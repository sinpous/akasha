package dev.akasha.provider.localasr

import android.content.Context
import dev.akasha.core.model.LocalAsrModelState
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Shares one offline-ASR installation and its user-visible lifecycle across the app. */
class LocalAsrModelController(
    private val installer: ModelInstaller,
    private val descriptor: ModelDescriptor = LocalAsrModels.ZIPFORMER_ZH_14M_MOBILE,
) : ModelInstaller {
    private val operationMutex = Mutex()
    private val mutableState = MutableStateFlow(currentState())

    val state: StateFlow<LocalAsrModelState> = mutableState.asStateFlow()

    /** Installs or verifies the production model without swallowing coroutine cancellation. */
    suspend fun prepare(): Result<Unit> = try {
        ensure(descriptor)
        Result.success(Unit)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        Result.failure(error)
    }

    override suspend fun ensure(descriptor: ModelDescriptor): File {
        require(descriptor == this.descriptor) { "Unsupported local ASR model: ${descriptor.id}" }
        return operationMutex.withLock {
            mutableState.value = if (installer.isInstalled(descriptor)) {
                LocalAsrModelState.Ready
            } else {
                LocalAsrModelState.Downloading
            }
            try {
                installer.ensure(descriptor).also {
                    mutableState.value = LocalAsrModelState.Ready
                }
            } catch (cancelled: CancellationException) {
                mutableState.value = currentState()
                throw cancelled
            } catch (blocked: ModelDownloadNotAllowedException) {
                mutableState.value = LocalAsrModelState.WaitingForWifi
                throw blocked
            } catch (error: Throwable) {
                mutableState.value = LocalAsrModelState.Failed
                throw error
            }
        }
    }

    override fun isInstalled(descriptor: ModelDescriptor): Boolean =
        descriptor == this.descriptor && installer.isInstalled(descriptor)

    private fun currentState(): LocalAsrModelState =
        if (installer.isInstalled(descriptor)) LocalAsrModelState.Ready else LocalAsrModelState.NotInstalled

    companion object {
        fun create(context: Context, wifiOnlyModelDownload: Boolean = true): LocalAsrModelController =
            LocalAsrModelController(
                ModelManager(
                    context.filesDir,
                    downloadPolicy = AndroidModelDownloadPolicy(context, wifiOnlyModelDownload),
                ),
            )
    }
}
