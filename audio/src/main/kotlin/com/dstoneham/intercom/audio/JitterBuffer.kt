package com.dstoneham.intercom.audio

import kotlin.math.abs
import kotlin.math.ceil

/** One 10 ms playout slot. */
sealed interface Frame {
    /** A received packet to decode. */
    class Packet(val payload: ByteArray) : Frame

    /** Missing packet: run PLC, or FEC-decode [next] if it is available. */
    class Lost(val next: ByteArray?) : Frame

    /** Nothing to play (DTX gap, underrun or still pre-buffering). */
    object Silence : Frame
}

/**
 * Adaptive jitter buffer for 10 ms Opus frames with 16-bit wrapping sequence numbers.
 * [pop] must be called once per 10 ms. Thread-safe.
 */
class JitterBuffer(private val clockNanos: () -> Long = { System.nanoTime() }) {

    private val lock = Any()
    private val packets = HashMap<Int, ByteArray>()
    private val received = BooleanArray(SEQ_MOD)

    private var started = false
    private var buffering = true
    private var played = false
    private var nextSeq = 0

    private var jitterEstimateMs = 0.0
    private var haveArrival = false
    private var lastHighSeq = 0
    private var lastArrivalNanos = 0L

    private var lostCount = 0L
    private var lateCount = 0L
    private var duplicateCount = 0L
    private var underrunCount = 0L
    private var overflowCount = 0L

    val depthMs: Int get() = synchronized(lock) { packets.size * FRAME_MS }
    val targetMs: Int get() = synchronized(lock) { targetFramesLocked() * FRAME_MS }
    val jitterMs: Double get() = synchronized(lock) { jitterEstimateMs }
    val lost: Long get() = synchronized(lock) { lostCount }
    val late: Long get() = synchronized(lock) { lateCount }
    val duplicates: Long get() = synchronized(lock) { duplicateCount }
    val underruns: Long get() = synchronized(lock) { underrunCount }
    val overflows: Long get() = synchronized(lock) { overflowCount }

    /** Returns true if the packet was queued, false if it was a duplicate or too late. */
    fun put(seq: Int, payload: ByteArray): Boolean = synchronized(lock) { putLocked(seq and 0xFFFF, payload) }

    fun pop(): Frame = synchronized(lock) { popLocked() }

    private fun putLocked(s: Int, payload: ByteArray): Boolean {
        val now = clockNanos()
        if (!started) {
            resetStreamLocked(s)
            started = true
        }
        var diff = seqDiff(s, nextSeq)
        if (diff > MAX_AHEAD || diff < -MAX_BEHIND_RESET) {
            resetStreamLocked(s)
            diff = 0
        }
        if (received[s]) {
            duplicateCount++
            return false
        }
        if (diff < 0) {
            if (!played && buffering) {
                // Reordering before playout began: just move the start back.
                nextSeq = s
            } else {
                lateCount++
                return false
            }
        }
        packets[s] = payload
        received[s] = true
        received[(s + SEQ_MOD / 2) and 0xFFFF] = false
        updateJitterLocked(s, now)
        return true
    }

    private fun resetStreamLocked(s: Int) {
        packets.clear()
        received.fill(false)
        nextSeq = s
        buffering = true
        played = false
        haveArrival = false
    }

    private fun updateJitterLocked(s: Int, now: Long) {
        if (!haveArrival) {
            haveArrival = true
            lastHighSeq = s
            lastArrivalNanos = now
            return
        }
        val d = seqDiff(s, lastHighSeq)
        if (d > 0) {
            val expectedMs = d * FRAME_MS.toDouble()
            val actualMs = (now - lastArrivalNanos) / 1_000_000.0
            val dev = abs(actualMs - expectedMs)
            // Large deviations are talkspurt starts after DTX, not network jitter.
            if (dev < JITTER_OUTLIER_MS) {
                jitterEstimateMs += (dev - jitterEstimateMs) / 16.0
            }
            lastHighSeq = s
            lastArrivalNanos = now
        }
    }

    private fun targetFramesLocked(): Int {
        val rawMs = ceil(jitterEstimateMs * 2.0 / FRAME_MS).toInt() * FRAME_MS
        return rawMs.coerceIn(MIN_TARGET_MS, MAX_TARGET_MS) / FRAME_MS
    }

    private fun minSeqLocked(): Int {
        var best = -1
        var bestDiff = Int.MAX_VALUE
        for (k in packets.keys) {
            val d = seqDiff(k, nextSeq)
            if (d < bestDiff) {
                bestDiff = d
                best = k
            }
        }
        return best
    }

    private fun popLocked(): Frame {
        if (!started) return Frame.Silence
        if (buffering) {
            if (packets.size < targetFramesLocked()) return Frame.Silence
            buffering = false
            nextSeq = minSeqLocked()
        }
        if (packets.isEmpty()) {
            // DTX gap or underrun: wait for the next talkspurt to pre-fill again.
            underrunCount++
            buffering = true
            return Frame.Silence
        }
        played = true

        if (packets.size > targetFramesLocked() + OVERFLOW_EXTRA) {
            // Latency crept up (burst after a stall): drop the oldest frame.
            packets.remove(minSeqLocked())
            nextSeq = minSeqLocked()
            overflowCount++
        }

        val oldest = minSeqLocked()
        val gap = seqDiff(oldest, nextSeq)
        if (gap > MAX_PLC_RUN) {
            // Long hole: don't conceal it frame by frame, jump ahead.
            lostCount += gap
            nextSeq = oldest
        }

        val current = packets.remove(nextSeq)
        if (current != null) {
            nextSeq = (nextSeq + 1) and 0xFFFF
            return Frame.Packet(current)
        }
        lostCount++
        val following = packets[(nextSeq + 1) and 0xFFFF]
        nextSeq = (nextSeq + 1) and 0xFFFF
        return Frame.Lost(following)
    }

    companion object {
        const val FRAME_MS = 10
        const val MIN_TARGET_MS = 20
        const val MAX_TARGET_MS = 40

        private const val SEQ_MOD = 65536
        private const val MAX_AHEAD = 100
        private const val MAX_BEHIND_RESET = 500
        private const val MAX_PLC_RUN = 3
        private const val OVERFLOW_EXTRA = 3
        private const val JITTER_OUTLIER_MS = 200.0

        /** Signed distance a - b on the 16-bit sequence circle, in -32768..32767. */
        fun seqDiff(a: Int, b: Int): Int = (((a - b) and 0xFFFF) xor 0x8000) - 0x8000
    }
}
