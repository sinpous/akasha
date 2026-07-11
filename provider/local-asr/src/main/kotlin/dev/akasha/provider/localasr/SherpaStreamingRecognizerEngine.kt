package dev.akasha.provider.localasr

import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File

/** sherpa-onnx Zipformer implementation loaded from an installed model directory. */
class SherpaStreamingRecognizerEngine(modelDir: File, numThreads: Int = 2) : StreamingRecognizerEngine {
    private val recognizer = OnlineRecognizer(
        config = OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = File(modelDir, ENCODER).absolutePath,
                    decoder = File(modelDir, DECODER).absolutePath,
                    joiner = File(modelDir, JOINER).absolutePath,
                ),
                tokens = File(modelDir, TOKENS).absolutePath,
                numThreads = numThreads,
                modelType = "zipformer",
            ),
            endpointConfig = EndpointConfig(
                rule1 = EndpointRule(false, 2.4f, 0f),
                rule2 = EndpointRule(true, 0.6f, 0f),
                rule3 = EndpointRule(false, 0f, 12f),
            ),
        ),
    )

    override fun createSession(hotWords: List<String>): StreamingRecognitionSession =
        SherpaSession(recognizer, recognizer.createStream(hotWords.joinToString("/")))

    override fun close() = recognizer.release()

    private class SherpaSession(
        private val recognizer: OnlineRecognizer,
        private val stream: OnlineStream,
    ) : StreamingRecognitionSession {
        override fun accept(samples: FloatArray) = stream.acceptWaveform(samples, SAMPLE_RATE)
        override fun decodeReady() { while (recognizer.isReady(stream)) recognizer.decode(stream) }
        override fun text(): String = recognizer.getResult(stream).text
        override fun isEndpoint(): Boolean = recognizer.isEndpoint(stream)
        override fun reset() = recognizer.reset(stream)
        override fun finishInput() = stream.inputFinished()
        override fun close() = stream.release()
    }

    companion object {
        const val ENCODER = "encoder-epoch-99-avg-1.int8.onnx"
        const val DECODER = "decoder-epoch-99-avg-1.onnx"
        const val JOINER = "joiner-epoch-99-avg-1.int8.onnx"
        const val TOKENS = "tokens.txt"
        const val SAMPLE_RATE = 16_000
    }
}
