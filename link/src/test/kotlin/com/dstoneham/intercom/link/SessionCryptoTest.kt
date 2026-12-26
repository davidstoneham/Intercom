package com.dstoneham.intercom.link

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SessionCryptoTest {
    private val pairKey = ByteArray(32) { it.toByte() }
    private val nServer = ByteArray(16) { 1 }
    private val nClient = ByteArray(16) { 2 }

    private fun pair(): Pair<SessionCrypto, SessionCrypto> =
        Pair(
            SessionCrypto.derive(pairKey, nServer, nClient, true),
            SessionCrypto.derive(pairKey, nServer, nClient, false),
        )

    @Test
    fun roundTripBothDirections() {
        val (server, client) = pair()
        val w1 = server.seal(PacketType.AUDIO, 7, 1000, "hello".toByteArray())
        val r1 = client.open(w1) as OpenResult.Ok
        assertThat(String(r1.packet.payload)).isEqualTo("hello")
        assertThat(r1.packet.type).isEqualTo(PacketType.AUDIO)
        assertThat(r1.packet.seq).isEqualTo(7)
        assertThat(r1.packet.timestamp).isEqualTo(1000)

        val w2 = client.seal(PacketType.STATE, 0, 5, byteArrayOf(3))
        val r2 = server.open(w2) as OpenResult.Ok
        assertThat(r2.packet.payload).isEqualTo(byteArrayOf(3))
    }

    @Test
    fun emptyPayloadWorks() {
        val (server, client) = pair()
        val r = client.open(server.seal(PacketType.BYE, 0, 0, ByteArray(0))) as OpenResult.Ok
        assertThat(r.packet.payload).isEmpty()
    }

    @Test
    fun wireIsHeaderPlusPayloadPlusTag() {
        val (server, _) = pair()
        val w = server.seal(PacketType.AUDIO, 0, 0, ByteArray(30))
        assertThat(w.size).isEqualTo(PacketCodec.HEADER_SIZE + 30 + PacketCodec.TAG_SIZE)
    }

    @Test
    fun directionsUseDifferentKeys() {
        val (server, _) = pair()
        val other = SessionCrypto.derive(pairKey, nServer, nClient, true)
        // A packet sealed by the server must not open on another server-role instance.
        val w = server.seal(PacketType.AUDIO, 0, 0, byteArrayOf(1))
        assertThat(other.open(w)).isEqualTo(OpenResult.Invalid)
    }

    @Test
    fun tamperedCiphertextHeaderAndTagRejected() {
        val (server, client) = pair()
        val w = server.seal(PacketType.AUDIO, 1, 2, ByteArray(10) { 5 })
        for (idx in listOf(0, 3, 8, PacketCodec.HEADER_SIZE, w.size - 1)) {
            val t = w.copyOf()
            t[idx] = (t[idx].toInt() xor 1).toByte()
            assertThat(client.open(t)).isEqualTo(OpenResult.Invalid)
        }
        // The untampered packet still opens afterwards.
        assertThat(client.open(w)).isInstanceOf(OpenResult.Ok::class.java)
    }

    @Test
    fun truncatedRejected() {
        val (server, client) = pair()
        val w = server.seal(PacketType.AUDIO, 1, 2, ByteArray(10))
        assertThat(client.open(w.copyOf(w.size - 1))).isEqualTo(OpenResult.Invalid)
        assertThat(client.open(ByteArray(3))).isEqualTo(OpenResult.Invalid)
    }

    @Test
    fun replayRejected() {
        val (server, client) = pair()
        val w = server.seal(PacketType.AUDIO, 1, 2, ByteArray(4))
        assertThat(client.open(w)).isInstanceOf(OpenResult.Ok::class.java)
        assertThat(client.open(w)).isInstanceOf(OpenResult.Replay::class.java)
    }

    @Test
    fun outOfOrderWithinWindowAcceptedOnceAndOldRejected() {
        val (server, client) = pair()
        val wires = (0 until 100).map { server.seal(PacketType.AUDIO, it, it, byteArrayOf(it.toByte())) }
        assertThat(client.open(wires[99])).isInstanceOf(OpenResult.Ok::class.java)
        assertThat(client.open(wires[90])).isInstanceOf(OpenResult.Ok::class.java)
        assertThat(client.open(wires[90])).isInstanceOf(OpenResult.Replay::class.java)
        assertThat(client.open(wires[10])).isInstanceOf(OpenResult.Replay::class.java) // too old
        assertThat(client.open(wires[36])).isInstanceOf(OpenResult.Ok::class.java) // 63 behind: edge of window
        assertThat(client.open(wires[35])).isInstanceOf(OpenResult.Replay::class.java) // 64 behind
    }

    @Test
    fun noncesNeverRepeat() {
        val (server, _) = pair()
        val a = server.seal(PacketType.AUDIO, 0, 0, byteArrayOf(1, 2, 3))
        val b = server.seal(PacketType.AUDIO, 0, 0, byteArrayOf(1, 2, 3))
        assertThat(a).isNotEqualTo(b)
        val ha = PacketCodec.readHeader(a)!!
        val hb = PacketCodec.readHeader(b)!!
        assertThat(hb.counter).isEqualTo(ha.counter + 1)
    }

    @Test
    fun differentNoncesOrKeysDoNotInteroperate() {
        val server = SessionCrypto.derive(pairKey, nServer, nClient, true)
        val wrongNonce = SessionCrypto.derive(pairKey, nServer, ByteArray(16) { 9 }, false)
        val wrongKey = SessionCrypto.derive(ByteArray(32) { 7 }, nServer, nClient, false)
        val w = server.seal(PacketType.AUDIO, 0, 0, byteArrayOf(1))
        assertThat(wrongNonce.open(w)).isEqualTo(OpenResult.Invalid)
        assertThat(wrongKey.open(w)).isEqualTo(OpenResult.Invalid)
    }

    @Test
    fun hkdfMatchesRfc5869TestCase1() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = Bytes.fromHex("000102030405060708090a0b0c")
        val info = Bytes.fromHex("f0f1f2f3f4f5f6f7f8f9")
        val okm = Hkdf.derive(ikm, salt, info, 42)
        assertThat(Bytes.toHex(okm)).isEqualTo(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
        )
    }
}
