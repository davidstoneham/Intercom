package com.dstoneham.intercom.link

import java.nio.ByteBuffer
import java.security.MessageDigest

/** Rotating advertisement tag: truncated HMAC(pairKey, bucket || deviceId). */
object DiscoveryTag {
    const val BUCKET_MS = 15L * 60L * 1000L
    const val TAG_LEN = 8

    fun bucket(nowMs: Long): Long = Math.floorDiv(nowMs, BUCKET_MS)

    fun compute(pairKey: ByteArray, bucket: Long, deviceId: ByteArray): ByteArray {
        val data = ByteBuffer.allocate(8 + deviceId.size).putLong(bucket).put(deviceId).array()
        return Hkdf.hmac(pairKey, data).copyOf(TAG_LEN)
    }

    fun current(pairKey: ByteArray, nowMs: Long, deviceId: ByteArray): ByteArray =
        compute(pairKey, bucket(nowMs), deviceId)

    /** Accepts the current bucket and both adjacent ones (clock skew / rotation edges). */
    fun verify(pairKey: ByteArray, nowMs: Long, deviceId: ByteArray, tag: ByteArray): Boolean {
        if (tag.size != TAG_LEN) return false
        val b = bucket(nowMs)
        var ok = false
        for (d in -1L..1L) {
            if (MessageDigest.isEqual(compute(pairKey, b + d, deviceId), tag)) ok = true
        }
        return ok
    }
}

/** Advertisement service data layout: head(8) || psm(2, big-endian). Head is a tag or a device ID. */
object DiscoveryPayload {
    const val HEAD_LEN = 8

    class Decoded(val head: ByteArray, val psm: Int)

    fun encode(head: ByteArray, psm: Int): ByteArray {
        require(head.size == HEAD_LEN)
        return ByteBuffer.allocate(HEAD_LEN + 2).put(head).putShort(psm.toShort()).array()
    }

    fun decode(data: ByteArray?): Decoded? {
        if (data == null || data.size < HEAD_LEN + 2) return null
        val head = data.copyOfRange(0, HEAD_LEN)
        val psm = ((data[HEAD_LEN].toInt() and 0xFF) shl 8) or (data[HEAD_LEN + 1].toInt() and 0xFF)
        return Decoded(head, psm)
    }
}
