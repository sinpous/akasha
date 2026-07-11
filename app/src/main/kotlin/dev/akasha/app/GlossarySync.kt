package dev.akasha.app

import dev.akasha.core.common.NetworkGuard
import dev.akasha.engine.translation.GlossaryEntry
import dev.akasha.engine.translation.GlossarySyncSource
import dev.akasha.engine.translation.TerminologyRepository
import java.io.IOException
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.CertificatePinner
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import okio.Buffer

/** Manual, bidirectional exchange with an optional app-owned organization glossary endpoint. */
internal class PinnedGlossarySyncSource private constructor(
    private val endpoint: HttpUrl,
    private val client: OkHttpClient,
    private val credentialProvider: () -> String?,
    private val json: Json = Json { ignoreUnknownKeys = true },
) : GlossarySyncSource {
    override suspend fun exchange(local: List<GlossaryEntry>): List<GlossaryEntry> = withContext(Dispatchers.IO) {
        require(local.size <= TerminologyRepository.MAX_ENTRIES)
        require(local.all(GlossaryEntry::isValidForSync))
        val credential = requireNotNull(credentialProvider()?.trim()?.takeIf(String::isNotEmpty)) {
            "Glossary sync credential is not configured"
        }
        require(credential.none(Char::isISOControl)) { "Glossary sync credential contains control characters" }
        val payload = GlossarySyncEnvelope(
            schemaVersion = SCHEMA_VERSION,
            entries = local.map { entry ->
                GlossarySyncEntry(entry.source, entry.target, entry.updatedAtMs)
            },
        )
        val request = Request.Builder()
            .url(endpoint)
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $credential")
            .post(json.encodeToString(payload).toRequestBody(JSON_MEDIA_TYPE))
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Glossary sync failed with HTTP ${response.code}")
            }
            val body = response.body ?: throw IOException("Glossary sync response body is missing")
            val remote = json.decodeFromString<GlossarySyncEnvelope>(body.readBoundedUtf8())
            if (remote.schemaVersion != SCHEMA_VERSION) {
                throw IOException("Unsupported glossary sync schema ${remote.schemaVersion}")
            }
            if (remote.entries.size > TerminologyRepository.MAX_ENTRIES) {
                throw IOException("Glossary sync response exceeds ${TerminologyRepository.MAX_ENTRIES} entries")
            }
            remote.entries.map { entry ->
                GlossaryEntry(entry.source, entry.target, entry.updatedAtMs).also { decoded ->
                    if (!decoded.isValidForSync()) throw IOException("Glossary sync response contains an invalid entry")
                }
            }
        }
    }

    companion object {
        fun createOrNull(
            endpoint: String,
            certificatePin: String,
            baseClient: OkHttpClient = OkHttpClient(),
            credentialProvider: () -> String? = { null },
        ): PinnedGlossarySyncSource? {
            if (endpoint.isBlank() && certificatePin.isBlank()) return null
            require(endpoint.isNotBlank() && certificatePin.isNotBlank()) {
                "Glossary sync endpoint and certificate pin must be configured together"
            }
            val url = requireNotNull(endpoint.toHttpUrlOrNull()) { "Invalid glossary sync endpoint" }
            require(url.isHttps) { "Glossary sync requires HTTPS" }
            require(url.username.isEmpty() && url.password.isEmpty()) {
                "Glossary sync endpoint must not contain user credentials"
            }
            require(certificatePin.matches(PIN_PATTERN)) { "Invalid glossary sync certificate pin" }
            val pinner = CertificatePinner.Builder().add(url.host, certificatePin).build()
            val client = baseClient.newBuilder()
                .addInterceptor(NetworkGuard.Global)
                .certificatePinner(pinner)
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
            return PinnedGlossarySyncSource(url, client, credentialProvider)
        }

        private val PIN_PATTERN = Regex("sha256/[A-Za-z0-9+/]{43}=")
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val SCHEMA_VERSION = 1
        internal const val MAX_RESPONSE_BYTES = 3L * 1024 * 1024
    }
}

@Serializable
private data class GlossarySyncEnvelope(
    @SerialName("schema_version") val schemaVersion: Int,
    val entries: List<GlossarySyncEntry>,
)

@Serializable
private data class GlossarySyncEntry(
    val source: String,
    val target: String,
    @SerialName("updated_at_ms") val updatedAtMs: Long,
)

private fun ResponseBody.readBoundedUtf8(): String {
    if (contentLength() > PinnedGlossarySyncSource.MAX_RESPONSE_BYTES) {
        throw IOException("Glossary sync response is too large")
    }
    val input = source()
    val output = Buffer()
    var remaining = PinnedGlossarySyncSource.MAX_RESPONSE_BYTES + 1
    while (remaining > 0) {
        val read = input.read(output, min(8_192L, remaining))
        if (read == -1L) break
        remaining -= read
    }
    if (output.size > PinnedGlossarySyncSource.MAX_RESPONSE_BYTES || !input.exhausted()) {
        throw IOException("Glossary sync response is too large")
    }
    return output.readUtf8()
}

private fun GlossaryEntry.isValidForSync(): Boolean =
    source.isNotBlank() && target.isNotBlank() &&
        source.length <= TerminologyRepository.MAX_SOURCE_LENGTH &&
        target.length <= TerminologyRepository.MAX_TARGET_LENGTH &&
        source.none { it == '\r' || it == '\n' } &&
        target.none { it == '\r' || it == '\n' } &&
        updatedAtMs >= 0
