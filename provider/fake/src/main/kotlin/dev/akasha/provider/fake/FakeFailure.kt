package dev.akasha.provider.fake

import dev.akasha.core.model.ProviderError
import kotlin.random.Random

internal class FakeFailure(
    private val failAfter: Int?,
    private val errorRate: Double,
    private val random: Random,
) {
    init {
        require(failAfter == null || failAfter >= 0) { "failAfter must be non-negative" }
        require(errorRate in 0.0..1.0) { "errorRate must be between 0 and 1" }
    }

    fun shouldFail(emitted: Int): Boolean =
        (failAfter != null && emitted >= failAfter) || random.nextDouble() < errorRate

    fun error(): ProviderError = ProviderError(
        code = ProviderError.Code.INJECTED,
        message = "Injected fake provider failure",
        retryable = true,
    )
}
