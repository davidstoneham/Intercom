package com.dstoneham.intercom.link

import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest

/**
 * Pure pairing state machine. Transport-agnostic: feed it received messages, send what it returns.
 *
 * Flow: both sides send HELLO (X25519 public key, device ID, name). On receiving the peer's HELLO
 * each side derives the shared secret, the 6-digit short authentication code and the pair key.
 * The user compares codes and confirms on both phones; each side then sends CONFIRM carrying an
 * HMAC under the pair key, so a man in the middle (different keys on each side) is detected.
 */
class PairingProtocol(
    private val localId: ByteArray,
    private val localName: String,
    private val keyGen: () -> X25519KeyPair = { X25519.generate() },
) {
    sealed class State {
        object WaitingForPeer : State()
        class AwaitingConfirm(val code: String) : State()
        class Done(val peer: PairedPeer) : State()
        class Failed(val reason: String) : State()
    }

    var state: State = State.WaitingForPeer
        private set

    private val keyPair: X25519KeyPair by lazy(LazyThreadSafetyMode.NONE) { keyGen() }
    private var peerId: ByteArray? = null
    private var peerName: String = ""
    private var pairKey: ByteArray? = null
    private var iAmServer = false
    private var localConfirmed = false
    private var peerConfirmed = false
    private var code: String = ""

    /** The first message to send. */
    fun start(): ByteArray {
        val name = localName.toByteArray(Charsets.UTF_8).let { if (it.size > MAX_NAME) it.copyOf(MAX_NAME) else it }
        val buf = ByteBuffer.allocate(1 + 32 + ID_LEN + 1 + name.size)
        buf.put(MSG_HELLO)
        buf.put(keyPair.publicRaw)
        buf.put(localId.copyOf(ID_LEN))
        buf.put(name.size.toByte())
        buf.put(name)
        return buf.array()
    }

    /** Handles a received message; returns messages to send in reply (possibly empty). */
    fun onMessage(msg: ByteArray): List<ByteArray> {
        if (isTerminal() || msg.isEmpty()) return emptyList()
        when (msg[0]) {
            MSG_HELLO -> onHello(msg)
            MSG_CONFIRM -> onConfirm(msg)
            MSG_CANCEL -> state = State.Failed("Peer cancelled")
            else -> fail("Unexpected message")
        }
        return emptyList()
    }

    /** The user confirmed that the codes match. Returns messages to send. */
    fun confirm(): List<ByteArray> {
        val st = state
        if (st !is State.AwaitingConfirm || localConfirmed) return emptyList()
        val key = pairKey ?: return emptyList()
        localConfirmed = true
        val mac = Hkdf.hmac(key, label(iAmServer))
        finishIfReady()
        return listOf(byteArrayOf(MSG_CONFIRM) + mac)
    }

    fun cancel(): List<ByteArray> {
        if (isTerminal()) return emptyList()
        state = State.Failed("Cancelled")
        return listOf(byteArrayOf(MSG_CANCEL))
    }

    private fun onHello(msg: ByteArray) {
        if (peerId != null) return
        if (msg.size < 1 + 32 + ID_LEN + 1) return fail("Malformed hello")
        val buf = ByteBuffer.wrap(msg)
        buf.get()
        val peerPub = ByteArray(32).also { buf.get(it) }
        val pid = ByteArray(ID_LEN).also { buf.get(it) }
        val nameLen = buf.get().toInt() and 0xFF
        if (nameLen > buf.remaining()) return fail("Malformed hello")
        val nameBytes = ByteArray(nameLen).also { buf.get(it) }
        if (Bytes.compareUnsigned(pid, localId.copyOf(ID_LEN)) == 0) return fail("Peer has the same device ID")
        val shared = try {
            X25519.agree(keyPair.privateKey, peerPub)
        } catch (e: GeneralSecurityException) {
            return fail("Key exchange failed")
        }
        peerId = pid
        peerName = String(nameBytes, Charsets.UTF_8)
        iAmServer = Roles.isServer(localId.copyOf(ID_LEN), pid)
        val serverPub = if (iAmServer) keyPair.publicRaw else peerPub
        val clientPub = if (iAmServer) peerPub else keyPair.publicRaw
        val salt = serverPub + clientPub
        pairKey = Hkdf.derive(shared, salt, "intercom pair key".toByteArray(), 32)
        val sas = Hkdf.derive(shared, salt, "intercom short auth code".toByteArray(), 4)
        val n = ByteBuffer.wrap(sas).int and 0x7FFFFFFF
        code = (n % 1_000_000).toString().padStart(6, '0')
        state = State.AwaitingConfirm(code)
    }

    private fun onConfirm(msg: ByteArray) {
        val key = pairKey ?: return fail("Unexpected confirm")
        if (msg.size != 1 + 32) return fail("Malformed confirm")
        val expected = Hkdf.hmac(key, label(!iAmServer))
        if (!MessageDigest.isEqual(expected, msg.copyOfRange(1, msg.size))) {
            return fail("Codes did not match")
        }
        peerConfirmed = true
        finishIfReady()
    }

    private fun finishIfReady() {
        val key = pairKey
        val pid = peerId
        if (localConfirmed && peerConfirmed && key != null && pid != null) {
            state = State.Done(PairedPeer(pid, peerName, key))
        }
    }

    private fun fail(reason: String) {
        state = State.Failed(reason)
    }

    private fun isTerminal(): Boolean = state is State.Done || state is State.Failed

    private fun label(server: Boolean): ByteArray =
        (if (server) "confirm:server" else "confirm:client").toByteArray()

    companion object {
        const val ID_LEN = 8
        private const val MAX_NAME = 40
        private const val MSG_HELLO: Byte = 1
        private const val MSG_CONFIRM: Byte = 2
        private const val MSG_CANCEL: Byte = 3
    }
}
