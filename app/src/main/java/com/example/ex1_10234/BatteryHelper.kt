package com.example.ex1_10234

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat

/**
 * Reads the current battery percentage and reports live changes.
 * Call [start] in `onResume` and [stop] in `onPause`.
 */
class BatteryHelper(
    context: Context,
    private val onBatteryChanged: (percent: Int) -> Unit,
) {

    companion object {
        /** Set to `true` to show the current battery percentage in the password helper text. */
        const val SHOW_BATTERY_HINT_FOR_DEBUG = false

        const val UNKNOWN_PERCENT = -1
    }

    private val appContext = context.applicationContext
    private val batteryManager: BatteryManager? = appContext.getSystemService(BatteryManager::class.java)
    private var isRegistered = false

    /** Latest known battery percentage (0..100), or [UNKNOWN_PERCENT]. */
    var currentPercent: Int = readBatteryPercent()
        private set

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_BATTERY_CHANGED) return
            val fromManager = readCapacityProperty()
            update(if (fromManager in 0..100) fromManager else percentFromIntent(intent))
        }
    }

    fun start() {
        if (isRegistered) return
        ContextCompat.registerReceiver(
            appContext,
            receiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        isRegistered = true
        update(readBatteryPercent())
    }

    fun stop() {
        if (!isRegistered) return
        try {
            appContext.unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
            // Already unregistered.
        }
        isRegistered = false
    }

    private fun update(percent: Int) {
        if (percent != currentPercent) {
            currentPercent = percent
            onBatteryChanged(percent)
        }
    }

    private fun readBatteryPercent(): Int {
        val capacity = readCapacityProperty()
        if (capacity in 0..100) return capacity
        // Fallback: the sticky ACTION_BATTERY_CHANGED intent (registering a null receiver just reads it).
        val sticky = ContextCompat.registerReceiver(
            appContext,
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        return sticky?.let(::percentFromIntent) ?: UNKNOWN_PERCENT
    }

    private fun readCapacityProperty(): Int = try {
        batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: Int.MIN_VALUE
    } catch (_: Exception) {
        Int.MIN_VALUE
    }

    private fun percentFromIntent(intent: Intent): Int {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return UNKNOWN_PERCENT
        return Math.round(level * 100f / scale).coerceIn(0, 100)
    }
}
