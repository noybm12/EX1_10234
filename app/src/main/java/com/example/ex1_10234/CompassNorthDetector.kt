package com.example.ex1_10234

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

// ---- Calibration constants -------------------------------------------------------------------

/** Accept headings within ±this many degrees of magnetic north (345°..360° and 0°..15°). */
const val NORTH_TOLERANCE_DEG = 15f

/** Heading must stay within tolerance continuously for this long before latching. */
const val HOLD_DURATION_MS = 600L

/** Exponential-moving-average factor for the circular (sin/cos) heading smoothing. */
const val SMOOTHING_ALPHA = 0.2f

/** Switch to "upright" mapping when |R[8]| drops below this… */
const val UPRIGHT_ENTER_THRESHOLD = 0.5f

/** …and back to "flat" mapping only once |R[8]| rises above this (hysteresis). */
const val UPRIGHT_EXIT_THRESHOLD = 0.65f

// -----------------------------------------------------------------------------------------------

/**
 * Pure heading math + hold/latch state, independent of Android sensors so it is unit-testable.
 */
class CompassHeadingTracker(
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {

    enum class Phase { TRACKING, HOLDING, VERIFIED }

    data class Reading(
        val phase: Phase,
        /** Smoothed heading in [0, 360). */
        val headingDeg: Float,
        val distanceFromNorthDeg: Float,
        val cardinal: String,
    )

    private var sinAvg = 0f
    private var cosAvg = 0f
    private var hasSample = false
    private var holdStartMs: Long? = null

    var isVerified: Boolean = false
        private set

    /** Last smoothed heading in [0, 360), or `null` before the first sample. */
    var smoothedHeadingDeg: Float? = null
        private set

    /** Feeds a raw azimuth (any range, degrees) and returns the updated reading. */
    fun update(rawAzimuthDeg: Float): Reading {
        if (isVerified) {
            val heading = smoothedHeadingDeg ?: 0f
            return Reading(Phase.VERIFIED, heading, distanceFromNorth(heading), cardinal(heading))
        }

        val radians = Math.toRadians(normalize(rawAzimuthDeg).toDouble())
        val s = sin(radians).toFloat()
        val c = cos(radians).toFloat()
        if (!hasSample) {
            sinAvg = s
            cosAvg = c
            hasSample = true
        } else {
            sinAvg += SMOOTHING_ALPHA * (s - sinAvg)
            cosAvg += SMOOTHING_ALPHA * (c - cosAvg)
        }

        val heading = normalize(Math.toDegrees(atan2(sinAvg, cosAvg).toDouble()).toFloat())
        smoothedHeadingDeg = heading
        val distance = distanceFromNorth(heading)
        val now = clock()

        val phase = if (distance <= NORTH_TOLERANCE_DEG) {
            val start = holdStartMs ?: now.also { holdStartMs = it }
            if (now - start >= HOLD_DURATION_MS) {
                isVerified = true
                Phase.VERIFIED
            } else {
                Phase.HOLDING
            }
        } else {
            holdStartMs = null
            Phase.TRACKING
        }
        return Reading(phase, heading, distance, cardinal(heading))
    }

    fun reset() {
        sinAvg = 0f
        cosAvg = 0f
        hasSample = false
        holdStartMs = null
        isVerified = false
        smoothedHeadingDeg = null
    }

    companion object {
        private val CARDINALS = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

        /** Maps any angle into [0, 360). */
        fun normalize(degrees: Float): Float {
            val r = degrees % 360f
            val n = if (r < 0f) r + 360f else r
            return if (n >= 360f) 0f else n
        }

        /** Shortest angular distance to 0° (north), in [0, 180]. */
        fun distanceFromNorth(degrees: Float): Float {
            val n = normalize(degrees)
            return min(n, 360f - n)
        }

        /** 8-point label using 45° sectors centered on each direction. */
        fun cardinal(degrees: Float): String =
            CARDINALS[((normalize(degrees) + 22.5f) / 45f).toInt() % CARDINALS.size]
    }
}

/**
 * Reads the device heading relative to magnetic north (no location permission needed) and feeds
 * it to [CompassHeadingTracker]. Register with [start] in `onResume`, [stop] in `onPause`.
 * Callbacks run on the main thread.
 */
class CompassNorthDetector(
    context: Context,
    private val listener: Listener,
    private val tracker: CompassHeadingTracker = CompassHeadingTracker(),
) : SensorEventListener {

    interface Listener {
        fun onCompassReading(reading: CompassHeadingTracker.Reading, needsCalibration: Boolean)
        fun onCompassUnavailable()
    }

    private val sensorManager: SensorManager? = context.getSystemService(SensorManager::class.java)

    private val rotationSensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)
    private val accelSensor: Sensor? =
        if (rotationSensor == null) sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) else null
    private val magSensor: Sensor? =
        if (rotationSensor == null) sensorManager?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD) else null

    val isAvailable: Boolean
        get() = rotationSensor != null || (accelSensor != null && magSensor != null)

    /** True while the magnetic sensor reports SENSOR_STATUS_UNRELIABLE (show a figure-8 tip). */
    var needsCalibration: Boolean = false
        private set

    private val rotationMatrix = FloatArray(9)
    private val remappedMatrix = FloatArray(9)
    private val orientation = FloatArray(3)
    private val rotationVector = FloatArray(4)
    private val accelValues = FloatArray(3)
    private val magValues = FloatArray(3)
    private var hasAccel = false
    private var hasMag = false
    private var isUpright = false
    private var isListening = false

    /** @return `true` if sensors exist and listening started (or already running). */
    fun start(): Boolean {
        val manager = sensorManager
        if (manager == null || !isAvailable) {
            listener.onCompassUnavailable()
            return false
        }
        if (isListening) return true

        isListening = if (rotationSensor != null) {
            manager.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_UI)
        } else {
            val accelOk = manager.registerListener(this, accelSensor, SensorManager.SENSOR_DELAY_UI)
            val magOk = manager.registerListener(this, magSensor, SensorManager.SENSOR_DELAY_UI)
            if (!(accelOk && magOk)) manager.unregisterListener(this)
            accelOk && magOk
        }
        if (!isListening) listener.onCompassUnavailable()
        return isListening
    }

    fun stop() {
        if (isListening) sensorManager?.unregisterListener(this)
        isListening = false
        hasAccel = false
        hasMag = false
    }

    fun reset() {
        tracker.reset()
        needsCalibration = false
        isUpright = false
        hasAccel = false
        hasMag = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (tracker.isVerified) return

        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR -> {
                // Some devices send 5 values, which older getRotationMatrixFromVector rejects.
                val count = min(event.values.size, rotationVector.size)
                rotationVector.fill(0f)
                System.arraycopy(event.values, 0, rotationVector, 0, count)
                SensorManager.getRotationMatrixFromVector(rotationMatrix, rotationVector)
                handleRotationMatrix()
            }

            Sensor.TYPE_ACCELEROMETER -> {
                System.arraycopy(event.values, 0, accelValues, 0, 3)
                hasAccel = true
                if (hasMag && SensorManager.getRotationMatrix(rotationMatrix, null, accelValues, magValues)) {
                    handleRotationMatrix()
                }
            }

            Sensor.TYPE_MAGNETIC_FIELD -> {
                System.arraycopy(event.values, 0, magValues, 0, 3)
                hasMag = true
                if (hasAccel && SensorManager.getRotationMatrix(rotationMatrix, null, accelValues, magValues)) {
                    handleRotationMatrix()
                }
            }
        }
    }

    private fun handleRotationMatrix() {
        // R[8] = world-Z component of the screen normal: ~1 flat, ~0 upright.
        val tilt = abs(rotationMatrix[8])
        isUpright = if (isUpright) tilt < UPRIGHT_EXIT_THRESHOLD else tilt < UPRIGHT_ENTER_THRESHOLD

        val matrix = if (isUpright) {
            // Upright: measure where the back camera (-Z) points instead of the top edge.
            SensorManager.remapCoordinateSystem(
                rotationMatrix, SensorManager.AXIS_X, SensorManager.AXIS_Z, remappedMatrix
            )
            remappedMatrix
        } else {
            rotationMatrix // Flat / tilted: the top edge (+Y) direction.
        }
        SensorManager.getOrientation(matrix, orientation)
        val azimuthDeg = Math.toDegrees(orientation[0].toDouble()).toFloat()

        listener.onCompassReading(tracker.update(azimuthDeg), needsCalibration)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        val type = sensor?.type ?: return
        if (type == Sensor.TYPE_ACCELEROMETER) return // Not related to heading accuracy.
        needsCalibration = accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE
    }
}
