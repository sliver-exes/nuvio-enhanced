package main

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/rclone/rclone/fs/fshttp"
)

// The serve/start request is the one the app sends: native/rclone/testdata/serve-start.json is also
// checked against the Kotlin builder (RcloneServeTest), so both sides agree on the exact parameters.

func call(t *testing.T, method, input string) map[string]any {
	t.Helper()
	out, status := rpc(method, input)
	if status != 200 {
		t.Fatalf("%s returned %d: %s", method, status, out)
	}
	var m map[string]any
	if err := json.Unmarshal([]byte(out), &m); err != nil {
		t.Fatalf("%s returned invalid JSON: %v: %s", method, err, out)
	}
	return m
}

func TestLibrary(t *testing.T) {
	dir := t.TempDir()
	data := filepath.Join(dir, "data")
	if err := os.Mkdir(data, 0o755); err != nil {
		t.Fatal(err)
	}
	payload := []byte("0123456789abcdefghijklmnopqrstuvwxyz")
	file := filepath.Join(data, "movie.mkv")
	if err := os.WriteFile(file, payload, 0o644); err != nil {
		t.Fatal(err)
	}
	conf := filepath.Join(dir, "rclone.conf")
	if err := os.WriteFile(conf, []byte("[loc]\ntype = local\n"), 0o600); err != nil {
		t.Fatal(err)
	}

	if err := initialize(conf, 12); err != nil {
		t.Fatal(err)
	}
	if err := initialize(conf, 12); err == nil {
		t.Fatal("a second initialize must fail")
	}

	opts := call(t, "options/get", "{}")
	main, _ := opts["main"].(map[string]any)
	if got, _ := main["TPSLimit"].(float64); got != 12 {
		t.Fatalf("TPSLimit = %v, want 12", main["TPSLimit"])
	}

	if got, _ := main["TPSLimitBurst"].(float64); got != 1 {
		t.Fatalf("TPSLimitBurst = %v, want 1", main["TPSLimitBurst"])
	}

	limiterIsRunning(t)
	freeMemory()

	remotes := call(t, "config/listremotes", "{}")
	if list, _ := remotes["remotes"].([]any); len(list) != 1 || list[0] != "loc" {
		t.Fatalf("remotes = %v", remotes["remotes"])
	}

	listing := call(t, "operations/list", `{"fs":"loc:`+data+`","remote":""}`)
	items, _ := listing["list"].([]any)
	if len(items) != 1 || items[0].(map[string]any)["Name"] != "movie.mkv" {
		t.Fatalf("listing = %v", listing)
	}

	// A change rclone makes to a remote (this is the path a refreshed OAuth token takes: oauthutil.PutToken
	// -> config.SetValueAndSave -> configfile.Storage.Save) lands in the config file we pointed it at.
	call(t, "config/update", `{"name":"loc","parameters":{"nounc":"true"}}`)
	saved, err := os.ReadFile(conf)
	if err != nil || !strings.Contains(string(saved), "nounc = true") {
		t.Fatalf("config change was not written to %s: %q %v", conf, saved, err)
	}

	goldenPath := os.Getenv("NUVIORCLONE_GOLDEN")
	if goldenPath == "" {
		goldenPath = filepath.Join("..", "testdata", "serve-start.json")
	}
	golden, err := os.ReadFile(goldenPath)
	if err != nil {
		t.Fatal(err)
	}
	request := string(golden)
	for k, v := range map[string]string{"__FS__": "loc:" + data, "__USER__": "nuvio-user", "__PASS__": "nuvio-pass"} {
		request = strings.ReplaceAll(request, k, v)
	}
	started := call(t, "serve/start", request)
	id, _ := started["id"].(string)
	addr, _ := started["addr"].(string)
	if !strings.HasPrefix(addr, "127.0.0.1:") || strings.HasSuffix(addr, ":0") {
		t.Fatalf("server address = %q", addr)
	}
	defer call(t, "serve/stop", `{"id":"`+id+`"}`)

	url := "http://" + addr + "/movie.mkv"
	do := func(method string, auth bool, rangeHeader string) *http.Response {
		req, err := http.NewRequest(method, url, strings.NewReader("overwrite"))
		if err != nil {
			t.Fatal(err)
		}
		if auth {
			req.SetBasicAuth("nuvio-user", "nuvio-pass")
		}
		if rangeHeader != "" {
			req.Header.Set("Range", rangeHeader)
		}
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		return resp
	}

	if resp := do("GET", false, ""); resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("GET without credentials = %d, want 401", resp.StatusCode)
	}
	resp := do("GET", true, "bytes=10-19")
	body, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if resp.StatusCode != http.StatusPartialContent || string(body) != "abcdefghij" {
		t.Fatalf("range GET = %d %q, want 206 \"abcdefghij\"", resp.StatusCode, body)
	}
	for _, method := range []string{"PUT", "POST", "DELETE", "MKCOL"} {
		resp := do(method, true, "")
		resp.Body.Close()
		if resp.StatusCode < 400 {
			t.Fatalf("%s with credentials = %d, want a refusal", method, resp.StatusCode)
		}
	}
	after, err := os.ReadFile(file)
	if err != nil || string(after) != string(payload) {
		t.Fatalf("served file changed: %q %v", after, err)
	}
}

// limiterIsRunning proves the bucket exists, not just the option: options/get only shows the stored value, while
// the limiter is built by accounting.Start inside librclone.Initialize (rclone v1.76.0 fs/accounting/tpslimit.go:16-23)
// and waited on in fshttp.Transport.RoundTrip (fs/fshttp/http.go:651). Nine requests at 12 per second with a burst of
// one cannot finish in under 8/12 s; with no bucket they take a few milliseconds on loopback.
func limiterIsRunning(t *testing.T) {
	t.Helper()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {}))
	defer srv.Close()
	client := fshttp.NewClient(context.Background())
	start := time.Now()
	for i := 0; i < 9; i++ {
		resp, err := client.Get(srv.URL)
		if err != nil {
			t.Fatal(err)
		}
		resp.Body.Close()
	}
	if took := time.Since(start); took < 600*time.Millisecond {
		t.Fatalf("9 requests took %v: the 12 transactions per second limiter is not running", took)
	}
}
