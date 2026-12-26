package com.dstoneham.intercom.core

import com.dstoneham.intercom.audio.AudioRoute
import com.dstoneham.intercom.audio.AudioStats
import com.dstoneham.intercom.link.LinkState
import com.dstoneham.intercom.link.LinkStats
import com.dstoneham.intercom.link.PeerState
import com.dstoneham.intercom.link.TransportKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Owns the intercom session. The link runs from [turnOn] to [turnOff]; the audio pipeline (headset
 * link and microphone) runs only while the link is connected, so merely searching is cheap.
 */
class IntercomController(
    private val link: LinkPort,
    private val audio: AudioPort,
    private val settings: IntercomSettings,
    peerName: StateFlow<String?>,
    private val scope: CoroutineScope,
) {
    private enum class AudioMode { NONE, LINK, LOOPBACK }

    private data class Local(
        val muted: Boolean = false,
        val pttHeld: Boolean = false,
        val loopback: Boolean = false,
        val unavailable: Boolean = false,
    )

    private data class Desired(
        val connected: Boolean,
        val loopback: Boolean,
        val capture: Boolean,
        val peerState: PeerState,
    )

    private data class LinkBundle(
        val running: Boolean,
        val local: Local,
        val linkState: LinkState,
        val linkStats: LinkStats,
        val peer: PeerState,
    )

    private data class AudioBundle(
        val stats: AudioStats,
        val route: AudioRoute,
        val pttMode: Boolean,
        val debug: Boolean,
        val peerName: String?,
    )

    // A monitor, not a coroutine Mutex: reentrant, and everything it guards is non-suspending.
    private val lock = Any()
    private val _running = MutableStateFlow(false)
    private val local = MutableStateFlow(Local())

    // Guarded by [lock].
    private var audioMode = AudioMode.NONE
    private var lastSent: PeerState? = null

    /** True between a successful [turnOn] and [turnOff]. */
    val running: StateFlow<Boolean> = _running.asStateFlow()

    val state: StateFlow<IntercomUiState> = combine(
        combine(_running, local, link.state, link.stats, link.peerState) { r, l, ls, st, p ->
            LinkBundle(r, l, ls, st, p)
        },
        combine(audio.stats, audio.route, settings.pttMode, settings.debugOverlay, peerName) { s, r, p, d, n ->
            AudioBundle(s, r, p, d, n)
        },
    ) { a, b -> buildUiState(a, b) }
        .stateIn(scope, SharingStarted.Eagerly, IntercomUiState())

    init {
        link.setAudioListener { seq, payload -> audio.onEncodedFrame(seq, payload) }
        link.preferWifi = settings.preferWifi.value
        scope.launch {
            settings.preferWifi.collect { link.preferWifi = it }
        }
        scope.launch {
            combine(_running, link.state, local, settings.pttMode) { running, ls, l, ptt ->
                val connected = running && ls is LinkState.Connected
                val loopback = l.loopback && !running
                val capture = loopback || isCaptureEnabled(connected, l.muted, ptt, l.pttHeld)
                Desired(
                    connected = connected,
                    loopback = loopback,
                    capture = capture,
                    peerState = PeerState(pttMode = ptt, talking = connected && capture, muted = l.muted),
                )
            }.distinctUntilChanged().collect { d ->
                synchronized(lock) { apply(d) }
            }
        }
    }

    /** Starts the link. Returns false (and sets [IntercomUiState.unavailable]) if it could not start. */
    suspend fun turnOn(): Boolean = synchronized(lock) {
        if (_running.value) return@synchronized true
        link.start()
        if (link.state.value is LinkState.Idle) {
            local.update { it.copy(unavailable = true, loopback = false) }
            return@synchronized false
        }
        local.update { it.copy(unavailable = false, loopback = false) }
        _running.value = true
        true
    }

    suspend fun turnOff() {
        synchronized(lock) {
            if (!_running.value) return@synchronized
            _running.value = false
            stopAudioLocked()
            link.stop()
            lastSent = null
        }
    }

    /** Fire-and-forget [turnOff] for callers without a coroutine (service teardown, UI). */
    fun requestTurnOff() {
        scope.launch { turnOff() }
    }

    fun setMuted(muted: Boolean) {
        local.update { it.copy(muted = muted) }
    }

    fun toggleMuted() {
        local.update { it.copy(muted = !it.muted) }
    }

    fun setPttHeld(held: Boolean) {
        local.update { it.copy(pttHeld = held) }
    }

    fun setPttMode(enabled: Boolean) {
        settings.setPttMode(enabled)
        if (!enabled) local.update { it.copy(pttHeld = false) }
    }

    /** One-phone audio test; only allowed while the intercom is off. */
    suspend fun setLoopback(enabled: Boolean): Boolean = synchronized(lock) {
        if (_running.value) return@synchronized false
        local.update { it.copy(loopback = enabled) }
        true
    }

    fun requestStopLoopback() {
        scope.launch { setLoopback(false) }
    }

    private fun apply(d: Desired) {
        val wanted = when {
            d.loopback -> AudioMode.LOOPBACK
            d.connected -> AudioMode.LINK
            else -> AudioMode.NONE
        }
        if (wanted != audioMode) {
            stopAudioLocked()
            if (wanted != AudioMode.NONE) {
                audio.setCaptureEnabled(d.capture)
                if (wanted == AudioMode.LINK) {
                    audio.start { frame -> link.sendAudio(frame) }
                } else {
                    audio.startLoopback()
                }
                audioMode = wanted
            }
        } else if (audioMode != AudioMode.NONE) {
            audio.setCaptureEnabled(d.capture)
        }
        if (d.connected) {
            if (d.peerState != lastSent) {
                lastSent = d.peerState
                link.sendState(d.peerState)
            }
        } else {
            lastSent = null
        }
    }

    private fun stopAudioLocked() {
        if (audioMode != AudioMode.NONE) {
            audio.stop()
            audioMode = AudioMode.NONE
        }
    }

    private fun buildUiState(a: LinkBundle, b: AudioBundle): IntercomUiState {
        val phase = when {
            !a.running -> Phase.OFF
            a.linkState is LinkState.Connecting -> Phase.CONNECTING
            a.linkState is LinkState.Connected -> Phase.CONNECTED
            else -> Phase.SEARCHING
        }
        val connected = phase == Phase.CONNECTED
        val transport: TransportKind? = (a.linkState as? LinkState.Connected)?.activeTransport
        val capture = isCaptureEnabled(connected, a.local.muted, b.pttMode, a.local.pttHeld)
        return IntercomUiState(
            phase = phase,
            transport = if (connected) transport else null,
            peerName = b.peerName,
            peerTalking = connected && a.peer.talking,
            peerMuted = connected && a.peer.muted,
            peerPttMode = connected && a.peer.pttMode,
            pttMode = b.pttMode,
            pttHeld = a.local.pttHeld,
            talking = capture,
            muted = a.local.muted,
            loopback = a.local.loopback && !a.running,
            unavailable = a.local.unavailable && !a.running,
            debugOverlay = b.debug,
            linkStats = a.linkStats,
            audioStats = b.stats,
            route = b.route,
        )
    }
}
