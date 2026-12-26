// Package main builds rclone as the in-process library Nuvio calls for its cloud browser.
//
// The workflow copies this directory into an rclone checkout as cmd/nuviorclone and builds it
// as a c-shared library (Android, JNI exports) or a c-archive (iOS, plain C exports). librclone's
// own cgo package is not used because it does not link the "serve" commands, which Nuvio needs
// for streaming, and it has no way to set the transactions-per-second limit.
package main

import (
	"context"
	"errors"
	"runtime/debug"
	"sync"

	"github.com/rclone/rclone/fs"
	"github.com/rclone/rclone/fs/config"
	"github.com/rclone/rclone/librclone/librclone"

	// The common backend set; anything else in a config is reported as unsupported by the bridge.
	_ "github.com/rclone/rclone/backend/alias"
	_ "github.com/rclone/rclone/backend/b2"
	_ "github.com/rclone/rclone/backend/combine"
	_ "github.com/rclone/rclone/backend/crypt"
	_ "github.com/rclone/rclone/backend/drive"
	_ "github.com/rclone/rclone/backend/dropbox"
	_ "github.com/rclone/rclone/backend/ftp"
	_ "github.com/rclone/rclone/backend/http"
	_ "github.com/rclone/rclone/backend/local"
	_ "github.com/rclone/rclone/backend/mega"
	_ "github.com/rclone/rclone/backend/onedrive"
	_ "github.com/rclone/rclone/backend/pcloud"
	_ "github.com/rclone/rclone/backend/s3"
	_ "github.com/rclone/rclone/backend/sftp"
	_ "github.com/rclone/rclone/backend/union"
	_ "github.com/rclone/rclone/backend/webdav"
	_ "github.com/rclone/rclone/cmd/serve/http" // registers serve/start type=http (pulls in cmd/serve)
	_ "github.com/rclone/rclone/fs/operations"  // operations/list, operations/stat
)

var (
	initMu      sync.Mutex
	initialized bool
)

// initialize points rclone at its config file and starts the library. The transactions-per-second
// limiter is built once, by accounting.Start inside librclone.Initialize, from the global config
// at that moment, so the limit has to be set before that call: an options/set afterwards changes
// the stored value but never starts the limiter (fs/accounting/tpslimit.go:16-23).
//
// The limiter is one package-level bucket (tpslimit.go:11) that every transaction waits on:
// fshttp.Transport.RoundTrip (fs/fshttp/http.go:651) for every HTTP based backend including mega, which builds
// its client with fshttp.NewClient (backend/mega/mega.go:257), plus the two backends that do not use HTTP,
// sftp (backend/sftp/sftp.go:909) and ftp (backend/ftp/ftp.go:566). Burst is pinned to 1 so the limit is a
// steady rate. The log level is pinned to NOTICE: INFO and DEBUG lines carry URLs and request details.
func initialize(configPath string, tpsLimit float64) error {
	initMu.Lock()
	defer initMu.Unlock()
	if initialized {
		return errors.New("rclone is already initialized")
	}
	if configPath == "" {
		return errors.New("empty rclone config path")
	}
	if err := config.SetConfigPath(configPath); err != nil {
		return err
	}
	cfg := fs.GetConfig(context.Background())
	cfg.TPSLimit = tpsLimit
	cfg.TPSLimitBurst = 1
	cfg.LogLevel = fs.LogLevelNotice
	librclone.Initialize()
	initialized = true
	return nil
}

// rpc runs one rc call. status is an HTTP status, 200 for success.
func rpc(method, input string) (output string, status int) {
	return librclone.RPC(method, input)
}

// freeMemory returns what the Go runtime has freed back to the operating system. It runs a collection
// first, which is what debug.FreeOSMemory does. The app calls it after the local servers were stopped for
// being idle.
func freeMemory() {
	debug.FreeOSMemory()
}

func main() {}
