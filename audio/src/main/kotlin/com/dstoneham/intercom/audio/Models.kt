package com.dstoneham.intercom.audio

/** Where call audio is currently routed. */
enum class AudioRoute { BLE_HEADSET, SCO_HEADSET, WIRED, PHONE }

/** Snapshot of audio pipeline health for the debug overlay. */
data class AudioStats(
    val jitterDepthMs: Int = 0,
    val lost: Long = 0,
    val late: Long = 0,
    val capturing: Boolean = false,
    val framesSent: Long = 0,
    val framesReceived: Long = 0,
)
