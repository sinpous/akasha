package dev.akasha.core.common

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NetworkGuardTest {
    @Test
    fun `global offline policy blocks before socket request`() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("ok"))
            val client = OkHttpClient.Builder().addInterceptor(NetworkGuard.Global).build()
            NetworkAccessPolicy.offlineOnly = true
            try {
                assertThrows(NetworkBlockedException::class.java) {
                    client.newCall(Request.Builder().url(server.url("test")).build()).execute()
                }
                assertEquals(0, server.requestCount)
            } finally {
                NetworkAccessPolicy.offlineOnly = false
            }
        }
    }
}
