package dev.akasha.provider.openai

import dev.akasha.core.model.ChatRole
import dev.akasha.core.common.TextRedactor
import dev.akasha.core.model.ProviderError
import dev.akasha.provider.api.LlmDelta
import dev.akasha.provider.api.LlmProvider
import dev.akasha.provider.api.LlmRequest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** OpenAI-compatible chat-completions provider. */
class OpenAiLlmProvider(
    override val id: String,
    private val config: OpenAiConfig,
    private val http: OpenAiHttpClient = OpenAiHttpClient(config),
    private val quirks: ProviderQuirksCache = ProviderQuirksCache(),
    private val redactor: TextRedactor = TextRedactor(),
) : LlmProvider {
    private val closed = AtomicBoolean(false)
    private val json = Json { ignoreUnknownKeys = true }

    override fun stream(request: LlmRequest): Flow<LlmDelta> = callbackFlow {
        if (closed.get()) {
            trySend(LlmDelta.Failed(closedError()))
            close()
            return@callbackFlow
        }
        val response = try {
            http.execute { chatRequest(request.copy(stream = true)) }
        } catch (error: ProviderError) {
            trySend(LlmDelta.Failed(error))
            close()
            return@callbackFlow
        }
        response.use {
            if (!it.isSuccessful) {
                trySend(LlmDelta.Failed(it.toProviderError()))
                close()
                return@callbackFlow
            }
            val body = it.body ?: run {
                trySend(LlmDelta.Failed(invalid("Missing response body")))
                close()
                return@callbackFlow
            }
            withContext(Dispatchers.IO) {
                var done = false
                try {
                    done = SseParser.parse(body.source()) { event ->
                        when (event) {
                            is SseEvent.Data -> parseDelta(event.value)?.let { delta -> trySend(delta) }
                            SseEvent.Done -> trySend(LlmDelta.Done)
                        }
                    }
                } catch (_: Exception) {
                    trySend(LlmDelta.Failed(invalid("Malformed or interrupted SSE response")))
                }
                if (!done) trySend(LlmDelta.Done)
            }
        }
        close()
        awaitClose()
    }

    override suspend fun complete(request: LlmRequest): Result<String> = runCatching {
        checkOpen()
        http.execute { chatRequest(request.copy(stream = false)) }.use { response ->
            if (!response.isSuccessful) throw response.toProviderError()
            val root = json.parseToJsonElement(response.body?.string() ?: error("Missing response body")).jsonObject
            root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
                ?.takeIf(String::isNotBlank)
                ?: throw invalid("Missing completion content")
        }
    }

    override suspend fun listModels(): Result<List<String>> = runCatching {
        checkOpen()
        if (!quirks.get(id).modelsEndpointAvailable) return@runCatching emptyList()
        http.execute {
            Request.Builder().url(config.endpoint("models")).get().build()
        }.use { response ->
            if (!response.isSuccessful) {
                if (response.code == 404 || response.code == 405) {
                    quirks.update(id) { it.copy(modelsEndpointAvailable = false) }
                    return@use emptyList()
                }
                throw response.toProviderError()
            }
            val root = json.parseToJsonElement(response.body?.string() ?: error("Missing response body")).jsonObject
            (root["data"] as? JsonArray).orEmpty().mapNotNull { item ->
                (item as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull
            }
        }
    }

    /** Prevents new calls; active OkHttp calls remain cancellation-owned by their collectors. */
    fun close() {
        closed.set(true)
    }

    private fun chatRequest(request: LlmRequest): Request {
        val payload = buildJsonObject {
            put("model", JsonPrimitive(request.model.ifBlank { config.chatModel.orEmpty() }))
            put("stream", JsonPrimitive(request.stream))
            put("temperature", JsonPrimitive(request.temperature))
            request.maxTokens?.let { put("max_tokens", JsonPrimitive(it)) }
            request.responseFormat?.let { format ->
                put("response_format", buildJsonObject { put("type", JsonPrimitive(format)) })
            }
            put("messages", buildJsonArray {
                request.messages.forEach { message ->
                    add(buildJsonObject {
                        put("role", JsonPrimitive(message.role.wireName()))
                        put("content", JsonPrimitive(redactor.redact(message.content)))
                    })
                }
            })
        }
        return Request.Builder()
            .url(config.endpoint("chat/completions"))
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
    }

    private fun parseDelta(payload: String): LlmDelta? = try {
        val root = json.parseToJsonElement(payload).jsonObject
        val choice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject ?: return null
        val text = choice["delta"]?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
            ?: choice["text"]?.jsonPrimitive?.contentOrNull
        if (!text.isNullOrEmpty()) LlmDelta.Token(text) else null
    } catch (_: Exception) {
        LlmDelta.Failed(invalid("Invalid SSE JSON payload"))
    }

    private fun checkOpen() {
        if (closed.get()) throw closedError()
    }

    private fun closedError() = ProviderError(ProviderError.Code.CLOSED, "Provider is closed", false)
    private fun invalid(message: String) = ProviderError(ProviderError.Code.INVALID_RESPONSE, message, false)

    private fun ChatRole.wireName(): String = name.lowercase()

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
