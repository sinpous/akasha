package dev.akasha.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.akasha.core.model.AudioChunk
import dev.akasha.provider.api.AsrEvent
import dev.akasha.provider.api.AsrOptions
import dev.akasha.provider.localasr.LocalAsrModels
import dev.akasha.provider.localasr.LocalAsrProvider
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalAsrProviderDeviceTest {
    @Test
    fun installedOfficialModelRecognizesBundledChineseSample() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val descriptor = LocalAsrModels.ZIPFORMER_ZH_14M_MOBILE
        val modelDir = File(context.filesDir, "models/${descriptor.id}")
        val marker = File(modelDir, ".installed.sha256")
        val sample = File(modelDir, "test_wavs/0.wav")
        assumeTrue(
            "Install the verified official model under the target app's files/models directory",
            marker.readTextOrNull()?.trim()?.equals(descriptor.sha256, ignoreCase = true) == true && sample.isFile,
        )
        val pcm = readPcm16Mono16Khz(sample)
        val provider = LocalAsrProvider.create(context)
        try {
            assertTrue(withTimeout(30_000) { provider.warmUp() }.isSuccess)
            val events = withTimeout(30_000) {
                provider.transcribe(
                    flow {
                        pcm.asListOfChunks().forEach { emit(it) }
                    },
                    AsrOptions(),
                ).toList()
            }

            assertTrue(events.filterIsInstance<AsrEvent.Final>().any { it.text.isNotBlank() })
        } finally {
            provider.close()
        }
    }

    private fun readPcm16Mono16Khz(file: File): ByteArray = RandomAccessFile(file, "r").use { wav ->
        check(wav.readFourCc() == "RIFF")
        wav.skipBytes(4)
        check(wav.readFourCc() == "WAVE")
        var pcm16Mono16Khz = false
        while (wav.filePointer + 8 <= wav.length()) {
            val chunk = wav.readFourCc()
            val size = wav.readLittleEndianInt()
            check(size >= 0 && wav.filePointer + size <= wav.length())
            when (chunk) {
                "fmt " -> {
                    check(size >= 16)
                    val format = wav.readLittleEndianShort()
                    val channels = wav.readLittleEndianShort()
                    val sampleRate = wav.readLittleEndianInt()
                    wav.skipBytes(6)
                    val bitsPerSample = wav.readLittleEndianShort()
                    pcm16Mono16Khz = format == 1 && channels == 1 && sampleRate == 16_000 && bitsPerSample == 16
                    wav.skipBytes(size - 16)
                }
                "data" -> {
                    check(pcm16Mono16Khz) { "Expected mono 16 kHz PCM16 WAV" }
                    return@use ByteArray(size).also(wav::readFully)
                }
                else -> wav.skipBytes(size)
            }
            if (size % 2 == 1) wav.skipBytes(1)
        }
        error("WAV data chunk is missing")
    }

    private fun ByteArray.asListOfChunks(): List<AudioChunk> {
        var offset = 0
        var timestampMs = 0L
        return buildList {
            while (offset < this@asListOfChunks.size) {
                val bytes = this@asListOfChunks.copyOfRange(
                    offset,
                    minOf(offset + PCM_BYTES_PER_CHUNK, this@asListOfChunks.size),
                )
                add(AudioChunk(bytes, timestampMs).also { timestampMs += it.durationMs })
                offset += bytes.size
            }
        }
    }

    private fun RandomAccessFile.readFourCc(): String =
        ByteArray(4).also(::readFully).toString(Charsets.US_ASCII)

    private fun RandomAccessFile.readLittleEndianShort(): Int =
        readUnsignedByte() or (readUnsignedByte() shl 8)

    private fun RandomAccessFile.readLittleEndianInt(): Int =
        readLittleEndianShort() or (readLittleEndianShort() shl 16)

    private fun File.readTextOrNull(): String? = runCatching(::readText).getOrNull()

    private companion object {
        const val PCM_BYTES_PER_CHUNK = 6_400
    }
}
