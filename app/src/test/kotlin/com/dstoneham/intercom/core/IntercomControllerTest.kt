package com.dstoneham.intercom.core

import com.dstoneham.intercom.audio.AudioRoute
import com.dstoneham.intercom.audio.AudioStats
import com.dstoneham.intercom.link.LinkState
import com.dstoneham.intercom.link.LinkStats
import com.dstoneham.intercom.link.PeerState
import com.dstoneham.intercom.link.TransportKind
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

private class FakeLink : LinkPort {
    val stateFlow = MutableStateFlow<LinkState>(LinkState.Idle)
    override val state: StateFlow<LinkState> get() = stateFlow
    val statsFlow = MutableStateFlow(LinkStats())
    override val stats: StateFlow<LinkStats> get() = statsFlow
    val peerFlow = MutableStateFlow(PeerState())
    override val peerState: StateFlow<PeerState> get() = peerFlow
    override var preferWifi: Boolean = false
    var failStart = false
    var startCount = 0
    var stopCount = 0
    val sentAudio = mutableListOf<ByteArray>()
    val sentStates = mutableListOf<PeerState>()
    var listener: ((Int, ByteArray) -> Unit)? = null

    override fun start() {
        startCount++
        if (!failStart) stateFlow.value = LinkState.Searching
    }

    override fun stop() {
        stopCount++
        stateFlow.value = LinkState.Idle
    }

    override fun sendAudio(payload: ByteArray) {
        sentAudio.add(payload)
    }

    override fun sendState(state: PeerState) {
        sentStates.add(state)
    }

    override fun setAudioListener(listener: ((seq: Int, payload: ByteArray) -> Unit)?) {
        this.listener = listener
    }
}

private class FakeAudio : AudioPort {
    override val stats = MutableStateFlow(AudioStats())
    override val route = MutableStateFlow(AudioRoute.PHONE)
    var startCount = 0
    var loopbackCount = 0
    var stopCount = 0
    var running = false
    var capture: Boolean? = null
    var sink: ((ByteArray) -> Unit)? = null
    val received = mutableListOf<Int>()

    override fun start(onEncodedFrame: (ByteArray) -> Unit) {
        startCount++
        running = true
        sink = onEncodedFrame
    }

    override fun startLoopback() {
        loopbackCount++
        running = true
    }

    override fun stop() {
        stopCount++
        running = false
    }

    override fun setCaptureEnabled(enabled: Boolean) {
        capture = enabled
    }

    override fun onEncodedFrame(seq: Int, payload: ByteArray) {
        received.add(seq)
    }
}

private class FakeSettings : IntercomSettings {
    override val pttMode = MutableStateFlow(false)
    override val preferWifi = MutableStateFlow(false)
    override val debugOverlay = MutableStateFlow(false)
    override fun setPttMode(value: Boolean) {
        pttMode.value = value
    }

    override fun setPreferWifi(value: Boolean) {
        preferWifi.value = value
    }

    override fun setDebugOverlay(value: Boolean) {
        debugOverlay.value = value
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class IntercomControllerTest {

    private val link = FakeLink()
    private val audio = FakeAudio()
    private val settings = FakeSettings()
    private val name = MutableStateFlow<String?>("Alex")

    private fun controller(scope: kotlinx.coroutines.CoroutineScope) =
        IntercomController(link, audio, settings, name, scope)

    @Test
    fun captureEnabledTruthTable() {
        assertThat(isCaptureEnabled(connected = false, muted = false, pttMode = false, pttHeld = false)).isFalse()
        assertThat(isCaptureEnabled(connected = true, muted = false, pttMode = false, pttHeld = false)).isTrue()
        assertThat(isCaptureEnabled(connected = true, muted = true, pttMode = false, pttHeld = false)).isFalse()
        assertThat(isCaptureEnabled(connected = true, muted = false, pttMode = true, pttHeld = false)).isFalse()
        assertThat(isCaptureEnabled(connected = true, muted = false, pttMode = true, pttHeld = true)).isTrue()
        assertThat(isCaptureEnabled(connected = true, muted = true, pttMode = true, pttHeld = true)).isFalse()
    }

    @Test
    fun offUntilTurnedOn() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(backgroundScope)
        assertThat(c.state.value.phase).isEqualTo(Phase.OFF)
        assertThat(link.startCount).isEqualTo(0)
        assertThat(c.state.value.peerName).isEqualTo("Alex")
    }

    @Test
    fun searchingDoesNotStartAudio() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(backgroundScope)
        assertThat(c.turnOn()).isTrue()
        assertThat(c.state.value.phase).isEqualTo(Phase.SEARCHING)
        link.stateFlow.value = LinkState.Connecting
        assertThat(c.state.value.phase).isEqualTo(Phase.CONNECTING)
        assertThat(audio.startCount).isEqualTo(0)
    }

    @Test
    fun turnOnFailsWhenLinkStaysIdle() = runTest(UnconfinedTestDispatcher()) {
        link.failStart = true
        val c = controller(backgroundScope)
        assertThat(c.turnOn()).isFalse()
        assertThat(c.state.value.phase).isEqualTo(Phase.OFF)
        assertThat(c.state.value.unavailable).isTrue()
    }

    @Test
    fun connectedStartsAudioAndForwardsFrames() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(backgroundScope)
        c.turnOn()
        link.stateFlow.value = LinkState.Connected(TransportKind.BLE)
        assertThat(audio.startCount).isEqualTo(1)
        assertThat(audio.capture).isTrue()
        assertThat(c.state.value.phase).isEqualTo(Phase.CONNECTED)
        assertThat(c.state.value.transport).isEqualTo(TransportKind.BLE)
        audio.sink!!.invoke(byteArrayOf(1, 2))
        assertThat(link.sentAudio).hasSize(1)
        link.listener!!.invoke(7, byteArrayOf(3))
        assertThat(audio.received).containsExactly(7)
    }

    @Test
    fun linkDropStopsAudio() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(backgroundScope)
        c.turnOn()
        link.stateFlow.value = LinkState.Connected(TransportKind.WIFI)
        link.stateFlow.value = LinkState.Searching
        assertThat(audio.stopCount).isEqualTo(1)
        assertThat(audio.running).isFalse()
        assertThat(c.state.value.phase).isEqualTo(Phase.SEARCHING)
    }

    @Test
    fun muteAndPttControlCapture() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(backgroundScope)
        c.turnOn()
        link.stateFlow.value = LinkState.Connected(TransportKind.BLE)
        c.setMuted(true)
        assertThat(audio.capture).isFalse()
        assertThat(c.state.value.talking).isFalse()
        c.setMuted(false)
        assertThat(audio.capture).isTrue()
        c.setPttMode(true)
        assertThat(audio.capture).isFalse()
        c.setPttHeld(true)
        assertThat(audio.capture).isTrue()
        assertThat(c.state.value.talking).isTrue()
        c.setPttHeld(false)
        assertThat(audio.capture).isFalse()
        assertThat(audio.startCount).isEqualTo(1)
    }

    @Test
    fun peerStateIsSentWhenItChanges() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(backgroundScope)
        c.turnOn()
        link.stateFlow.value = LinkState.Connected(TransportKind.BLE)
        assertThat(link.sentStates.last()).isEqualTo(PeerState(pttMode = false, talking = true, muted = false))
        c.setMuted(true)
        assertThat(link.sentStates.last()).isEqualTo(PeerState(pttMode = false, talking = false, muted = true))
        c.setMuted(false)
        c.setPttMode(true)
        assertThat(link.sentStates.last()).isEqualTo(PeerState(pttMode = true, talking = false, muted = false))
        c.setPttHeld(true)
        assertThat(link.sentStates.last()).isEqualTo(PeerState(pttMode = true, talking = true, muted = false))
    }

    @Test
    fun peerStateMapsToUi() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(backgroundScope)
        c.turnOn()
        link.stateFlow.value = LinkState.Connected(TransportKind.BLE)
        link.peerFlow.value = PeerState(pttMode = true, talking = true, muted = false)
        val s = c.state.value
        assertThat(s.peerTalking).isTrue()
        assertThat(s.peerPttMode).isTrue()
        assertThat(s.peerMuted).isFalse()
        audio.route.value = AudioRoute.BLE_HEADSET
        assertThat(c.state.value.route).isEqualTo(AudioRoute.BLE_HEADSET)
    }

    @Test
    fun turnOffStopsEverything() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(backgroundScope)
        c.turnOn()
        link.stateFlow.value = LinkState.Connected(TransportKind.BLE)
        c.turnOff()
        assertThat(audio.running).isFalse()
        assertThat(link.stopCount).isEqualTo(1)
        assertThat(c.state.value.phase).isEqualTo(Phase.OFF)
        assertThat(c.running.value).isFalse()
    }

    @Test
    fun preferWifiIsApplied() = runTest(UnconfinedTestDispatcher()) {
        controller(backgroundScope)
        settings.setPreferWifi(true)
        assertThat(link.preferWifi).isTrue()
    }

    @Test
    fun loopbackOnlyWhileOff() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(backgroundScope)
        assertThat(c.setLoopback(true)).isTrue()
        assertThat(audio.loopbackCount).isEqualTo(1)
        assertThat(c.state.value.loopback).isTrue()
        assertThat(c.setLoopback(false)).isTrue()
        assertThat(audio.running).isFalse()
        c.turnOn()
        assertThat(c.setLoopback(true)).isFalse()
        assertThat(audio.loopbackCount).isEqualTo(1)
    }
}
