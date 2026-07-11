package dev.akasha.provider.localasr

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import dev.akasha.core.common.NetworkGuard
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

/** Download metadata and integrity constraints for one local model. */
data class ModelDescriptor(
    val id: String,
    val url: String,
    val sha256: String,
    val requiredFiles: Set<String>,
) {
    init {
        require(id.matches(Regex("[A-Za-z0-9._-]+")))
        require(sha256.matches(Regex("[a-fA-F0-9]{64}")))
        require(requiredFiles.isNotEmpty())
        require(requiredFiles.none { File(it).isAbsolute || it.split('/', '\\').contains("..") })
    }
}

/** Decides whether a model download may start on the current network. */
fun interface ModelDownloadPolicy {
    /** True when network and user settings permit a large transfer. */
    fun canDownload(): Boolean
}

/** Resumable and integrity-checked sherpa model installer. */
class ModelManager(
    filesDir: File,
    client: OkHttpClient = OkHttpClient(),
    private val downloadPolicy: ModelDownloadPolicy = ModelDownloadPolicy { true },
) : ModelInstaller {
    private val client = client.newBuilder().addInterceptor(NetworkGuard.Global).build()
    private val modelsDir = File(filesDir, "models").apply { mkdirs() }
    private val installMutex = Mutex()

    /** Returns an installed model directory, downloading and extracting it when needed. */
    override suspend fun ensure(descriptor: ModelDescriptor): File = installMutex.withLock { withContext(Dispatchers.IO) {
        val installed = File(modelsDir, descriptor.id)
        if (installed.isValid(descriptor)) return@withContext installed
        if (!downloadPolicy.canDownload()) throw ModelDownloadNotAllowedException()

        val partial = File(modelsDir, ".${descriptor.id}.tar.bz2.part")
        download(descriptor, partial)
        check(partial.sha256().equals(descriptor.sha256, ignoreCase = true)) { "Model checksum mismatch" }

        val staging = File(modelsDir, ".${descriptor.id}.staging")
        staging.deleteRecursively()
        staging.mkdirs()
        try {
            extract(partial, staging)
            val modelRoot = findModelRoot(staging, descriptor)
            check(modelRoot.hasRequiredFiles(descriptor)) { "Model archive is missing required files" }
            installed.deleteRecursively()
            if (modelRoot == staging) {
                check(staging.renameTo(installed)) { "Unable to install model" }
            } else {
                check(modelRoot.renameTo(installed)) { "Unable to install model" }
                staging.deleteRecursively()
            }
            File(installed, INSTALL_MARKER).writeText(descriptor.sha256.lowercase())
            partial.delete()
            installed
        } catch (error: Throwable) {
            staging.deleteRecursively()
            throw error
        }
    } }

    override fun isInstalled(descriptor: ModelDescriptor): Boolean =
        File(modelsDir, descriptor.id).isValid(descriptor)

    private suspend fun download(descriptor: ModelDescriptor, target: File) {
        try {
            runInterruptible(Dispatchers.IO) {
                var retryFromStart: Boolean
                do {
                    retryFromStart = false
                    val existing = target.length()
                    val request = Request.Builder().url(descriptor.url).apply {
                        if (existing > 0) header("Range", "bytes=$existing-")
                    }.build()
                    client.newCall(request).execute().use { response ->
                        if (existing > 0 && response.code == 416) {
                            target.delete()
                            retryFromStart = true
                        } else {
                            check(response.isSuccessful) { "Model download failed with HTTP ${response.code}" }
                            val append = existing > 0 && response.code == 206
                            if (append) {
                                check(response.header("Content-Range")?.startsWith("bytes $existing-") == true) {
                                    "Model download returned an invalid Content-Range"
                                }
                            }
                            if (existing > 0 && response.code != 206) target.delete()
                            val body = response.body ?: error("Model download returned no body")
                            FileOutputStream(target, append).use { output -> body.byteStream().copyTo(output) }
                        }
                    }
                } while (retryFromStart)
            }
        } catch (error: Throwable) {
            currentCoroutineContext().ensureActive()
            throw error
        }
    }

    private fun extract(archive: File, destination: File) {
        val root = destination.canonicalFile
        TarArchiveInputStream(BZip2CompressorInputStream(FileInputStream(archive), true)).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                check(!entry.isSymbolicLink && !entry.isLink) { "Model archive links are not allowed" }
                val output = File(destination, entry.name).canonicalFile
                check(output.path == root.path || output.path.startsWith(root.path + File.separator)) {
                    "Model archive entry escapes destination"
                }
                when {
                    entry.isDirectory -> output.mkdirs()
                    entry.isFile -> {
                        output.parentFile?.mkdirs()
                        FileOutputStream(output).use { tar.copyTo(it) }
                    }
                }
            }
        }
    }

    private fun findModelRoot(staging: File, descriptor: ModelDescriptor): File {
        if (staging.hasRequiredFiles(descriptor)) return staging
        return staging.listFiles()?.singleOrNull { it.isDirectory && it.hasRequiredFiles(descriptor) } ?: staging
    }

    private fun File.isValid(descriptor: ModelDescriptor): Boolean = runCatching {
        val marker = File(this, INSTALL_MARKER)
        marker.isFile &&
            marker.readText().trim().equals(descriptor.sha256, ignoreCase = true) &&
            hasRequiredFiles(descriptor)
    }.getOrDefault(false)

    private fun File.hasRequiredFiles(descriptor: ModelDescriptor): Boolean =
        descriptor.requiredFiles.all { relative -> File(this, relative).isFile }

    private fun File.sha256(): String = FileInputStream(this).use { input ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val INSTALL_MARKER = ".installed.sha256"
    }
}

/** Installs or resolves a model for the local provider. */
fun interface ModelInstaller {
    /** Returns a verified model directory. */
    suspend fun ensure(descriptor: ModelDescriptor): File

    /** True only when the descriptor's verified files are already present. */
    fun isInstalled(descriptor: ModelDescriptor): Boolean = false
}

/** A large model transfer was blocked by the configured network policy. */
class ModelDownloadNotAllowedException : RuntimeException(
    "Model download is not allowed on the current network",
)
