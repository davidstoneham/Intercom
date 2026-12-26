package com.dstoneham.intercom.link

import java.io.ByteArrayOutputStream
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.NoSuchAlgorithmException
import java.security.PrivateKey
import java.security.spec.NamedParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** HKDF (RFC 5869) over HMAC-SHA256, plus a raw HMAC helper. */
object Hkdf {
    private const val HMAC = "HmacSHA256"

    fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance(HMAC)
        mac.init(SecretKeySpec(if (key.isEmpty()) ByteArray(32) else key, HMAC))
        return mac.doFinal(data)
    }

    fun extract(salt: ByteArray, ikm: ByteArray): ByteArray =
        hmac(if (salt.isEmpty()) ByteArray(32) else salt, ikm)

    fun expand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 1..(255 * 32))
        val out = ByteArrayOutputStream()
        var t = ByteArray(0)
        var i = 1
        while (out.size() < length) {
            t = hmac(prk, t + info + byteArrayOf(i.toByte()))
            out.write(t, 0, t.size)
            i++
        }
        return out.toByteArray().copyOf(length)
    }

    fun derive(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray =
        expand(extract(salt, ikm), info, length)
}

class X25519KeyPair(val privateKey: PrivateKey, val publicRaw: ByteArray)

/** X25519 via platform JCA, with raw 32-byte public key encoding. */
object X25519 {
    private val SPKI_PREFIX = Bytes.fromHex("302a300506032b656e032100")

    fun generate(): X25519KeyPair {
        val kpg = try {
            KeyPairGenerator.getInstance("X25519")
        } catch (e: NoSuchAlgorithmException) {
            val g = KeyPairGenerator.getInstance("XDH")
            g.initialize(NamedParameterSpec("X25519"))
            g
        }
        val kp = kpg.generateKeyPair()
        val enc = kp.public.encoded
        return X25519KeyPair(kp.private, enc.copyOfRange(enc.size - 32, enc.size))
    }

    /** Throws [GeneralSecurityException] on invalid input. */
    fun agree(privateKey: PrivateKey, peerPublicRaw: ByteArray): ByteArray {
        if (peerPublicRaw.size != 32) throw GeneralSecurityException("bad public key length")
        val kf = try {
            KeyFactory.getInstance("X25519")
        } catch (e: NoSuchAlgorithmException) {
            KeyFactory.getInstance("XDH")
        }
        val pub = kf.generatePublic(X509EncodedKeySpec(SPKI_PREFIX + peerPublicRaw))
        val ka = try {
            KeyAgreement.getInstance("X25519")
        } catch (e: NoSuchAlgorithmException) {
            KeyAgreement.getInstance("XDH")
        }
        ka.init(privateKey)
        ka.doPhase(pub, true)
        return ka.generateSecret()
    }
}
