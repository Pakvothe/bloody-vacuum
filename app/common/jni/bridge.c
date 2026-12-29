// JNI side shared by every app. core_call() comes from core_direct.c (64-bit) or core_wasm.c (32-bit).
#include <jni.h>
#include <stdlib.h>
#include "core.h"

JNIEXPORT jint JNICALL Java_ar_fran_bloody_NativeCore_call(JNIEnv *j, jclass c, jint op, jbyteArray in, jbyteArray out) {
    (void) c;
    jsize n = (*j)->GetArrayLength(j, in), cap = (*j)->GetArrayLength(j, out);
    uint8_t *a = malloc(n > 0 ? (size_t) n : 1), *b = malloc(cap > 0 ? (size_t) cap : 1);
    jint r = CORE_FAILED;
    if (a && b) {
        (*j)->GetByteArrayRegion(j, in, 0, n, (jbyte *) a);
        r = core_call((uint32_t) op, a, (uint32_t) n, b, (uint32_t) cap);
        if (r > cap) r = CORE_FAILED;
        if (r > 0) (*j)->SetByteArrayRegion(j, out, 0, r, (jbyte *) b);
    }
    free(a);
    free(b);
    return r;
}
