// Copyright (c) 2023 Xiaomi Corporation
package com.k2fsa.sherpa.onnx

import android.content.res.AssetManager

/** Silero model options consumed by sherpa-onnx JNI. */
data class SileroVadModelConfig(
    var model: String,
    var threshold: Float = 0.5f,
    var minSilenceDuration: Float = 0.25f,
    var minSpeechDuration: Float = 0.25f,
    var windowSize: Int = 512,
    var maxSpeechDuration: Float = 12f,
)

/** Runtime options consumed by sherpa-onnx JNI. */
data class VadModelConfig(
    var sileroVadModelConfig: SileroVadModelConfig,
    var sampleRate: Int = 16_000,
    var numThreads: Int = 1,
    var provider: String = "cpu",
    var debug: Boolean = false,
)

/** One complete speech region returned by sherpa-onnx. */
class SpeechSegment(val start: Int, val samples: FloatArray)

/** sherpa-onnx VAD JNI binding matching the v1.10.30 official Kotlin API. */
class Vad(assetManager: AssetManager? = null, var config: VadModelConfig) {
    private var ptr = if (assetManager == null) newFromFile(config) else newFromAsset(assetManager, config)

    /** Supplies one model window of normalized float audio. */
    fun acceptWaveform(samples: FloatArray) = acceptWaveform(ptr, samples)

    /** Whether the recurrent Silero state currently indicates speech. */
    fun isSpeechDetected(): Boolean = isSpeechDetected(ptr)

    /** Whether the completed-segment queue is empty. */
    fun empty(): Boolean = empty(ptr)

    /** Removes the first completed segment. */
    fun pop() = pop(ptr)

    /** Returns the first completed segment. */
    fun front(): SpeechSegment {
        val segment = front(ptr)
        return SpeechSegment(segment[0] as Int, segment[1] as FloatArray)
    }

    /** Clears queued completed segments. */
    fun clear() = clear(ptr)

    /** Resets recurrent state for a new stream. */
    fun reset() = reset(ptr)

    /** Flushes buffered samples at end of input. */
    fun flush() = flush(ptr)

    /** Releases native state. */
    fun release() {
        if (ptr != 0L) {
            delete(ptr)
            ptr = 0
        }
    }

    @Suppress("deprecation")
    protected fun finalize() = release()

    private external fun delete(ptr: Long)
    private external fun newFromAsset(assetManager: AssetManager, config: VadModelConfig): Long
    private external fun newFromFile(config: VadModelConfig): Long
    private external fun acceptWaveform(ptr: Long, samples: FloatArray)
    private external fun empty(ptr: Long): Boolean
    private external fun pop(ptr: Long)
    private external fun clear(ptr: Long)
    private external fun front(ptr: Long): Array<Any>
    private external fun isSpeechDetected(ptr: Long): Boolean
    private external fun reset(ptr: Long)
    private external fun flush(ptr: Long)

    private companion object {
        init {
            System.loadLibrary("sherpa-onnx-jni")
        }
    }
}
