package com.dstoneham.intercom.link

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PairingProtocolTest {
    private val idLow = ByteArray(8) { 1 }
    private val idHigh = ByteArray(8) { 2 }
    private val idThird = ByteArray(8) { 3 }

    private fun exchangeHellos(a: PairingProtocol, b: PairingProtocol) {
        val ha = a.start()
        val hb = b.start()
        a.onMessage(hb)
        b.onMessage(ha)
    }

    private fun code(p: PairingProtocol): String = (p.state as PairingProtocol.State.AwaitingConfirm).code

    @Test
    fun happyPath() {
        val a = PairingProtocol(idLow, "Alice")
        val b = PairingProtocol(idHigh, "Bob")
        exchangeHellos(a, b)
        assertThat(code(a)).matches("[0-9]{6}")
        assertThat(code(a)).isEqualTo(code(b))

        val ca = a.confirm()
        assertThat(a.state).isInstanceOf(PairingProtocol.State.AwaitingConfirm::class.java)
        val cb = b.confirm()
        for (m in ca) b.onMessage(m)
        for (m in cb) a.onMessage(m)

        val da = a.state as PairingProtocol.State.Done
        val db = b.state as PairingProtocol.State.Done
        assertThat(da.peer.pairKey).isEqualTo(db.peer.pairKey)
        assertThat(da.peer.pairKey.size).isEqualTo(32)
        assertThat(da.peer.peerId).isEqualTo(idHigh)
        assertThat(db.peer.peerId).isEqualTo(idLow)
        assertThat(da.peer.name).isEqualTo("Bob")
        assertThat(db.peer.name).isEqualTo("Alice")
    }

    @Test
    fun peerConfirmArrivingBeforeLocalConfirmStillCompletes() {
        val a = PairingProtocol(idLow, "A")
        val b = PairingProtocol(idHigh, "B")
        exchangeHellos(a, b)
        for (m in b.confirm()) a.onMessage(m)
        assertThat(a.state).isInstanceOf(PairingProtocol.State.AwaitingConfirm::class.java)
        val ca = a.confirm()
        assertThat(a.state).isInstanceOf(PairingProtocol.State.Done::class.java)
        for (m in ca) b.onMessage(m)
        assertThat(b.state).isInstanceOf(PairingProtocol.State.Done::class.java)
    }

    @Test
    fun mismatchedKeysAreDetected() {
        val a = PairingProtocol(idLow, "A")
        val b = PairingProtocol(idHigh, "B")
        val mitm = PairingProtocol(idThird, "M")
        // A talks to the attacker, B talks to A's hello relayed unchanged: keys differ on each side.
        val ha = a.start()
        val hb = b.start()
        val hm = mitm.start()
        a.onMessage(hm)
        b.onMessage(ha)
        a.onMessage(hb) // ignored: A already has a peer
        assertThat(code(a)).isNotEqualTo(code(b))
        val ca = a.confirm()
        b.confirm()
        for (m in ca) b.onMessage(m)
        val failed = b.state as PairingProtocol.State.Failed
        assertThat(failed.reason).isNotEmpty()
        assertThat(b.state).isNotInstanceOf(PairingProtocol.State.Done::class.java)
    }

    @Test
    fun cancelPropagates() {
        val a = PairingProtocol(idLow, "A")
        val b = PairingProtocol(idHigh, "B")
        exchangeHellos(a, b)
        val out = a.cancel()
        assertThat(a.state).isInstanceOf(PairingProtocol.State.Failed::class.java)
        for (m in out) b.onMessage(m)
        assertThat(b.state).isInstanceOf(PairingProtocol.State.Failed::class.java)
        assertThat(a.confirm()).isEmpty()
    }

    @Test
    fun sameDeviceIdFails() {
        val a = PairingProtocol(idLow, "A")
        val b = PairingProtocol(idLow, "B")
        exchangeHellos(a, b)
        assertThat(a.state).isInstanceOf(PairingProtocol.State.Failed::class.java)
    }

    @Test
    fun garbageFails() {
        val a = PairingProtocol(idLow, "A")
        a.start()
        a.onMessage(byteArrayOf(9, 9, 9))
        assertThat(a.state).isInstanceOf(PairingProtocol.State.Failed::class.java)
    }

    @Test
    fun confirmBeforeHelloIsIgnored() {
        val a = PairingProtocol(idLow, "A")
        a.start()
        assertThat(a.confirm()).isEmpty()
        assertThat(a.state).isEqualTo(PairingProtocol.State.WaitingForPeer)
    }
}
