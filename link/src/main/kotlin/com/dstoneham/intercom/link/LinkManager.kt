package com.dstoneham.intercom.link

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.IOException
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * Public entry point of the link layer: discovers and connects to the paired peer over BLE
 * L2CAP, optionally brings up Wi-Fi Aware, and moves traffic between them per [LinkPolicy].
 * Runtime permissions must already be granted. [onAudio] is invoked on I/O threads.
 */
@SuppressLint("MissingPermission")
class LinkManager(context: Context, private val pairStore: PairStore) {
    private val appContext = context.applicationContext
    private val clock: () -> Long = { SystemClock.elapsedRealtime() }

    private val _state = MutableStateFlow<LinkState>(LinkState.Idle)
    val state: StateFlow<LinkState> = _state.asStateFlow()
    private val _stats = MutableStateFlow(LinkStats())
    val stats: StateFlow<LinkStats> = _stats.asStateFlow()
    private val _peerState = MutableStateFlow(PeerState())
    val peerState: StateFlow<PeerState> = _peerState.asStateFlow()

    private val policy = LinkPolicy()

    var preferWifi: Boolean
        get() = policy.preferWifi
        set(value) {
            policy.preferWifi = value
        }

    @Volatile
    var onAudio: ((seq: Int, payload: ByteArray) -> Unit)? = null

    private class Link(
        val transport: Transport,
        val quality: LinkQuality,
        val createdMs: Long,
    ) {
        val tx = AtomicLong(0)
        val pingId = AtomicInteger(0)

        @Volatile
        var lastRxMs = createdMs

        @Volatile
        var upMs = 0L
    }

    private class Session(val crypto: SessionCrypto, val isServer: Boolean, val startedMs: Long) {
        @Volatile
        var authenticated = false
    }

    private val lock = Any()
    private val discoveryLock = Any()

    @Volatile
    private var running = false
    private var scope: CoroutineScope? = null
    private var peer: PairedPeer? = null
    private var serverSocket: BluetoothServerSocket? = null
    private var psm = 0
    private val discovery by lazy { BleDiscovery(appContext) }
    private var discoveryOn = false
    private var adBucket = -1L
    private val connecting = AtomicBoolean(false)

    @Volatile
    private var bleLink: Link? = null

    @Volatile
    private var wifiLink: Link? = null

    @Volatile
    private var session: Session? = null

    @Volatile
    private var localNonce = ByteArray(0)

    @Volatile
    private var decision = PolicyDecision.IDLE

    @Volatile
    private var localState = PeerState()

    @Volatile
    private var remoteWantsWifi = false

    @Volatile
    private var remoteWifiSupported = false

    @Volatile
    private var announcedWant = false

    private val audioSeq = AtomicInteger(0)
    private val localWifiSupported by lazy { WifiAwareTransport.isSupported(appContext) }
    private var wifiRetryAt = 0L

    /** Advertise + scan, auto-connect to the paired peer, reconnect on loss. */
    @Synchronized
    fun start() {
        if (running) return
        val p = pairStore.load()
        val adapter = (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (p == null || adapter == null || !adapter.isEnabled) {
            _state.value = LinkState.Idle
            return
        }
        val srv: BluetoothServerSocket
        try {
            srv = BleL2capTransport.listen(adapter)
        } catch (e: IOException) {
            _state.value = LinkState.Idle
            return
        }
        peer = p
        serverSocket = srv
        psm = srv.psm
        running = true
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = s
        _state.value = LinkState.Searching
        s.launch {
            while (running) {
                val sock = try {
                    srv.accept()
                } catch (e: IOException) {
                    break
                }
                onSocket(sock)
            }
        }
        s.launch {
            var n = 0
            while (running) {
                delay(TICK_MS)
                n++
                try {
                    tick(n)
                } catch (e: Exception) {
                    // keep ticking
                }
            }
        }
        startDiscovery()
    }

    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        val sess = session
        if (sess != null && sess.authenticated) {
            try {
                sendControl(PacketType.BYE, ByteArray(0))
                Thread.sleep(50) // let the BYE leave the queue
            } catch (e: Exception) {
                // best effort
            }
        }
        stopDiscovery()
        closeWifi()
        bleLink?.transport?.close()
        BleL2capTransport.closeQuietly(serverSocket)
        serverSocket = null
        scope?.cancel()
        scope = null
        synchronized(lock) {
            bleLink = null
            session = null
        }
        resetConnectionState()
        _state.value = LinkState.Idle
    }

    /** Assigns the audio sequence number, encrypts and sends on the active link(s). Non-blocking. */
    fun sendAudio(payload: ByteArray) {
        val sess = session ?: return
        if (!sess.authenticated) return
        val seq = audioSeq.getAndIncrement() and 0xFFFF
        val wire = try {
            sess.crypto.seal(PacketType.AUDIO, seq, nowTs(), payload)
        } catch (e: Exception) {
            return
        }
        val d = decision
        val ble = bleLink
        val wifi = wifiLink
        val wifiOk = wifi != null && wifi.transport.connected.value
        if (d.active == TransportKind.WIFI && wifi != null && wifiOk) {
            var sent = sendRaw(wifi, wire)
            if (ble != null && (d.dualSend || !sent)) sent = sendRaw(ble, wire) || sent
        } else {
            if (ble != null) sendRaw(ble, wire)
            if (d.dualSend && wifi != null && wifiOk) sendRaw(wifi, wire)
        }
    }

    fun sendState(state: PeerState) {
        localState = state
        sendControl(PacketType.STATE, state.encode())
    }

    // ---- connection setup -------------------------------------------------------------

    private fun onSocket(socket: BluetoothSocket) {
        val s = scope
        if (!running || s == null) {
            BleL2capTransport.closeQuietly(socket)
            return
        }
        val transport = BleL2capTransport(socket, s)
        val now = clock()
        val link = Link(transport, LinkQuality(now), now)
        val nonce = ByteArray(NONCE_LEN)
        SecureRandom().nextBytes(nonce)
        synchronized(lock) {
            if (bleLink != null) {
                BleL2capTransport.closeQuietly(socket)
                return
            }
            bleLink = link
            localNonce = nonce
            session = null
        }
        _state.value = LinkState.Connecting
        stopDiscovery()
        transport.onReceive = { data -> onBleFrame(link, data) }
        transport.start()
        transport.send(byteArrayOf(HELLO_TAG) + nonce)
        s.launch {
            transport.connected.first { !it }
            onLinkClosed(link)
        }
    }

    private fun onBleFrame(link: Link, data: ByteArray) {
        if (session == null) {
            if (data.size == 1 + NONCE_LEN && data[0] == HELLO_TAG) {
                onHello(link, data.copyOfRange(1, data.size))
            }
            return
        }
        handleFrame(link, data)
    }

    private fun onHello(link: Link, peerNonce: ByteArray) {
        val p = peer ?: return
        synchronized(lock) {
            if (session != null || bleLink !== link) return
            val isServer = Roles.isServer(pairStore.localDeviceId, p.peerId)
            val local = localNonce
            val crypto = if (isServer) {
                SessionCrypto.derive(p.pairKey, local, peerNonce, true)
            } else {
                SessionCrypto.derive(p.pairKey, peerNonce, local, false)
            }
            session = Session(crypto, isServer, clock())
        }
        sendPing(link)
    }

    private fun onLinkClosed(link: Link) {
        synchronized(lock) {
            if (bleLink !== link) return
            bleLink = null
            session = null
        }
        closeWifi()
        resetConnectionState()
        if (running) {
            _state.value = LinkState.Searching
            startDiscovery()
        } else {
            _state.value = LinkState.Idle
        }
    }

    private fun resetConnectionState() {
        policy.reset()
        decision = PolicyDecision.IDLE
        remoteWantsWifi = false
        remoteWifiSupported = false
        announcedWant = false
        _peerState.value = PeerState()
        _stats.value = LinkStats()
    }

    // ---- discovery --------------------------------------------------------------------

    private fun startDiscovery() {
        synchronized(discoveryLock) {
            if (!running || bleLink != null) return
            discoveryOn = true
            advertise()
            discovery.startScan(BleDiscovery.SERVICE_UUID, lowPower = true) { hit -> onScanHit(hit) }
        }
    }

    private fun advertise() {
        val p = peer ?: return
        val wall = System.currentTimeMillis()
        val tag = DiscoveryTag.current(p.pairKey, wall, pairStore.localDeviceId)
        adBucket = DiscoveryTag.bucket(wall)
        discovery.startAdvertising(
            BleDiscovery.SERVICE_UUID,
            DiscoveryPayload.encode(tag, psm),
            lowPower = true,
        )
    }

    private fun stopDiscovery() {
        synchronized(discoveryLock) {
            discoveryOn = false
            discovery.stopAll()
        }
    }

    private fun onScanHit(hit: ScanHit) {
        val p = peer ?: return
        val s = scope ?: return
        if (!running || bleLink != null) return
        val decoded = DiscoveryPayload.decode(hit.serviceData) ?: return
        if (!DiscoveryTag.verify(p.pairKey, System.currentTimeMillis(), p.peerId, decoded.head)) return
        // The lower ID is the server and just waits for the dial.
        if (Roles.isServer(pairStore.localDeviceId, p.peerId)) return
        if (!connecting.compareAndSet(false, true)) return
        s.launch {
            try {
                val sock = BleL2capTransport.connect(hit.device, decoded.psm)
                onSocket(sock)
            } catch (e: Exception) {
                delay(1000)
            } finally {
                connecting.set(false)
            }
        }
    }

    // ---- receive path -----------------------------------------------------------------

    private fun handleFrame(link: Link, data: ByteArray) {
        val sess = session ?: return
        val now = clock()
        when (val r = sess.crypto.open(data)) {
            is OpenResult.Invalid -> return
            is OpenResult.Replay -> {
                link.lastRxMs = now
                link.quality.onPacketReceived(r.header.timestamp, now)
            }
            is OpenResult.Ok -> {
                link.lastRxMs = now
                link.quality.onPacketReceived(r.packet.timestamp, now)
                if (!sess.authenticated) {
                    sess.authenticated = true
                    onAuthenticated()
                }
                dispatch(link, r.packet, now)
            }
        }
    }

    private fun dispatch(link: Link, p: Packet, now: Long) {
        when (p.type) {
            PacketType.AUDIO -> onAudio?.invoke(p.seq, p.payload)
            PacketType.PING -> {
                if (p.payload.size >= 8) {
                    val buf = ByteBuffer.wrap(p.payload)
                    val id = buf.int
                    val peerTx = buf.int.toLong() and 0xFFFFFFFFL
                    link.quality.onPeerTxCount(peerTx, now)
                    sendOn(link, PacketType.PONG, ByteBuffer.allocate(4).putInt(id).array())
                }
            }
            PacketType.PONG -> {
                if (p.payload.size >= 4) {
                    link.quality.onPongReceived(ByteBuffer.wrap(p.payload).int, now)
                }
            }
            PacketType.STATE -> {
                PeerState.decode(p.payload)?.let { _peerState.value = it }
            }
            PacketType.LINK_SWITCH -> {
                if (p.payload.isNotEmpty()) {
                    val b = p.payload[0].toInt()
                    remoteWantsWifi = (b and 1) != 0
                    remoteWifiSupported = (b and 2) != 0
                }
            }
            PacketType.BYE -> bleLink?.transport?.close()
        }
    }

    private fun onAuthenticated() {
        scope?.launch {
            sendControl(PacketType.STATE, localState.encode())
            sendLinkSwitch()
            publish(clock())
        }
    }

    // ---- send helpers -----------------------------------------------------------------

    private fun nowTs(): Int = clock().toInt()

    private fun sendRaw(link: Link, wire: ByteArray): Boolean {
        val ok = link.transport.send(wire)
        if (ok) link.tx.incrementAndGet()
        return ok
    }

    private fun sendOn(link: Link, type: PacketType, payload: ByteArray) {
        val sess = session ?: return
        val wire = try {
            sess.crypto.seal(type, 0, nowTs(), payload)
        } catch (e: Exception) {
            return
        }
        sendRaw(link, wire)
    }

    /** Sends a control packet on every connected link; the receiver dedups copies. */
    private fun sendControl(type: PacketType, payload: ByteArray) {
        val sess = session ?: return
        if (!sess.authenticated && type != PacketType.BYE) return
        val wire = try {
            sess.crypto.seal(type, 0, nowTs(), payload)
        } catch (e: Exception) {
            return
        }
        bleLink?.let { sendRaw(it, wire) }
        wifiLink?.let { if (it.transport.connected.value) sendRaw(it, wire) }
    }

    private fun sendPing(link: Link) {
        val sess = session ?: return
        val id = link.pingId.incrementAndGet()
        val count = link.tx.get() + 1
        val payload = ByteBuffer.allocate(8).putInt(id).putInt(count.toInt()).array()
        val wire = try {
            sess.crypto.seal(PacketType.PING, 0, nowTs(), payload)
        } catch (e: Exception) {
            return
        }
        link.quality.onPingSent(id, clock())
        sendRaw(link, wire)
    }

    private fun sendLinkSwitch() {
        val want = decision.wantWifi
        announcedWant = want
        var b = 0
        if (want) b = b or 1
        if (localWifiSupported) b = b or 2
        sendControl(PacketType.LINK_SWITCH, byteArrayOf(b.toByte()))
    }

    // ---- periodic work ----------------------------------------------------------------

    private fun tick(n: Int) {
        val now = clock()
        val ble = bleLink
        val sess = session

        if (ble == null) {
            if (discoveryOn && DiscoveryTag.bucket(System.currentTimeMillis()) != adBucket) {
                synchronized(discoveryLock) {
                    if (discoveryOn) advertise()
                }
            }
            return
        }
        if ((sess == null || !sess.authenticated) && now - ble.createdMs > AUTH_TIMEOUT_MS) {
            ble.transport.close() // stranger or broken handshake
            return
        }
        if (sess == null || !sess.authenticated) return

        var wifi = wifiLink
        if (wifi != null && wifi.transport.isClosed) {
            wifiLink = null
            wifi = null
            wifiRetryAt = now + WIFI_RETRY_MS
        }
        val wifiUp = wifi != null && wifi.transport.connected.value
        if (wifi != null && wifiUp) {
            if (wifi.upMs == 0L) wifi.upMs = now
            if (now - maxOf(wifi.lastRxMs, wifi.upMs) > WIFI_SILENCE_MS) {
                closeWifi()
                wifiRetryAt = now + WIFI_RETRY_MS
                wifi = null
            }
        }

        if (n % 2 == 0) {
            sendPing(ble)
            if (wifi != null && wifiUp) sendPing(wifi)
        }

        val supported = localWifiSupported && remoteWifiSupported
        val d = policy.update(
            nowMs = now,
            bleUp = true,
            wifiUp = wifi != null && wifi.transport.connected.value,
            bleQuality = ble.quality.snapshot(now),
            remoteWantsWifi = remoteWantsWifi,
            wifiSupported = supported,
        )
        decision = d
        if (d.wantWifi != announcedWant || n % 4 == 0) sendLinkSwitch()

        if (d.keepWifi) {
            val w = wifiLink
            if (w == null && now >= wifiRetryAt) {
                startWifi(sess, now)
            } else if (w != null && !w.transport.connected.value && now - w.createdMs > WIFI_SETUP_MS) {
                closeWifi()
                wifiRetryAt = now + WIFI_RETRY_MS
            }
        } else if (wifiLink != null) {
            closeWifi()
        }

        publish(now)
    }

    private fun startWifi(sess: Session, now: Long) {
        val s = scope ?: return
        val p = peer ?: return
        val t = WifiAwareTransport(appContext, p.pairKey, sess.isServer, s)
        val link = Link(t, LinkQuality(now), now)
        t.onReceive = { data -> handleFrame(link, data) }
        wifiLink = link
        t.start()
    }

    private fun closeWifi() {
        val w = wifiLink ?: return
        wifiLink = null
        w.transport.close()
    }

    private fun publish(now: Long) {
        val ble = bleLink
        val sess = session
        if (ble == null) {
            _state.value = if (running) LinkState.Searching else LinkState.Idle
            return
        }
        if (sess == null || !sess.authenticated) {
            _state.value = LinkState.Connecting
            return
        }
        val active = decision.active ?: TransportKind.BLE
        val wifi = wifiLink
        val link = if (active == TransportKind.WIFI && wifi != null) wifi else ble
        val q = link.quality.snapshot(now)
        _state.value = LinkState.Connected(active)
        _stats.value = LinkStats(
            rttMs = q.rttMs?.roundToInt() ?: -1,
            jitterMs = q.jitterMs.roundToInt(),
            lossPct = q.lossPct.toFloat(),
            activeTransport = active,
            wifiUp = wifi != null && wifi.transport.connected.value,
        )
    }

    private companion object {
        const val TICK_MS = 500L
        const val NONCE_LEN = 16
        const val HELLO_TAG: Byte = 0x48
        const val AUTH_TIMEOUT_MS = 3_000L
        const val WIFI_SETUP_MS = 25_000L
        const val WIFI_RETRY_MS = 10_000L
        const val WIFI_SILENCE_MS = 6_000L
    }
}
