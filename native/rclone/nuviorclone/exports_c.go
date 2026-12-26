package main

/*
#include <stdlib.h>
*/
import "C"

import "unsafe"

// NuvioRcloneInitialize returns NULL on success, or an error message the caller frees with NuvioRcloneFree.
//
//export NuvioRcloneInitialize
func NuvioRcloneInitialize(configPath *C.char, tpsLimit C.double) *C.char {
	if err := initialize(C.GoString(configPath), float64(tpsLimit)); err != nil {
		return C.CString(err.Error())
	}
	return nil
}

// NuvioRcloneRPC returns the JSON output, which the caller frees with NuvioRcloneFree, and stores the HTTP status.
//
//export NuvioRcloneRPC
func NuvioRcloneRPC(method *C.char, input *C.char, status *C.int) *C.char {
	output, st := rpc(C.GoString(method), C.GoString(input))
	*status = C.int(st)
	return C.CString(output)
}

// NuvioRcloneFree releases a string returned by the functions above.
//
//export NuvioRcloneFree
func NuvioRcloneFree(p *C.char) {
	C.free(unsafe.Pointer(p))
}
