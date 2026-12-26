package com.dstoneham.intercom.audio

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class JitterBufferTest {

    private var nowNanos = 0L
    private val buffer = JitterBuffer(clockNanos = { nowNanos })

    private fun advanceMs(ms: Long) {
        nowNanos += ms * 1_000_000L
    }

    private fun pk(n: Int) = byteArrayOf(n.toByte())

    private fun expectPacket(frame: Frame, n: Int) {
        assertThat(frame).isInstanceOf(Frame.Packet::class.java)
        assertThat((frame as Frame.Packet).payload).isEqualTo(pk(n))
    }

    @Test
    fun inOrder_playsInOrderThenUnderruns() {
        buffer.put(0, pk(0))
        assertThat(buffer.pop()).isSameInstanceAs(Frame.Silence) // still pre-buffering
        buffer.put(1, pk(1))
        expectPacket(buffer.pop(), 0)
        expectPacket(buffer.pop(), 1)
        assertThat(buffer.pop()).isSameInstanceAs(Frame.Silence)
        assertThat(buffer.underruns).isEqualTo(1)
        assertThat(buffer.lost).isEqualTo(0)
    }

    @Test
    fun reorder_isPlayedInSequence() {
        buffer.put(0, pk(0))
        buffer.put(2, pk(2))
        buffer.put(1, pk(1))
        expectPacket(buffer.pop(), 0)
        expectPacket(buffer.pop(), 1)
        expectPacket(buffer.pop(), 2)
        assertThat(buffer.lost).isEqualTo(0)
        assertThat(buffer.late).isEqualTo(0)
    }

    @Test
    fun reorderBeforePlayoutStarts_firstPacketArrivingSecondIsNotLate() {
        buffer.put(1, pk(1))
        buffer.put(0, pk(0))
        expectPacket(buffer.pop(), 0)
        expectPacket(buffer.pop(), 1)
        assertThat(buffer.late).isEqualTo(0)
    }

    @Test
    fun duplicate_isRejectedBeforeAndAfterPlayout() {
        assertThat(buffer.put(0, pk(0))).isTrue()
        assertThat(buffer.put(0, pk(0))).isFalse()
        buffer.put(1, pk(1))
        assertThat(buffer.duplicates).isEqualTo(1)
        expectPacket(buffer.pop(), 0)
        assertThat(buffer.put(0, pk(0))).isFalse()
        assertThat(buffer.duplicates).isEqualTo(2)
        assertThat(buffer.late).isEqualTo(0)
        expectPacket(buffer.pop(), 1)
        assertThat(buffer.pop()).isSameInstanceAs(Frame.Silence)
    }

    @Test
    fun singleLoss_returnsLostWithNextForFec() {
        for (s in listOf(0, 1, 3, 4)) buffer.put(s, pk(s))
        expectPacket(buffer.pop(), 0)
        expectPacket(buffer.pop(), 1)
        val lost = buffer.pop()
        assertThat(lost).isInstanceOf(Frame.Lost::class.java)
        assertThat((lost as Frame.Lost).next).isEqualTo(pk(3))
        expectPacket(buffer.pop(), 3)
        expectPacket(buffer.pop(), 4)
        assertThat(buffer.lost).isEqualTo(1)
    }

    @Test
    fun doubleLoss_firstLostHasNoNextSecondHasNext() {
        for (s in listOf(0, 1, 4, 5)) buffer.put(s, pk(s))
        expectPacket(buffer.pop(), 0)
        expectPacket(buffer.pop(), 1)
        val first = buffer.pop() as Frame.Lost
        assertThat(first.next).isNull()
        val second = buffer.pop() as Frame.Lost
        assertThat(second.next).isEqualTo(pk(4))
        expectPacket(buffer.pop(), 4)
        assertThat(buffer.lost).isEqualTo(2)
    }

    @Test
    fun longGap_isSkippedAndCountedAsLost() {
        buffer.put(0, pk(0))
        buffer.put(1, pk(1))
        buffer.put(10, pk(10))
        expectPacket(buffer.pop(), 0)
        expectPacket(buffer.pop(), 1)
        expectPacket(buffer.pop(), 10)
        assertThat(buffer.lost).isEqualTo(8)
    }

    @Test
    fun wraparound_65535ToZero() {
        buffer.put(65534, pk(0))
        buffer.put(65535, pk(1))
        buffer.put(0, pk(2))
        buffer.put(1, pk(3))
        for (i in 0..3) expectPacket(buffer.pop(), i)
        assertThat(buffer.lost).isEqualTo(0)
        assertThat(buffer.late).isEqualTo(0)
    }

    @Test
    fun wraparound_lossAcrossBoundary() {
        buffer.put(65534, pk(0))
        buffer.put(0, pk(2))
        buffer.put(1, pk(3))
        expectPacket(buffer.pop(), 0)
        val lost = buffer.pop() as Frame.Lost
        assertThat(lost.next).isEqualTo(pk(2))
        expectPacket(buffer.pop(), 2)
        expectPacket(buffer.pop(), 3)
        assertThat(buffer.lost).isEqualTo(1)
    }

    @Test
    fun wraparound_duplicateAndLateAcrossBoundary() {
        buffer.put(65535, pk(0))
        buffer.put(0, pk(1))
        buffer.put(2, pk(3))
        expectPacket(buffer.pop(), 0)
        expectPacket(buffer.pop(), 1)
        assertThat(buffer.put(65535, pk(0))).isFalse()
        assertThat(buffer.duplicates).isEqualTo(1)
        assertThat((buffer.pop() as Frame.Lost).next).isEqualTo(pk(3))
        assertThat(buffer.put(1, pk(9))).isFalse() // seq 1 was played already
    }

    @Test
    fun underrun_thenResumeWithoutCountingLoss() {
        assertThat(buffer.pop()).isSameInstanceAs(Frame.Silence)
        buffer.put(0, pk(0))
        buffer.put(1, pk(1))
        expectPacket(buffer.pop(), 0)
        expectPacket(buffer.pop(), 1)
        assertThat(buffer.pop()).isSameInstanceAs(Frame.Silence)
        assertThat(buffer.pop()).isSameInstanceAs(Frame.Silence)
        // New talkspurt after a DTX gap with skipped sequence numbers.
        buffer.put(50, pk(50))
        assertThat(buffer.pop()).isSameInstanceAs(Frame.Silence) // re-buffering
        buffer.put(51, pk(51))
        expectPacket(buffer.pop(), 50)
        expectPacket(buffer.pop(), 51)
        assertThat(buffer.lost).isEqualTo(0)
    }

    @Test
    fun latePacket_isDroppedAndCounted() {
        for (s in listOf(0, 1, 3, 4)) buffer.put(s, pk(s))
        buffer.pop()
        buffer.pop()
        assertThat(buffer.pop()).isInstanceOf(Frame.Lost::class.java)
        assertThat(buffer.put(2, pk(2))).isFalse()
        assertThat(buffer.late).isEqualTo(1)
    }

    @Test
    fun depth_tracksQueuedFrames() {
        buffer.put(0, pk(0))
        buffer.put(1, pk(1))
        buffer.put(2, pk(2))
        assertThat(buffer.depthMs).isEqualTo(30)
        buffer.pop()
        assertThat(buffer.depthMs).isEqualTo(20)
    }

    @Test
    fun targetDepth_isMinimumWhenSteady() {
        for (i in 0 until 100) {
            advanceMs(10)
            buffer.put(i, pk(i))
            buffer.pop()
        }
        assertThat(buffer.targetMs).isEqualTo(20)
    }

    @Test
    fun targetDepth_growsToMaxUnderJitterAndRecovers() {
        for (i in 0 until 200) {
            advanceMs(if (i % 2 == 0) 50 else 0)
            buffer.put(i, pk(i))
            buffer.pop()
        }
        assertThat(buffer.targetMs).isEqualTo(40)
        for (i in 200 until 900) {
            advanceMs(10)
            buffer.put(i, pk(i))
            buffer.pop()
        }
        assertThat(buffer.targetMs).isEqualTo(20)
    }

    @Test
    fun overflow_dropsOldestToBoundLatency() {
        for (i in 0 until 10) buffer.put(i, pk(i))
        // 10 queued > 2 + 3 allowed: the oldest frame (0) is dropped, then frame 1 plays.
        expectPacket(buffer.pop(), 1)
        assertThat(buffer.overflows).isEqualTo(1)
    }
}
