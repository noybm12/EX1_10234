package com.example.ex1_10234

import java.io.Serializable

/** Which single camera is currently bound. Only one camera is ever active at a time. */
enum class CameraMode { SMILE_FRONT, COLOR_REAR }

/**
 * Immutable snapshot of the login screen.
 *
 * Conditions 1, 3, 4 and 5 latch to `true` once satisfied. Condition 2 (battery percentage in the
 * password) is re-evaluated live on every keystroke and every battery change.
 */
data class LoginState(
    val isSmileVerified: Boolean = false,
    val isBatteryPasswordValid: Boolean = false,
    val isVolumeVerified: Boolean = false,
    val isNorthVerified: Boolean = false,
    val isColorVerified: Boolean = false,

    val smileStatus: String = "",
    val batteryStatus: String = "",
    val volumeStatus: String = "",
    val northStatus: String = "",
    val colorStatus: String = "",

    /** Live 0..2 progress of the Volume Up → Volume Down sequence. */
    val volumeProgress: Int = 0,

    val cameraMode: CameraMode = CameraMode.SMILE_FRONT,
) : Serializable {

    val verifiedCount: Int
        get() = listOf(
            isSmileVerified,
            isBatteryPasswordValid,
            isVolumeVerified,
            isNorthVerified,
            isColorVerified,
        ).count { it }

    val allConditionsMet: Boolean
        get() = verifiedCount == TOTAL_CONDITIONS

    companion object {
        const val TOTAL_CONDITIONS = 5
        private const val serialVersionUID = 3L
    }
}
