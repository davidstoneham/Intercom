package com.dstoneham.intercom.link

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Drives pairing over a BLE L2CAP channel using [PairingProtocol]. Both phones call [start] and
 * collect; when [PairingState.ConfirmCode] appears both users compare codes and call [confirm].
 * On success the peer is saved to [pairStore] before [PairingState.Done] is emitted.
 * Collecting the flow runs the pairing; cancelling the collection stops it.
 */
@SuppressLint("MissingPermission")
class PairingManager(
    context: Context,
    private val pairStore: PairStore = PairStore(context),
) {
    private val appContext = context.applicationContext

    @Volatile
    private var current: Run? = null

    fun start(): Flow<PairingState> = callbackFlow {
        val run = Run(this)
        current = run
        run.begin()
        awaitClose {
            run.shutdown()
            if (current === run) current = null
        }
    }

    /** The user confirmed that the code shown matches the other phone. */
    fun confirm() {
        current?.confirm()
    }

    /** Abort pairing; the flow emits [PairingState.Failed] and completes. */
    fun cancel() {
        current?.cancel()
    }

    private inner class Run(private val ch: ProducerScope<PairingState>) {
        private val localId = pairStore.localDeviceId
        private val protocol = PairingProtocol(localId, pairStore.localName)
        private val lock = Any()
        private val discovery = BleDiscovery(appContext)
        private val dialing = AtomicBoolean(false)

        @Volatile
        private var conn: FramedSocket? = null

        @Volatile
        private var server: BluetoothServerSocket? = null

        @Volatile
        private var finished = false

        @Volatile
        private var codeShown = false

        fun begin() {
            val adapter = (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            if (adapter == null || !adapter.isEnabled) {
                fail("Bluetooth is off")
                return
            }
            ch.trySend(PairingState.Searching)
            val srv: BluetoothServerSocket
            try {
                srv = BleL2capTransport.listen(adapter)
            } catch (e: IOException) {
                fail("Could not open Bluetooth channel")
                return
            }
            server = srv
            val psm = srv.psm
            ch.launch(Dispatchers.IO) {
                while (!finished) {
                    val s = try {
                        srv.accept()
                    } catch (e: IOException) {
                        break
                    }
                    runConnection(s)
                }
            }
            discovery.startAdvertising(
                BleDiscovery.PAIRING_UUID,
                DiscoveryPayload.encode(localId.copyOf(PairingProtocol.ID_LEN), psm),
                lowPower = false,
            )
            discovery.startScan(BleDiscovery.PAIRING_UUID, lowPower = false) { hit -> onHit(hit) }
            ch.launch {
                delay(TIMEOUT_MS)
                if (conn == null) fail("Timed out")
            }
        }

        private fun onHit(hit: ScanHit) {
            if (finished || conn != null) return
            val decoded = DiscoveryPayload.decode(hit.serviceData) ?: return
            val myId = localId.copyOf(PairingProtocol.ID_LEN)
            if (Bytes.compareUnsigned(decoded.head, myId) == 0) return
            // The lower ID is the server and waits; the other side dials.
            if (Roles.isServer(myId, decoded.head)) return
            if (!dialing.compareAndSet(false, true)) return
            ch.launch(Dispatchers.IO) {
                try {
                    val s = BleL2capTransport.connect(hit.device, decoded.psm)
                    runConnection(s)
                } catch (e: Exception) {
                    delay(1000)
                } finally {
                    dialing.set(false)
                }
            }
        }

        private fun runConnection(socket: BluetoothSocket) {
            val c = FramedSocket(socket)
            synchronized(lock) {
                if (conn != null || finished) {
                    c.close()
                    return
                }
                conn = c
            }
            discovery.stopAll()
            try {
                c.send(protocol.start())
                while (!finished) {
                    val msg = c.read() ?: break
                    val outs = synchronized(lock) { protocol.onMessage(msg) }
                    for (o in outs) c.send(o)
                    afterChange()
                }
            } catch (e: IOException) {
                // handled below
            } finally {
                if (!finished) fail("Connection lost")
                c.close()
            }
        }

        fun confirm() {
            val outs = synchronized(lock) { protocol.confirm() }
            send(outs)
            afterChange()
        }

        fun cancel() {
            val outs = synchronized(lock) { protocol.cancel() }
            send(outs)
            fail("Cancelled")
        }

        private fun send(outs: List<ByteArray>) {
            val c = conn ?: return
            try {
                for (o in outs) c.send(o)
            } catch (e: IOException) {
                // read loop will notice
            }
        }

        private fun afterChange() {
            val st = synchronized(lock) { protocol.state }
            when (st) {
                is PairingProtocol.State.AwaitingConfirm -> {
                    if (!codeShown) {
                        codeShown = true
                        ch.trySend(PairingState.ConfirmCode(st.code))
                    }
                }
                is PairingProtocol.State.Done -> {
                    if (finishOnce()) {
                        pairStore.save(st.peer)
                        ch.trySend(PairingState.Done(st.peer))
                        closeSoon()
                    }
                }
                is PairingProtocol.State.Failed -> fail(st.reason)
                else -> {}
            }
        }

        private fun finishOnce(): Boolean {
            return synchronized(lock) {
                if (finished) {
                    false
                } else {
                    finished = true
                    true
                }
            }
        }

        private fun fail(reason: String) {
            if (!finishOnce()) return
            ch.trySend(PairingState.Failed(reason))
            closeSoon()
        }

        /** Short grace period so the last message reaches the peer before the socket closes. */
        private fun closeSoon() {
            ch.launch {
                delay(300)
                ch.close()
            }
        }

        fun shutdown() {
            finished = true
            discovery.stopAll()
            BleL2capTransport.closeQuietly(server)
            conn?.close()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 120_000L
    }
}
