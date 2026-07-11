package dev.akasha.audio.route

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** Android communication-device adapter for modern and legacy Bluetooth APIs. */
class AndroidCommunicationRoutePlatform(context: Context) : CommunicationRoutePlatform {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private var listener: CommunicationRoutePlatform.Listener? = null
    private var legacyScoResult: CompletableDeferred<Boolean>? = null
    private var closed = false

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (removedDevices.any { it.isBluetoothCommunicationDevice() }) {
                listener?.onHeadsetDisconnected()
            }
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> listener?.onHeadsetDisconnected()
                AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED -> {
                    val state = intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, AudioManager.SCO_AUDIO_STATE_ERROR)
                    when (state) {
                        AudioManager.SCO_AUDIO_STATE_CONNECTED -> legacyScoResult?.complete(true)
                        AudioManager.SCO_AUDIO_STATE_DISCONNECTED,
                        AudioManager.SCO_AUDIO_STATE_ERROR,
                        -> legacyScoResult?.complete(false)
                    }
                }
            }
        }
    }

    init {
        audioManager.registerAudioDeviceCallback(deviceCallback, null)
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            appContext.registerReceiver(receiver, filter)
        }
    }

    override val hasBluetoothPermission: Boolean
        get() = Build.VERSION.SDK_INT < 31 ||
            appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    override suspend fun activateHeadset(): RouteActivation {
        check(!closed) { "Route platform is closed" }
        if (Build.VERSION.SDK_INT >= 31) {
            val device = audioManager.availableCommunicationDevices.firstOrNull { it.isBluetoothCommunicationDevice() }
                ?: return RouteActivation(false)
            return RouteActivation(audioManager.setCommunicationDevice(device), device.productName?.toString())
        }
        return activateLegacySco()
    }

    override fun usePhoneMic() {
        if (Build.VERSION.SDK_INT >= 31) {
            audioManager.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION") // Required compatibility path until minSdk reaches API 31.
            audioManager.stopBluetoothSco()
            @Suppress("DEPRECATION")
            audioManager.isBluetoothScoOn = false
        }
    }

    override fun setListener(listener: CommunicationRoutePlatform.Listener?) {
        this.listener = listener
    }

    override fun close() {
        if (closed) return
        closed = true
        listener = null
        legacyScoResult?.cancel()
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        runCatching { appContext.unregisterReceiver(receiver) }
    }

    @Suppress("DEPRECATION")
    private suspend fun activateLegacySco(): RouteActivation {
        val result = CompletableDeferred<Boolean>().also { legacyScoResult = it }
        // startBluetoothSco is the only communication-route API available on API 30 and below.
        audioManager.startBluetoothSco()
        audioManager.isBluetoothScoOn = true
        val connected = withTimeoutOrNull(LEGACY_SCO_TIMEOUT_MS) { result.await() } ?: false
        if (legacyScoResult === result) legacyScoResult = null
        return RouteActivation(connected, if (connected) "Bluetooth SCO" else null)
    }

    private fun AudioDeviceInfo.isBluetoothCommunicationDevice(): Boolean = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> true
        AudioDeviceInfo.TYPE_BLE_HEADSET -> Build.VERSION.SDK_INT >= 31
        else -> false
    }

    private companion object { const val LEGACY_SCO_TIMEOUT_MS = 3_000L }
}
