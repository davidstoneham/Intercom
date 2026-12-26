#include <jni.h>
#include <opus.h>
#include <stddef.h>
#include <stdint.h>

#define MAX_PACKET_BYTES 1500
#define MAX_FRAME_SAMPLES 5760

JNIEXPORT jlong JNICALL
Java_com_dstoneham_intercom_audio_OpusNative_encoderCreate(
        JNIEnv *env, jobject thiz, jint sampleRate, jint bitrate, jint lossPercent) {
    int err = 0;
    OpusEncoder *enc = opus_encoder_create(sampleRate, 1, OPUS_APPLICATION_VOIP, &err);
    if (err != OPUS_OK || enc == NULL) {
        return 0;
    }
    opus_encoder_ctl(enc, OPUS_SET_BITRATE(bitrate));
    opus_encoder_ctl(enc, OPUS_SET_SIGNAL(OPUS_SIGNAL_VOICE));
    opus_encoder_ctl(enc, OPUS_SET_INBAND_FEC(1));
    opus_encoder_ctl(enc, OPUS_SET_DTX(1));
    opus_encoder_ctl(enc, OPUS_SET_PACKET_LOSS_PERC(lossPercent));
    opus_encoder_ctl(enc, OPUS_SET_COMPLEXITY(5));
    return (jlong) (intptr_t) enc;
}

JNIEXPORT jint JNICALL
Java_com_dstoneham_intercom_audio_OpusNative_encoderEncode(
        JNIEnv *env, jobject thiz, jlong handle, jshortArray pcm, jint frameSize,
        jbyteArray out, jint maxBytes) {
    OpusEncoder *enc = (OpusEncoder *) (intptr_t) handle;
    if (enc == NULL || frameSize <= 0 || frameSize > MAX_FRAME_SAMPLES) {
        return OPUS_BAD_ARG;
    }
    if (maxBytes > MAX_PACKET_BYTES) {
        maxBytes = MAX_PACKET_BYTES;
    }
    if (maxBytes <= 0) {
        return OPUS_BAD_ARG;
    }
    opus_int16 in[MAX_FRAME_SAMPLES];
    unsigned char buf[MAX_PACKET_BYTES];
    (*env)->GetShortArrayRegion(env, pcm, 0, frameSize, (jshort *) in);
    if ((*env)->ExceptionCheck(env)) {
        return OPUS_BAD_ARG;
    }
    int n = opus_encode(enc, in, frameSize, buf, maxBytes);
    if (n > 0) {
        (*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte *) buf);
    }
    return n;
}

JNIEXPORT void JNICALL
Java_com_dstoneham_intercom_audio_OpusNative_encoderDestroy(
        JNIEnv *env, jobject thiz, jlong handle) {
    OpusEncoder *enc = (OpusEncoder *) (intptr_t) handle;
    if (enc != NULL) {
        opus_encoder_destroy(enc);
    }
}

JNIEXPORT jlong JNICALL
Java_com_dstoneham_intercom_audio_OpusNative_decoderCreate(
        JNIEnv *env, jobject thiz, jint sampleRate) {
    int err = 0;
    OpusDecoder *dec = opus_decoder_create(sampleRate, 1, &err);
    if (err != OPUS_OK || dec == NULL) {
        return 0;
    }
    return (jlong) (intptr_t) dec;
}

/* data == NULL (or len <= 0) requests packet loss concealment. fec != 0 decodes the
 * in-band FEC data carried by `data` (the packet following the lost one). */
JNIEXPORT jint JNICALL
Java_com_dstoneham_intercom_audio_OpusNative_decoderDecode(
        JNIEnv *env, jobject thiz, jlong handle, jbyteArray data, jint len,
        jshortArray out, jint frameSize, jint fec) {
    OpusDecoder *dec = (OpusDecoder *) (intptr_t) handle;
    if (dec == NULL || frameSize <= 0 || frameSize > MAX_FRAME_SAMPLES) {
        return OPUS_BAD_ARG;
    }
    opus_int16 pcm[MAX_FRAME_SAMPLES];
    unsigned char buf[MAX_PACKET_BYTES];
    const unsigned char *in = NULL;
    int inLen = 0;
    if (data != NULL && len > 0) {
        if (len > MAX_PACKET_BYTES) {
            return OPUS_BAD_ARG;
        }
        (*env)->GetByteArrayRegion(env, data, 0, len, (jbyte *) buf);
        if ((*env)->ExceptionCheck(env)) {
            return OPUS_BAD_ARG;
        }
        in = buf;
        inLen = len;
    }
    int n = opus_decode(dec, in, inLen, pcm, frameSize, fec ? 1 : 0);
    if (n > 0) {
        (*env)->SetShortArrayRegion(env, out, 0, n, (const jshort *) pcm);
    }
    return n;
}

JNIEXPORT void JNICALL
Java_com_dstoneham_intercom_audio_OpusNative_decoderDestroy(
        JNIEnv *env, jobject thiz, jlong handle) {
    OpusDecoder *dec = (OpusDecoder *) (intptr_t) handle;
    if (dec != NULL) {
        opus_decoder_destroy(dec);
    }
}
