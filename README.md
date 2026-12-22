# EX1_10234 — Multi-Condition Android Login App

A minimal, fully offline Android application built in **Kotlin** (XML Views, ViewBinding, Material Components) featuring a single login screen gated by five real-time device conditions. Access to `SuccessActivity` is granted only when all five conditions are verified.

---

## Features & Login Conditions

Conditions **1, 3, 4, and 5** latch as verified once satisfied so the user does not need to trigger them simultaneously. Condition **2** stays live and dynamically re-evaluates whenever the password text or battery level changes.

| # | Condition | How It Works | Verification Threshold | Behavior |
|---|---|---|---|---|
| 1 | **Smile at the camera** | Front camera (`CameraX`) + ML Kit Face Detection (`CLASSIFICATION_MODE_ALL`) | `smilingProbability >= 0.70` for 3 consecutive frames & `400 ms` | Latches; auto-switches to rear camera if color is not yet verified |
| 2 | **Battery percentage in password** | `BatteryManager.BATTERY_PROPERTY_CAPACITY` + live `ACTION_BATTERY_CHANGED` listener | Password contains the exact current battery percentage (extra characters allowed) | **Live / dynamic** (hidden from UI unless debug flag is enabled) |
| 3 | **Volume Up, then Down** | Hardware key sequence via `dispatchKeyEvent` (`VolumeSequenceDetector`) | `Volume Up` followed by `Volume Down` within `2500 ms` | Latches; suppresses volume slider only while unverified |
| 4 | **Face North** | Magnetic north via `TYPE_ROTATION_VECTOR` (with fallbacks to `TYPE_GEOMAGNETIC_ROTATION_VECTOR`, then accelerometer + magnetometer) | Within `±15°` of magnetic north (`345°–15°`) held for `600 ms` | Latches; supports flat & upright posture with no location permission |
| 5 | **Show a target color** | Rear camera (`CameraX` RGBA_8888) sampling a centered `20% × 20%` ROI in HSV | `>= 60%` matching pixels for 5 consecutive frames & `500 ms` (default: `BLUE`) | Latches; auto-switches to front camera if smile is not yet verified |

### Additional UX & Security Details
* **Single active camera:** Switches cleanly between front (smile) and rear (color) cameras by unbinding before rebinding (`unbindAll()`), avoiding `ConcurrentCamera` hardware limitations.
* **Automatic reset on exit:** Leaving or backgrounding the app (`onStop()`), tapping **Reset**, or tapping **Logout & Reset** clears all five verifications, wipes the password field, and resets detectors back to `0/5`. Screen rotation (`isChangingConfigurations`) preserves progress and typed input.
* **Actionable login button:** The **Login** button looks disabled until `5/5`, but remains tappable so an early tap lists missing conditions and highlights unverified rows.
* **Forced LTR English UI:** Minimal flat layout locked to `android:layoutDirection="ltr"` so labels, icons, and counters (`0/5`, `0/2`) stay aligned even on RTL devices.
* **Graceful permission handling:** Denying camera access never crashes the app; permanently denied permissions display a **Settings** shortcut directly in the affected indicator row.

---

## Tech Stack & Dependencies

* **Language:** Kotlin (JVM Target `17`)
* **UI:** XML Views, ViewBinding, `AppCompatActivity`, Material Components, Edge-to-Edge (`ViewCompat.setOnApplyWindowInsetsListener`)
* **SDK Versions:** `minSdk = 26` | `compileSdk = 36` | `targetSdk = 36`
* **Libraries:**
  * `com.google.mlkit:face-detection:16.1.7`
  * `androidx.camera:camera-core:1.6.2`
  * `androidx.camera:camera-camera2:1.6.2`
  * `androidx.camera:camera-lifecycle:1.6.2`
  * `androidx.camera:camera-view:1.6.2`
  * `androidx.core:core-ktx:1.17.0` (pinned in `gradle/libs.versions.toml` for `compileSdk = 36` compatibility)
* **Offline:** No backend, no Firebase, no internet or location permissions required.

---

## Permissions

Declared in `app/src/main/AndroidManifest.xml`:
* `android.permission.CAMERA` — smile and color detection via CameraX
* `android.permission.VIBRATE` — subtle haptic feedback on condition verification
* `<uses-feature android:name="android.hardware.camera" android:required="false" />` — prevents blocking installation on camera-less environments

---

## Project Structure

```text
app/src/main/java/com/example/ex1_10234/
├── LoginState.kt              # Holds 5 verification flags, row status messages, camera mode, and allConditionsMet
├── BatteryHelper.kt           # Reads battery percentage and listens for live changes
├── SmileAnalyzer.kt           # CameraX analyzer using ML Kit Face Detection for smile verification
├── ColorAnalyzer.kt           # CameraX RGBA_8888 analyzer sampling center ROI in HSV
├── VolumeSequenceDetector.kt  # Testable state machine for Volume Up -> Volume Down sequence
├── CompassNorthDetector.kt    # Magnetic north detector + pure CompassHeadingTracker (vector smoothing & hold)
├── MainActivity.kt            # Login screen, runtime permissions, camera switching, key events, reset-on-exit
└── SuccessActivity.kt         # Approval screen with Logout & Reset and background-return redirect

app/src/main/res/layout/
├── activity_main.xml          # Main login screen (camera preview, password field, 5 condition rows, login button)
├── activity_success.xml       # Login approved screen
└── item_condition.xml         # Reusable row layout shared by all 5 conditions

app/src/test/java/com/example/ex1_10234/
├── VolumeSequenceDetectorTest.kt
└── CompassHeadingTrackerTest.kt
```

---

## Configuration Constants

Common tweaks can be made directly at the top of their respective files:
* **Target color (`ColorAnalyzer.kt`):** Change `ACTIVE_TARGET_COLOR` (default: `TargetColor.BLUE`; supports `BLUE`, `GREEN`, `RED`, `YELLOW`).
* **Debug battery hint (`BatteryHelper.kt`):** Set `SHOW_BATTERY_HINT_FOR_DEBUG = true` to reveal the current battery value during testing (default: `false`).
* **Volume sequence timeout (`VolumeSequenceDetector.kt`):** `MAX_SEQUENCE_GAP_MS = 2500L`.
* **Compass calibration (`CompassNorthDetector.kt`):** `NORTH_TOLERANCE_DEG = 15f`, `HOLD_DURATION_MS = 600L`, `SMOOTHING_ALPHA = 0.2f`.

---

## Getting Started

1. Clone the repository:
   ```bash
   git clone <repository-url>
   cd EX1_10234
   ```
2. Open the project in **Android Studio** and let Gradle sync.
3. Connect a physical Android device (API 26+) with USB debugging enabled and press **Run**.

### Running Unit Tests & Lint

```bash
./gradlew test
./gradlew lint
```

---

## Testing on a Physical Device

A real Android device is strongly recommended — emulators typically lack reliable magnetic/rotation sensors and live front/rear cameras.

* **Smile:** Keep your face well-lit inside the front camera preview and smile steadily for ~0.4 seconds.
* **Battery password:** Enter any text containing the phone's exact current battery percentage. Delete a digit or wait for the level to drop to verify live re-evaluation.
* **Volume sequence:** Press **Volume Up**, then **Volume Down** within 2.5 seconds. While unverified, the system volume bar is suppressed; once verified, normal volume behavior resumes.
* **Compass (North):** Rotate the device toward magnetic north (`345°–15°`) and hold briefly. If readings feel inaccurate indoors near metal or electronics, move the phone in a figure-8 motion to calibrate the magnetometer.
* **Color:** Hold a solid **blue** object (phone case, notebook, or screen) filling the center square under normal lighting.
* **Reset on exit:** Press Home or switch away from the app, then return — progress and the password should reset to `0/5`.
