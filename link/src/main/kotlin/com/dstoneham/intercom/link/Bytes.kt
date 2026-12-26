package com.dstoneham.intercom.link

/** Small byte-array helpers shared by the pure logic classes. */
object Bytes {
    private const val HEX = "0123456789abcdef"

    fun toHex(b: ByteArray): String {
        val sb = StringBuilder(b.size * 2)
        for (x in b) {
            val v = x.toInt() and 0xFF
            sb.append(HEX[v ushr 4])
            sb.append(HEX[v and 0x0F])
        }
        return sb.toString()
    }

    fun fromHex(s: String): ByteArray {
        require(s.length % 2 == 0) { "odd hex length" }
        val out = ByteArray(s.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(s[i * 2], 16)
            val lo = Character.digit(s[i * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "bad hex" }
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    /** Lexicographic unsigned comparison; shorter array sorts first on a common prefix. */
    fun compareUnsigned(a: ByteArray, b: ByteArray): Int {
        val n = minOf(a.size, b.size)
        for (i in 0 until n) {
            val x = a[i].toInt() and 0xFF
            val y = b[i].toInt() and 0xFF
            if (x != y) return if (x < y) -1 else 1
        }
        return a.size.compareTo(b.size)
    }
}

/** Deterministic role selection: the lower device ID is the server (listens / publishes). */
object Roles {
    fun isServer(localId: ByteArray, peerId: ByteArray): Boolean =
        Bytes.compareUnsigned(localId, peerId) < 0
}
