package dev.akasha.provider.openai

import java.util.concurrent.ConcurrentHashMap

/** Capability differences discovered from endpoint behavior, never vendor names. */
data class ProviderQuirks(
    val supportsPcmTts: Boolean = true,
    val supportsTtsSampleRate: Boolean = true,
    val modelsEndpointAvailable: Boolean = true,
    val requiresModelInAsr: Boolean = true,
)

/** Process-wide capability cache keyed only by provider id. */
class ProviderQuirksCache {
    private val entries = ConcurrentHashMap<String, ProviderQuirks>()

    /** Returns cached capabilities or conservative OpenAI-compatible defaults. */
    fun get(providerId: String): ProviderQuirks = entries[providerId] ?: ProviderQuirks()

    /** Atomically updates discovered capabilities. */
    fun update(providerId: String, transform: (ProviderQuirks) -> ProviderQuirks): ProviderQuirks =
        entries.compute(providerId) { _, current -> transform(current ?: ProviderQuirks()) }!!
}
