package com.recordcollection.app.ui.random

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlin.math.sqrt

/**
 * Fires [onShake] after a few hard jolts in quick succession. Register with [start] while the
 * screen is in front and [stop] otherwise, so a phone in a pocket never triggers it.
 */
class ShakeDetector(
    context: Context,
    private val onShake: () -> Unit,
) : SensorEventListener {

    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accelerometer = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private var windowStart = 0L
    private var lastSpike = 0L
    private var spikes = 0
    private var lastTrigger = 0L

    fun start() {
        accelerometer?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
    }

    fun stop() {
        sensors.unregisterListener(this)
        spikes = 0
    }

    override fun onSensorChanged(event: SensorEvent) {
        val (x, y, z) = event.values
        val g = sqrt(x * x + y * y + z * z) / SensorManager.GRAVITY_EARTH
        if (g < SPIKE_G) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastTrigger < COOLDOWN_MS) return
        if (now - lastSpike < MIN_GAP_MS) return      // one jolt can span several samples
        lastSpike = now

        if (spikes == 0 || now - windowStart > WINDOW_MS) { spikes = 0; windowStart = now }
        spikes++
        if (spikes >= SPIKES_NEEDED) {
            spikes = 0
            lastTrigger = now
            onShake()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private companion object {
        const val SPIKE_G = 2.4f        // total acceleration, in g (1.0 g is the phone at rest)
        const val SPIKES_NEEDED = 3     // jolts needed ...
        const val WINDOW_MS = 900L      // ... within this time
        const val MIN_GAP_MS = 90L
        const val COOLDOWN_MS = 1500L
    }
}
