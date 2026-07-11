package dev.akasha.provider.localtts

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import dev.akasha.core.common.NetworkGuard
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

data class TtsModelDescriptor(
    val id: String,
    val url: String,
    val sha256: String,
    val requiredFiles: Set<String> = setOf("model.onnx", "tokens.txt"),
) {
    init {
        require(id.matches(Regex("[A-Za-z0-9._-]+")))
        require(sha256.matches(Regex("[a-fA-F0-9]{64}")))
        require(requiredFiles.isNotEmpty())
        require(requiredFiles.none { File(it).isAbsolute || it.split('/', '\\').contains("..") })
    }
}

/** Pinned bilingual MeloTTS model published by the sherpa-onnx project. */
object DefaultTtsModels {
    val MeloZhEn = TtsModelDescriptor(
        id = "vits-melo-tts-zh_en",
        url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/" +
            "vits-melo-tts-zh_en.tar.bz2",
        sha256 = "e58351ed7149f290a54534538badd4077cdbe6fddc964b24d0bee870415d1514",
        requiredFiles = setOf(
            "model.onnx",
            "tokens.txt",
            "lexicon.txt",
            "dict/jieba.dict.utf8",
            "dict/hmm_model.utf8",
        ),
    )
}

fun interface TtsModelInstaller {
    suspend fun ensure(descriptor: TtsModelDescriptor): File
}

/** Resumable, SHA-256 verified installer for the on-demand VITS model. */
class HttpTtsModelInstaller(
    filesDir: File,
    client: OkHttpClient = OkHttpClient(),
    private val canDownload: () -> Boolean = { true },
) : TtsModelInstaller {
    private val client = client.newBuilder().addInterceptor(NetworkGuard.Global).build()
    private val modelsDir = File(filesDir, "models").apply(File::mkdirs)
    private val mutex = Mutex()

    override suspend fun ensure(descriptor: TtsModelDescriptor): File = mutex.withLock {
        withContext(Dispatchers.IO) {
            val installed = File(modelsDir, descriptor.id)
            if (installed.valid(descriptor)) return@withContext installed
            check(canDownload()) { "Model download is disabled" }
            val archive = File(modelsDir, ".${descriptor.id}.tar.bz2.part")
            download(descriptor.url, archive)
            check(archive.sha256().equals(descriptor.sha256, true)) { "Model checksum mismatch" }
            val staging = File(modelsDir, ".${descriptor.id}.staging")
            staging.deleteRecursively()
            staging.mkdirs()
            try {
                extract(archive, staging)
                val root = sequenceOf(staging) + staging.listFiles().orEmpty().asSequence().filter(File::isDirectory)
                val modelRoot = root.firstOrNull { it.contains(descriptor.requiredFiles) }
                    ?: error("Model archive is missing required files")
                installed.deleteRecursively()
                check(modelRoot.renameTo(installed)) { "Unable to install model" }
                if (modelRoot != staging) staging.deleteRecursively()
                File(installed, MARKER).writeText(descriptor.sha256.lowercase())
                archive.delete()
                installed
            } catch (error: Throwable) {
                staging.deleteRecursively()
                throw error
            }
        }
    }

    private fun download(url: String, target: File) {
        val offset = target.length()
        val request = Request.Builder().url(url).apply { if (offset > 0) header("Range", "bytes=$offset-") }.build()
        client.newCall(request).execute().use { response ->
            if (offset > 0 && response.code == 416) {
                target.delete()
                return download(url, target)
            }
            check(response.isSuccessful) { "Model download failed with HTTP ${response.code}" }
            val append = offset > 0 && response.code == 206
            if (append) check(response.header("Content-Range")?.startsWith("bytes $offset-") == true)
            if (offset > 0 && !append) target.delete()
            FileOutputStream(target, append).use { output ->
                response.body?.byteStream()?.copyTo(output) ?: error("Model download returned no body")
            }
        }
    }

    private fun extract(archive: File, destination: File) {
        val canonicalRoot = destination.canonicalFile
        TarArchiveInputStream(BZip2CompressorInputStream(FileInputStream(archive), true)).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                check(!entry.isLink && !entry.isSymbolicLink) { "Model archive links are not allowed" }
                val output = File(destination, entry.name).canonicalFile
                check(output.path == canonicalRoot.path || output.path.startsWith(canonicalRoot.path + File.separator))
                if (entry.isDirectory) output.mkdirs() else if (entry.isFile) {
                    output.parentFile?.mkdirs()
                    FileOutputStream(output).use { tar.copyTo(it) }
                }
            }
        }
    }

    private fun File.valid(descriptor: TtsModelDescriptor): Boolean =
        File(this, MARKER).takeIf(File::isFile)?.readText()?.trim()?.equals(descriptor.sha256, true) == true &&
            contains(descriptor.requiredFiles)

    private fun File.contains(required: Set<String>) = required.all { File(this, it).isFile }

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

    private companion object { const val MARKER = ".installed.sha256" }
}
