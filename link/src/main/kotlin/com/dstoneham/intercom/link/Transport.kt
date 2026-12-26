package com.dstoneham.intercom.link

import kotlinx.coroutines.flow.StateFlow
import java.io.IOException
import java.io.InputStream

/** A bidirectional datagram-ish pipe to the peer. Implementations own their threads. */
interface Transport {
    val kind: TransportKind

    /** True while the link can carry traffic. */
    val connected: StateFlow<Boolean>

    /** True once closed for good (failed or [close]d); a closed transport is never reused. */
    val isClosed: Boolean

    /** Called on an arbitrary I/O thread for every received frame. */
    var onReceive: ((ByteArray) -> Unit)?

    /** Queues a frame; never blocks. Returns false if it could not be queued. */
    fun send(data: ByteArray): Boolean

    fun close()
}

/** Stream framing: 2-byte big-endian length followed by the payload. */
object Framing {
    const val MAX_FRAME = 0xFFFF

    fun encode(payload: ByteArray): ByteArray {
        require(payload.size <= MAX_FRAME)
        val out = ByteArray(2 + payload.size)
        out[0] = (payload.size ushr 8).toByte()
        out[1] = payload.size.toByte()
        System.arraycopy(payload, 0, out, 2, payload.size)
        return out
    }

    /** Reads one frame; null on clean end of stream. Throws [IOException] on truncated data. */
    fun readFrame(input: InputStream): ByteArray? {
        val b0 = input.read()
        if (b0 < 0) return null
        val b1 = input.read()
        if (b1 < 0) throw IOException("truncated frame header")
        val len = (b0 shl 8) or b1
        val buf = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = input.read(buf, off, len - off)
            if (n < 0) throw IOException("truncated frame")
            off += n
        }
        return buf
    }
}
