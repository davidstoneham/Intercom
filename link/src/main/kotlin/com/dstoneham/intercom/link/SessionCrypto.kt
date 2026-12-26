package com.dstoneham.intercom.link

import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

sealed class OpenResult {
    /** Authentic, first time seen. */
    class Ok(val packet: Packet, val counter: Long) : OpenResult()

    /** Authentic but already seen (or too old): duplicate from the other link or a replay. */
    class Replay(val header: PacketHeader) : OpenResult()

    /** Malformed or failed authentication. */
    object Invalid : OpenResult()
}

/**
 * Per-session AEAD. Separate keys per direction (so the same counter value in both directions
 * never reuses a key/nonce pair). Nonce = 4 zero bytes || 64-bit big-endian counter, where the
 * counter is a 32-bit send counter carried in the cleartext header. Header is AAD.
 * Thread-safe. The same sealed bytes may be sent on several links; the receiver dedups them.
 */
class SessionCrypto(sendKey: ByteArray, recvKey: ByteArray) {
    private val sendKeySpec = SecretKeySpec(sendKey, "ChaCha20")
    private val recvKeySpec = SecretKeySpec(recvKey, "ChaCha20")
    private val sendLock = Any()
    private val recvLock = Any()
    private val sendCipher: Cipher = Cipher.getInstance("ChaCha20-Poly1305")
    private var sendCounter = 0L
    private var highest = -1L
    private var bitmap = 0L

    fun seal(type: PacketType, seq: Int, timestamp: Int, payload: ByteArray): ByteArray {
        return synchronized(sendLock) {
            if (sendCounter > PacketCodec.MAX_COUNTER) throw IllegalStateException("counter exhausted")
            val counter = sendCounter
            sendCounter++
            val header = PacketCodec.writeHeader(type, seq, timestamp, counter)
            sendCipher.init(Cipher.ENCRYPT_MODE, sendKeySpec, IvParameterSpec(nonce(counter)))
            sendCipher.updateAAD(header)
            val body = sendCipher.doFinal(payload)
            PacketCodec.frame(header, body)
        }
    }

    fun open(wire: ByteArray): OpenResult {
        val header = PacketCodec.readHeader(wire) ?: return OpenResult.Invalid
        return synchronized(recvLock) {
            val plain: ByteArray
            try {
                // Fresh instance per packet: some JCA providers refuse to re-init a cipher with
                // the key/nonce of its previous operation, which a duplicate or retry would hit.
                val recvCipher = Cipher.getInstance("ChaCha20-Poly1305")
                recvCipher.init(Cipher.DECRYPT_MODE, recvKeySpec, IvParameterSpec(nonce(header.counter)))
                recvCipher.updateAAD(wire, 0, PacketCodec.HEADER_SIZE)
                plain = recvCipher.doFinal(wire, PacketCodec.HEADER_SIZE, wire.size - PacketCodec.HEADER_SIZE)
            } catch (e: GeneralSecurityException) {
                return@synchronized OpenResult.Invalid
            }
            if (isReplay(header.counter)) return@synchronized OpenResult.Replay(header)
            markSeen(header.counter)
            OpenResult.Ok(Packet(header.type, header.seq, header.timestamp, plain), header.counter)
        }
    }

    private fun isReplay(c: Long): Boolean {
        if (c > highest) return false
        val diff = highest - c
        if (diff >= 64) return true
        return ((bitmap ushr diff.toInt()) and 1L) != 0L
    }

    private fun markSeen(c: Long) {
        if (c > highest) {
            val shift = c - highest
            bitmap = if (highest < 0 || shift >= 64) 0L else bitmap shl shift.toInt()
            bitmap = bitmap or 1L
            highest = c
        } else {
            bitmap = bitmap or (1L shl (highest - c).toInt())
        }
    }

    private fun nonce(counter: Long): ByteArray =
        ByteBuffer.allocate(12).putInt(0).putLong(counter).array()

    companion object {
        private val INFO_S2C = "intercom session server-to-client".toByteArray()
        private val INFO_C2S = "intercom session client-to-server".toByteArray()

        /** [serverNonce]/[clientNonce] are the nonces contributed by the server and client roles. */
        fun derive(
            pairKey: ByteArray,
            serverNonce: ByteArray,
            clientNonce: ByteArray,
            isServer: Boolean,
        ): SessionCrypto {
            val salt = serverNonce + clientNonce
            val s2c = Hkdf.derive(pairKey, salt, INFO_S2C, 32)
            val c2s = Hkdf.derive(pairKey, salt, INFO_C2S, 32)
            return if (isServer) SessionCrypto(s2c, c2s) else SessionCrypto(c2s, s2c)
        }
    }
}
