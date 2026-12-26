package com.dstoneham.intercom.link

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PacketTest {
    @Test
    fun headerRoundTripsAllTypes() {
        for (type in PacketType.values()) {
            val h = PacketCodec.writeHeader(type, 0xABCD, -12345, 0xFFFFFFF0L)
            assertThat(h.size).isEqualTo(PacketCodec.HEADER_SIZE)
            val wire = PacketCodec.frame(h, ByteArray(20) { it.toByte() })
            val parsed = PacketCodec.readHeader(wire)
            assertThat(parsed).isEqualTo(PacketHeader(type, 0xABCD, -12345, 0xFFFFFFF0L))
        }
    }

    @Test
    fun splitReturnsBodyIncludingTag() {
        val body = ByteArray(PacketCodec.TAG_SIZE + 5) { (it + 1).toByte() }
        val wire = PacketCodec.frame(PacketCodec.writeHeader(PacketType.AUDIO, 1, 2, 3), body)
        val (header, rest) = PacketCodec.split(wire)!!
        assertThat(header.type).isEqualTo(PacketType.AUDIO)
        assertThat(rest).isEqualTo(body)
    }

    @Test
    fun rejectsShortAndUnknownType() {
        assertThat(PacketCodec.readHeader(ByteArray(10))).isNull()
        assertThat(PacketCodec.readHeader(ByteArray(PacketCodec.HEADER_SIZE + PacketCodec.TAG_SIZE - 1))).isNull()
        val bad = ByteArray(PacketCodec.HEADER_SIZE + PacketCodec.TAG_SIZE)
        bad[0] = 99
        assertThat(PacketCodec.readHeader(bad)).isNull()
    }

    @Test
    fun seqIsMaskedTo16Bits() {
        val h = PacketCodec.writeHeader(PacketType.PING, 0x1FFFF, 0, 0)
        val parsed = PacketCodec.readHeader(h + ByteArray(PacketCodec.TAG_SIZE))!!
        assertThat(parsed.seq).isEqualTo(0xFFFF)
    }

    @Test
    fun framingRoundTripAndEof() {
        val a = ByteArray(300) { it.toByte() }
        val b = ByteArray(0)
        val stream = java.io.ByteArrayInputStream(Framing.encode(a) + Framing.encode(b))
        assertThat(Framing.readFrame(stream)).isEqualTo(a)
        assertThat(Framing.readFrame(stream)).isEqualTo(b)
        assertThat(Framing.readFrame(stream)).isNull()
    }

    @Test
    fun peerStateRoundTrip() {
        for (v in 0..7) {
            val s = PeerState((v and 1) != 0, (v and 2) != 0, (v and 4) != 0)
            assertThat(PeerState.decode(s.encode())).isEqualTo(s)
        }
        assertThat(PeerState.decode(ByteArray(0))).isNull()
    }

    @Test
    fun discoveryPayloadRoundTrip() {
        val head = ByteArray(8) { (it * 3).toByte() }
        val d = DiscoveryPayload.decode(DiscoveryPayload.encode(head, 0x93))!!
        assertThat(d.head).isEqualTo(head)
        assertThat(d.psm).isEqualTo(0x93)
        assertThat(DiscoveryPayload.decode(ByteArray(5))).isNull()
    }

    @Test
    fun roleSelectionLowerIdIsServer() {
        val low = byteArrayOf(0x01, 0x7F)
        val high = byteArrayOf(0x01, 0x80.toByte())
        assertThat(Roles.isServer(low, high)).isTrue()
        assertThat(Roles.isServer(high, low)).isFalse()
        assertThat(Roles.isServer(low, low)).isFalse()
    }
}
