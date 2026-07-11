package dev.akasha.engine.explanation

import app.cash.turbine.testIn
import app.cash.turbine.turbineScope
import dev.akasha.core.database.ExplanationSummary
import dev.akasha.core.database.ExplanationSummaryStore
import dev.akasha.core.model.ChatMessage
import dev.akasha.provider.api.LlmDelta
import dev.akasha.provider.api.LlmProvider
import dev.akasha.provider.api.LlmRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ExplanationAgentTest {
    @Test
    fun `automatic trigger requires glossary or long technical text`() {
        val agent = agent(SequenceProvider(listOf(Result.success(json("ok")))))
        assertFalse(agent.shouldExplain(ExplanationRequest("1", "普通短句")))
        assertTrue(agent.shouldExplain(ExplanationRequest("2", "这里讨论 GPU", mapOf("GPU" to "图形处理器"))))
        assertTrue(agent.shouldExplain(ExplanationRequest("3", "这是一个超过二十个字符并且包含 API 技术缩写的讨论内容")))
        assertTrue(agent.shouldExplain(ExplanationRequest("4", "短句", manual = true)))
        agent.close()
    }

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun `queue drops oldest and keeps latest four requests`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val provider = SequenceProvider(List(5) { Result.success(json("ok")) })
        val agent = agent(provider, dispatcher)
        turbineScope {
            val events = agent.events.testIn(backgroundScope)
            runCurrent()
            repeat(6) { index -> agent.submit(ExplanationRequest("u$index", "manual", manual = true)) }
            advanceUntilIdle()
            val completed = List(5) { events.awaitItem() as ExplanationEvent.Completed }
            assertEquals(listOf("u0", "u2", "u3", "u4", "u5"), completed.map { it.utteranceId })
            events.cancelAndIgnoreRemainingEvents()
        }
        agent.close()
    }

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun `json format rejection retries and loose parser stores summary only`() = runTest {
        val provider = SequenceProvider(
            listOf(Result.failure(IllegalStateException("unsupported")), Result.success("summary: 回退摘要, extra")),
        )
        val memory = FakeMemory()
        val agent = agent(provider, StandardTestDispatcher(testScheduler), memory)
        turbineScope {
            val events = agent.events.testIn(backgroundScope)
            runCurrent()
            agent.submit(ExplanationRequest("u1", "manual", manual = true))
            advanceUntilIdle()
            val event = events.awaitItem() as ExplanationEvent.Completed
            assertEquals("回退摘要", event.explanation.summary)
            assertEquals("回退摘要", memory.entries.single().summary)
            assertEquals("json_object", provider.requests.first().responseFormat)
            assertEquals(null, provider.requests.last().responseFormat)
            events.cancelAndIgnoreRemainingEvents()
        }
        agent.close()
    }

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun `thirty second explanation timeouts do not change subtitle P95`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val agent = agent(HangingProvider(), dispatcher)
        val baseline = List(100) { 0L }
        val withExplanation = buildList {
            repeat(100) { index ->
                val before = testScheduler.currentTime
                agent.submit(ExplanationRequest("u$index", "manual", manual = true))
                add(testScheduler.currentTime - before)
            }
        }
        val baselineP95 = percentile95(baseline)
        val explanationP95 = percentile95(withExplanation)
        val change = if (baselineP95 == 0L) explanationP95.toDouble() else
            (explanationP95 - baselineP95).toDouble() / baselineP95
        assertTrue(change < 0.05, "P95 change was $change")
        agent.close()
    }

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun `memory failure does not stop later explanation work`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val memory = FailingOnceMemory()
        val provider = SequenceProvider(List(2) { Result.success(json("ok")) })
        val agent = agent(provider, dispatcher, memory)
        turbineScope {
            val events = agent.events.testIn(backgroundScope)
            runCurrent()
            agent.submit(ExplanationRequest("first", "manual", manual = true))
            agent.submit(ExplanationRequest("second", "manual", manual = true))
            advanceUntilIdle()
            assertEquals("first", (events.awaitItem() as ExplanationEvent.Failed).utteranceId)
            assertEquals("second", (events.awaitItem() as ExplanationEvent.Completed).utteranceId)
            events.cancelAndIgnoreRemainingEvents()
        }
        agent.close()
    }

    private fun agent(
        provider: LlmProvider,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
        memory: ExplanationSummaryStore = FakeMemory(),
    ) = ExplanationAgent(provider, "model", memory, "return JSON", dispatcher)

    private fun json(summary: String) = "{\"summary\":\"$summary\",\"terms\":[],\"clarify\":[]}"

    private fun percentile95(values: List<Long>): Long = values.sorted()[(values.size * 0.95).toInt().coerceAtMost(values.lastIndex)]

    private class FakeMemory : ExplanationSummaryStore {
        val entries = mutableListOf<ExplanationSummary>()
        override suspend fun recent(limit: Int): List<ExplanationSummary> = entries.takeLast(limit)
        override suspend fun remember(summary: ExplanationSummary) { entries += summary }
    }

    private class SequenceProvider(private val responses: List<Result<String>>) : LlmProvider {
        override val id = "sequence"
        val requests = mutableListOf<LlmRequest>()
        private var index = 0
        override fun stream(request: LlmRequest): Flow<LlmDelta> = emptyFlow()
        override suspend fun complete(request: LlmRequest): Result<String> {
            requests += request
            return responses[index++.coerceAtMost(responses.lastIndex)]
        }
        override suspend fun listModels(): Result<List<String>> = Result.success(emptyList())
    }

    private class FailingOnceMemory : ExplanationSummaryStore {
        private var failed = false
        override suspend fun recent(limit: Int): List<ExplanationSummary> = emptyList()
        override suspend fun remember(summary: ExplanationSummary) {
            if (!failed) {
                failed = true
                error("disk failure")
            }
        }
    }

    private class HangingProvider : LlmProvider {
        override val id = "hanging"
        override fun stream(request: LlmRequest): Flow<LlmDelta> = emptyFlow()
        override suspend fun complete(request: LlmRequest): Result<String> {
            delay(60_000)
            return Result.failure(IllegalStateException("timeout"))
        }
        override suspend fun listModels(): Result<List<String>> = Result.success(emptyList())
    }
}
