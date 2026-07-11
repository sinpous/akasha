package dev.akasha.provider.fake

import dev.akasha.provider.api.LlmDelta
import dev.akasha.provider.api.LlmProvider
import dev.akasha.provider.api.LlmRequest
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

class FakeLlmProvider(
    override val id: String = "fake-llm",
    private val responseText: String = "Fake response",
    private val models: List<String> = listOf("fake-chat"),
    private val latencyMs: Long = 0,
    private val tokenIntervalMs: Long = 34,
    failAfter: Int? = null,
    errorRate: Double = 0.0,
    random: Random = Random.Default,
) : LlmProvider {
    private val failure = FakeFailure(failAfter, errorRate, random)

    init {
        require(latencyMs >= 0) { "latencyMs must be non-negative" }
        require(tokenIntervalMs >= 0) { "tokenIntervalMs must be non-negative" }
    }

    override fun stream(request: LlmRequest): Flow<LlmDelta> = flow {
        delay(latencyMs)
        responseText.forEachIndexed { index, char ->
            if (failure.shouldFail(index)) {
                emit(LlmDelta.Failed(failure.error()))
                return@flow
            }
            emit(LlmDelta.Token(char.toString()))
            delay(tokenIntervalMs)
        }
        emit(LlmDelta.Done)
    }

    override suspend fun complete(request: LlmRequest): Result<String> {
        delay(latencyMs)
        return if (failure.shouldFail(0)) Result.failure(failure.error()) else Result.success(responseText)
    }

    override suspend fun listModels(): Result<List<String>> {
        delay(latencyMs)
        return if (failure.shouldFail(0)) Result.failure(failure.error()) else Result.success(models)
    }
}
