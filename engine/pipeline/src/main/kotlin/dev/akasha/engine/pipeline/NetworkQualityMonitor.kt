package dev.akasha.engine.pipeline

import java.io.Closeable
import kotlin.math.roundToLong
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

fun interface RttProbe {
    /** Returns RTT in milliseconds, or null when the probe could not reach the network. */
    suspend fun sampleMs(): Long?
}

interface NetworkMonitor {
    val quality: StateFlow<NetworkQuality>
}

/** Periodic RTT monitor with EMA smoothing and two-sample transition debounce. */
class NetworkQualityMonitor(
    private val probe: RttProbe,
    initial: NetworkQuality = NetworkQuality.Good,
    private val intervalMs: Long = 15_000,
    private val alpha: Double = 0.3,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : NetworkMonitor, Closeable {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val tracker = NetworkQualityTracker(initial, alpha)
    private val mutableQuality = MutableStateFlow(initial)
    private val mutableRttMs = MutableStateFlow<Long?>(null)
    @Volatile private var connected = initial != NetworkQuality.Offline

    override val quality: StateFlow<NetworkQuality> = mutableQuality.asStateFlow()
    val rttMs: StateFlow<Long?> = mutableRttMs.asStateFlow()

    init {
        require(intervalMs > 0 && alpha in 0.0..1.0)
        scope.launch {
            while (true) {
                if (connected) probe.sampleMs()?.let(::onRttSample)
                delay(intervalMs)
            }
        }
    }

    /** Connectivity callbacks bypass RTT debounce so hard disconnects fail over immediately. */
    fun setConnected(value: Boolean) {
        val changed = connected != value
        connected = value
        if (!value) {
            mutableRttMs.value = null
            mutableQuality.value = tracker.disconnected()
        } else if (changed) {
            scope.launch { probe.sampleMs()?.let(::onRttSample) }
        }
    }

    fun onRttSample(rttMs: Long) {
        require(rttMs >= 0)
        if (!connected) return
        mutableQuality.value = tracker.sample(rttMs)
        mutableRttMs.value = tracker.smoothedRttMs
    }

    val smoothedRttMs: Long? get() = tracker.smoothedRttMs

    override fun close() = scope.cancel()
}

/** Pure transition tracker shared by the runtime monitor and tests. */
class NetworkQualityTracker(initial: NetworkQuality, private val alpha: Double = 0.3) {
    private var current = initial
    private var ema: Double? = null
    private var candidate: NetworkQuality? = null
    private var candidateCount = 0

    val smoothedRttMs: Long? get() = ema?.roundToLong()

    fun disconnected(): NetworkQuality {
        current = NetworkQuality.Offline
        ema = null
        candidate = null
        candidateCount = 0
        return current
    }

    fun sample(rttMs: Long): NetworkQuality {
        ema = ema?.let { previous -> alpha * rttMs + (1.0 - alpha) * previous } ?: rttMs.toDouble()
        val observed = if (checkNotNull(ema) > WEAK_RTT_MS) NetworkQuality.Weak else NetworkQuality.Good
        if (current == NetworkQuality.Offline) {
            current = observed
            candidate = null
            candidateCount = 0
            return current
        }
        if (observed == current) {
            candidate = null
            candidateCount = 0
            return current
        }
        if (candidate == observed) candidateCount++ else {
            candidate = observed
            candidateCount = 1
        }
        if (candidateCount >= REQUIRED_CONSECUTIVE_SAMPLES) {
            current = observed
            candidate = null
            candidateCount = 0
        }
        return current
    }

    private companion object {
        const val WEAK_RTT_MS = 800
        const val REQUIRED_CONSECUTIVE_SAMPLES = 2
    }
}
