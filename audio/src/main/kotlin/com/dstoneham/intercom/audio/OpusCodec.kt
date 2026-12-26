package com.dstoneham.intercom.audio

/** JNI entry points. Names must match opus_jni.c exactly. */
object OpusNative {
    init {
        System.loadLibrary("intercom_opus")
    }

    external fun encoderCreate(sampleRate: Int, bitrate: Int, lossPercent: Int): Long
    external fun encoderEncode(handle: Long, pcm: ShortArray, frameSize: Int, out: ByteArray, maxBytes: Int): Int
    external fun encoderDestroy(handle: Long)
    external fun decoderCreate(sampleRate: Int): Long
    external fun decoderDecode(handle: Long, data: ByteArray?, len: Int, out: ShortArray, frameSize: Int, fec: Int): Int
    external fun decoderDestroy(handle: Long)
}

object OpusCodec {
    const val SAMPLE_RATE = 16_000
    const val FRAME_MS = 10
    const val FRAME_SAMPLES = SAMPLE_RATE * FRAME_MS / 1000 // 160
    const val BITRATE = 24_000
    const val EXPECTED_LOSS_PERCENT = 5
    const val MAX_PACKET_BYTES = 400
}

/** 16 kHz mono VoIP encoder, 10 ms frames, in-band FEC and DTX on. */
class OpusEncoder : AutoCloseable {
    private var handle: Long =
        OpusNative.encoderCreate(OpusCodec.SAMPLE_RATE, OpusCodec.BITRATE, OpusCodec.EXPECTED_LOSS_PERCENT)

    init {
        check(handle != 0L) { "opus_encoder_create failed" }
    }

    /** Encodes exactly [OpusCodec.FRAME_SAMPLES] samples; returns packet size in bytes or a negative error. */
    @Synchronized
    fun encode(pcm: ShortArray, out: ByteArray): Int {
        check(handle != 0L) { "encoder closed" }
        require(pcm.size >= OpusCodec.FRAME_SAMPLES) { "need ${OpusCodec.FRAME_SAMPLES} samples" }
        return OpusNative.encoderEncode(handle, pcm, OpusCodec.FRAME_SAMPLES, out, out.size)
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) {
            OpusNative.encoderDestroy(handle)
            handle = 0L
        }
    }
}

/** 16 kHz mono decoder with packet-loss concealment and FEC recovery. */
class OpusDecoder : AutoCloseable {
    private var handle: Long = OpusNative.decoderCreate(OpusCodec.SAMPLE_RATE)

    init {
        check(handle != 0L) { "opus_decoder_create failed" }
    }

    /** Decodes a packet; returns samples written (normally 160) or a negative error. */
    @Synchronized
    fun decode(payload: ByteArray, out: ShortArray): Int {
        check(handle != 0L) { "decoder closed" }
        return OpusNative.decoderDecode(handle, payload, payload.size, out, OpusCodec.FRAME_SAMPLES, 0)
    }

    /** Packet loss concealment for one missing frame. */
    @Synchronized
    fun decodeLost(out: ShortArray): Int {
        check(handle != 0L) { "decoder closed" }
        return OpusNative.decoderDecode(handle, null, 0, out, OpusCodec.FRAME_SAMPLES, 0)
    }

    /** Recovers the missing frame preceding [next] from [next]'s in-band FEC data. */
    @Synchronized
    fun decodeFec(next: ByteArray, out: ShortArray): Int {
        check(handle != 0L) { "decoder closed" }
        return OpusNative.decoderDecode(handle, next, next.size, out, OpusCodec.FRAME_SAMPLES, 1)
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) {
            OpusNative.decoderDestroy(handle)
            handle = 0L
        }
    }
}
