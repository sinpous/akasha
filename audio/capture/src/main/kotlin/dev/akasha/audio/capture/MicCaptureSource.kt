package dev.akasha.audio.capture

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import dev.akasha.core.model.AudioChunk
import dev.akasha.core.model.AudioProcessingMode
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** AudioRecord-backed phone microphone source. Collection must occur off the main thread. */
class MicCaptureSource(
    context: Context,
    private val recordFactory: AudioRecordFactory = PlatformAudioRecordFactory(context),
    private val processingMode: AudioProcessingMode = AudioProcessingMode.Auto,
    private val effectSettings: AudioEffectSettings = processingMode.effectSettings(),
    softwareApm: SoftwareApm? = null,
) : AudioCaptureSource {
    private val queue = DroppingAudioQueue(QUEUE_CAPACITY)
    private val collecting = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private var record: AudioRecord? = null
    private var effectChain: AudioEffectChain? = null
    private val levelMonitor = MicrophoneLevelMonitor()
    private val softwareApm = softwareApm ?: RnnoiseSoftwareApm(
        enabled = { shouldUseSoftwareApm(processingMode, effectState.value) },
    )

    override val audioSessionId: Int
        get() = record?.audioSessionId ?: AudioRecord.ERROR_BAD_VALUE

    override val droppedChunks = queue.dropped
    override val effectState = MutableStateFlow(AudioEffectState())
    override val lowVolume = levelMonitor.lowVolume
    override val softwareApmDiagnostics: SoftwareApmDiagnostics
        get() = softwareApm.diagnostics

    override fun audioChunks(): Flow<AudioChunk> = flow {
        check(collecting.compareAndSet(false, true)) { "Only one capture collector is supported" }
        check(!closed.get()) { "Capture source is closed" }
        queue.clear()
        val sourceRate = negotiateSampleRate(recordFactory)
        val audioRecord = recordFactory.create(sourceRate).also { record = it }
        val effects = AudioEffectChain(audioRecord.audioSessionId, effectSettings).also {
            effectChain = it
            effectState.value = it.state.value
        }
        softwareApm.prepare()
        val resampler = LinearPcm16Resampler(sourceRate)
        try {
            audioRecord.startRecording()
            if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw AudioCaptureException("AudioRecord did not enter recording state")
            }
            kotlinx.coroutines.coroutineScope {
                val producer = launch(Dispatchers.IO) {
                    val sourceSamples = ShortArray((sourceRate * CHUNK_MILLIS / 1_000).coerceAtLeast(1))
                    while (currentCoroutineContext().isActive && !closed.get()) {
                        var filled = 0
                        while (filled < sourceSamples.size && currentCoroutineContext().isActive && !closed.get()) {
                            val read = audioRecord.read(
                                sourceSamples,
                                filled,
                                sourceSamples.size - filled,
                                AudioRecord.READ_BLOCKING,
                            )
                            if (read < 0) throw AudioCaptureException("AudioRecord read failed: $read")
                            if (read == 0) {
                                delay(1)
                                continue
                            }
                            filled += read
                        }
                        if (filled != sourceSamples.size) continue
                        val target = resampler.resample(sourceSamples)
                        val chunk = softwareApm.process(AudioChunk(
                            pcm = target.toLittleEndianBytes(),
                            timestampMs = SystemClock.elapsedRealtime(),
                        ))
                        levelMonitor.add(chunk)
                        queue.offer(chunk)
                    }
                }
                try {
                    while (currentCoroutineContext().isActive && producer.isActive) {
                        val chunk = withContext(Dispatchers.IO) { queue.poll() }
                        if (chunk == null) delay(QUEUE_POLL_MILLIS) else emit(chunk)
                    }
                    producer.join()
                } finally {
                    producer.cancel()
                }
            }
        } finally {
            effects.close()
            effectChain = null
            runCatching { if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) audioRecord.stop() }
            audioRecord.release()
            record = null
            collecting.set(false)
            softwareApm.close()
        }
    }

    override fun close() {
        closed.set(true)
        effectChain?.close()
        runCatching { record?.stop() }
        softwareApm.close()
    }

    private fun ShortArray.toLittleEndianBytes(): ByteArray = ByteArray(size * 2).also { bytes ->
        forEachIndexed { index, sample ->
            bytes[index * 2] = sample.toInt().toByte()
            bytes[index * 2 + 1] = (sample.toInt() shr 8).toByte()
        }
    }

    private companion object {
        const val CHUNK_MILLIS = 20
        const val QUEUE_CAPACITY = 2_000 / CHUNK_MILLIS
        const val QUEUE_POLL_MILLIS = 2L

        fun negotiateSampleRate(factory: AudioRecordFactory): Int {
            if (factory.isSupported(LinearPcm16Resampler.TARGET_SAMPLE_RATE)) {
                return LinearPcm16Resampler.TARGET_SAMPLE_RATE
            }
            val nativeRate = factory.nativeSampleRate
            if (nativeRate != null && factory.isSupported(nativeRate)) return nativeRate
            return listOf(48_000, 44_100, 32_000).firstOrNull(factory::isSupported)
                ?: throw AudioCaptureException("No supported microphone sample rate")
        }
    }
}

internal fun AudioProcessingMode.effectSettings(): AudioEffectSettings = when (this) {
    AudioProcessingMode.Auto, AudioProcessingMode.System -> AudioEffectSettings()
    AudioProcessingMode.Rnnoise -> AudioEffectSettings(
        aecEnabled = false,
        noiseSuppressorEnabled = false,
        automaticGainEnabled = false,
    )
}

internal fun shouldUseSoftwareApm(mode: AudioProcessingMode, state: AudioEffectState): Boolean = when (mode) {
    AudioProcessingMode.Auto ->
        state.aec == AudioEffectStatus.UNSUPPORTED || state.aec == AudioEffectStatus.FAILED ||
            state.noiseSuppressor == AudioEffectStatus.UNSUPPORTED ||
            state.noiseSuppressor == AudioEffectStatus.FAILED
    AudioProcessingMode.System -> false
    AudioProcessingMode.Rnnoise -> true
}

/** Factory seam for deterministic device and unit testing. */
interface AudioRecordFactory {
    /** Device-preferred hardware rate when Android exposes one. */
    val nativeSampleRate: Int?

    /** Returns whether a mono PCM16 recorder can be initialized at [sampleRate]. */
    fun isSupported(sampleRate: Int): Boolean

    /** Creates an initialized recorder at [sampleRate]. */
    fun create(sampleRate: Int): AudioRecord
}

private class PlatformAudioRecordFactory(context: Context) : AudioRecordFactory {
    private val audioManager = context.getSystemService(AudioManager::class.java)

    override val nativeSampleRate: Int? =
        audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()?.takeIf { it > 0 }

    override fun isSupported(sampleRate: Int): Boolean =
        AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT) > 0

    @SuppressLint("MissingPermission")
    override fun create(sampleRate: Int): AudioRecord {
        val minBuffer = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val builder = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minBuffer, sampleRate * 2 / 5))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setPrivacySensitive(true)
        }
        return builder.build().also {
            if (it.state != AudioRecord.STATE_INITIALIZED) {
                it.release()
                throw AudioCaptureException("Unable to initialize AudioRecord")
            }
        }
    }
}
