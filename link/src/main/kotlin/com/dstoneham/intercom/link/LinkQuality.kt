package com.dstoneham.intercom.link

import kotlin.math.abs
import kotlin.math.max

/**
 * Per-link RTT / jitter / loss over a sliding window. Time is injected (all methods take nowMs).
 *
 * - RTT: ping/pong round trips.
 * - Jitter: mean |D| over consecutive packets, D = (arrival delta) - (sender timestamp delta).
 * - Loss: the peer reports in each PING how many packets it has sent on this link; loss is
 *   (sent - received) accumulated over the window. Needs [minLossSamples] packets before it
 *   reports anything (a single lost ping on an idle link is not evidence of a bad link).
 * - Silence: no packet for [silenceMs] reports 100% loss.
 */
class LinkQuality(
    startMs: Long,
    private val windowMs: Long = 10_000L,
    private val silenceMs: Long = 2_500L,
    private val minLossSamples: Int = 20,
) {
    data class Snapshot(val rttMs: Double?, val jitterMs: Double, val lossPct: Double)

    private class Sample(val t: Long, val a: Double, val b: Double)

    private val rtts = ArrayDeque<Sample>()
    private val jitters = ArrayDeque<Sample>()
    private val losses = ArrayDeque<Sample>() // a = sent, b = lost
    private val pending = LinkedHashMap<Int, Long>()

    private var rxCount = 0L
    private var lastRxMs = startMs
    private var hasPrev = false
    private var prevArrival = 0L
    private var prevTs = 0
    private var lastPeerTx = -1L
    private var rxAtLastReport = 0L

    @Synchronized
    fun onPingSent(id: Int, nowMs: Long) {
        pending[id] = nowMs
        while (pending.size > 16) {
            val first = pending.keys.iterator().next()
            pending.remove(first)
        }
    }

    @Synchronized
    fun onPongReceived(id: Int, nowMs: Long) {
        val sent = pending.remove(id) ?: return
        rtts.addLast(Sample(nowMs, (nowMs - sent).toDouble(), 0.0))
    }

    /** Call for every authenticated packet received on this link (including duplicates). */
    @Synchronized
    fun onPacketReceived(senderTimestamp: Int, nowMs: Long) {
        rxCount++
        if (hasPrev) {
            val dArrival = nowMs - prevArrival
            val dTs = (senderTimestamp - prevTs).toLong()
            if (dArrival >= 0 && abs(dTs) < 10_000L) {
                jitters.addLast(Sample(nowMs, abs(dArrival - dTs).toDouble(), 0.0))
            }
        }
        hasPrev = true
        prevArrival = nowMs
        prevTs = senderTimestamp
        lastRxMs = nowMs
    }

    /** Call when a PING arrives carrying the peer's cumulative send count for this link. */
    @Synchronized
    fun onPeerTxCount(peerTx: Long, nowMs: Long) {
        if (lastPeerTx >= 0) {
            val dTx = peerTx - lastPeerTx
            val dRx = rxCount - rxAtLastReport
            if (dTx > 0) {
                losses.addLast(Sample(nowMs, dTx.toDouble(), max(0L, dTx - dRx).toDouble()))
            }
        }
        lastPeerTx = peerTx
        rxAtLastReport = rxCount
    }

    @Synchronized
    fun snapshot(nowMs: Long): Snapshot {
        prune(rtts, nowMs)
        prune(jitters, nowMs)
        prune(losses, nowMs)
        val rtt = if (rtts.isEmpty()) null else rtts.sumOf { it.a } / rtts.size
        val jitter = if (jitters.isEmpty()) 0.0 else jitters.sumOf { it.a } / jitters.size
        val sent = losses.sumOf { it.a }
        val lost = losses.sumOf { it.b }
        var loss = if (sent >= minLossSamples) lost * 100.0 / sent else 0.0
        if (nowMs - lastRxMs > silenceMs) loss = 100.0
        return Snapshot(rtt, jitter, loss)
    }

    private fun prune(q: ArrayDeque<Sample>, nowMs: Long) {
        while (q.isNotEmpty() && nowMs - q.first().t > windowMs) q.removeFirst()
    }
}
