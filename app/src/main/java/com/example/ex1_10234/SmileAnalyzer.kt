package com.example.ex1_10234

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions

/**
 * CameraX analyzer that uses on-device ML Kit face detection to verify a stable smile.
 *
 * [onResult] is invoked on the main thread (ML Kit task listeners default to it).
 */
class SmileAnalyzer(
    private val onResult: (Result) -> Unit,
) : ImageAnalysis.Analyzer {

    enum class Result { NO_FACE, FACE_NOT_SMILING, SMILE_STABILIZING, VERIFIED }

    companion object {
        const val SMILE_THRESHOLD = 0.70f

        /** A smile must persist for at least this many consecutive frames… */
        const val MIN_STABLE_FRAMES = 3

        /** …and for at least this long, to filter out single-frame spikes. */
        const val MIN_STABLE_DURATION_MS = 400L
    }

    private val detector: FaceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .setMinFaceSize(0.15f)
            .build()
    )

    @Volatile private var isLatched = false
    @Volatile private var isClosed = false

    // Touched only from ML Kit callbacks (main thread) and reset() (main thread).
    private var consecutiveSmileFrames = 0
    private var smileStartedAtMs = 0L

    @OptIn(ExperimentalGetImage::class)
    override fun analyze(imageProxy: ImageProxy) {
        val mediaImage = imageProxy.image
        if (isLatched || isClosed || mediaImage == null) {
            imageProxy.close()
            return
        }

        val input = try {
            InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
        } catch (_: Exception) {
            imageProxy.close()
            return
        }

        try {
            detector.process(input)
                .addOnSuccessListener { faces -> handleFaces(faces) }
                .addOnFailureListener { resetStability() }
                // Always close the frame, success or failure, so the pipeline never stalls.
                .addOnCompleteListener { imageProxy.close() }
        } catch (_: Exception) {
            // Detector already closed (activity destroyed).
            imageProxy.close()
        }
    }

    private fun handleFaces(faces: List<Face>) {
        if (isLatched || isClosed) return

        if (faces.isEmpty()) {
            resetStability()
            onResult(Result.NO_FACE)
            return
        }

        val isSmiling = faces.any { face ->
            val probability = face.smilingProbability
            probability != null && probability >= SMILE_THRESHOLD
        }
        if (!isSmiling) {
            resetStability()
            onResult(Result.FACE_NOT_SMILING)
            return
        }

        val now = SystemClock.elapsedRealtime()
        if (consecutiveSmileFrames == 0) smileStartedAtMs = now
        consecutiveSmileFrames++

        val isStable = consecutiveSmileFrames >= MIN_STABLE_FRAMES &&
            now - smileStartedAtMs >= MIN_STABLE_DURATION_MS
        if (isStable) {
            isLatched = true
            onResult(Result.VERIFIED)
        } else {
            onResult(Result.SMILE_STABILIZING)
        }
    }

    private fun resetStability() {
        consecutiveSmileFrames = 0
        smileStartedAtMs = 0L
    }

    /** Marks the smile as already verified (e.g. after a configuration change). */
    fun latch() {
        isLatched = true
    }

    /** Clears the latch so the smile must be verified again. */
    fun reset() {
        isLatched = false
        resetStability()
    }

    fun close() {
        isClosed = true
        detector.close()
    }
}
