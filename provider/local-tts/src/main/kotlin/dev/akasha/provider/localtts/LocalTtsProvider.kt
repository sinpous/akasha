package dev.akasha.provider.localtts

import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import dev.akasha.core.model.PcmChunk
import dev.akasha.core.model.VoiceSpec
import dev.akasha.provider.api.TtsCapability
import dev.akasha.provider.api.TtsProvider
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** On-device bilingual VITS provider backed by sherpa-onnx. */
class LocalTtsProvider(
    private val installer: TtsModelInstaller,
    private val descriptor: TtsModelDescriptor,
    private val engineFactory: (File) -> LocalTtsEngine = ::SherpaVitsEngine,
    override val id: String = "local-vits-zh-en",
) : TtsProvider {
    override val capability = TtsCapability(streaming = false, offline = true, sampleRate = 22_050)
    private val loadMutex = Mutex()
    @Volatile private var engine: LocalTtsEngine? = null

    override fun synthesize(text: String, voice: VoiceSpec): Flow<PcmChunk> = flow {
        require(text.isNotBlank()) { "Text must not be blank" }
        val generated = loadedEngine().generate(text, voice.speed)
        val blockBytes = generated.sampleRate * 2 * CHUNK_MILLIS / 1_000
        var offset = 0
        while (offset < generated.pcm.size) {
            val end = minOf(offset + blockBytes, generated.pcm.size)
            emit(
                PcmChunk(
                    pcm = generated.pcm.copyOfRange(offset, end),
                    sampleRate = generated.sampleRate,
                    timestampMs = offset.toLong() * 1_000 / (generated.sampleRate * 2),
                    isLast = end == generated.pcm.size,
                ),
            )
            offset = end
        }
    }.flowOn(Dispatchers.Default)

    override suspend fun availableVoices(): List<VoiceSpec> = listOf(
        VoiceSpec("bilingual-default", "Bilingual VITS", "zh-Hans,en"),
    )

    suspend fun warmUp() = loadedEngine()

    fun close() {
        engine?.close()
        engine = null
    }

    private suspend fun loadedEngine(): LocalTtsEngine = engine ?: loadMutex.withLock {
        engine ?: engineFactory(installer.ensure(descriptor)).also { engine = it }
    }

    private companion object { const val CHUNK_MILLIS = 40 }
}

data class LocalTtsAudio(val pcm: ByteArray, val sampleRate: Int)

interface LocalTtsEngine : AutoCloseable {
    fun generate(text: String, speed: Float): LocalTtsAudio
}

private class SherpaVitsEngine(modelDir: File) : LocalTtsEngine {
    private val tts = OfflineTts(
        OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = File(modelDir, MODEL).path,
                    lexicon = File(modelDir, LEXICON).takeIf(File::isFile)?.path.orEmpty(),
                    tokens = File(modelDir, TOKENS).path,
                    dataDir = File(modelDir, DATA_DIR).takeIf(File::isDirectory)?.path.orEmpty(),
                    dictDir = File(modelDir, DICT_DIR).takeIf(File::isDirectory)?.path.orEmpty(),
                ),
            ),
            ruleFsts = listOf("phone.fst", "date.fst", "number.fst")
                .map { File(modelDir, it) }
                .filter(File::isFile)
                .joinToString(",") { it.path },
        ),
    )

    override fun generate(text: String, speed: Float): LocalTtsAudio {
        require(speed in 0.5f..2.0f) { "Speed must be between 0.5 and 2.0" }
        val audio = tts.generate(text, speed = speed)
        val pcm = ByteArray(audio.samples.size * 2)
        audio.samples.forEachIndexed { index, value ->
            val sample = (value.coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort()
            pcm[index * 2] = sample.toInt().toByte()
            pcm[index * 2 + 1] = (sample.toInt() ushr 8).toByte()
        }
        return LocalTtsAudio(pcm, audio.sampleRate)
    }

    override fun close() = tts.close()

    private companion object {
        const val MODEL = "model.onnx"
        const val TOKENS = "tokens.txt"
        const val LEXICON = "lexicon.txt"
        const val DATA_DIR = "espeak-ng-data"
        const val DICT_DIR = "dict"
    }
}
