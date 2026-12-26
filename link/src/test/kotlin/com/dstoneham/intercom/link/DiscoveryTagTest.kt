package com.dstoneham.intercom.link

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DiscoveryTagTest {
    private val key = ByteArray(32) { (it * 7).toByte() }
    private val id = ByteArray(8) { (it + 1).toByte() }
    private val bucketMs = DiscoveryTag.BUCKET_MS

    @Test
    fun tagIsStableWithinBucketAndChangesAcrossBuckets() {
        val t0 = 10 * bucketMs
        val a = DiscoveryTag.current(key, t0, id)
        assertThat(a.size).isEqualTo(DiscoveryTag.TAG_LEN)
        assertThat(DiscoveryTag.current(key, t0 + bucketMs - 1, id)).isEqualTo(a)
        assertThat(DiscoveryTag.current(key, t0 + bucketMs, id)).isNotEqualTo(a)
    }

    @Test
    fun verifyAcceptsAdjacentBucketsAtTheEdges() {
        val t0 = 10 * bucketMs
        val tag = DiscoveryTag.current(key, t0, id)
        // Verifier clock anywhere in buckets 9, 10, 11 accepts a bucket-10 tag.
        assertThat(DiscoveryTag.verify(key, t0 - 1, id, tag)).isTrue()
        assertThat(DiscoveryTag.verify(key, t0, id, tag)).isTrue()
        assertThat(DiscoveryTag.verify(key, t0 + 2 * bucketMs - 1, id, tag)).isTrue()
        // Two buckets away is rejected.
        assertThat(DiscoveryTag.verify(key, t0 + 2 * bucketMs, id, tag)).isFalse()
        assertThat(DiscoveryTag.verify(key, t0 - bucketMs - 1, id, tag)).isFalse()
    }

    @Test
    fun verifyRejectsWrongKeyIdOrLength() {
        val t0 = 10 * bucketMs
        val tag = DiscoveryTag.current(key, t0, id)
        assertThat(DiscoveryTag.verify(ByteArray(32), t0, id, tag)).isFalse()
        assertThat(DiscoveryTag.verify(key, t0, ByteArray(8), tag)).isFalse()
        assertThat(DiscoveryTag.verify(key, t0, id, tag.copyOf(4))).isFalse()
    }
}
