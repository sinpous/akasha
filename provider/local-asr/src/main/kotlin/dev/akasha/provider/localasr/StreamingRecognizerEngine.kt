package dev.akasha.provider.localasr

import java.io.Closeable

/** Testable streaming recognizer abstraction around sherpa JNI. */
interface StreamingRecognizerEngine : Closeable {
    /** Creates one independent recognition session. */
    fun createSession(hotWords: List<String>): StreamingRecognitionSession
}

/** One mutable streaming recognition session. */
interface StreamingRecognitionSession : Closeable {
    /** Supplies normalized mono samples. */
    fun accept(samples: FloatArray)

    /** Decodes all currently-ready frames. */
    fun decodeReady()

    /** Current unstable or stable text. */
    fun text(): String

    /** Whether sherpa endpoint detection closed an utterance. */
    fun isEndpoint(): Boolean

    /** Resets decoder state after emitting a final utterance. */
    fun reset()

    /** Marks upstream completion before final decoding. */
    fun finishInput()
}
