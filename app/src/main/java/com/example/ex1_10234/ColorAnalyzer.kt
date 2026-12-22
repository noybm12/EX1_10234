package com.example.ex1_10234

import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import kotlin.math.max
import kotlin.math.min

/** Change the required color here — a single line. */
val ACTIVE_TARGET_COLOR = TargetColor.BLUE

/**
 * Target colors expressed as HSV ranges. Saturation/Value floors keep white, gray and black from
 * passing as any color.
 */
enum class TargetColor(
    @param:StringRes val labelRes: Int,
    private val hueRanges: List<ClosedFloatingPointRange<Float>>,
    private val minSaturation: Float,
    private val minValue: Float,
) {
    BLUE(R.string.color_blue, listOf(190f..250f), 0.35f, 0.25f),
    GREEN(R.string.color_green, listOf(85f..155f), 0.35f, 0.25f),
    RED(R.string.color_red, listOf(0f..20f, 340f..360f), 0.40f, 0.25f),
    YELLOW(R.string.color_yellow, listOf(40f..70f), 0.40f, 0.35f);

    /** [hsv]: hue in [0..360), saturation and value in [0..1]. */
    fun matches(hsv: FloatArray): Boolean =
        hsv[1] >= minSaturation && hsv[2] >= minValue && hueRanges.any { hsv[0] in it }
}

/**
 * CameraX analyzer (RGBA_8888 output) that checks whether the central ROI of the frame shows the
 * [target] color steadily. [onResult] is delivered on the main thread.
 */
class ColorAnalyzer(
    private val target: TargetColor,
    private val onResult: (Result) -> Unit,
) : ImageAnalysis.Analyzer {

    /**
     * @param frameWidth / [frameHeight] are the upright (rotation-applied) frame dimensions, used to
     * size the on-screen reticle so it matches the sampled region.
     */
    data class Result(
        val matchRatio: Float,
        val isVerified: Boolean,
        val frameWidth: Int,
        val frameHeight: Int,
    )

    companion object {
        /** Side of the central square ROI, as a fraction of the frame's shorter side. */
        const val ROI_FRACTION = 0.20f

        /** Fraction of sampled ROI pixels that must match the target color. */
        const val MIN_MATCH_RATIO = 0.60f

        const val MIN_STABLE_FRAMES = 5
        const val MIN_STABLE_DURATION_MS = 500L

        /** Roughly this many samples per ROI side (subsampling stride for performance). */
        private const val SAMPLES_PER_SIDE = 24
        private const val RGBA_BYTES_PER_PIXEL = 4
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val hsv = FloatArray(3)

    @Volatile private var isLatched = false
    @Volatile private var resetRequested = false

    // Analyzer-thread only.
    private var consecutiveMatchFrames = 0
    private var matchStartedAtMs = 0L

    override fun analyze(image: ImageProxy) {
        try {
            if (resetRequested) {
                consecutiveMatchFrames = 0
                matchStartedAtMs = 0L
                resetRequested = false
            }
            if (isLatched) return
            if (image.planes.isEmpty() || image.planes[0].pixelStride < RGBA_BYTES_PER_PIXEL) return

            val ratio = sampleCenterMatchRatio(image)
            val now = SystemClock.elapsedRealtime()

            if (ratio >= MIN_MATCH_RATIO) {
                if (consecutiveMatchFrames == 0) matchStartedAtMs = now
                consecutiveMatchFrames++
            } else {
                consecutiveMatchFrames = 0
                matchStartedAtMs = 0L
            }

            val verified = consecutiveMatchFrames >= MIN_STABLE_FRAMES &&
                now - matchStartedAtMs >= MIN_STABLE_DURATION_MS
            if (verified) isLatched = true

            val rotated = image.imageInfo.rotationDegrees % 180 != 0
            val result = Result(
                matchRatio = ratio,
                isVerified = verified,
                frameWidth = if (rotated) image.height else image.width,
                frameHeight = if (rotated) image.width else image.height,
            )
            mainHandler.post { onResult(result) }
        } catch (_: Exception) {
            // Skip a malformed frame; never crash the analysis pipeline.
        } finally {
            image.close()
        }
    }

    /**
     * Reads the single RGBA plane (R, G, B, A byte order) honoring rowStride and pixelStride, and
     * returns the fraction of subsampled center-ROI pixels matching [target].
     */
    private fun sampleCenterMatchRatio(image: ImageProxy): Float {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val limit = buffer.limit()

        val width = image.width
        val height = image.height
        val side = max(1, (min(width, height) * ROI_FRACTION).toInt())
        val left = (width - side) / 2
        val top = (height - side) / 2
        val step = max(1, side / SAMPLES_PER_SIDE)

        var total = 0
        var matched = 0
        var y = top
        while (y < top + side) {
            val rowOffset = y * rowStride
            var x = left
            while (x < left + side) {
                val index = rowOffset + x * pixelStride
                if (index + 2 < limit) {
                    val r = buffer.get(index).toInt() and 0xFF
                    val g = buffer.get(index + 1).toInt() and 0xFF
                    val b = buffer.get(index + 2).toInt() and 0xFF
                    Color.RGBToHSV(r, g, b, hsv)
                    total++
                    if (target.matches(hsv)) matched++
                }
                x += step
            }
            y += step
        }
        return if (total == 0) 0f else matched.toFloat() / total
    }

    /** Marks the color as already verified (e.g. after a configuration change). */
    fun latch() {
        isLatched = true
    }

    fun reset() {
        isLatched = false
        resetRequested = true
    }
}
