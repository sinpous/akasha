package dev.akasha.provider.openai

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NetworkGuardTest {
    @Test
    fun `offline mode rejects request before server receives it`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("ok"))
            val offline = AtomicBoolean(true)
            val client = OkHttpClient.Builder().addInterceptor(NetworkGuard(offline::get)).build()

            assertThrows(NetworkBlockedException::class.java) {
                client.newCall(Request.Builder().url(server.url("speech")).build()).execute()
            }
            assertEquals(0, server.requestCount)
        }
    }
}
