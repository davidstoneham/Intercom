package com.dstoneham.intercom.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Process
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Full-duplex voice pipeline: AudioRecord -> Opus -> callback, and network frames -> jitter buffer
 * -> Opus -> AudioTrack. The caller must hold RECORD_AUDIO before [start] / [setCaptureEnabled].
 */
class AudioEngine(context: Context) {

    private val router = AudioRouter(context)
    private val lifecycleLock = Any()

    @Volatile
    private var jitter = JitterBuffer()
    private val framesSent = AtomicLong(0)
    private val framesReceived = AtomicLong(0)
    private val loopbackSeq = AtomicInteger(0)

    private val statsFlow = MutableStateFlow(AudioStats())
    val stats: StateFlow<AudioStats> = statsFlow.asStateFlow()
    val route: StateFlow<AudioRoute> get() = router.route

    private var running = false
    private var captureEnabled = true
    private var frameSink: ((ByteArray) -> Unit)? = null
    private var playbackThread: PlaybackThread? = null
    private var captureThread: CaptureThread? = null

    /** [onEncodedFrame] is invoked on the capture thread, once per 10 ms frame (DTX frames throttled). */
    fun start(onEncodedFrame: (ByteArray) -> Unit) {
        synchronized(lifecycleLock) {
            if (running) return
            running = true
            frameSink = onEncodedFrame
            jitter = JitterBuffer()
            framesSent.set(0)
            framesReceived.set(0)
            statsFlow.value = AudioStats()
            router.start()
            playbackThread = PlaybackThread().also { it.start() }
            if (captureEnabled) startCaptureLocked()
        }
    }

    /** One-phone test: encoded frames go straight back into the jitter buffer. */
    fun startLoopback() {
        loopbackSeq.set(0)
        start { frame -> onEncodedFrame(loopbackSeq.getAndIncrement() and 0xFFFF, frame) }
    }

    /** PTT / mute. When false the AudioRecord is stopped and released. */
    fun setCaptureEnabled(enabled: Boolean) {
        synchronized(lifecycleLock) {
            captureEnabled = enabled
            if (!running) return
            if (enabled) startCaptureLocked() else stopCaptureLocked()
        }
    }

    /** Called with each packet received from the network, on any thread. */
    fun onEncodedFrame(seq: Int, payload: ByteArray) {
        jitter.put(seq, payload)
    }

    fun stop() {
        synchronized(lifecycleLock) {
            if (!running) return
            running = false
            stopCaptureLocked()
            playbackThread?.let {
                it.active = false
                it.join(1000)
            }
            playbackThread = null
            router.stop()
            frameSink = null
            statsFlow.value = AudioStats()
        }
    }

    private fun startCaptureLocked() {
        if (captureThread != null) return
        val sink = frameSink ?: return
        captureThread = CaptureThread(sink).also { it.start() }
        statsFlow.update { it.copy(capturing = true) }
    }

    private fun stopCaptureLocked() {
        captureThread?.let {
            it.active = false
            it.join(500)
        }
        captureThread = null
        statsFlow.update { it.copy(capturing = false) }
    }

    @SuppressLint("MissingPermission")
    private inner class CaptureThread(private val sink: (ByteArray) -> Unit) : Thread("intercom-capture") {
        @Volatile
        var active = true

        override fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val frameSamples = OpusCodec.FRAME_SAMPLES
            val minBuf = AudioRecord.getMinBufferSize(
                OpusCodec.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            val bufferBytes = maxOf(minBuf, frameSamples * 2 * 4)
            val record: AudioRecord = try {
                AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(OpusCodec.SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build(),
                    )
                    .setBufferSizeInBytes(bufferBytes)
                    .build()
            } catch (e: Exception) {
                return
            }
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                return
            }
            val encoder = OpusEncoder()
            try {
                record.startRecording()
                val pcm = ShortArray(frameSamples)
                val packet = ByteArray(OpusCodec.MAX_PACKET_BYTES)
                var dtxSkipped = 0
                while (active) {
                    var filled = 0
                    while (filled < frameSamples && active) {
                        val n = record.read(pcm, filled, frameSamples - filled, AudioRecord.READ_BLOCKING)
                        if (n < 0) return
                        filled += n
                    }
                    if (filled < frameSamples) break
                    val len = encoder.encode(pcm, packet)
                    if (len <= 0) continue
                    if (len <= DTX_MAX_BYTES) {
                        dtxSkipped++
                        if (dtxSkipped < DTX_KEEPALIVE_FRAMES) continue
                    }
                    dtxSkipped = 0
                    framesSent.incrementAndGet()
                    sink(packet.copyOf(len))
                }
            } finally {
                try {
                    record.stop()
                } catch (e: IllegalStateException) {
                    // already stopped
                }
                record.release()
                encoder.close()
            }
        }
    }

    private inner class PlaybackThread : Thread("intercom-playback") {
        @Volatile
        var active = true

        override fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val frameSamples = OpusCodec.FRAME_SAMPLES
            val minBuf = AudioTrack.getMinBufferSize(
                OpusCodec.SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            val bufferBytes = maxOf(minBuf, frameSamples * 2 * 2)
            val track: AudioTrack = try {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(OpusCodec.SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    )
                    .setBufferSizeInBytes(bufferBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .build()
            } catch (e: Exception) {
                return
            }
            val decoder = OpusDecoder()
            try {
                track.play()
                val pcm = ShortArray(frameSamples)
                var tick = 0
                while (active) {
                    val buffer = jitter
                    val decoded = when (val frame = buffer.pop()) {
                        is Frame.Packet -> {
                            framesReceived.incrementAndGet()
                            decoder.decode(frame.payload, pcm)
                        }
                        is Frame.Lost -> {
                            val next = frame.next
                            if (next != null) decoder.decodeFec(next, pcm) else decoder.decodeLost(pcm)
                        }
                        Frame.Silence -> 0
                    }
                    if (decoded < frameSamples) {
                        java.util.Arrays.fill(pcm, maxOf(decoded, 0), frameSamples, 0.toShort())
                    }
                    val written = track.write(pcm, 0, frameSamples, AudioTrack.WRITE_BLOCKING)
                    if (written < 0) {
                        try {
                            Thread.sleep(10)
                        } catch (e: InterruptedException) {
                            return
                        }
                    }
                    if (++tick % STATS_EVERY_TICKS == 0) publishStats(buffer)
                }
            } finally {
                try {
                    track.stop()
                } catch (e: IllegalStateException) {
                    // not playing
                }
                track.release()
                decoder.close()
            }
        }
    }

    private fun publishStats(buffer: JitterBuffer) {
        val depth = buffer.depthMs
        val lost = buffer.lost
        val late = buffer.late
        val sent = framesSent.get()
        val received = framesReceived.get()
        statsFlow.update {
            it.copy(
                jitterDepthMs = depth,
                lost = lost,
                late = late,
                framesSent = sent,
                framesReceived = received,
            )
        }
    }

    private companion object {
        const val DTX_MAX_BYTES = 2
        const val DTX_KEEPALIVE_FRAMES = 40 // ~400 ms
        const val STATS_EVERY_TICKS = 10
    }
}
