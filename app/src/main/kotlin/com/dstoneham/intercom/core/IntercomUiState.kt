package com.dstoneham.intercom.core

import com.dstoneham.intercom.audio.AudioRoute
import com.dstoneham.intercom.audio.AudioStats
import com.dstoneham.intercom.link.LinkStats
import com.dstoneham.intercom.link.TransportKind

enum class Phase { OFF, SEARCHING, CONNECTING, CONNECTED }

data class IntercomUiState(
    val phase: Phase = Phase.OFF,
    val transport: TransportKind? = null,
    val peerName: String? = null,
    val peerTalking: Boolean = false,
    val peerMuted: Boolean = false,
    val peerPttMode: Boolean = false,
    val pttMode: Boolean = false,
    val pttHeld: Boolean = false,
    val talking: Boolean = false,
    val muted: Boolean = false,
    val loopback: Boolean = false,
    /** The last attempt to switch on failed (Bluetooth off or no paired device). */
    val unavailable: Boolean = false,
    val debugOverlay: Boolean = false,
    val linkStats: LinkStats = LinkStats(),
    val audioStats: AudioStats = AudioStats(),
    val route: AudioRoute = AudioRoute.PHONE,
) {
    val on: Boolean get() = phase != Phase.OFF
    val connected: Boolean get() = phase == Phase.CONNECTED
}

/** Whether the microphone should be open. Pure so it can be unit tested exhaustively. */
fun isCaptureEnabled(connected: Boolean, muted: Boolean, pttMode: Boolean, pttHeld: Boolean): Boolean =
    connected && !muted && (!pttMode || pttHeld)
