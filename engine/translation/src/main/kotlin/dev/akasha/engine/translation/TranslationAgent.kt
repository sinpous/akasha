package dev.akasha.engine.translation

import dev.akasha.provider.api.AsrEvent
import dev.akasha.provider.api.LlmDelta
import dev.akasha.provider.api.LlmRequest
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch

/** Converts stable ASR utterances into streaming English translations with fallback routing. */
class TranslationAgent(
    private val backends: List<TranslationBackend>,
    private val prompt: TranslationPrompt,
    private val localFallback: LocalMachineTranslator? = null,
    private val glossarySelector: GlossarySelector = GlossarySelector.Empty,
    private val elapsedRealtimeMs: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val maxConcurrent: Int = 2,
    private val maxQueueMs: Long = 3_000,
    private val requestTimeoutMs: Long = 8_000,
) {
    private val semaphore = Semaphore(maxConcurrent)
    private val history = ArrayDeque<TranslationContext>()
    private val historyMutex = Mutex()
    private val draftJobs = ConcurrentHashMap<String, Job>()
    private val draftedKeys = ConcurrentHashMap.newKeySet<String>()

    init {
        require(maxConcurrent > 0 && maxQueueMs > 0 && requestTimeoutMs > 0)
    }

    /** Processes ASR events without allowing one translation to block collection of later sentences. */
    fun translate(
        asrEvents: Flow<AsrEvent>,
        hotWords: List<String> = emptyList(),
        userGlossary: Map<String, String> = emptyMap(),
    ): Flow<TranslationEvent> = channelFlow {
        asrEvents.collect { event ->
            when (event) {
                is AsrEvent.Partial -> {
                    val key = key(event.startMs)
                    if (elapsedRealtimeMs() - event.startMs > DRAFT_AFTER_MS && draftedKeys.add(key)) {
                        draftJobs[key] = launch {
                            translateOne(key, event.text, isDraft = true, hotWords, userGlossary)
                        }
                    }
                }
                is AsrEvent.Final -> {
                    val key = key(event.startMs)
                    draftJobs.remove(key)?.cancel()
                    draftedKeys.remove(key)
                    launch { translateOne(key, event.text, isDraft = false, hotWords, userGlossary) }
                }
                is AsrEvent.Error -> Unit
            }
        }
    }

    private suspend fun ProducerScope<TranslationEvent>.translateOne(
        key: String,
        source: String,
        isDraft: Boolean,
        hotWords: List<String>,
        userGlossary: Map<String, String>,
    ) {
        val acquired = withTimeoutOrNull(maxQueueMs) { semaphore.acquire(); true } == true
        if (!acquired) {
            send(TranslationEvent.Dropped(key, source, isDraft))
            return
        }
        try {
            send(TranslationEvent.Started(key, source, isDraft))
            val context = historyMutex.withLock { history.toList() }
            val selected = glossarySelector.select(
                (context.map(TranslationContext::source) + source).joinToString("\n"),
            )
            val messages = prompt.messages(
                source,
                context,
                (hotWords + selected.hotWords).distinct().take(ContextGlossarySelector.MAX_INJECTED),
                mergeGlossary(selected.translations, userGlossary),
            )
            for (backend in backends) {
                val translated = failureAsNull {
                    withTimeoutOrNull(requestTimeoutMs) {
                        streamBackend(key, source, isDraft, backend, messages)
                    }
                }
                if (!translated.isNullOrBlank()) {
                    send(TranslationEvent.Completed(key, source, isDraft, translated))
                    if (!isDraft) remember(source, translated)
                    return
                }
                send(TranslationEvent.Delta(key, source, isDraft, ""))
            }
            val local = failureAsNull {
                withTimeoutOrNull(requestTimeoutMs) { localFallback?.translate(source)?.getOrNull() }
            }
            if (!local.isNullOrBlank()) {
                send(TranslationEvent.Delta(key, source, isDraft, local))
                send(TranslationEvent.Completed(key, source, isDraft, local))
                if (!isDraft) remember(source, local)
            } else {
                send(TranslationEvent.Unavailable(key, source, isDraft))
            }
        } finally {
            semaphore.release()
        }
    }

    private suspend fun ProducerScope<TranslationEvent>.streamBackend(
        key: String,
        source: String,
        isDraft: Boolean,
        backend: TranslationBackend,
        messages: List<dev.akasha.core.model.ChatMessage>,
    ): String? {
        val translated = StringBuilder()
        var succeeded = false
        var failed = false
        backend.provider.stream(LlmRequest(model = backend.model, messages = messages)).collect { delta ->
            when (delta) {
                is LlmDelta.Token -> {
                    translated.append(delta.text)
                    send(TranslationEvent.Delta(key, source, isDraft, translated.toString()))
                }
                LlmDelta.Done -> succeeded = !failed
                is LlmDelta.Failed -> failed = true
            }
        }
        if (!succeeded) {
            if (translated.isNotEmpty()) send(TranslationEvent.Delta(key, source, isDraft, ""))
            return null
        }
        return translated.toString().trim()
    }

    private suspend fun remember(source: String, translation: String) = historyMutex.withLock {
        history.addLast(TranslationContext(source, translation))
        while (history.size > CONTEXT_SIZE) history.removeFirst()
    }

    private fun key(startMs: Long) = "utterance-$startMs"

    private fun mergeGlossary(
        selected: Map<String, String>,
        explicit: Map<String, String>,
    ): Map<String, String> = linkedMapOf<String, String>().apply {
        selected.forEach { (source, target) -> if (size < ContextGlossarySelector.MAX_INJECTED) put(source, target) }
        explicit.forEach { (source, target) ->
            if (containsKey(source) || size < ContextGlossarySelector.MAX_INJECTED) put(source, target)
        }
    }

    private suspend fun <T> failureAsNull(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val DRAFT_AFTER_MS = 6_000L
        const val CONTEXT_SIZE = 3
    }
}
