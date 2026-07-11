package dev.akasha.provider.fake

import dev.akasha.core.model.AsrError
import dev.akasha.core.model.AudioChunk
import dev.akasha.provider.api.AsrEvent
import dev.akasha.provider.api.AsrOptions
import dev.akasha.provider.api.AsrProvider
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

class FakeAsrProvider(
    override val id: String = "fake-asr",
    private val latencyMs: Long = 0,
    failAfter: Int? = null,
    errorRate: Double = 0.0,
    random: Random = Random.Default,
    private val fixturePath: String = "assets/fixtures/zh_transcript.jsonl",
) : AsrProvider {
    override val isOnline: Boolean = false

    private val closed = AtomicBoolean(false)
    private val failure = FakeFailure(failAfter, errorRate, random)

    init {
        require(latencyMs >= 0) { "latencyMs must be non-negative" }
    }

    override fun transcribe(audio: Flow<AudioChunk>, options: AsrOptions): Flow<AsrEvent> = flow {
        if (closed.get()) {
            emit(closedError())
            return@flow
        }

        coroutineScope {
            val audioCollector = launch { audio.collect() }
            try {
                var emitted = 0
                var previousAtMs = 0L
                for (event in readFixture()) {
                    delay((event.atMs - previousAtMs).coerceAtLeast(0) + if (emitted == 0) latencyMs else 0)
                    previousAtMs = event.atMs
                    if (failure.shouldFail(emitted)) {
                        emit(injectedError())
                        return@coroutineScope
                    }
                    emit(event.toAsrEvent())
                    emitted++
                }
            } finally {
                audioCollector.cancelAndJoin()
            }
        }
    }

    override suspend fun warmUp(): Result<Unit> =
        if (closed.get()) Result.failure(closedError().cause) else runCatching { readFixture() }.map { }

    override fun close() {
        closed.set(true)
    }

    private fun readFixture(): List<TranscriptEvent> {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream(fixturePath)) {
            "Missing fake transcript fixture: $fixturePath"
        }
        return stream.bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() }
                .map { Json.decodeFromString<TranscriptEvent>(it) }
                .toList()
        }
    }

    private fun TranscriptEvent.toAsrEvent(): AsrEvent = when (type) {
        TranscriptType.PARTIAL -> AsrEvent.Partial(text, startMs)
        TranscriptType.FINAL -> AsrEvent.Final(text, startMs, requireNotNull(endMs), confidence)
    }

    private fun injectedError(): AsrEvent.Error {
        val error = failure.error()
        return AsrEvent.Error(
            cause = AsrError(error.code, error.message),
            recoverable = true,
        )
    }

    private fun closedError() = AsrEvent.Error(
        cause = AsrError(dev.akasha.core.model.ProviderError.Code.CLOSED, "Fake ASR provider is closed"),
        recoverable = false,
    )
}

@Serializable
private data class TranscriptEvent(
    val atMs: Long,
    val type: TranscriptType,
    val text: String,
    val startMs: Long,
    val endMs: Long? = null,
    val confidence: Float? = null,
)

@Serializable
private enum class TranscriptType {
    @SerialName("partial")
    PARTIAL,

    @SerialName("final")
    FINAL,
}
