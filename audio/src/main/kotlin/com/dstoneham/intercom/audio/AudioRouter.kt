package com.dstoneham.intercom.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Puts the phone into communication mode and routes call audio to the best available device:
 * BLE headset, then Bluetooth SCO, then wired, then earpiece/speaker.
 */
class AudioRouter(context: Context) {

    private val audioManager: AudioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val routeFlow = MutableStateFlow(AudioRoute.PHONE)
    val route: StateFlow<AudioRoute> = routeFlow.asStateFlow()

    private var started = false
    private var previousMode = AudioManager.MODE_NORMAL
    private var focusRequest: AudioFocusRequest? = null

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            updateRoute()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            updateRoute()
        }
    }

    @Synchronized
    fun start() {
        if (started) return
        started = true
        previousMode = audioManager.mode
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION

        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { }
            .build()
        audioManager.requestAudioFocus(request)
        focusRequest = request

        audioManager.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
        updateRoute()
    }

    @Synchronized
    fun stop() {
        if (!started) return
        started = false
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        audioManager.clearCommunicationDevice()
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
        audioManager.mode = previousMode
        routeFlow.value = AudioRoute.PHONE
    }

    @Synchronized
    private fun updateRoute() {
        if (!started) return
        val devices = audioManager.availableCommunicationDevices
        val chosen = PRIORITY.firstNotNullOfOrNull { group ->
            devices.firstOrNull { it.type in group.types }?.let { device -> group to device }
        }
        if (chosen == null) {
            audioManager.clearCommunicationDevice()
            routeFlow.value = AudioRoute.PHONE
            return
        }
        val (group, device) = chosen
        val current = audioManager.communicationDevice
        if (current == null || current.id != device.id) {
            if (!audioManager.setCommunicationDevice(device)) {
                routeFlow.value = AudioRoute.PHONE
                return
            }
        }
        routeFlow.value = group.route
    }

    private class Group(val route: AudioRoute, val types: Set<Int>)

    private companion object {
        private val PRIORITY = listOf(
            Group(AudioRoute.BLE_HEADSET, setOf(AudioDeviceInfo.TYPE_BLE_HEADSET)),
            Group(AudioRoute.SCO_HEADSET, setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)),
            Group(
                AudioRoute.WIRED,
                setOf(
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_USB_HEADSET,
                ),
            ),
            Group(AudioRoute.PHONE, setOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)),
            Group(AudioRoute.PHONE, setOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)),
        )
    }
}
