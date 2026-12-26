package com.dstoneham.intercom.link

enum class TransportKind { BLE, WIFI }

sealed class LinkState {
    object Idle : LinkState()
    object Searching : LinkState()
    object Connecting : LinkState()
    data class Connected(val activeTransport: TransportKind) : LinkState()
}

data class LinkStats(
    val rttMs: Int = -1,
    val jitterMs: Int = 0,
    val lossPct: Float = 0f,
    val activeTransport: TransportKind? = null,
    val wifiUp: Boolean = false,
)

/** What the peer is doing: PTT mode on/off, currently talking, muted. */
data class PeerState(
    val pttMode: Boolean = false,
    val talking: Boolean = false,
    val muted: Boolean = false,
) {
    fun encode(): ByteArray {
        var v = 0
        if (pttMode) v = v or 1
        if (talking) v = v or 2
        if (muted) v = v or 4
        return byteArrayOf(v.toByte())
    }

    companion object {
        fun decode(b: ByteArray): PeerState? {
            if (b.isEmpty()) return null
            val v = b[0].toInt()
            return PeerState(
                pttMode = (v and 1) != 0,
                talking = (v and 2) != 0,
                muted = (v and 4) != 0,
            )
        }
    }
}

/** The single paired peer. [peerId] is the peer's 8-byte device ID. */
class PairedPeer(
    val peerId: ByteArray,
    val name: String,
    val pairKey: ByteArray,
)

sealed class PairingState {
    object Searching : PairingState()
    data class ConfirmCode(val code: String) : PairingState()
    data class Done(val peer: PairedPeer) : PairingState()
    data class Failed(val reason: String) : PairingState()
}
