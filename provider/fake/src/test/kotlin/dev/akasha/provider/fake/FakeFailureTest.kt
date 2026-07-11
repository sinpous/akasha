package dev.akasha.provider.fake

import dev.akasha.core.model.ProviderError
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FakeFailureTest {
    @Test
    fun `failure plan supports deterministic failAfter`() {
        val failure = FakeFailure(failAfter = 2, errorRate = 0.0, random = Random(1))
        assertFalse(failure.shouldFail(0))
        assertFalse(failure.shouldFail(1))
        assertTrue(failure.shouldFail(2))
        assertEquals(ProviderError.Code.INJECTED, failure.error().code)
    }

    @Test
    fun `failure plan validates arguments`() {
        assertThrows(IllegalArgumentException::class.java) {
            FakeFailure(failAfter = -1, errorRate = 0.0, random = Random(1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            FakeFailure(failAfter = null, errorRate = 1.1, random = Random(1))
        }
    }
}
