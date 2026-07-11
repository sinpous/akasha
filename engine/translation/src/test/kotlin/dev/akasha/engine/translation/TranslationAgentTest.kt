package dev.akasha.engine.translation

import dev.akasha.core.model.ProviderError
import dev.akasha.provider.api.AsrEvent
import dev.akasha.provider.api.LlmDelta
import dev.akasha.provider.api.LlmProvider
import dev.akasha.provider.api.LlmRequest
import dev.akasha.provider.fake.FakeLlmProvider
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TranslationAgentTest {
    @Test
    fun `partials under six seconds do not trigger translation`() = runTest {
        val events = agent(now = { 5_999 }).translate(flowOf(AsrEvent.Partial("草稿", 0))).toList()
        assertTrue(events.isEmpty())
    }

    @Test
    fun `draft and final use same stable key and replace in two terminal updates`() = runTest {
        val input = flow {
            emit(AsrEvent.Partial("草稿", 100))
            delay(10)
            emit(AsrEvent.Final("定稿", 100, 7_000, null))
        }
        val completed = agent(now = { 7_000 }).translate(input).toList()
            .filterIsInstance<TranslationEvent.Completed>()

        assertEquals(2, completed.size)
        assertEquals(listOf(true, false), completed.map { it.isDraft })
        assertEquals(1, completed.map { it.key }.distinct().size)
    }

    @Test
    fun `failed primary falls through to next provider`() = runTest {
        val failed = object : LlmProvider {
            override val id = "failed"
            override fun stream(request: LlmRequest) = flowOf(LlmDelta.Failed(error()))
            override suspend fun complete(request: LlmRequest) = Result.failure<String>(error())
            override suspend fun listModels() = Result.success(emptyList<String>())
        }
        val agent = TranslationAgent(
            listOf(
                TranslationBackend(failed, "bad"),
                TranslationBackend(FakeLlmProvider(responseText = "fallback", tokenIntervalMs = 0), "good"),
            ),
            TranslationPrompt("translate"),
        )
        val completed = agent.translate(flowOf(AsrEvent.Final("句子", 0, 100, null))).toList()
            .filterIsInstance<TranslationEvent.Completed>()
        assertEquals("fallback", completed.single().translatedText)
    }

    @Test
    fun `throwing primary falls through without cancelling translation stream`() = runTest {
        val throwing = object : LlmProvider {
            override val id = "throwing"
            override fun stream(request: LlmRequest): Flow<LlmDelta> = flow { throw error() }
            override suspend fun complete(request: LlmRequest) = Result.failure<String>(error())
            override suspend fun listModels() = Result.success(emptyList<String>())
        }
        val agent = TranslationAgent(
            listOf(
                TranslationBackend(throwing, "bad"),
                TranslationBackend(FakeLlmProvider(responseText = "recovered", tokenIntervalMs = 0), "good"),
            ),
            TranslationPrompt("translate"),
        )

        val completed = agent.translate(flowOf(AsrEvent.Final("句子", 0, 100, null))).toList()
            .filterIsInstance<TranslationEvent.Completed>()

        assertEquals("recovered", completed.single().translatedText)
    }

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun `fifty flaky sentences all reach terminal state without blocking followers`() = runTest {
        val primary = FakeLlmProvider(
            responseText = "ok",
            tokenIntervalMs = 0,
            errorRate = 0.3,
            random = Random(7),
        )
        val fallback = FakeLlmProvider(responseText = "safe", tokenIntervalMs = 0)
        val agent = TranslationAgent(
            listOf(TranslationBackend(primary, "primary"), TranslationBackend(fallback, "fallback")),
            TranslationPrompt("translate"),
        )
        val input = flow {
            repeat(50) { index -> emit(AsrEvent.Final("句$index", index * 100L, index * 100L + 50, null)) }
        }
        val arrivals = mutableListOf<Long>()

        val events = mutableListOf<TranslationEvent>()
        agent.translate(input).collect { event ->
            events += event
            if (event is TranslationEvent.Completed) arrivals += testScheduler.currentTime
        }

        assertEquals(50, events.filterIsInstance<TranslationEvent.Completed>().size)
        val maxGap = arrivals.zipWithNext { a, b -> b - a }.maxOrNull() ?: 0
        assertTrue(maxGap < 3_000, "max inter-arrival was $maxGap ms")
    }

    @Test
    fun `request queued beyond three seconds is dropped`() = runTest {
        val hanging = DelayedProvider(delayMs = 5_000)
        val agent = TranslationAgent(
            listOf(TranslationBackend(hanging, "slow")),
            TranslationPrompt("translate"),
            requestTimeoutMs = 10_000,
        )
        val input = flow {
            repeat(3) { index -> emit(AsrEvent.Final("句$index", index.toLong(), index + 1L, null)) }
        }
        val events = agent.translate(input).toList()
        assertEquals(1, events.filterIsInstance<TranslationEvent.Dropped>().size)
        assertEquals(2, events.filterIsInstance<TranslationEvent.Completed>().size)
    }

    @Test
    fun `local fallback is used before unavailable state`() = runTest {
        val agent = TranslationAgent(
            backends = emptyList(),
            prompt = TranslationPrompt("translate"),
            localFallback = LocalMachineTranslator { Result.success("offline") },
        )
        val events = agent.translate(flowOf(AsrEvent.Final("原文", 0, 1, null))).toList()
        assertEquals("offline", events.filterIsInstance<TranslationEvent.Completed>().single().translatedText)
    }

    @Test
    fun `local timeout marks each sentence unavailable without blocking followers`() = runTest {
        val agent = TranslationAgent(
            backends = emptyList(),
            prompt = TranslationPrompt("translate"),
            localFallback = LocalMachineTranslator {
                delay(1_000)
                Result.success("too late")
            },
            requestTimeoutMs = 100,
        )
        val input = flow {
            emit(AsrEvent.Final("第一句", 0, 1, null))
            emit(AsrEvent.Final("第二句", 2, 3, null))
        }

        val events = agent.translate(input).toList()

        assertEquals(2, events.filterIsInstance<TranslationEvent.Unavailable>().size)
    }

    @Test
    fun `each final sentence injects at most thirty context relevant glossary entries`() = runTest {
        val provider = RecordingProvider()
        val entries = (1..35).map { index ->
            GlossaryEntry("term$index", "translation$index", index.toLong())
        } + GlossaryEntry("unrelated", "must-not-be-sent", 100)
        val source = (1..35).joinToString(" ") { "term$it" }
        val agent = TranslationAgent(
            listOf(TranslationBackend(provider, "model")),
            TranslationPrompt("translate"),
            glossarySelector = GlossarySelector { context ->
                ContextGlossarySelector.select(context, entries)
            },
        )

        agent.translate(flowOf(AsrEvent.Final(source, 0, 1, null))).toList()

        val prompt = provider.requests.single().messages.last().content
        val injected = prompt.substringAfter("Glossary: ").split("; ")
        assertEquals(30, injected.size)
        assertTrue(injected.all { '=' in it })
        assertTrue(injected.any { it.endsWith("=translation35") })
        assertFalse(prompt.contains("must-not-be-sent"))
    }

    private fun agent(now: () -> Long) = TranslationAgent(
        listOf(TranslationBackend(FakeLlmProvider(responseText = "translated", tokenIntervalMs = 0), "model")),
        TranslationPrompt("translate"),
        elapsedRealtimeMs = now,
    )

    private fun error() = ProviderError(ProviderError.Code.INJECTED, "failed", true)

    private class DelayedProvider(private val delayMs: Long) : LlmProvider {
        override val id = "delayed"
        override fun stream(request: LlmRequest): Flow<LlmDelta> = flow {
            delay(delayMs)
            emit(LlmDelta.Token("ok"))
            emit(LlmDelta.Done)
        }
        override suspend fun complete(request: LlmRequest) = Result.success("ok")
        override suspend fun listModels() = Result.success(emptyList<String>())
    }

    private class RecordingProvider : LlmProvider {
        override val id = "recording"
        val requests = mutableListOf<LlmRequest>()

        override fun stream(request: LlmRequest): Flow<LlmDelta> = flow {
            requests += request
            emit(LlmDelta.Token("translated"))
            emit(LlmDelta.Done)
        }

        override suspend fun complete(request: LlmRequest) = Result.success("translated")
        override suspend fun listModels() = Result.success(emptyList<String>())
    }
}
