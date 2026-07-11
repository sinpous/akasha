package dev.akasha.audio.route

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

data class LeAudioEndpointCapabilities(
    val sdkInt: Int,
    val hasBluetoothPermission: Boolean,
    val hasBleInput: Boolean,
    val hasBleOutput: Boolean,
)

object LeAudioCapabilityRule {
    fun supported(value: LeAudioEndpointCapabilities): Boolean =
        value.sdkInt >= 33 && value.hasBluetoothPermission && value.hasBleInput && value.hasBleOutput
}

/** Android device probe for bidirectional LE Audio support. */
class LeAudioCapabilityDetector(context: Context) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)

    fun isSupported(): Boolean = runCatching {
        if (Build.VERSION.SDK_INT < 33) return false
        val permission = appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        LeAudioCapabilityRule.supported(
            LeAudioEndpointCapabilities(
                Build.VERSION.SDK_INT,
                permission,
                inputs.any(AudioDeviceInfo::isBleEndpoint),
                outputs.any(AudioDeviceInfo::isBleEndpoint),
            ),
        )
    }.getOrDefault(false)
}

private fun AudioDeviceInfo.isBleEndpoint(): Boolean =
    type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER
