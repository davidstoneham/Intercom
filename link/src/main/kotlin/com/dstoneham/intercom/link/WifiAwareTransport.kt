package com.dstoneham.intercom.link

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.DiscoverySession
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.PublishConfig
import android.net.wifi.aware.PublishDiscoverySession
import android.net.wifi.aware.SubscribeConfig
import android.net.wifi.aware.SubscribeDiscoverySession
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareNetworkInfo
import android.net.wifi.aware.WifiAwareNetworkSpecifier
import android.net.wifi.aware.WifiAwareSession
import android.os.Handler
import android.os.HandlerThread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.InetSocketAddress
import java.net.SocketAddress

/**
 * UDP over a Wi-Fi Aware data path (IPv6 link-local). The server role publishes and acts as the
 * data-path responder; the client subscribes and initiates. Service name and PSK passphrase are
 * derived from the pair key, so only the paired phone can discover or join.
 *
 * Becomes [connected] once the first datagram (a 1-byte keepalive punch or real traffic) has been
 * received. Construct, set [onReceive], then call [start]. Check [isSupported] first.
 */
@SuppressLint("MissingPermission")
class WifiAwareTransport(
    context: Context,
    pairKey: ByteArray,
    private val isServer: Boolean,
    private val scope: CoroutineScope,
) : Transport {
    override val kind: TransportKind = TransportKind.WIFI

    private val appContext = context.applicationContext
    private val serviceName =
        "ic-" + Bytes.toHex(Hkdf.derive(pairKey, ByteArray(0), "intercom wifi aware service".toByteArray(), 6))
    private val passphrase =
        Bytes.toHex(Hkdf.derive(pairKey, ByteArray(0), "intercom wifi aware psk".toByteArray(), 16))

    private val _connected = MutableStateFlow(false)
    override val connected: StateFlow<Boolean> = _connected.asStateFlow()

    @Volatile
    private var closed = false
    override val isClosed: Boolean get() = closed

    @Volatile
    override var onReceive: ((ByteArray) -> Unit)? = null

    private val outbox = Channel<ByteArray>(capacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val handlerThread = HandlerThread("intercom-wifi-aware").also { it.start() }
    private val handler = Handler(handlerThread.looper)

    @Volatile
    private var awareSession: WifiAwareSession? = null

    @Volatile
    private var discoverySession: DiscoverySession? = null

    @Volatile
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var socket: DatagramSocket? = null

    @Volatile
    private var remote: SocketAddress? = null

    @Volatile
    private var requested = false

    @Volatile
    private var pathReady = false

    fun start() {
        val mgr = appContext.getSystemService(Context.WIFI_AWARE_SERVICE) as? WifiAwareManager
        if (mgr == null || !mgr.isAvailable) {
            close()
            return
        }
        scope.launch {
            delay(CONNECT_TIMEOUT_MS)
            if (!_connected.value) close()
        }
        mgr.attach(
            object : AttachCallback() {
                override fun onAttached(session: WifiAwareSession) {
                    awareSession = session
                    if (closed) {
                        session.close()
                        return
                    }
                    if (isServer) publish(session) else subscribe(session)
                }

                override fun onAttachFailed() {
                    close()
                }
            },
            handler,
        )
    }

    private fun publish(session: WifiAwareSession) {
        val config = PublishConfig.Builder().setServiceName(serviceName).build()
        session.publish(
            config,
            object : DiscoverySessionCallback() {
                override fun onPublishStarted(session: PublishDiscoverySession) {
                    discoverySession = session
                }

                override fun onMessageReceived(peerHandle: PeerHandle, message: ByteArray) {
                    val d = discoverySession ?: return
                    requestDataPath(d, peerHandle)
                }
            },
            handler,
        )
    }

    private fun subscribe(session: WifiAwareSession) {
        val config = SubscribeConfig.Builder().setServiceName(serviceName).build()
        session.subscribe(
            config,
            object : DiscoverySessionCallback() {
                override fun onSubscribeStarted(session: SubscribeDiscoverySession) {
                    discoverySession = session
                }

                override fun onServiceDiscovered(
                    peerHandle: PeerHandle,
                    serviceSpecificInfo: ByteArray?,
                    matchFilter: List<ByteArray>?,
                ) {
                    val d = discoverySession ?: return
                    if (requested) return
                    d.sendMessage(peerHandle, 1, byteArrayOf(1))
                    requestDataPath(d, peerHandle)
                }
            },
            handler,
        )
    }

    private fun requestDataPath(d: DiscoverySession, peer: PeerHandle) {
        if (requested || closed) return
        requested = true
        try {
            val builder = WifiAwareNetworkSpecifier.Builder(d, peer).setPskPassphrase(passphrase)
            if (isServer) {
                val sock = DatagramSocket(0)
                socket = sock
                builder.setPort(sock.localPort)
            }
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI_AWARE)
                .setNetworkSpecifier(builder.build())
                .build()
            val cm = appContext.getSystemService(ConnectivityManager::class.java)
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (pathReady) return
                    val info = caps.transportInfo as? WifiAwareNetworkInfo ?: return
                    val addr = info.peerIpv6Addr ?: return
                    pathReady = true
                    val port = info.port
                    scope.launch(Dispatchers.IO) { onDataPath(network, addr, port) }
                }

                override fun onLost(network: Network) {
                    close()
                }

                override fun onUnavailable() {
                    close()
                }
            }
            networkCallback = cb
            cm.requestNetwork(request, cb, NETWORK_TIMEOUT_MS)
        } catch (e: Exception) {
            close()
        }
    }

    private fun onDataPath(network: Network, peerAddr: Inet6Address, port: Int) {
        try {
            val sock: DatagramSocket
            if (isServer) {
                sock = socket ?: throw IOException("no socket")
            } else {
                sock = DatagramSocket()
                network.bindSocket(sock)
                sock.connect(InetSocketAddress(peerAddr, port))
                socket = sock
            }
            if (closed) {
                sock.close()
                return
            }
            startReader(sock)
            startWriter(sock)
            if (!isServer) {
                scope.launch {
                    while (!closed && !_connected.value) {
                        outbox.trySend(PUNCH)
                        delay(300)
                    }
                }
            }
        } catch (e: Exception) {
            close()
        }
    }

    private fun startReader(sock: DatagramSocket) {
        scope.launch(Dispatchers.IO) {
            val buf = ByteArray(2048)
            try {
                while (!closed) {
                    val p = DatagramPacket(buf, buf.size)
                    sock.receive(p)
                    if (isServer) remote = p.socketAddress
                    if (!_connected.value) _connected.value = true
                    if (p.length <= 1) {
                        if (isServer) outbox.trySend(PUNCH)
                        continue
                    }
                    val frame = buf.copyOfRange(0, p.length)
                    try {
                        onReceive?.invoke(frame)
                    } catch (e: Exception) {
                        // consumer bug must not kill the link
                    }
                }
            } catch (e: IOException) {
                // socket closed or network gone
            } finally {
                close()
            }
        }
    }

    private fun startWriter(sock: DatagramSocket) {
        scope.launch(Dispatchers.IO) {
            try {
                for (data in outbox) {
                    val packet: DatagramPacket = if (isServer) {
                        val dest = remote ?: continue
                        DatagramPacket(data, data.size, dest)
                    } else {
                        DatagramPacket(data, data.size)
                    }
                    sock.send(packet)
                }
            } catch (e: IOException) {
                close()
            }
        }
    }

    override fun send(data: ByteArray): Boolean {
        if (closed || !_connected.value || data.size > MAX_DATAGRAM) return false
        return outbox.trySend(data).isSuccess
    }

    override fun close() {
        if (closed) return
        closed = true
        _connected.value = false
        outbox.close()
        try {
            socket?.close()
        } catch (e: Exception) {
            // ignore
        }
        val cb = networkCallback
        networkCallback = null
        if (cb != null) {
            try {
                appContext.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(cb)
            } catch (e: IllegalArgumentException) {
                // not registered
            }
        }
        try {
            discoverySession?.close()
            awareSession?.close()
        } catch (e: Exception) {
            // ignore
        }
        handlerThread.quitSafely()
    }

    companion object {
        private val PUNCH = byteArrayOf(0)
        private const val MAX_DATAGRAM = 1400
        private const val NETWORK_TIMEOUT_MS = 20_000
        private const val CONNECT_TIMEOUT_MS = 30_000L

        fun isSupported(context: Context): Boolean =
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)
    }
}
