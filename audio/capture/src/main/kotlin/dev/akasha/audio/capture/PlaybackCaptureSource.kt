package dev.akasha.audio.capture

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjection.Callback
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.akasha.core.model.AudioChunk
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

class PlaybackCaptureNotAllowedException : AudioCaptureException(
    "The source app blocks playback capture, or no capturable playback audio is active",
)

class PlaybackCaptureHealth(private val maxSilentReads: Int = 750) {
    private var silentReads = 0
    fun onRead(samples: ShortArray, count: Int) {
        val containsAudio = count > 0 && (0 until count).any { index -> samples[index] != 0.toShort() }
        if (containsAudio) silentReads = 0 else silentReads++
        if (silentReads >= maxSilentReads) throw PlaybackCaptureNotAllowedException()
    }
}

/** Android 10+ MediaProjection playback source for explicit meeting mode. */
class PlaybackCaptureSource(private val projection: MediaProjection) : AudioCaptureSource {
    private val closed = AtomicBoolean(false)
    private val dropped = MutableStateFlow(0L)
    private val effects = MutableStateFlow(AudioEffectState())
    private val volume = MutableStateFlow(false)
    private val stopped = AtomicBoolean(false)
    private var record: AudioRecord? = null
    private val callback = object : Callback() { override fun onStop() { stopped.set(true); close() } }

    init { projection.registerCallback(callback, Handler(Looper.getMainLooper())) }

    override val audioSessionId: Int get() = record?.audioSessionId ?: AudioRecord.ERROR_BAD_VALUE
    override val droppedChunks = dropped
    override val effectState = effects
    override val lowVolume = volume

    @SuppressLint("MissingPermission")
    override fun audioChunks(): Flow<AudioChunk> = flow {
        check(!closed.get()) { "Playback capture source is closed" }
        val configuration = android.media.AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val audioRecord = try {
            AudioRecord.Builder()
                .setAudioFormat(format)
                .setAudioPlaybackCaptureConfig(configuration)
                .setBufferSizeInBytes(FRAME_BYTES * 8)
                .build().also { record = it }
        } catch (denied: SecurityException) {
            throw AudioCaptureException("Microphone or MediaProjection permission was revoked")
        }
        val health = PlaybackCaptureHealth()
        val samples = ShortArray(FRAME_SAMPLES)
        try {
            audioRecord.startRecording()
            while (currentCoroutineContext().isActive && !closed.get() && !stopped.get()) {
                val count = withContext(Dispatchers.IO) {
                    audioRecord.read(samples, 0, samples.size, AudioRecord.READ_BLOCKING)
                }
                if (count < 0) throw AudioCaptureException("Playback capture read failed: $count")
                health.onRead(samples, count)
                if (count == 0) continue
                emit(AudioChunk(samples.copyOf(count).toBytes(), SystemClock.elapsedRealtime()))
            }
            if (stopped.get()) throw PlaybackCaptureNotAllowedException()
        } finally {
            runCatching { audioRecord.stop() }
            audioRecord.release()
            record = null
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { record?.stop() }
        projection.unregisterCallback(callback)
        projection.stop()
    }

    private fun ShortArray.toBytes() = ByteArray(size * 2).also { output ->
        forEachIndexed { index, value ->
            output[index * 2] = value.toInt().toByte()
            output[index * 2 + 1] = (value.toInt() shr 8).toByte()
        }
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_SAMPLES = 320
        const val FRAME_BYTES = FRAME_SAMPLES * 2
    }
}
