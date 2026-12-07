package dev.akasha.app

import dev.akasha.core.common.NetworkAccessPolicy
import dev.akasha.engine.pipeline.PipelineFailureMetric
import dev.akasha.feature.diagnostics.AnonymousErrorCode
import dev.akasha.feature.diagnostics.AnonymousTelemetryPayload
import dev.akasha.feature.diagnostics.DiagnosticsSnapshot
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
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

class AnonymousTelemetryTest {
    @Test
    fun `disabled controller never invokes transport`() = runTest {
        val sent = mutableListOf<AnonymousTelemetryPayload>()
        val controller = AnonymousTelemetryController(
            AnonymousTelemetrySender { payload ->
                sent += payload
                Result.success(Unit)
            },
        )
        controller.record(AnonymousErrorCode.AsrProvider)

        val uploaded = controller.uploadIfEnabled(false, DiagnosticsSnapshot(droppedFrames = 3))

        assertFalse(uploaded.getOrThrow())
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `enabled controller sends only typed cumulative aggregates`() = runTest {
        val sent = mutableListOf<AnonymousTelemetryPayload>()
        val controller = AnonymousTelemetryController(
            AnonymousTelemetrySender { payload ->
                sent += payload
                Result.success(Unit)
            },
        )
        controller.record(AnonymousErrorCode.TranslationUnavailable)
        controller.record(AnonymousErrorCode.TranslationUnavailable)

        val uploaded = controller.uploadIfEnabled(
            true,
            DiagnosticsSnapshot(asrFirstTokenP95Ms = 640, droppedFrames = 4),
        )

        assertTrue(uploaded.getOrThrow())
        assertEquals(640, sent.single().asrFirstTokenP95Ms)
        assertEquals(4, sent.single().droppedFrames)
        assertEquals(mapOf(AnonymousErrorCode.TranslationUnavailable to 2L), sent.single().errorCounts)
    }

    @Test
    fun `pinned uploader sends aggregates without redirects and honors offline mode`() = runTest {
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
            server.enqueue(MockResponse().setResponseCode(204))
            server.enqueue(
                MockResponse().setResponseCode(302).addHeader("Location", "/redirect-target"),
            )
            server.start()
            val baseClient = OkHttpClient.Builder()
                .sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
                .build()
            val uploader = requireNotNull(
                AnonymousTelemetryUploader.createOrNull(
                    server.localUrl("/v1/telemetry").toString(),
                    CertificatePinner.pin(certificate.certificate),
                    baseClient,
                ),
            )
            val payload = AnonymousTelemetryPayload(
                asrFirstTokenP50Ms = 120,
                asrFirstTokenP95Ms = 450,
                translationP50Ms = 600,
                translationP95Ms = 1_200,
                droppedFrames = 2,
                errorCounts = mapOf(AnonymousErrorCode.TtsPlayback to 3L),
            )

            assertTrue(uploader.send(payload).isSuccess)

            val request = server.takeRequest()
            val body = request.body.readUtf8()
            val root = Json.parseToJsonElement(body).jsonObject
            assertEquals("POST", request.method)
            assertEquals("/v1/telemetry", request.path)
            assertEquals("application/json; charset=utf-8", request.getHeader("Content-Type"))
            assertEquals(1, root.getValue("schema_version").jsonPrimitive.content.toInt())
            assertEquals(
                3,
                root.getValue("error_counts").jsonObject
                    .getValue(AnonymousErrorCode.TtsPlayback.wireName).jsonPrimitive.content.toInt(),
            )
            assertFalse(body.contains("text", ignoreCase = true))
            assertFalse(body.contains("model", ignoreCase = true))
            assertFalse(body.contains("device", ignoreCase = true))

            assertTrue(uploader.send(payload).isFailure)
            assertEquals(2, server.requestCount)

            NetworkAccessPolicy.offlineOnly = true
            try {
                assertTrue(uploader.send(payload).isFailure)
                assertEquals(2, server.requestCount)
            } finally {
                NetworkAccessPolicy.offlineOnly = false
            }

            val wrongPinBaseClient = OkHttpClient.Builder()
                .sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
                .build()
            val wrongPinUploader = requireNotNull(
                AnonymousTelemetryUploader.createOrNull(
                    server.localUrl("/v1/telemetry").toString(),
                    "sha256/${"A".repeat(43)}=",
                    wrongPinBaseClient,
                ),
            )
            assertTrue(wrongPinUploader.send(payload).isFailure)
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun `production uploader requires paired HTTPS endpoint and pin`() {
        val pin = "sha256/${"A".repeat(43)}="

        assertNull(AnonymousTelemetryUploader.createOrNull("", ""))
        assertThrows(IllegalArgumentException::class.java) {
            AnonymousTelemetryUploader.createOrNull("https://telemetry.example/v1/events", "")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AnonymousTelemetryUploader.createOrNull("http://telemetry.example/v1/events", pin)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AnonymousTelemetryUploader.createOrNull(
                "https://user:password@telemetry.example/v1/events",
                pin,
            )
        }
        assertNotNull(
            AnonymousTelemetryUploader.createOrNull("https://telemetry.example/v1/events", pin),
        )
    }

    @Test
    fun `pipeline failures map to fixed anonymous codes`() {
        assertEquals(
            AnonymousErrorCode.AsrProvider,
            PipelineFailureMetric.AsrProvider.toAnonymousErrorCode(),
        )
        assertEquals(
            AnonymousErrorCode.Explanation,
            PipelineFailureMetric.Explanation.toAnonymousErrorCode(),
        )
    }

    @Test
    fun `upload waits for routing and refuses privacy mode`() {
        assertFalse(canUploadAnonymousTelemetry(enabled = true, available = true, offlineOnly = null))
        assertFalse(canUploadAnonymousTelemetry(enabled = true, available = true, offlineOnly = true))
        assertFalse(canUploadAnonymousTelemetry(enabled = false, available = true, offlineOnly = false))
        assertFalse(canUploadAnonymousTelemetry(enabled = true, available = false, offlineOnly = false))
        assertTrue(canUploadAnonymousTelemetry(enabled = true, available = true, offlineOnly = false))
    }

    /** MockWebServer.url() renders 127.0.0.1 on Windows; pinned certs use SAN localhost. */
    private fun okhttp3.mockwebserver.MockWebServer.localUrl(path: String): HttpUrl =
        url(path).newBuilder().apply { host("localhost") }.build()

}
