package dev.akasha.app

import android.app.PendingIntent
import android.content.Context
import android.icu.util.ULocale
import android.os.Build
import android.os.CancellationSignal
import android.view.translation.TranslationCapability
import android.view.translation.TranslationContext
import android.view.translation.TranslationManager
import android.view.translation.TranslationRequest
import android.view.translation.TranslationRequestValue
import android.view.translation.TranslationResponse
import android.view.translation.TranslationResponseValue
import android.view.translation.TranslationSpec
import android.view.translation.Translator
import androidx.annotation.RequiresApi
import dev.akasha.core.model.LocalTranslationModelState
import dev.akasha.engine.translation.LocalMachineTranslator
import java.io.Closeable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Uses Android's system-owned on-device translation model without initiating model downloads. */
internal class AndroidLocalMachineTranslator(context: Context) : LocalMachineTranslator, Closeable {
    private val delegate: Delegate = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Api31Delegate(context.applicationContext)
    } else {
        UnsupportedDelegate
    }

    val modelState: StateFlow<LocalTranslationModelState> = delegate.modelState

    override suspend fun translate(text: String): Result<String> = delegate.translate(text)

    suspend fun refresh(): LocalTranslationModelState = delegate.refresh()

    fun openModelSettings(): Boolean = delegate.openModelSettings()

    override fun close() = delegate.close()
}

private interface Delegate : Closeable {
    val modelState: StateFlow<LocalTranslationModelState>
    suspend fun translate(text: String): Result<String>
    suspend fun refresh(): LocalTranslationModelState
    fun openModelSettings(): Boolean
}

private object UnsupportedDelegate : Delegate {
    private val state = MutableStateFlow(LocalTranslationModelState.Unavailable)
    override val modelState: StateFlow<LocalTranslationModelState> = state.asStateFlow()
    override suspend fun translate(text: String) = Result.failure<String>(
        IllegalStateException("On-device translation requires Android 12 or later"),
    )
    override suspend fun refresh() = LocalTranslationModelState.Unavailable
    override fun openModelSettings() = false
    override fun close() = Unit
}

@RequiresApi(Build.VERSION_CODES.S)
private class Api31Delegate(context: Context) : Delegate {
    private val manager = context.getSystemService(TranslationManager::class.java)
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { task ->
        Thread(task, "akasha-local-mt").apply { isDaemon = true }
    }
    private val mutableState = MutableStateFlow(readState())
    override val modelState: StateFlow<LocalTranslationModelState> = mutableState.asStateFlow()
    private val closed = AtomicBoolean(false)
    private val translator = AtomicReference<Translator?>(null)
    private val creationMutex = Mutex()
    private val translationMutex = Mutex()
    private val capabilityListener = Consumer<TranslationCapability> { capability ->
        if (!closed.get() && capability.matchesChineseToEnglish()) {
            mutableState.value = readState()
        }
    }

    init {
        manager?.addOnDeviceTranslationCapabilityUpdateListener(executor, capabilityListener)
    }

    override suspend fun translate(text: String): Result<String> = runCatching {
        require(text.isNotBlank()) { "Text must not be blank" }
        check(!closed.get()) { "Local translator is closed" }
        translationMutex.withLock {
            check(refresh() == LocalTranslationModelState.Ready) {
                "Chinese-to-English model is not installed"
            }
            requestTranslation(getOrCreateTranslator(), text)
        }
    }

    override suspend fun refresh(): LocalTranslationModelState {
        val value = readState()
        mutableState.value = value
        if (value != LocalTranslationModelState.Ready) {
            translator.getAndSet(null)?.destroy()
        }
        return value
    }

    override fun openModelSettings(): Boolean = runCatching {
        val intent: PendingIntent = checkNotNull(manager?.onDeviceTranslationSettingsActivityIntent)
        intent.send()
        true
    }.getOrDefault(false)

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        manager?.removeOnDeviceTranslationCapabilityUpdateListener(capabilityListener)
        translator.getAndSet(null)?.destroy()
        executor.shutdownNow()
    }

    private fun readState(): LocalTranslationModelState {
        val capabilities = runCatching {
            manager?.getOnDeviceTranslationCapabilities(
                TranslationSpec.DATA_FORMAT_TEXT,
                TranslationSpec.DATA_FORMAT_TEXT,
            ).orEmpty().filter(TranslationCapability::matchesChineseToEnglish)
        }.getOrDefault(emptyList())
        return when {
            capabilities.any { it.state == TranslationCapability.STATE_ON_DEVICE } ->
                LocalTranslationModelState.Ready
            capabilities.any { it.state == TranslationCapability.STATE_DOWNLOADING } ->
                LocalTranslationModelState.Downloading
            capabilities.any { it.state == TranslationCapability.STATE_AVAILABLE_TO_DOWNLOAD } ->
                LocalTranslationModelState.AvailableToDownload
            else -> LocalTranslationModelState.Unavailable
        }
    }

    private suspend fun getOrCreateTranslator(): Translator {
        translator.get()?.takeUnless(Translator::isDestroyed)?.let { return it }
        return creationMutex.withLock {
            translator.get()?.takeUnless(Translator::isDestroyed) ?: createTranslator().also(translator::set)
        }
    }

    private suspend fun createTranslator(): Translator = suspendCancellableCoroutine { continuation ->
        val localManager = manager
        if (localManager == null) {
            continuation.resumeWithException(IllegalStateException("Translation service is unavailable"))
            return@suspendCancellableCoroutine
        }
        localManager.createOnDeviceTranslator(TRANSLATION_CONTEXT, executor) { created ->
            if (created == null) {
                if (continuation.isActive) {
                    continuation.resumeWithException(IllegalStateException("Unable to create on-device translator"))
                }
            } else if (continuation.isActive) {
                continuation.resume(created)
            } else {
                created.destroy()
            }
        }
    }

    private suspend fun requestTranslation(localTranslator: Translator, text: String): String =
        suspendCancellableCoroutine { continuation ->
            val cancellation = CancellationSignal()
            val completed = AtomicBoolean(false)
            continuation.invokeOnCancellation { cancellation.cancel() }
            val request = TranslationRequest.Builder()
                .setFlags(TranslationRequest.FLAG_TRANSLATION_RESULT)
                .setTranslationRequestValues(listOf(TranslationRequestValue.forText(text)))
                .build()
            localTranslator.translate(
                request,
                cancellation,
                executor,
                Consumer<TranslationResponse> { response ->
                    if (!response.isFinalResponse || !completed.compareAndSet(false, true)) return@Consumer
                    val value = response.translationResponseValues[0]
                    val translated = value?.text?.toString()?.trim()
                    if (response.translationStatus == TranslationResponse.TRANSLATION_STATUS_SUCCESS &&
                        value?.statusCode == TranslationResponseValue.STATUS_SUCCESS &&
                        !translated.isNullOrBlank()
                    ) {
                        if (continuation.isActive) continuation.resume(translated)
                    } else if (continuation.isActive) {
                        continuation.resumeWithException(IllegalStateException("On-device translation failed"))
                    }
                },
            )
        }

    private companion object {
        val SOURCE_SPEC = TranslationSpec(ULocale.forLanguageTag("zh-CN"), TranslationSpec.DATA_FORMAT_TEXT)
        val TARGET_SPEC = TranslationSpec(ULocale.forLanguageTag("en-US"), TranslationSpec.DATA_FORMAT_TEXT)
        val TRANSLATION_CONTEXT = TranslationContext.Builder(SOURCE_SPEC, TARGET_SPEC)
            .setTranslationFlags(TranslationContext.FLAG_LOW_LATENCY)
            .build()
    }
}

@RequiresApi(Build.VERSION_CODES.S)
private fun TranslationCapability.matchesChineseToEnglish(): Boolean =
    sourceSpec.locale.language.equals("zh", ignoreCase = true) &&
        targetSpec.locale.language.equals("en", ignoreCase = true)
