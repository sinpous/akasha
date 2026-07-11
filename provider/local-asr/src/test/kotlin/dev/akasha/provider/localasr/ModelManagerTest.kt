package dev.akasha.provider.localasr

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ModelManagerTest {
    @TempDir lateinit var temp: Path
    private lateinit var server: MockWebServer

    @BeforeEach fun start() { server = MockWebServer().also { it.start() } }
    @AfterEach fun stop() { server.shutdown() }

    @Test
    fun `resumes partial archive and installs verified model`() = runTest {
        val archive = archive(mapOf("model/encoder.onnx" to byteArrayOf(1, 2), "model/tokens.txt" to byteArrayOf(3)))
        val partial = temp.resolve("models/.zh.tar.bz2.part").toFile().apply {
            requireNotNull(parentFile).mkdirs()
            writeBytes(archive.copyOfRange(0, archive.size / 2))
        }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                assertEquals("bytes=${partial.length()}-", request.getHeader("Range"))
                return MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes ${partial.length()}-${archive.lastIndex}/${archive.size}")
                    .setBody(Buffer().write(archive, partial.length().toInt(), archive.size - partial.length().toInt()))
            }
        }

        val installed = manager().ensure(descriptor(archive))

        assertArrayEquals(byteArrayOf(1, 2), File(installed, "encoder.onnx").readBytes())
        assertTrue(manager().isInstalled(descriptor(archive)))
        assertFalse(partial.exists())
        assertEquals(1, server.requestCount)
        assertEquals(installed, manager().ensure(descriptor(archive)))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `server ignoring range restarts download safely`() = runTest {
        val archive = archive(mapOf("encoder.onnx" to byteArrayOf(9), "tokens.txt" to byteArrayOf(8)))
        temp.resolve("models/.zh.tar.bz2.part").toFile().apply { requireNotNull(parentFile).mkdirs(); writeText("stale") }
        server.enqueue(MockResponse().setBody(Buffer().write(archive)))
        val installed = manager().ensure(descriptor(archive))
        assertArrayEquals(byteArrayOf(9), File(installed, "encoder.onnx").readBytes())
    }

    @Test
    fun `checksum mismatch never installs model`() {
        val archive = archive(mapOf("encoder.onnx" to byteArrayOf(1), "tokens.txt" to byteArrayOf(2)))
        server.enqueue(MockResponse().setBody(Buffer().write(archive)))
        val wrong = descriptor(archive).copy(sha256 = "0".repeat(64))
        assertThrows(IllegalStateException::class.java) { kotlinx.coroutines.runBlocking { manager().ensure(wrong) } }
        assertFalse(temp.resolve("models/zh").toFile().exists())
    }

    @Test
    fun `network policy denial performs no request`() {
        val archive = archive(mapOf("encoder.onnx" to byteArrayOf(1), "tokens.txt" to byteArrayOf(2)))
        val manager = ModelManager(temp.toFile(), downloadPolicy = ModelDownloadPolicy { false })
        assertThrows(ModelDownloadNotAllowedException::class.java) {
            kotlinx.coroutines.runBlocking { manager.ensure(descriptor(archive)) }
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `corrupt installation marker is treated as not installed`() {
        val archive = archive(mapOf("encoder.onnx" to byteArrayOf(1), "tokens.txt" to byteArrayOf(2)))
        temp.resolve("models/zh").toFile().apply {
            mkdirs()
            resolve("encoder.onnx").writeBytes(byteArrayOf(1))
            resolve("tokens.txt").writeBytes(byteArrayOf(2))
            resolve(".installed.sha256").writeText("corrupt")
        }

        assertFalse(manager().isInstalled(descriptor(archive)))
    }

    @Test
    fun `archive path traversal is rejected`() {
        val archive = archive(mapOf("../escaped/encoder.onnx" to byteArrayOf(1), "tokens.txt" to byteArrayOf(2)))
        server.enqueue(MockResponse().setBody(Buffer().write(archive)))
        assertThrows(IllegalStateException::class.java) {
            kotlinx.coroutines.runBlocking { manager().ensure(descriptor(archive)) }
        }
        assertFalse(temp.resolve("escaped/encoder.onnx").toFile().exists())
    }

    @Test
    fun `range not satisfiable clears stale partial and retries from zero`() = runTest {
        val archive = archive(mapOf("encoder.onnx" to byteArrayOf(1), "tokens.txt" to byteArrayOf(2)))
        temp.resolve("models/.zh.tar.bz2.part").toFile().apply {
            requireNotNull(parentFile).mkdirs()
            writeBytes(ByteArray(archive.size + 10))
        }
        server.enqueue(MockResponse().setResponseCode(416))
        server.enqueue(MockResponse().setBody(Buffer().write(archive)))
        val installed = manager().ensure(descriptor(archive))
        assertEquals(true, File(installed, "encoder.onnx").isFile)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `cancelling a slow download interrupts IO and leaves no installed model`() = runBlocking {
        val archive = archive(mapOf("encoder.onnx" to byteArrayOf(1), "tokens.txt" to byteArrayOf(2)))
        server.enqueue(
            MockResponse()
                .setBody(Buffer().write(archive))
                .throttleBody(1, 1, TimeUnit.SECONDS),
        )
        val manager = manager()
        val installation = launch(Dispatchers.Default) { manager.ensure(descriptor(archive)) }
        assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(2, TimeUnit.SECONDS) })

        installation.cancel()
        withTimeout(2_000) { installation.join() }

        assertTrue(installation.isCancelled)
        assertFalse(temp.resolve("models/zh").toFile().exists())
    }

    private fun manager() = ModelManager(temp.toFile())

    private fun descriptor(archive: ByteArray) = ModelDescriptor(
        id = "zh",
        url = server.url("/model.tar.bz2").toString(),
        sha256 = archive.sha256(),
        requiredFiles = setOf("encoder.onnx", "tokens.txt"),
    )

    private fun archive(files: Map<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        BZip2CompressorOutputStream(bytes).use { bzip ->
            TarArchiveOutputStream(bzip).use { tar ->
                files.forEach { (name, content) ->
                    val entry = TarArchiveEntry(name).apply { size = content.size.toLong() }
                    tar.putArchiveEntry(entry)
                    tar.write(content)
                    tar.closeArchiveEntry()
                }
            }
        }
        return bytes.toByteArray()
    }

    private fun ByteArray.sha256(): String = MessageDigest.getInstance("SHA-256")
        .digest(this)
        .joinToString("") { "%02x".format(it) }
}
