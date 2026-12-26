package com.dstoneham.intercom.ui

import android.content.Context
import com.dstoneham.intercom.R
import com.dstoneham.intercom.audio.AudioRoute
import com.dstoneham.intercom.core.IntercomUiState
import com.dstoneham.intercom.core.Phase
import com.dstoneham.intercom.link.TransportKind

/** Human-readable one-line status, shared by the UI and the notification. */
fun statusText(context: Context, state: IntercomUiState): String {
    val peer = state.peerName ?: context.getString(R.string.peer_fallback_name)
    return when (state.phase) {
        Phase.OFF -> context.getString(if (state.unavailable) R.string.status_unavailable else R.string.status_off)
        Phase.SEARCHING -> context.getString(R.string.status_searching, peer)
        Phase.CONNECTING -> context.getString(R.string.status_connecting, peer)
        Phase.CONNECTED -> context.getString(R.string.status_connected, peer)
    }
}

fun transportLabel(context: Context, transport: TransportKind?): String = when (transport) {
    TransportKind.BLE -> context.getString(R.string.link_bluetooth)
    TransportKind.WIFI -> context.getString(R.string.link_wifi)
    null -> context.getString(R.string.link_none)
}

fun routeLabel(context: Context, route: AudioRoute): String = context.getString(
    when (route) {
        AudioRoute.BLE_HEADSET -> R.string.route_le_audio
        AudioRoute.SCO_HEADSET -> R.string.route_sco
        AudioRoute.WIRED -> R.string.route_wired
        AudioRoute.PHONE -> R.string.route_phone
    },
)
