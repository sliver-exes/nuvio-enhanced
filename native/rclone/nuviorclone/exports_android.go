//go:build android

package main

/*
#include <jni.h>

static jsize nuvioLength(JNIEnv *env, jbyteArray a) {
	return (*env)->GetArrayLength(env, a);
}

static void nuvioRead(JNIEnv *env, jbyteArray a, jsize n, char *dst) {
	(*env)->GetByteArrayRegion(env, a, 0, n, (jbyte *)dst);
}

static jbyteArray nuvioBytes(JNIEnv *env, const char *src, jsize n) {
	jbyteArray a = (*env)->NewByteArray(env, n);
	if (a != NULL && n > 0) {
		(*env)->SetByteArrayRegion(env, a, 0, n, (const jbyte *)src);
	}
	return a;
}
*/
import "C"

import (
	"strconv"
	"unsafe"
)

// Strings cross the boundary as UTF-8 byte arrays: GetStringUTFChars returns modified UTF-8,
// which mangles characters outside the BMP (emoji in file names).

func readBytes(env *C.JNIEnv, a C.jbyteArray) string {
	n := C.nuvioLength(env, a)
	if n <= 0 {
		return ""
	}
	buf := make([]byte, int(n))
	C.nuvioRead(env, a, n, (*C.char)(unsafe.Pointer(&buf[0])))
	return string(buf)
}

func newBytes(env *C.JNIEnv, s string) C.jbyteArray {
	if s == "" {
		return C.nuvioBytes(env, nil, 0)
	}
	b := []byte(s)
	return C.nuvioBytes(env, (*C.char)(unsafe.Pointer(&b[0])), C.jsize(len(b)))
}

// Java: RcloneJni.nativeInitialize(configPath: ByteArray, tpsLimit: Double): ByteArray
// An empty result means success, anything else is the error message.
//
//export Java_com_nuvio_app_features_rclone_RcloneJni_nativeInitialize
func Java_com_nuvio_app_features_rclone_RcloneJni_nativeInitialize(env *C.JNIEnv, thiz C.jobject, configPath C.jbyteArray, tpsLimit C.jdouble) C.jbyteArray {
	if err := initialize(readBytes(env, configPath), float64(tpsLimit)); err != nil {
		return newBytes(env, err.Error())
	}
	return newBytes(env, "")
}

// Java: RcloneJni.nativeRpc(method: ByteArray, input: ByteArray): ByteArray
// The result is "<status>\n<json output>".
//
//export Java_com_nuvio_app_features_rclone_RcloneJni_nativeRpc
func Java_com_nuvio_app_features_rclone_RcloneJni_nativeRpc(env *C.JNIEnv, thiz C.jobject, method C.jbyteArray, input C.jbyteArray) C.jbyteArray {
	output, status := rpc(readBytes(env, method), readBytes(env, input))
	return newBytes(env, strconv.Itoa(status)+"\n"+output)
}

// Java: RcloneJni.nativeFreeMemory()
// Runs debug.FreeOSMemory. A library built before this existed has no such symbol; the app then falls back to
// the core/gc rc call.
//
//export Java_com_nuvio_app_features_rclone_RcloneJni_nativeFreeMemory
func Java_com_nuvio_app_features_rclone_RcloneJni_nativeFreeMemory(env *C.JNIEnv, thiz C.jobject) {
	freeMemory()
}
