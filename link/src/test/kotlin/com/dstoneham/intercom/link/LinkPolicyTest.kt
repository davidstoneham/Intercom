package com.dstoneham.intercom.link

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LinkPolicyTest {
    private val good = LinkQuality.Snapshot(20.0, 5.0, 0.0)
    private val lossy = LinkQuality.Snapshot(20.0, 5.0, 5.0)
    private val jittery = LinkQuality.Snapshot(20.0, 45.0, 0.0)

    private fun LinkPolicy.ble(t: Long, q: LinkQuality.Snapshot, wifiUp: Boolean = false, remote: Boolean = false) =
        update(t, bleUp = true, wifiUp = wifiUp, bleQuality = q, remoteWantsWifi = remote)

    @Test
    fun startsOnBleAndStaysWhenHealthy() {
        val p = LinkPolicy()
        for (t in 0L..60_000L step 1000L) {
            val d = p.ble(t, good)
            assertThat(d.active).isEqualTo(TransportKind.BLE)
            assertThat(d.wantWifi).isFalse()
            assertThat(d.keepWifi).isFalse()
        }
    }

    @Test
    fun nothingConnectedIsIdle() {
        val p = LinkPolicy()
        assertThat(p.update(0, false, false, null)).isEqualTo(PolicyDecision.IDLE)
    }

    @Test
    fun badLossSustainedForThreeSecondsRequestsWifi() {
        val p = LinkPolicy()
        assertThat(p.ble(0, lossy).wantWifi).isFalse()
        assertThat(p.ble(2900, lossy).wantWifi).isFalse()
        val d = p.ble(3000, lossy)
        assertThat(d.wantWifi).isTrue()
        assertThat(d.keepWifi).isTrue()
        assertThat(d.active).isEqualTo(TransportKind.BLE) // Wi-Fi not up yet
    }

    @Test
    fun badJitterAlsoRequestsWifi() {
        val p = LinkPolicy()
        p.ble(0, jittery)
        assertThat(p.ble(3000, jittery).wantWifi).isTrue()
    }

    @Test
    fun shortBurstDoesNotTrigger() {
        val p = LinkPolicy()
        p.ble(0, lossy)
        p.ble(2000, good)
        p.ble(2500, lossy)
        assertThat(p.ble(5000, lossy).wantWifi).isFalse() // bad since 2500 only
        assertThat(p.ble(5500, lossy).wantWifi).isTrue()
    }

    @Test
    fun handoverToWifiIsMakeBeforeBreak() {
        val p = LinkPolicy()
        p.ble(0, lossy)
        p.ble(3000, lossy)
        val d = p.ble(3500, lossy, wifiUp = true)
        assertThat(d.active).isEqualTo(TransportKind.WIFI)
        assertThat(d.dualSend).isTrue()
        val later = p.ble(3500 + 600, lossy, wifiUp = true)
        assertThat(later.active).isEqualTo(TransportKind.WIFI)
        assertThat(later.dualSend).isFalse()
        assertThat(later.keepWifi).isTrue()
    }

    private fun policyOnWifi(): LinkPolicy {
        val p = LinkPolicy()
        p.ble(0, lossy)
        p.ble(3000, lossy)
        p.ble(3500, lossy, wifiUp = true)
        p.ble(4500, lossy, wifiUp = true)
        return p
    }

    @Test
    fun returnsToBleOnlyAfterThirtySecondsHealthy() {
        val p = policyOnWifi()
        assertThat(p.ble(10_000, good, wifiUp = true).active).isEqualTo(TransportKind.WIFI) // good since 10s
        assertThat(p.ble(39_900, good, wifiUp = true).active).isEqualTo(TransportKind.WIFI)
        val d = p.ble(40_000, good, wifiUp = true)
        assertThat(d.active).isEqualTo(TransportKind.BLE)
        assertThat(d.dualSend).isTrue()
        assertThat(d.keepWifi).isTrue() // still up during the dual-send window
        assertThat(d.wantWifi).isFalse()
        val after = p.ble(40_600, good, wifiUp = true)
        assertThat(after.dualSend).isFalse()
        assertThat(after.keepWifi).isFalse() // Wi-Fi can be dropped now
    }

    @Test
    fun hysteresisBadBlipResetsTheHealthyTimer() {
        val p = policyOnWifi()
        p.ble(10_000, good, wifiUp = true)
        p.ble(30_000, good, wifiUp = true)
        p.ble(30_500, lossy, wifiUp = true) // resets
        p.ble(31_000, good, wifiUp = true)
        assertThat(p.ble(60_900, good, wifiUp = true).active).isEqualTo(TransportKind.WIFI)
        assertThat(p.ble(61_000, good, wifiUp = true).active).isEqualTo(TransportKind.BLE)
    }

    @Test
    fun wifiLossFallsBackToBle() {
        val p = policyOnWifi()
        val d = p.ble(5000, lossy, wifiUp = false)
        assertThat(d.active).isEqualTo(TransportKind.BLE)
        assertThat(d.dualSend).isFalse()
        assertThat(d.keepWifi).isTrue() // still wanted: BLE is bad; manager will retry
    }

    @Test
    fun preferWifiWantsWifiImmediatelyAndNeverReturns() {
        val p = LinkPolicy(preferWifi = true)
        val d0 = p.ble(0, good)
        assertThat(d0.wantWifi).isTrue()
        assertThat(d0.active).isEqualTo(TransportKind.BLE)
        assertThat(p.ble(1000, good, wifiUp = true).active).isEqualTo(TransportKind.WIFI)
        assertThat(p.ble(120_000, good, wifiUp = true).active).isEqualTo(TransportKind.WIFI)
        assertThat(p.ble(120_000, good, wifiUp = true).keepWifi).isTrue()
    }

    @Test
    fun turningPreferWifiOffReleasesWifiOnceBleHasBeenHealthy() {
        val p = LinkPolicy(preferWifi = true)
        p.ble(0, good, wifiUp = true)
        p.preferWifi = false
        assertThat(p.ble(10_000, good, wifiUp = true).active).isEqualTo(TransportKind.WIFI)
        assertThat(p.ble(30_000, good, wifiUp = true).active).isEqualTo(TransportKind.BLE)
    }

    @Test
    fun remoteRequestForcesWifiWithoutLocalWant() {
        val p = LinkPolicy()
        val d = p.ble(0, good, wifiUp = true, remote = true)
        assertThat(d.active).isEqualTo(TransportKind.WIFI)
        assertThat(d.wantWifi).isFalse()
        assertThat(d.keepWifi).isTrue()
    }

    @Test
    fun unsupportedWifiNeverRequested() {
        val p = LinkPolicy(preferWifi = true)
        p.update(0, true, false, lossy, wifiSupported = false)
        val d = p.update(10_000, true, false, lossy, wifiSupported = false)
        assertThat(d.wantWifi).isFalse()
        assertThat(d.keepWifi).isFalse()
    }

    @Test
    fun bleDownResetsState() {
        val p = LinkPolicy()
        p.ble(0, lossy)
        p.ble(3000, lossy)
        assertThat(p.update(3100, false, false, null)).isEqualTo(PolicyDecision.IDLE)
        assertThat(p.ble(3200, good).wantWifi).isFalse()
    }
}
