#ifndef NUVIO_RCLONE_H
#define NUVIO_RCLONE_H

// C entry points of libnuviorclone.a (iOS). Implemented in native/rclone/nuviorclone/exports_c.go.
// Strings are UTF-8. Returned strings are released with NuvioRcloneFree.

// Returns NULL on success, otherwise an error message.
extern char *NuvioRcloneInitialize(const char *configPath, double tpsLimit);

// Runs one rc call and returns its JSON output. *status receives the HTTP status, 200 for success.
extern char *NuvioRcloneRPC(const char *method, const char *input, int *status);

extern void NuvioRcloneFree(char *p);

#endif
