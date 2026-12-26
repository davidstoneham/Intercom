package com.dstoneham.intercom.link

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Persists the single paired peer and this device's stable random ID. The pair key is stored
 * encrypted with an AES-GCM key that lives in the Android Keystore.
 */
@SuppressLint("ApplySharedPref")
class PairStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Stable random 8-byte local device ID. */
    val localDeviceId: ByteArray by lazy {
        synchronized(this) {
            val existing = prefs.getString(KEY_LOCAL_ID, null)
            if (existing != null) {
                Bytes.fromHex(existing)
            } else {
                val id = ByteArray(PairingProtocol.ID_LEN)
                SecureRandom().nextBytes(id)
                prefs.edit().putString(KEY_LOCAL_ID, Bytes.toHex(id)).commit()
                id
            }
        }
    }

    /** Name shown to the peer when pairing. */
    val localName: String
        get() = prefs.getString(KEY_LOCAL_NAME, null) ?: Build.MODEL ?: "Phone"

    @Synchronized
    fun load(): PairedPeer? {
        val id = prefs.getString(KEY_PEER_ID, null) ?: return null
        val name = prefs.getString(KEY_PEER_NAME, null) ?: return null
        val iv = prefs.getString(KEY_KEY_IV, null) ?: return null
        val ct = prefs.getString(KEY_KEY_CT, null) ?: return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, Bytes.fromHex(iv)))
            val pairKey = cipher.doFinal(Bytes.fromHex(ct))
            PairedPeer(Bytes.fromHex(id), name, pairKey)
        } catch (e: Exception) {
            // Keystore key lost (e.g. restored backup): the pairing is unusable.
            clear()
            null
        }
    }

    @Synchronized
    fun save(peer: PairedPeer) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val ct = cipher.doFinal(peer.pairKey)
        prefs.edit()
            .putString(KEY_PEER_ID, Bytes.toHex(peer.peerId))
            .putString(KEY_PEER_NAME, peer.name)
            .putString(KEY_KEY_IV, Bytes.toHex(cipher.iv))
            .putString(KEY_KEY_CT, Bytes.toHex(ct))
            .commit()
    }

    @Synchronized
    fun clear() {
        prefs.edit()
            .remove(KEY_PEER_ID)
            .remove(KEY_PEER_NAME)
            .remove(KEY_KEY_IV)
            .remove(KEY_KEY_CT)
            .commit()
    }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        val existing = ks.getKey(KEY_ALIAS, null)
        if (existing is SecretKey) return existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private companion object {
        const val PREFS = "intercom_pair"
        const val KEY_ALIAS = "intercom_pair_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_LOCAL_ID = "local_id"
        const val KEY_LOCAL_NAME = "local_name"
        const val KEY_PEER_ID = "peer_id"
        const val KEY_PEER_NAME = "peer_name"
        const val KEY_KEY_IV = "key_iv"
        const val KEY_KEY_CT = "key_ct"
    }
}
