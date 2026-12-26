package com.dstoneham.intercom.link

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.Closeable
import java.io.IOException

/** Length-prefixed frames over a connected BLE L2CAP channel socket. Call [start] after setting [onReceive]. */
@SuppressLint("MissingPermission")
class BleL2capTransport(
    private val socket: BluetoothSocket,
    private val scope: CoroutineScope,
) : Transport {
    override val kind: TransportKind = TransportKind.BLE

    private val _connected = MutableStateFlow(true)
    override val connected: StateFlow<Boolean> = _connected.asStateFlow()
    override val isClosed: Boolean get() = !_connected.value

    @Volatile
    override var onReceive: ((ByteArray) -> Unit)? = null

    private val outbox = Channel<ByteArray>(capacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    fun start() {
        scope.launch(Dispatchers.IO) {
            try {
                val input = socket.inputStream
                while (true) {
                    val frame = Framing.readFrame(input) ?: break
                    try {
                        onReceive?.invoke(frame)
                    } catch (e: Exception) {
                        // A bug in the consumer must not kill the link.
                    }
                }
            } catch (e: IOException) {
                // fall through to close
            } finally {
                close()
            }
        }
        scope.launch(Dispatchers.IO) {
            try {
                val output = socket.outputStream
                for (frame in outbox) {
                    output.write(Framing.encode(frame))
                    output.flush()
                }
            } catch (e: IOException) {
                close()
            }
        }
    }

    override fun send(data: ByteArray): Boolean {
        if (!_connected.value || data.size > Framing.MAX_FRAME) return false
        return outbox.trySend(data).isSuccess
    }

    override fun close() {
        if (_connected.compareAndSet(true, false)) {
            outbox.close()
            try {
                socket.close()
            } catch (e: IOException) {
                // ignore
            }
        }
    }

    companion object {
        /** Opens an insecure LE L2CAP server socket (PSM is dynamic: read it from the socket). */
        fun listen(adapter: android.bluetooth.BluetoothAdapter): android.bluetooth.BluetoothServerSocket =
            adapter.listenUsingInsecureL2capChannel()

        /** Blocking: connects to [psm] on [device]. Call from an I/O thread. */
        fun connect(device: BluetoothDevice, psm: Int): BluetoothSocket {
            val s = device.createInsecureL2capChannel(psm)
            try {
                s.connect()
            } catch (e: IOException) {
                closeQuietly(s)
                throw e
            }
            return s
        }

        fun closeQuietly(c: Closeable?) {
            try {
                c?.close()
            } catch (e: IOException) {
                // ignore
            }
        }
    }
}

/** Blocking framed access to a socket, used by the pairing flow. */
@SuppressLint("MissingPermission")
class FramedSocket(private val socket: BluetoothSocket) {
    private val writeLock = Any()

    @Throws(IOException::class)
    fun send(msg: ByteArray) {
        synchronized(writeLock) {
            val out = socket.outputStream
            out.write(Framing.encode(msg))
            out.flush()
        }
    }

    /** Blocking; null at end of stream. */
    @Throws(IOException::class)
    fun read(): ByteArray? = Framing.readFrame(socket.inputStream)

    fun close() = BleL2capTransport.closeQuietly(socket)
}
