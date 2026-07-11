package dev.akasha.audio.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** Android transient audio-focus implementation; it never requests permanent focus. */
class AndroidPlaybackFocus(context: Context) : PlaybackFocus {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var request: AudioFocusRequest? = null

    @Synchronized
    override fun request(mode: FocusMode): Boolean {
        abandon()
        val gain = when (mode) {
            FocusMode.Duck -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            FocusMode.Pause -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
        }
        val value = AudioFocusRequest.Builder(gain)
            .setAudioAttributes(ATTRIBUTES)
            .setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener { }
            .build()
        request = value
        return audioManager.requestAudioFocus(value) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    @Synchronized
    override fun abandon() {
        request?.let(audioManager::abandonAudioFocusRequest)
        request = null
    }

    private companion object {
        val ATTRIBUTES = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }
}

/** PCM16 mono AudioTrack sink configured for low-latency streaming playback. */
class AndroidAudioTrackBackend : AudioPlaybackBackend {
    @Volatile private var track: AudioTrack? = null

    override suspend fun play(sentence: PreparedSentence, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val minimum = AudioTrack.getMinBufferSize(
            sentence.sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val local = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sentence.sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minimum, sentence.sampleRate / 5 * 2))
            .build()
        track = local
        try {
            local.play()
            var offset = 0
            while (offset < sentence.pcm.size) {
                coroutineContext.ensureActive()
                val count = local.write(sentence.pcm, offset, sentence.pcm.size - offset, AudioTrack.WRITE_BLOCKING)
                check(count >= 0) { "AudioTrack write failed: $count" }
                offset += count
                onProgress(offset.toFloat() / sentence.pcm.size)
            }
            local.stop()
        } finally {
            local.release()
            if (track === local) track = null
        }
    }

    override fun flush() {
        track?.pause()
        track?.flush()
    }

    override fun close() {
        track?.release()
        track = null
    }
}
