package dev.akasha.provider.localasr

import dev.akasha.core.model.LocalAsrModelState
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LocalAsrModelControllerTest {
    @Test
    fun `prepare publishes downloading and ready states`() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val installer = FakeInstaller {
            started.complete(Unit)
            release.await()
        }
        val controller = LocalAsrModelController(installer, descriptor())

        val preparation = launch { assertTrue(controller.prepare().isSuccess) }
        started.await()
        assertEquals(LocalAsrModelState.Downloading, controller.state.value)

        installer.installed = true
        release.complete(Unit)
        preparation.join()
        assertEquals(LocalAsrModelState.Ready, controller.state.value)
    }

    @Test
    fun `network policy state can be retried successfully`() = runTest {
        val installer = FakeInstaller { throw ModelDownloadNotAllowedException() }
        val controller = LocalAsrModelController(installer, descriptor())

        assertTrue(controller.prepare().isFailure)
        assertEquals(LocalAsrModelState.WaitingForWifi, controller.state.value)

        installer.operation = { installer.installed = true }
        assertTrue(controller.prepare().isSuccess)
        assertEquals(LocalAsrModelState.Ready, controller.state.value)
    }

    @Test
    fun `cancelling preparation restores a stable state`() = runTest {
        val started = CompletableDeferred<Unit>()
        val installer = FakeInstaller {
            started.complete(Unit)
            awaitCancellation()
        }
        val controller = LocalAsrModelController(installer, descriptor())

        val preparation = launch { controller.prepare() }
        started.await()
        assertEquals(LocalAsrModelState.Downloading, controller.state.value)
        preparation.cancelAndJoin()

        assertEquals(LocalAsrModelState.NotInstalled, controller.state.value)
    }

    private fun descriptor() = ModelDescriptor(
        id = "test",
        url = "https://example.invalid/model",
        sha256 = "0".repeat(64),
        requiredFiles = setOf("encoder.onnx"),
    )

    private class FakeInstaller(
        var operation: suspend FakeInstaller.() -> Unit,
    ) : ModelInstaller {
        var installed = false

        override suspend fun ensure(descriptor: ModelDescriptor): File {
            operation()
            return File("/tmp/${descriptor.id}")
        }

        override fun isInstalled(descriptor: ModelDescriptor): Boolean = installed
    }
}
