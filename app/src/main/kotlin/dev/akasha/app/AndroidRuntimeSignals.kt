package dev.akasha.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.BatteryManager
import android.os.PowerManager
import dev.akasha.engine.pipeline.NetworkQuality
import dev.akasha.engine.pipeline.NetworkQualityMonitor
import dev.akasha.engine.pipeline.OkHttpRttProbe
import dev.akasha.engine.pipeline.RttProbe
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/** Live Android network, battery, and thermal inputs consumed by the route decision table. */
internal class AndroidRuntimeSignals(
    context: Context,
    probeUrl: String?,
    client: OkHttpClient = OkHttpClient(),
    private val intervalMs: Long = SIGNAL_INTERVAL_MS,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : Closeable {
    private val appContext = context.applicationContext
    private val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
    private val batteryManager = appContext.getSystemService(BatteryManager::class.java)
    private val powerManager = appContext.getSystemService(PowerManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val closed = AtomicBoolean(false)
    private val mutableBatteryPercent = MutableStateFlow(readBatteryPercent())
    private val mutableThermalThrottling = MutableStateFlow(isThermalThrottling(powerManager.currentThermalStatus))
    private val networkMonitor = NetworkQualityMonitor(
        probe = probeUrl?.let { OkHttpRttProbe(it, client) } ?: RttProbe { null },
        initial = if (hasDefaultNetwork()) NetworkQuality.Good else NetworkQuality.Offline,
        intervalMs = intervalMs,
        dispatcher = dispatcher,
    )
    private var networkCallbackRegistered = false
    private var thermalListenerRegistered = false

    val network: StateFlow<NetworkQuality> = networkMonitor.quality
    val networkRttMs: StateFlow<Long?> = networkMonitor.rttMs
    val batteryPercent: StateFlow<Int> = mutableBatteryPercent.asStateFlow()
    val thermalThrottling: StateFlow<Boolean> = mutableThermalThrottling.asStateFlow()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            networkMonitor.setConnected(true)
        }

        override fun onLost(network: Network) {
            networkMonitor.setConnected(false)
        }
    }
    private val thermalListener = PowerManager.OnThermalStatusChangedListener { status ->
        mutableThermalThrottling.value = isThermalThrottling(status)
    }

    init {
        require(intervalMs > 0)
        runCatching {
            connectivity.registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true
        }
        runCatching {
            powerManager.addThermalStatusListener(thermalListener)
            thermalListenerRegistered = true
        }
        scope.launch {
            while (true) {
                mutableBatteryPercent.value = readBatteryPercent()
                delay(intervalMs)
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        if (networkCallbackRegistered) runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
        if (thermalListenerRegistered) runCatching { powerManager.removeThermalStatusListener(thermalListener) }
        networkMonitor.close()
        scope.cancel()
    }

    private fun hasDefaultNetwork(): Boolean {
        return connectivity.activeNetwork != null
    }

    private fun readBatteryPercent(): Int = batteryManager
        .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        .takeIf { it in 0..100 }
        ?: 100

    private fun isThermalThrottling(status: Int): Boolean = status >= PowerManager.THERMAL_STATUS_MODERATE

    private companion object {
        const val SIGNAL_INTERVAL_MS = 15_000L
    }
}
