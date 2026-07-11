package dev.akasha.engine.explanation

import android.content.Context
import dev.akasha.core.database.ExplanationSummary
import dev.akasha.core.database.ExplanationSummaryStore
import dev.akasha.core.model.ChatMessage
import dev.akasha.core.model.ChatRole
import dev.akasha.provider.api.LlmProvider
import dev.akasha.provider.api.LlmRequest
import java.io.Closeable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Independent, lossy T3 worker that never suspends subtitle producers. */
class ExplanationAgent(
    private val provider: LlmProvider,
    private val model: String,
    private val memory: ExplanationSummaryStore,
    private val systemPrompt: String,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val timeoutMs: Long = 30_000,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : Closeable {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val queue = Channel<ExplanationRequest>(capacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val mutableEvents = MutableSharedFlow<ExplanationEvent>(extraBufferCapacity = 8)

    /** Completed or failed background explanation events. */
    val events: SharedFlow<ExplanationEvent> = mutableEvents.asSharedFlow()

    init {
        require(timeoutMs > 0)
        scope.launch {
            for (request in queue) {
                runCatching { process(request) }
                    .onFailure { mutableEvents.emit(ExplanationEvent.Failed(request.utteranceId)) }
            }
        }
    }

    /** Non-blocking submission; returns false when the utterance does not meet trigger rules. */
    fun submit(request: ExplanationRequest): Boolean {
        if (!shouldExplain(request)) return false
        return queue.trySend(request).isSuccess
    }

    /** Trigger rules shared by automatic and manual explanation actions. */
    fun shouldExplain(request: ExplanationRequest): Boolean {
        if (request.manual) return true
        if (request.glossary.keys.any { term -> request.text.contains(term, ignoreCase = true) }) return true
        return request.text.length > 20 && (DIGIT.containsMatchIn(request.text) || ACRONYM.containsMatchIn(request.text))
    }

    override fun close() {
        queue.close()
        scope.cancel()
    }

    private suspend fun process(request: ExplanationRequest) {
        val explanation = withTimeoutOrNull(timeoutMs) { requestExplanation(request) }
        if (explanation == null) {
            mutableEvents.emit(ExplanationEvent.Failed(request.utteranceId))
            return
        }
        memory.remember(ExplanationSummary(request.utteranceId, explanation.summary, nowMs()))
        mutableEvents.emit(ExplanationEvent.Completed(request.utteranceId, explanation))
    }

    private suspend fun requestExplanation(request: ExplanationRequest): Explanation? {
        val context = memory.recent(10).joinToString("\n") { "- ${it.summary}" }
        val user = buildString {
            append("Utterance:\n").append(request.text)
            if (request.glossary.isNotEmpty()) {
                append("\n\nGlossary: ")
                append(request.glossary.entries.joinToString("; ") { "${it.key}=${it.value}" })
            }
            if (context.isNotEmpty()) append("\n\nRecent summary context:\n").append(context)
        }
        val messages = listOf(
            ChatMessage(ChatRole.SYSTEM, systemPrompt),
            ChatMessage(ChatRole.USER, user),
        )
        val strict = provider.complete(
            LlmRequest(model, messages, stream = false, responseFormat = "json_object"),
        ).getOrNull()
        strict?.let(ExplanationParser::parse)?.let { return it }

        val fallbackMessages = messages + ChatMessage(
            ChatRole.USER,
            "Example output: {\"summary\":\"...\",\"terms\":[],\"clarify\":[]}. Return the same shape.",
        )
        return provider.complete(LlmRequest(model, fallbackMessages, stream = false)).getOrNull()
            ?.let(ExplanationParser::parse)
    }

    companion object {
        private val DIGIT = Regex("\\d")
        private val ACRONYM = Regex("\\b[A-Z]{2,}\\b")

        /** Loads the default prompt from this module's assets. */
        fun promptFromAssets(context: Context): String =
            context.assets.open("prompts/explain_zh.md").bufferedReader().use { it.readText() }
    }
}
