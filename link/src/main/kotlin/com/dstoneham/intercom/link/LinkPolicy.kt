package com.dstoneham.intercom.link

data class LinkPolicyConfig(
    val lossThresholdPct: Double = 3.0,
    val jitterThresholdMs: Double = 30.0,
    /** BLE must be bad this long before Wi-Fi is requested. */
    val badSustainMs: Long = 3_000L,
    /** BLE must be healthy this long before returning to it and dropping Wi-Fi. */
    val goodSustainMs: Long = 30_000L,
    /** Make-before-break: both links carry traffic for this long after a switch. */
    val dualSendMs: Long = 500L,
)

data class PolicyDecision(
    /** Link to send on, null if nothing is connected. */
    val active: TransportKind?,
    /** Also send on the other link (handover window). */
    val dualSend: Boolean,
    /** This side wants Wi-Fi (announce to the peer). */
    val wantWifi: Boolean,
    /** Wi-Fi should be brought up / kept (own or peer's request, or handover in progress). */
    val keepWifi: Boolean,
) {
    companion object {
        val IDLE = PolicyDecision(null, false, false, false)
    }
}

/**
 * Pure link switching policy; time is injected. Start on BLE; request Wi-Fi when BLE is bad
 * (loss or jitter over threshold) for [LinkPolicyConfig.badSustainMs]; once Wi-Fi is up move
 * audio to it; go back to BLE (and drop Wi-Fi) after BLE has been healthy for
 * [LinkPolicyConfig.goodSustainMs]. [preferWifi] keeps Wi-Fi whenever available.
 */
class LinkPolicy(
    private val config: LinkPolicyConfig = LinkPolicyConfig(),
    @Volatile var preferWifi: Boolean = false,
) {
    private var wantWifi = false
    private var badSince = -1L
    private var goodSince = -1L
    private var active: TransportKind? = null
    private var dualUntil = 0L

    @Synchronized
    fun reset() {
        wantWifi = false
        badSince = -1L
        goodSince = -1L
        active = null
        dualUntil = 0L
    }

    /**
     * @param bleQuality BLE link quality (also measured while Wi-Fi is active), null if unknown
     * @param remoteWantsWifi the peer asked for Wi-Fi (its receive path from us is bad)
     * @param wifiSupported both devices support Wi-Fi Aware
     */
    @Synchronized
    fun update(
        nowMs: Long,
        bleUp: Boolean,
        wifiUp: Boolean,
        bleQuality: LinkQuality.Snapshot?,
        remoteWantsWifi: Boolean = false,
        wifiSupported: Boolean = true,
    ): PolicyDecision {
        if (!bleUp && !wifiUp) {
            reset()
            return PolicyDecision.IDLE
        }

        if (!bleUp) {
            badSince = -1L
            goodSince = -1L
        } else if (bleQuality != null) {
            val bad = bleQuality.lossPct > config.lossThresholdPct ||
                bleQuality.jitterMs > config.jitterThresholdMs
            if (bad) {
                if (badSince < 0) badSince = nowMs
                goodSince = -1L
            } else {
                if (goodSince < 0) goodSince = nowMs
                badSince = -1L
            }
        }

        if (!wifiSupported) {
            wantWifi = false
        } else if (preferWifi) {
            wantWifi = true
        } else if (!wantWifi) {
            if (bleUp && badSince >= 0 && nowMs - badSince >= config.badSustainMs) wantWifi = true
        } else {
            if (goodSince >= 0 && nowMs - goodSince >= config.goodSustainMs) wantWifi = false
        }

        val effective = wifiSupported && (wantWifi || remoteWantsWifi)
        val newActive = when {
            wifiUp && effective -> TransportKind.WIFI
            bleUp -> TransportKind.BLE
            wifiUp -> TransportKind.WIFI
            else -> null
        }
        val prev = active
        if (prev != null && newActive != null && prev != newActive) {
            dualUntil = nowMs + config.dualSendMs
        }
        active = newActive
        val dual = nowMs < dualUntil && bleUp && wifiUp
        return PolicyDecision(
            active = newActive,
            dualSend = dual,
            wantWifi = wantWifi,
            keepWifi = effective || dual,
        )
    }
}
