package dev.akasha.app

import dev.akasha.core.model.BuiltInTtsProviderIds
import dev.akasha.core.model.ProviderKind
import dev.akasha.core.model.ProviderProfile
import dev.akasha.core.model.RoutingPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AppTtsRouterTest {
    @Test
    fun `system tts is available before routing is configured`() {
        assertEquals(listOf(PlannedTtsType.System), TtsRoutePlanner.plan(emptyList(), null).types())
    }

    @Test
    fun `local primary falls back to system`() {
        val routes = TtsRoutePlanner.plan(emptyList(), policy(BuiltInTtsProviderIds.LOCAL))

        assertEquals(listOf(PlannedTtsType.Local, PlannedTtsType.System), routes.types())
    }

    @Test
    fun `configured cloud primary falls back to system`() {
        val cloud = profile()
        val routes = TtsRoutePlanner.plan(listOf(cloud), policy(cloud.uuid))

        assertEquals(listOf(PlannedTtsType.Cloud, PlannedTtsType.System), routes.types())
        assertEquals(cloud, routes.first().profile)
    }

    @Test
    fun `offline mode replaces persisted cloud route with local and system`() {
        val cloud = profile()
        val routes = TtsRoutePlanner.plan(listOf(cloud), policy(cloud.uuid, offlineOnly = true))

        assertEquals(listOf(PlannedTtsType.Local, PlannedTtsType.System), routes.types())
    }

    @Test
    fun `disabled cloud route cannot bypass system fallback`() {
        val cloud = profile().copy(enabled = false)
        val routes = TtsRoutePlanner.plan(listOf(cloud), policy(cloud.uuid))

        assertEquals(listOf(PlannedTtsType.System), routes.types())
    }

    private fun policy(ttsPrimary: String, offlineOnly: Boolean = false) = RoutingPolicy(
        chatPrimary = "chat",
        chatFallback = emptyList(),
        asrPrimary = "asr",
        ttsPrimary = ttsPrimary,
        offlineOnly = offlineOnly,
    )

    private fun profile() = ProviderProfile(
        uuid = "cloud-tts",
        displayName = "Cloud TTS",
        baseUrl = "https://example.com/v1",
        apiKeyRef = "key",
        kind = ProviderKind.TTS,
    )

    private fun List<PlannedTtsRoute>.types() = map(PlannedTtsRoute::type)
}
