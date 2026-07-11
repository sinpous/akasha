package dev.akasha.engine.explanation

/** One term explanation returned by T3. */
data class ExplainedTerm(val term: String, val zh: String)

/** Structured technical explanation and suggested English follow-up questions. */
data class Explanation(
    val summary: String,
    val terms: List<ExplainedTerm> = emptyList(),
    val clarify: List<String> = emptyList(),
)

/** Candidate utterance submitted to the independent explanation queue. */
data class ExplanationRequest(
    val utteranceId: String,
    val text: String,
    val glossary: Map<String, String> = emptyMap(),
    val manual: Boolean = false,
)

/** Observable result of background explanation work. */
sealed interface ExplanationEvent {
    val utteranceId: String

    data class Completed(
        override val utteranceId: String,
        val explanation: Explanation,
    ) : ExplanationEvent

    data class Failed(override val utteranceId: String) : ExplanationEvent
}
