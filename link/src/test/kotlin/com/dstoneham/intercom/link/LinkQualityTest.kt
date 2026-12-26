package com.dstoneham.intercom.link

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LinkQualityTest {
    @Test
    fun rttIsMeanOfPongRoundTrips() {
        val q = LinkQuality(0)
        q.onPingSent(1, 100)
        q.onPongReceived(1, 130)
        q.onPingSent(2, 200)
        q.onPongReceived(2, 250)
        assertThat(q.snapshot(260).rttMs).isWithin(0.001).of(40.0)
        // A pong for an unknown ping is ignored.
        q.onPongReceived(99, 270)
        assertThat(q.snapshot(270).rttMs).isWithin(0.001).of(40.0)
    }

    @Test
    fun jitterIsMeanAbsoluteDeviationFromSenderSpacing() {
        val q = LinkQuality(0)
        val arrivals = longArrayOf(0, 10, 20, 40, 50)
        val stamps = intArrayOf(0, 10, 20, 30, 40)
        for (i in arrivals.indices) q.onPacketReceived(stamps[i], arrivals[i])
        // D = 0, 0, 10, 0 -> mean 2.5
        assertThat(q.snapshot(60).jitterMs).isWithin(0.001).of(2.5)
    }

    @Test
    fun lossFromPeerTxCounts() {
        val q = LinkQuality(0)
        q.onPeerTxCount(0, 0) // baseline
        for (i in 0 until 95) q.onPacketReceived(i * 10, i * 10L)
        q.onPeerTxCount(100, 1000)
        assertThat(q.snapshot(1000).lossPct).isWithin(0.001).of(5.0)
    }

    @Test
    fun lossNeedsEnoughSamples() {
        val q = LinkQuality(0)
        q.onPeerTxCount(0, 0)
        for (i in 0 until 9) q.onPacketReceived(i * 100, i * 100L)
        q.onPeerTxCount(10, 1000)
        assertThat(q.snapshot(1000).lossPct).isEqualTo(0.0)
    }

    @Test
    fun duplicatesDoNotMaskLossBecauseOnlyCountedPerLink() {
        val q = LinkQuality(0)
        q.onPeerTxCount(0, 0)
        for (i in 0 until 50) q.onPacketReceived(i * 10, i * 10L)
        q.onPeerTxCount(50, 500)
        assertThat(q.snapshot(500).lossPct).isEqualTo(0.0)
    }

    @Test
    fun silenceReportsTotalLoss() {
        val q = LinkQuality(0)
        q.onPacketReceived(0, 100)
        assertThat(q.snapshot(2000).lossPct).isEqualTo(0.0)
        assertThat(q.snapshot(2700).lossPct).isEqualTo(100.0)
    }

    @Test
    fun oldSamplesLeaveTheWindow() {
        val q = LinkQuality(0, windowMs = 5000)
        q.onPeerTxCount(0, 0)
        for (i in 0 until 50) q.onPacketReceived(i, i.toLong())
        q.onPeerTxCount(100, 100) // 50% loss
        q.onPingSent(1, 0)
        q.onPongReceived(1, 20)
        assertThat(q.snapshot(100).lossPct).isWithin(0.001).of(50.0)
        q.onPacketReceived(0, 6000)
        val s = q.snapshot(6000)
        assertThat(s.lossPct).isEqualTo(0.0)
        assertThat(s.rttMs).isNull()
    }
}
