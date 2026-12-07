package dev.akasha.app

import dev.akasha.core.common.NetworkAccessPolicy
import dev.akasha.engine.translation.GlossaryEntry
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.CertificatePinner
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GlossarySyncTest {
    @Test
    fun `pinned sync exchanges typed entries without redirects and honors offline mode`() = runTest {
        MockWebServer().use { server ->
            val certificate = HeldCertificate.Builder()
                .commonName("localhost")
                .addSubjectAlternativeName("localhost")
                .build()
            val serverCertificates = HandshakeCertificates.Builder()
                .heldCertificate(certificate)
                .build()
            val clientCertificates = HandshakeCertificates.Builder()
                .addTrustedCertificate(certificate.certificate)
                .build()
            server.useHttps(serverCertificates.sslSocketFactory(), false)
            server.enqueue(
                MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(
                    """{"schema_version":1,"entries":[{"source":"Akasha","target":"阿卡夏","updated_at_ms":2}]}""",
                ),
            )
            server.start()
            val trustedClient = OkHttpClient.Builder()
                .sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
                .build()
            val endpoint = server.localUrl("/v1/glossary/exchange").toString()
            val source = requireNotNull(
                PinnedGlossarySyncSource.createOrNull(
                    endpoint,
                    CertificatePinner.pin(certificate.certificate),
                    trustedClient,
                    credentialProvider = { "test-token" },
                ),
            )

            val remote = source.exchange(listOf(GlossaryEntry("GPU", "图形处理器", 1)))

            assertEquals(listOf(GlossaryEntry("Akasha", "阿卡夏", 2)), remote)
            val request = server.takeRequest()
            val body = request.body.readUtf8()
            val root = Json.parseToJsonElement(body).jsonObject
            assertEquals("POST", request.method)
            assertEquals("/v1/glossary/exchange", request.path)
            assertEquals("Bearer test-token", request.getHeader("Authorization"))
            assertEquals(1, root.getValue("schema_version").jsonPrimitive.content.toInt())
            assertEquals("GPU", root.getValue("entries").jsonArray.single().jsonObject
                .getValue("source").jsonPrimitive.content)
            assertFalse(body.contains("device", ignoreCase = true))
            assertFalse(body.contains("api_key", ignoreCase = true))

        }
    }

    @Test
    fun `redirect offline mode and wrong pin never reach a second endpoint`() = runTest {
        MockWebServer().use { server ->
            val certificate = HeldCertificate.Builder()
                .commonName("localhost")
                .addSubjectAlternativeName("localhost")
                .build()
            val serverCertificates = HandshakeCertificates.Builder().heldCertificate(certificate).build()
            val clientCertificates = HandshakeCertificates.Builder()
                .addTrustedCertificate(certificate.certificate)
                .build()
            server.useHttps(serverCertificates.sslSocketFactory(), false)
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/redirect"))
            server.start()
            val trustedClient = OkHttpClient.Builder()
                .sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
                .build()
            val endpoint = server.localUrl("/v1/glossary/exchange").toString()
            val pinned = requireNotNull(
                PinnedGlossarySyncSource.createOrNull(
                    endpoint,
                    CertificatePinner.pin(certificate.certificate),
                    trustedClient,
                    credentialProvider = { "test-token" },
                ),
            )

            assertTrue(runCatching { pinned.exchange(emptyList()) }.isFailure)
            assertEquals(1, server.requestCount)

            NetworkAccessPolicy.offlineOnly = true
            try {
                assertTrue(runCatching { pinned.exchange(emptyList()) }.isFailure)
                assertEquals(1, server.requestCount)
            } finally {
                NetworkAccessPolicy.offlineOnly = false
            }

            val wrongPinClient = OkHttpClient.Builder()
                .sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
                .build()
            val wrongPin = requireNotNull(
                PinnedGlossarySyncSource.createOrNull(
                    endpoint,
                    "sha256/${"A".repeat(43)}=",
                    wrongPinClient,
                    credentialProvider = { "test-token" },
                ),
            )
            assertTrue(runCatching { wrongPin.exchange(emptyList()) }.isFailure)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `sync source requires a paired pinned https endpoint`() {
        val pin = "sha256/${"A".repeat(43)}="

        assertNull(PinnedGlossarySyncSource.createOrNull("", ""))
        assertThrows(IllegalArgumentException::class.java) {
            PinnedGlossarySyncSource.createOrNull("https://sync.example/v1/glossary", "")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PinnedGlossarySyncSource.createOrNull("http://sync.example/v1/glossary", pin)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PinnedGlossarySyncSource.createOrNull("https://user:pass@sync.example/v1/glossary", pin)
        }
        assertNotNull(PinnedGlossarySyncSource.createOrNull("https://sync.example/v1/glossary", pin))
    }

    @Test
    fun `sync refuses transport when encrypted credential is absent`() = runTest {
        val source = requireNotNull(
            PinnedGlossarySyncSource.createOrNull(
                "https://sync.example/v1/glossary",
                "sha256/${"A".repeat(43)}=",
            ),
        )

        assertTrue(runCatching { source.exchange(emptyList()) }.isFailure)
    }

    /** MockWebServer.url() renders 127.0.0.1 on Windows; pinned certs use SAN localhost. */
    private fun okhttp3.mockwebserver.MockWebServer.localUrl(path: String): HttpUrl =
        url(path).newBuilder().apply { host("localhost") }.build()

}
