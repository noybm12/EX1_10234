package com.example.ex1_10234

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.ColorRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.os.BundleCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import com.example.ex1_10234.databinding.ActivityMainBinding
import com.example.ex1_10234.databinding.ItemConditionBinding
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Login screen: wires the camera analyzers, sensors, battery helper and volume-key detector to
 * [LoginState] and renders it. Detection logic lives in the helper classes.
 */
class MainActivity : AppCompatActivity(), CompassNorthDetector.Listener {

    private lateinit var binding: ActivityMainBinding
    private lateinit var state: LoginState

    private lateinit var batteryHelper: BatteryHelper
    private lateinit var compassNorthDetector: CompassNorthDetector
    private val volumeSequenceDetector = VolumeSequenceDetector()
    private lateinit var smileAnalyzer: SmileAnalyzer
    private lateinit var colorAnalyzer: ColorAnalyzer

    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private var cameraProvider: ProcessCameraProvider? = null
    private var isCameraProviderLoading = false
    private var boundCameraMode: CameraMode? = null
    @StringRes private var cameraErrorRes: Int? = null

    private var hasCameraPermission = false
    private var cameraPermissionDenied = false
    private var cameraPermanentlyDenied = false

    private var isCompassAvailable = true
    private var showMissingHighlights = false
    private var isSyncingToggle = false
    private var transientCameraHint: String? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingAutoSwitch: Runnable? = null
    private val volumeTimeoutRunnable = Runnable { onVolumeTimeoutTick() }

    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Vibrator::class.java)
        }
    }

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission(), ::onCameraPermissionResult)

    // ---- Lifecycle ----------------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyWindowInsets()

        batteryHelper = BatteryHelper(this) { evaluateBatteryCondition() }
        compassNorthDetector = CompassNorthDetector(this, this)
        smileAnalyzer = SmileAnalyzer(::onSmileResult)
        colorAnalyzer = ColorAnalyzer(ACTIVE_TARGET_COLOR, ::onColorResult)

        restoreState(savedInstanceState)
        setupStaticUi()
        setupListeners()
        syncToggle(state.cameraMode)
        evaluateBatteryCondition()

        hasCameraPermission = isGranted(Manifest.permission.CAMERA)
        if (hasCameraPermission) {
            startCamera()
        } else if (savedInstanceState == null) {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
        render()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_RESET, false)) {
            intent.removeExtra(EXTRA_RESET)
            resetAll(showToast = false)
        }
    }

    override fun onResume() {
        super.onResume()
        batteryHelper.start()
        startCompassIfNeeded()
        refreshPermissionState()
        evaluateBatteryCondition()
        render()
    }

    override fun onPause() {
        batteryHelper.stop()
        compassNorthDetector.stop()
        cancelVolumeTimeout()
        if (!state.isVolumeVerified && volumeSequenceDetector.progress > 0) {
            // A half-finished sequence can't time out while paused, so start over.
            volumeSequenceDetector.reset()
            state = state.copy(volumeProgress = 0, volumeStatus = getString(R.string.volume_idle))
        }
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putSerializable(KEY_STATE, state)
        outState.putBoolean(KEY_CAMERA_DENIED, cameraPermissionDenied)
        outState.putBoolean(KEY_CAMERA_PERMANENT, cameraPermanentlyDenied)
        outState.putBoolean(KEY_SHOW_MISSING, showMissingHighlights)
    }

    override fun onDestroy() {
        cancelVolumeTimeout()
        mainHandler.removeCallbacksAndMessages(null)
        cameraProvider?.unbindAll()
        smileAnalyzer.close()
        cameraExecutor.shutdown()
        super.onDestroy()
    }

    /**
     * Catches the volume keys before any focused view (e.g. the password field) so condition 3
     * works everywhere on the screen. While unverified the keys are consumed so the system volume
     * slider doesn't appear; once verified they behave normally again.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val isVolumeKey = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        if (!isVolumeKey || state.isVolumeVerified) return super.dispatchKeyEvent(event)

        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            onVolumeKeyPressed(isUp = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP)
        }
        return true
    }

    // ---- Setup --------------------------------------------------------------------------------

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.main) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.updatePadding(
                left = bars.left,
                top = bars.top,
                right = bars.right,
                bottom = max(bars.bottom, ime.bottom),
            )
            WindowInsetsCompat.CONSUMED
        }
    }

    private fun restoreState(savedInstanceState: Bundle?) {
        val restored = savedInstanceState?.let {
            BundleCompat.getSerializable(it, KEY_STATE, LoginState::class.java)
        }
        if (restored == null) {
            state = freshState()
            return
        }
        state = restored.copy(
            volumeProgress = if (restored.isVolumeVerified) VOLUME_STEPS else 0,
            volumeStatus = if (restored.isVolumeVerified) restored.volumeStatus else getString(R.string.volume_idle),
            northStatus = if (restored.isNorthVerified) restored.northStatus else getString(R.string.north_waiting),
        )
        if (state.isSmileVerified) smileAnalyzer.latch()
        if (state.isColorVerified) colorAnalyzer.latch()

        cameraPermissionDenied = savedInstanceState.getBoolean(KEY_CAMERA_DENIED)
        cameraPermanentlyDenied = savedInstanceState.getBoolean(KEY_CAMERA_PERMANENT)
        showMissingHighlights = savedInstanceState.getBoolean(KEY_SHOW_MISSING)
    }

    private fun freshState() = LoginState(
        smileStatus = getString(R.string.smile_idle),
        batteryStatus = getString(R.string.battery_empty),
        volumeStatus = getString(R.string.volume_idle),
        northStatus = getString(R.string.north_waiting),
        colorStatus = getString(R.string.color_idle, colorName()),
        cameraMode = CameraMode.SMILE_FRONT,
    )

    private fun setupStaticUi() {
        with(binding) {
            rowSmile.titleText.setText(R.string.cond_smile_title)
            rowBattery.titleText.setText(R.string.cond_battery_title)
            rowVolume.titleText.setText(R.string.cond_volume_title)
            rowNorth.titleText.setText(R.string.cond_north_title)
            rowColor.titleText.setText(R.string.cond_color_title)

            rowSmile.actionButton.setup(R.drawable.ic_camera, R.string.cd_camera_smile)
            rowColor.actionButton.setup(R.drawable.ic_camera, R.string.cd_camera_color)
            rowBattery.actionButton.isVisible = false
            rowVolume.actionButton.isVisible = false // Uses hardware keys, nothing to tap.
            rowNorth.actionButton.isVisible = false
            rowNorth.staticIcon.setImageResource(R.drawable.ic_compass)
            rowNorth.staticIcon.isVisible = true

            cameraContainer.clipToOutline = true
        }
    }

    private fun com.google.android.material.button.MaterialButton.setup(
        iconRes: Int,
        @StringRes descriptionRes: Int,
    ) {
        setIconResource(iconRes)
        contentDescription = getString(descriptionRes)
        isVisible = true
    }

    private fun setupListeners() {
        with(binding) {
            resetButton.setOnClickListener { resetAll(showToast = true) }

            modeToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked || isSyncingToggle) return@addOnButtonCheckedListener
                setCameraMode(
                    if (checkedId == R.id.modeSmileButton) CameraMode.SMILE_FRONT else CameraMode.COLOR_REAR
                )
            }

            passwordInput.doAfterTextChanged { evaluateBatteryCondition() }

            rowSmile.actionButton.setOnClickListener { setCameraMode(CameraMode.SMILE_FRONT) }
            rowColor.actionButton.setOnClickListener { setCameraMode(CameraMode.COLOR_REAR) }

            rowSmile.settingsButton.setOnClickListener { openAppSettings() }
            rowColor.settingsButton.setOnClickListener { openAppSettings() }

            cameraPermissionButton.setOnClickListener {
                if (cameraPermanentlyDenied) {
                    openAppSettings()
                } else {
                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                }
            }

            loginButton.setOnClickListener { onLoginClicked() }
        }
    }

    // ---- State helpers ------------------------------------------------------------------------

    private inline fun updateState(transform: (LoginState) -> LoginState) {
        val newState = transform(state)
        if (newState != state) {
            state = newState
            render()
        }
    }

    private fun colorName(): String = getString(ACTIVE_TARGET_COLOR.labelRes)

    // ---- Condition 1 & 5: camera ----------------------------------------------------------------

    private fun startCamera() {
        if (!hasCameraPermission) return
        if (cameraProvider != null) {
            bindCamera()
            return
        }
        if (isCameraProviderLoading) return
        isCameraProviderLoading = true

        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            isCameraProviderLoading = false
            if (isDestroyed) return@addListener
            cameraProvider = try {
                future.get()
            } catch (_: Exception) {
                null
            }
            if (cameraProvider == null) {
                cameraErrorRes = R.string.camera_error
                render()
            } else {
                bindCamera()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** Binds exactly one camera for [LoginState.cameraMode]; always unbinds everything first. */
    private fun bindCamera() {
        val provider = cameraProvider ?: return
        if (!hasCameraPermission) return
        val mode = state.cameraMode
        if (boundCameraMode == mode) return

        provider.unbindAll()
        boundCameraMode = null

        val selector = when (mode) {
            CameraMode.SMILE_FRONT -> CameraSelector.DEFAULT_FRONT_CAMERA
            CameraMode.COLOR_REAR -> CameraSelector.DEFAULT_BACK_CAMERA
        }
        val hasCamera = try {
            provider.hasCamera(selector)
        } catch (_: Exception) {
            false
        }
        if (!hasCamera) {
            cameraErrorRes = R.string.camera_unavailable
            render()
            return
        }

        val resolutionSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .build()

        val preview = Preview.Builder()
            .setResolutionSelector(resolutionSelector)
            .build()
            .also { it.setSurfaceProvider(binding.previewView.surfaceProvider) }

        val analysisBuilder = ImageAnalysis.Builder()
            .setResolutionSelector(resolutionSelector)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        if (mode == CameraMode.COLOR_REAR) {
            analysisBuilder.setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
        }
        val analysis = analysisBuilder.build().also {
            it.setAnalyzer(
                cameraExecutor,
                if (mode == CameraMode.SMILE_FRONT) smileAnalyzer else colorAnalyzer,
            )
        }

        try {
            provider.bindToLifecycle(this, selector, preview, analysis)
            boundCameraMode = mode
            cameraErrorRes = null
        } catch (_: Exception) {
            cameraErrorRes = R.string.camera_error
        }
        render()
    }

    private fun setCameraMode(mode: CameraMode) {
        cancelAutoSwitch()
        transientCameraHint = null
        if (state.cameraMode != mode) state = state.copy(cameraMode = mode)
        syncToggle(mode)
        bindCamera()
        render()
    }

    private fun syncToggle(mode: CameraMode) {
        val targetId = if (mode == CameraMode.SMILE_FRONT) R.id.modeSmileButton else R.id.modeColorButton
        if (binding.modeToggle.checkedButtonId == targetId) return
        isSyncingToggle = true
        binding.modeToggle.check(targetId)
        isSyncingToggle = false
    }

    private fun scheduleAutoSwitch(target: CameraMode, @StringRes hintRes: Int) {
        cancelAutoSwitch()
        transientCameraHint = getString(hintRes)
        val runnable = Runnable {
            pendingAutoSwitch = null
            setCameraMode(target)
        }
        pendingAutoSwitch = runnable
        mainHandler.postDelayed(runnable, AUTO_SWITCH_DELAY_MS)
    }

    private fun cancelAutoSwitch() {
        pendingAutoSwitch?.let(mainHandler::removeCallbacks)
        pendingAutoSwitch = null
    }

    private fun onSmileResult(result: SmileAnalyzer.Result) {
        if (isFinishing || isDestroyed || state.isSmileVerified) return
        if (state.cameraMode != CameraMode.SMILE_FRONT) return

        if (result == SmileAnalyzer.Result.VERIFIED) {
            state = state.copy(isSmileVerified = true, smileStatus = getString(R.string.smile_verified))
            haptic()
            if (!state.isColorVerified) {
                scheduleAutoSwitch(CameraMode.COLOR_REAR, R.string.camera_hint_smile_done)
            }
            render()
            return
        }

        val status = when (result) {
            SmileAnalyzer.Result.NO_FACE -> R.string.smile_no_face
            SmileAnalyzer.Result.FACE_NOT_SMILING -> R.string.smile_face
            else -> R.string.smile_holding
        }
        updateState { it.copy(smileStatus = getString(status)) }
    }

    private fun onColorResult(result: ColorAnalyzer.Result) {
        if (isFinishing || isDestroyed) return
        updateReticleSize(result.frameWidth, result.frameHeight)
        if (state.isColorVerified || state.cameraMode != CameraMode.COLOR_REAR) return

        if (result.isVerified) {
            state = state.copy(isColorVerified = true, colorStatus = getString(R.string.color_verified))
            haptic()
            if (!state.isSmileVerified) {
                scheduleAutoSwitch(CameraMode.SMILE_FRONT, R.string.camera_hint_color_done)
            }
            render()
            return
        }

        val percent = ((result.matchRatio * 100) / 5).roundToInt() * 5
        updateState { it.copy(colorStatus = getString(R.string.color_progress, colorName(), percent)) }
    }

    /** Sizes the reticle to match the analyzer's ROI under PreviewView's FILL_CENTER scaling. */
    private fun updateReticleSize(frameWidth: Int, frameHeight: Int) {
        val viewWidth = binding.previewView.width
        val viewHeight = binding.previewView.height
        if (viewWidth == 0 || viewHeight == 0 || frameWidth == 0 || frameHeight == 0) return
        val scale = max(viewWidth / frameWidth.toFloat(), viewHeight / frameHeight.toFloat())
        val side = (min(frameWidth, frameHeight) * ColorAnalyzer.ROI_FRACTION * scale).roundToInt()
        val params = binding.reticle.layoutParams
        if (params.width != side) {
            params.width = side
            params.height = side
            binding.reticle.layoutParams = params
        }
    }

    // ---- Condition 2: battery percentage in password -------------------------------------------

    private fun evaluateBatteryCondition() {
        val percent = batteryHelper.currentPercent
        val password = binding.passwordInput.text?.toString().orEmpty()
        val isValid = percent in 0..100 && password.contains(percent.toString())

        val status = when {
            percent !in 0..100 -> R.string.battery_unknown
            isValid -> R.string.battery_valid
            password.isEmpty() -> R.string.battery_empty
            else -> R.string.battery_invalid
        }
        if (BatteryHelper.SHOW_BATTERY_HINT_FOR_DEBUG) {
            binding.passwordLayout.helperText = getString(R.string.password_helper_debug, percent)
        }
        updateState { it.copy(isBatteryPasswordValid = isValid, batteryStatus = getString(status)) }
    }

    // ---- Condition 3: Volume Up -> Volume Down ------------------------------------------------

    private fun onVolumeKeyPressed(isUp: Boolean) {
        val event = if (isUp) volumeSequenceDetector.onVolumeUp() else volumeSequenceDetector.onVolumeDown()
        when (event) {
            VolumeSequenceDetector.Event.STARTED,
            VolumeSequenceDetector.Event.UP_REFRESHED -> {
                scheduleVolumeTimeout(MAX_SEQUENCE_GAP_MS)
                updateState { it.copy(volumeProgress = 1, volumeStatus = getString(R.string.volume_waiting)) }
            }

            VolumeSequenceDetector.Event.VERIFIED -> {
                cancelVolumeTimeout()
                updateState {
                    it.copy(
                        isVolumeVerified = true,
                        volumeProgress = VOLUME_STEPS,
                        volumeStatus = getString(R.string.volume_verified),
                    )
                }
            }

            VolumeSequenceDetector.Event.WRONG_ORDER,
            VolumeSequenceDetector.Event.TIMED_OUT -> {
                cancelVolumeTimeout()
                updateState { it.copy(volumeProgress = 0, volumeStatus = getString(R.string.volume_wrong_order)) }
            }

            VolumeSequenceDetector.Event.IGNORED -> return
        }
        haptic()
    }

    /** Resets row 3 to 0/2 if Volume Down never follows Volume Up in time. */
    private fun onVolumeTimeoutTick() {
        if (state.isVolumeVerified) return
        when {
            volumeSequenceDetector.checkTimeout() -> updateState {
                it.copy(volumeProgress = 0, volumeStatus = getString(R.string.volume_wrong_order))
            }
            // Handler fired a hair early: wait out the remainder.
            volumeSequenceDetector.state == VolumeSequenceDetector.State.WAITING_FOR_DOWN ->
                scheduleVolumeTimeout(volumeSequenceDetector.remainingMs() + 1)
        }
    }

    private fun scheduleVolumeTimeout(delayMs: Long) {
        mainHandler.removeCallbacks(volumeTimeoutRunnable)
        mainHandler.postDelayed(volumeTimeoutRunnable, delayMs)
    }

    private fun cancelVolumeTimeout() {
        mainHandler.removeCallbacks(volumeTimeoutRunnable)
    }

    // ---- Condition 4: face north -------------------------------------------------------------

    private fun startCompassIfNeeded() {
        if (state.isNorthVerified) return
        isCompassAvailable = compassNorthDetector.start()
    }

    override fun onCompassReading(reading: CompassHeadingTracker.Reading, needsCalibration: Boolean) {
        if (isFinishing || isDestroyed || state.isNorthVerified) return

        if (reading.phase == CompassHeadingTracker.Phase.VERIFIED) {
            compassNorthDetector.stop() // Latched: no need to keep the sensors running.
            haptic()
            updateState { it.copy(isNorthVerified = true, northStatus = getString(R.string.north_verified)) }
            return
        }

        val degrees = reading.headingDeg.roundToInt() % 360
        val base = when (reading.phase) {
            CompassHeadingTracker.Phase.HOLDING -> getString(R.string.north_holding, degrees, reading.cardinal)
            else -> getString(R.string.north_tracking, degrees, reading.cardinal)
        }
        val status = if (needsCalibration) getString(R.string.north_with_calibration, base) else base
        updateState { it.copy(northStatus = status) }
    }

    override fun onCompassUnavailable() {
        isCompassAvailable = false
        render()
    }

    // ---- Permissions ---------------------------------------------------------------------------

    private fun onCameraPermissionResult(granted: Boolean) {
        hasCameraPermission = granted
        if (granted) {
            cameraPermissionDenied = false
            cameraPermanentlyDenied = false
            startCamera()
        } else {
            cameraPermissionDenied = true
            cameraPermanentlyDenied = !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
        }
        render()
    }

    /** Picks up permissions granted from system settings while the app was in the background. */
    private fun refreshPermissionState() {
        val cameraNow = isGranted(Manifest.permission.CAMERA)
        if (cameraNow && !hasCameraPermission) {
            hasCameraPermission = true
            cameraPermissionDenied = false
            cameraPermanentlyDenied = false
            startCamera()
        } else if (!cameraNow && hasCameraPermission) {
            hasCameraPermission = false
            boundCameraMode = null
            cameraProvider?.unbindAll()
        }
    }

    private fun isGranted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun openAppSettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.settings_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    // ---- Login / reset -------------------------------------------------------------------------

    private fun onLoginClicked() {
        evaluateBatteryCondition()
        if (state.allConditionsMet) {
            showMissingHighlights = false
            render()
            startActivity(Intent(this, SuccessActivity::class.java))
        } else {
            showMissingHighlights = true
            render()
        }
    }

    private fun resetAll(showToast: Boolean) {
        cancelAutoSwitch()
        transientCameraHint = null
        cancelVolumeTimeout()
        volumeSequenceDetector.reset()
        smileAnalyzer.reset()
        colorAnalyzer.reset()
        compassNorthDetector.reset()
        showMissingHighlights = false

        state = freshState()
        binding.passwordInput.text = null
        binding.passwordInput.clearFocus()
        evaluateBatteryCondition()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) startCompassIfNeeded()
        syncToggle(CameraMode.SMILE_FRONT)
        bindCamera()
        render()

        if (showToast) Toast.makeText(this, R.string.reset_done, Toast.LENGTH_SHORT).show()
    }

    // ---- Rendering -----------------------------------------------------------------------------

    private fun render() {
        val s = state
        val cameraBlocked = !hasCameraPermission
        val cameraBlockedStatus = getString(
            if (cameraPermanentlyDenied) R.string.camera_permission_denied_forever else R.string.camera_permission_needed
        )

        // Header
        binding.counterText.text = getString(R.string.counter_format, s.verifiedCount, LoginState.TOTAL_CONDITIONS)

        // Rows
        bindRow(
            row = binding.rowSmile,
            verified = s.isSmileVerified,
            status = if (cameraBlocked && !s.isSmileVerified) cameraBlockedStatus else s.smileStatus,
            showSettings = cameraBlocked && cameraPermanentlyDenied && !s.isSmileVerified,
        )
        bindRow(binding.rowBattery, s.isBatteryPasswordValid, s.batteryStatus)

        bindRow(binding.rowVolume, s.isVolumeVerified, s.volumeStatus)

        bindRow(
            row = binding.rowNorth,
            verified = s.isNorthVerified,
            status = if (!s.isNorthVerified && !isCompassAvailable) getString(R.string.north_unavailable) else s.northStatus,
        )
        bindRow(
            row = binding.rowColor,
            verified = s.isColorVerified,
            status = if (cameraBlocked && !s.isColorVerified) cameraBlockedStatus else s.colorStatus,
            showSettings = cameraBlocked && cameraPermanentlyDenied && !s.isColorVerified,
        )

        renderCamera(s)
        renderLogin(s)
    }

    private fun bindRow(
        row: ItemConditionBinding,
        verified: Boolean,
        status: String,
        showSettings: Boolean = false,
    ) {
        val (iconRes, tintRes) = when {
            verified -> R.drawable.ic_status_verified to R.color.verified
            showMissingHighlights -> R.drawable.ic_status_missing to R.color.error
            else -> R.drawable.ic_status_pending to R.color.pending
        }
        row.statusIcon.setImageResource(iconRes)
        row.statusIcon.imageTintList = ColorStateList.valueOf(color(tintRes))
        row.statusText.text = status
        row.statusText.setTextColor(color(if (verified) R.color.verified else R.color.text_secondary))
        row.settingsButton.isVisible = showSettings
    }

    private fun renderCamera(s: LoginState) {
        val isColorMode = s.cameraMode == CameraMode.COLOR_REAR
        binding.cameraPermissionPanel.isVisible = !hasCameraPermission
        binding.cameraPermissionBody.setText(
            if (cameraPermanentlyDenied) R.string.camera_permission_body_blocked else R.string.camera_permission_body
        )
        binding.cameraPermissionButton.setText(
            if (cameraPermanentlyDenied) R.string.open_settings else R.string.grant_access
        )
        binding.reticle.isVisible = hasCameraPermission && isColorMode && cameraErrorRes == null
        binding.reticle.setBackgroundResource(
            if (s.isColorVerified) R.drawable.bg_reticle_verified else R.drawable.bg_reticle
        )

        val hint = transientCameraHint
            ?: cameraErrorRes?.let(::getString)
            ?: when {
                s.isSmileVerified && s.isColorVerified -> getString(R.string.camera_hint_all_done)
                isColorMode && s.isColorVerified -> getString(R.string.color_verified)
                isColorMode -> getString(R.string.camera_hint_color, colorName())
                s.isSmileVerified -> getString(R.string.smile_verified)
                else -> getString(R.string.camera_hint_smile)
            }
        binding.cameraHint.text = hint
        binding.cameraHint.isVisible = hasCameraPermission
    }

    private fun renderLogin(s: LoginState) {
        val ready = s.allConditionsMet
        // The button stays clickable so an early tap can explain what is missing.
        binding.loginButton.backgroundTintList =
            ColorStateList.valueOf(color(if (ready) R.color.text_primary else R.color.disabled_bg))
        binding.loginButton.setTextColor(color(if (ready) R.color.white else R.color.disabled_text))

        if (ready) showMissingHighlights = false
        val missing = buildList {
            if (!s.isSmileVerified) add(getString(R.string.missing_smile))
            if (!s.isBatteryPasswordValid) add(getString(R.string.missing_battery))
            if (!s.isVolumeVerified) add(getString(R.string.missing_volume))
            if (!s.isNorthVerified) add(getString(R.string.missing_north))
            if (!s.isColorVerified) add(getString(R.string.missing_color))
        }
        binding.loginError.isVisible = showMissingHighlights && missing.isNotEmpty()
        binding.loginError.text = getString(R.string.login_missing, missing.joinToString(", "))
    }

    // ---- Misc ----------------------------------------------------------------------------------

    private fun color(@ColorRes res: Int) = ContextCompat.getColor(this, res)

    /** Short, subtle haptic tick. */
    private fun haptic() {
        val v = vibrator
        try {
            if (v != null && v.hasVibrator()) {
                val effect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                } else {
                    VibrationEffect.createOneShot(20L, VibrationEffect.DEFAULT_AMPLITUDE)
                }
                v.vibrate(effect)
                return
            }
        } catch (_: Exception) {
            // Fall through to view haptics.
        }
        binding.root.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    companion object {
        const val EXTRA_RESET = "com.example.ex1_10234.EXTRA_RESET"

        private const val VOLUME_STEPS = 2
        private const val AUTO_SWITCH_DELAY_MS = 1200L

        private const val KEY_STATE = "login_state"
        private const val KEY_CAMERA_DENIED = "camera_denied"
        private const val KEY_CAMERA_PERMANENT = "camera_permanent"
        private const val KEY_SHOW_MISSING = "show_missing"
    }
}
