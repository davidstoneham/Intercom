package com.dstoneham.intercom.core

import com.dstoneham.intercom.audio.AudioEngine
import com.dstoneham.intercom.audio.AudioRoute
import com.dstoneham.intercom.audio.AudioStats
import com.dstoneham.intercom.link.LinkManager
import com.dstoneham.intercom.link.LinkState
import com.dstoneham.intercom.link.LinkStats
import com.dstoneham.intercom.link.PeerState
import kotlinx.coroutines.flow.StateFlow

/** The slice of [LinkManager] the controller needs; faked in unit tests. */
interface LinkPort {
    val state: StateFlow<LinkState>
    val stats: StateFlow<LinkStats>
    val peerState: StateFlow<PeerState>
    var preferWifi: Boolean
    fun start()
    fun stop()
    fun sendAudio(payload: ByteArray)
    fun sendState(state: PeerState)
    fun setAudioListener(listener: ((seq: Int, payload: ByteArray) -> Unit)?)
}

/** The slice of [AudioEngine] the controller needs; faked in unit tests. */
interface AudioPort {
    val stats: StateFlow<AudioStats>
    val route: StateFlow<AudioRoute>
    fun start(onEncodedFrame: (ByteArray) -> Unit)
    fun startLoopback()
    fun stop()
    fun setCaptureEnabled(enabled: Boolean)
    fun onEncodedFrame(seq: Int, payload: ByteArray)
}

/** User preferences the controller reacts to. */
interface IntercomSettings {
    val pttMode: StateFlow<Boolean>
    val preferWifi: StateFlow<Boolean>
    val debugOverlay: StateFlow<Boolean>
    fun setPttMode(value: Boolean)
    fun setPreferWifi(value: Boolean)
    fun setDebugOverlay(value: Boolean)
}

class LinkManagerPort(private val manager: LinkManager) : LinkPort {
    override val state: StateFlow<LinkState> get() = manager.state
    override val stats: StateFlow<LinkStats> get() = manager.stats
    override val peerState: StateFlow<PeerState> get() = manager.peerState
    override var preferWifi: Boolean
        get() = manager.preferWifi
        set(value) {
            manager.preferWifi = value
        }

    override fun start() = manager.start()
    override fun stop() = manager.stop()
    override fun sendAudio(payload: ByteArray) = manager.sendAudio(payload)
    override fun sendState(state: PeerState) = manager.sendState(state)
    override fun setAudioListener(listener: ((seq: Int, payload: ByteArray) -> Unit)?) {
        manager.onAudio = listener
    }
}

class AudioEnginePort(private val engine: AudioEngine) : AudioPort {
    override val stats: StateFlow<AudioStats> get() = engine.stats
    override val route: StateFlow<AudioRoute> get() = engine.route
    override fun start(onEncodedFrame: (ByteArray) -> Unit) = engine.start(onEncodedFrame)
    override fun startLoopback() = engine.startLoopback()
    override fun stop() = engine.stop()
    override fun setCaptureEnabled(enabled: Boolean) = engine.setCaptureEnabled(enabled)
    override fun onEncodedFrame(seq: Int, payload: ByteArray) = engine.onEncodedFrame(seq, payload)
}
