#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <zstd.h>

static const jlong END_BIT = 1LL << 62;

JNIEXPORT jlong JNICALL
Java_app_pocketfoundry_core_system_NativeZstd_openDecompress(JNIEnv *env, jclass cls) {
    (void) env;
    (void) cls;
    ZSTD_DCtx *dctx = ZSTD_createDCtx();
    return (jlong) (intptr_t) dctx;
}

JNIEXPORT jlong JNICALL
Java_app_pocketfoundry_core_system_NativeZstd_decompress(JNIEnv *env, jclass cls, jlong handle,
                                                         jbyteArray in, jint inOff, jint inLen,
                                                         jbyteArray out, jint outOff, jint outLen) {
    (void) cls;
    ZSTD_DCtx *dctx = (ZSTD_DCtx *) (intptr_t) handle;
    jbyte *inBytes = (*env)->GetByteArrayElements(env, in, NULL);
    if (!inBytes)
        return -1;
    jbyte *outBytes = (*env)->GetByteArrayElements(env, out, NULL);
    if (!outBytes) {
        (*env)->ReleaseByteArrayElements(env, in, inBytes, JNI_ABORT);
        return -1;
    }

    ZSTD_inBuffer input = { inBytes + inOff, (size_t) inLen, 0 };
    ZSTD_outBuffer output = { outBytes + outOff, (size_t) outLen, 0 };
    size_t ret = ZSTD_decompressStream(dctx, &output, &input);

    (*env)->ReleaseByteArrayElements(env, out, outBytes, 0);
    (*env)->ReleaseByteArrayElements(env, in, inBytes, JNI_ABORT);

    if (ZSTD_isError(ret))
        return -(jlong) (ZSTD_getErrorCode(ret) + 1);
    return ((jlong) input.pos << 32) | (jlong) output.pos | (ret == 0 ? END_BIT : 0);
}

JNIEXPORT void JNICALL
Java_app_pocketfoundry_core_system_NativeZstd_closeDecompress(JNIEnv *env, jclass cls, jlong handle) {
    (void) env;
    (void) cls;
    ZSTD_freeDCtx((ZSTD_DCtx *) (intptr_t) handle);
}

JNIEXPORT jlong JNICALL
Java_app_pocketfoundry_core_system_NativeZstd_openCompress(JNIEnv *env, jclass cls, jint level, jlong pledgedSize) {
    (void) env;
    (void) cls;
    ZSTD_CCtx *cctx = ZSTD_createCCtx();
    if (!cctx)
        return 0;
    if (ZSTD_isError(ZSTD_CCtx_setParameter(cctx, ZSTD_c_compressionLevel, level)) ||
        ZSTD_isError(ZSTD_CCtx_setParameter(cctx, ZSTD_c_checksumFlag, 1))) {
        ZSTD_freeCCtx(cctx);
        return 0;
    }
    if (pledgedSize >= 0 &&
        ZSTD_isError(ZSTD_CCtx_setPledgedSrcSize(cctx, (unsigned long long) pledgedSize))) {
        ZSTD_freeCCtx(cctx);
        return 0;
    }
    return (jlong) (intptr_t) cctx;
}

JNIEXPORT jlong JNICALL
Java_app_pocketfoundry_core_system_NativeZstd_compress(JNIEnv *env, jclass cls, jlong handle,
                                                       jbyteArray in, jint inOff, jint inLen,
                                                       jbyteArray out, jint outOff, jint outLen,
                                                       jboolean endStream) {
    (void) cls;
    ZSTD_CCtx *cctx = (ZSTD_CCtx *) (intptr_t) handle;
    jbyte *inBytes = (*env)->GetByteArrayElements(env, in, NULL);
    if (!inBytes)
        return -1;
    jbyte *outBytes = (*env)->GetByteArrayElements(env, out, NULL);
    if (!outBytes) {
        (*env)->ReleaseByteArrayElements(env, in, inBytes, JNI_ABORT);
        return -1;
    }

    ZSTD_inBuffer input = { inBytes + inOff, (size_t) inLen, 0 };
    ZSTD_outBuffer output = { outBytes + outOff, (size_t) outLen, 0 };
    size_t ret = ZSTD_compressStream2(cctx, &output, &input, endStream ? ZSTD_e_end : ZSTD_e_continue);

    (*env)->ReleaseByteArrayElements(env, out, outBytes, 0);
    (*env)->ReleaseByteArrayElements(env, in, inBytes, JNI_ABORT);

    if (ZSTD_isError(ret))
        return -(jlong) (ZSTD_getErrorCode(ret) + 1);
    return ((jlong) input.pos << 32) | (jlong) output.pos | (endStream && ret == 0 ? END_BIT : 0);
}

JNIEXPORT void JNICALL
Java_app_pocketfoundry_core_system_NativeZstd_closeCompress(JNIEnv *env, jclass cls, jlong handle) {
    (void) env;
    (void) cls;
    ZSTD_freeCCtx((ZSTD_CCtx *) (intptr_t) handle);
}
