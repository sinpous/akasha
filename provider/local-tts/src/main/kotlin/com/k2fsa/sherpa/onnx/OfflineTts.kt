package com.k2fsa.sherpa.onnx

/** VITS model configuration matching sherpa-onnx 1.10.30 JNI. */
data class OfflineTtsVitsModelConfig(
    var model: String = "",
    var lexicon: String = "",
    var tokens: String = "",
    var dataDir: String = "",
    var dictDir: String = "",
    var noiseScale: Float = 0.667f,
    var noiseScaleW: Float = 0.8f,
    var lengthScale: Float = 1.0f,
)

data class OfflineTtsModelConfig(
    var vits: OfflineTtsVitsModelConfig = OfflineTtsVitsModelConfig(),
    var numThreads: Int = 2,
    var debug: Boolean = false,
    var provider: String = "cpu",
)

data class OfflineTtsConfig(
    var model: OfflineTtsModelConfig = OfflineTtsModelConfig(),
    var ruleFsts: String = "",
    var ruleFars: String = "",
    var maxNumSentences: Int = 1,
)

data class GeneratedAudio(val samples: FloatArray, val sampleRate: Int)

/** Official sherpa-onnx offline TTS JNI surface. */
class OfflineTts(config: OfflineTtsConfig) : AutoCloseable {
    private var ptr: Long = newFromFile(config)

    val sampleRate: Int get() = getSampleRate(ptr)
    val numSpeakers: Int get() = getNumSpeakers(ptr)

    fun generate(text: String, sid: Int = 0, speed: Float = 1.0f): GeneratedAudio {
        check(ptr != 0L) { "OfflineTts is closed" }
        val result = generateImpl(ptr, text, sid, speed)
        return GeneratedAudio(result[0] as FloatArray, result[1] as Int)
    }

    fun release() {
        if (ptr != 0L) {
            delete(ptr)
            ptr = 0L
        }
    }

    override fun close() = release()

    private external fun newFromFile(config: OfflineTtsConfig): Long
    private external fun delete(ptr: Long)
    private external fun generateImpl(ptr: Long, text: String, sid: Int, speed: Float): Array<Any>
    private external fun getSampleRate(ptr: Long): Int
    private external fun getNumSpeakers(ptr: Long): Int

    companion object {
        init { System.loadLibrary("sherpa-onnx-jni") }
    }
}
