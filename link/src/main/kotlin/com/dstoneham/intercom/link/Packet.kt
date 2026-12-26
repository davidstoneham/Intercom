package com.dstoneham.intercom.link

import java.nio.ByteBuffer

enum class PacketType(val code: Int) {
    AUDIO(1),
    PING(2),
    PONG(3),
    STATE(4),
    LINK_SWITCH(5),
    BYE(6);

    companion object {
        fun fromCode(code: Int): PacketType? = values().firstOrNull { it.code == code }
    }
}

/** A decrypted packet. [seq] is a 16-bit application sequence (audio sequence for AUDIO). */
class Packet(
    val type: PacketType,
    val seq: Int,
    val timestamp: Int,
    val payload: ByteArray,
)

/**
 * Cleartext header, also used as AEAD associated data.
 * [counter] is the 32-bit per-session send counter that forms the nonce.
 */
data class PacketHeader(
    val type: PacketType,
    val seq: Int,
    val timestamp: Int,
    val counter: Long,
)

/**
 * Wire layout: type(1) seq(2) timestamp(4) counter(4) | ciphertext | tag(16).
 * All integers big-endian.
 */
object PacketCodec {
    const val HEADER_SIZE = 11
    const val TAG_SIZE = 16
    const val MAX_COUNTER = 0xFFFFFFFFL

    fun writeHeader(type: PacketType, seq: Int, timestamp: Int, counter: Long): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_SIZE)
        buf.put(type.code.toByte())
        buf.putShort((seq and 0xFFFF).toShort())
        buf.putInt(timestamp)
        buf.putInt(counter.toInt())
        return buf.array()
    }

    /** Parses the header of a full wire packet; null if too short or of unknown type. */
    fun readHeader(wire: ByteArray): PacketHeader? {
        if (wire.size < HEADER_SIZE + TAG_SIZE) return null
        val buf = ByteBuffer.wrap(wire)
        val type = PacketType.fromCode(buf.get().toInt() and 0xFF) ?: return null
        val seq = buf.short.toInt() and 0xFFFF
        val ts = buf.int
        val counter = buf.int.toLong() and 0xFFFFFFFFL
        return PacketHeader(type, seq, ts, counter)
    }

    fun frame(header: ByteArray, body: ByteArray): ByteArray = header + body

    /** Splits a wire packet into its header and (ciphertext + tag) body. */
    fun split(wire: ByteArray): Pair<PacketHeader, ByteArray>? {
        val header = readHeader(wire) ?: return null
        return Pair(header, wire.copyOfRange(HEADER_SIZE, wire.size))
    }
}
