package dev.akasha.engine.explanation

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Strict JSON parser with a non-throwing loose-text fallback. */
object ExplanationParser {
    private val json = Json { ignoreUnknownKeys = true }

    /** Always returns an explanation when [raw] contains any nonblank content. */
    fun parse(raw: String): Explanation? {
        val cleaned = raw.trim().removeCodeFence().trim()
        if (cleaned.isBlank()) return null
        return runCatching { parseJson(cleaned) }.getOrNull() ?: parseLoose(cleaned)
    }

    private fun parseJson(raw: String): Explanation {
        val root = json.parseToJsonElement(raw).jsonObject
        val summary = root["summary"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        require(summary.isNotEmpty())
        val terms = (root["terms"] as? JsonArray).orEmpty().mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            val term = item["term"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val zh = item["zh"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (term.isEmpty() || zh.isEmpty()) null else ExplainedTerm(term, zh)
        }
        val clarify = (root["clarify"] as? JsonArray).orEmpty().mapNotNull { element ->
            element.jsonPrimitive.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
        }
        return Explanation(summary, terms, clarify)
    }

    private fun parseLoose(raw: String): Explanation {
        val labelled = SUMMARY_PATTERN.find(raw)?.groupValues?.get(1)?.trim()?.trim('"', '“', '”')
        val summary = labelled?.takeIf(String::isNotEmpty)
            ?: raw.lineSequence().map(String::trim).firstOrNull { it.isNotEmpty() }.orEmpty()
        return Explanation(summary.take(MAX_SUMMARY_CHARS))
    }

    private fun String.removeCodeFence(): String =
        replace(Regex("^```(?:json)?\\s*", RegexOption.IGNORE_CASE), "").replace(Regex("\\s*```$"), "")

    private val SUMMARY_PATTERN = Regex("[\\\"“]?summary[\\\"”]?\\s*[:：]\\s*([^,}\\n]+)", RegexOption.IGNORE_CASE)
    private const val MAX_SUMMARY_CHARS = 500
}
