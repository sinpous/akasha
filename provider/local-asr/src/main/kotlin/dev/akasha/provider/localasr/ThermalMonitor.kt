package dev.akasha.provider.localasr

import android.content.Context
import android.os.PowerManager

/** Reads the current platform thermal severity. */
fun interface ThermalMonitor {
    /** Android-compatible thermal status integer. */
    fun status(): Int
}

/** PowerManager-backed thermal monitor. */
class AndroidThermalMonitor(context: Context) : ThermalMonitor {
    private val power = context.getSystemService(PowerManager::class.java)
    override fun status(): Int = power.currentThermalStatus
}
