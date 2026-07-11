package dev.akasha.audio.route

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AndroidCommunicationRoutePlatformTest {
    @Test
    @Config(sdk = [30])
    fun `legacy route waits for connected SCO broadcast`() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val platform = AndroidCommunicationRoutePlatform(context)
        val result = async { platform.activateHeadset() }
        runCurrent()
        assertFalse(result.isCompleted)

        context.sendBroadcast(
            Intent(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
                .putExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, AudioManager.SCO_AUDIO_STATE_CONNECTED),
        )
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()

        assertTrue(result.await().success)
        platform.close()
    }

    @Test
    @Config(sdk = [35])
    fun `modern route reports failure when no communication headset exists`() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val platform = AndroidCommunicationRoutePlatform(context)
        assertFalse(platform.activateHeadset().success)
        platform.close()
    }

    @Test
    fun `merged manifest declares bluetooth connect permission`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val permission = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        ).requestedPermissions.orEmpty()
        assertTrue(permission.contains(Manifest.permission.BLUETOOTH_CONNECT))
        assertTrue(permission.contains(Manifest.permission.MODIFY_AUDIO_SETTINGS))
    }
}
