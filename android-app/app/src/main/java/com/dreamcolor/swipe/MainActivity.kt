package com.dreamcolor.swipe

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

class MainActivity : ComponentActivity(), GestureEngine.Listener {
    companion object {
        private const val TAG = "DoomScrollerMain"
    }

    private lateinit var engine: GestureEngine
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private var cameraBound = false
    private var cameraStartedForZone = false
    private var cameraGeneration = 0
    private var cameraErrorShown = false
    private var accessibilityAutoPrompted = false

    private lateinit var rootContainer: LinearLayout
    private var previewView: PreviewView? = null
    private var overlayView: FaceOverlayView? = null

    // Views updated live
    private var liveStatusTv: TextView? = null
    private var flaggedTv: TextView? = null
    private var actionTv: TextView? = null
    private var modelStatusTv: TextView? = null
    private val calibrationStatusViews = mutableMapOf<String, Pair<String, TextView>>()

    private val cameraPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && cameraStartedForZone) {
            startCameraPreview()
        } else if (!granted) {
            Toast.makeText(this, "Camera permission is needed for face detection.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = GestureEngine(applicationContext)
        engine.listener = this
        startListenerServiceIfNeeded()
        showHomeScreen()
    }

    override fun onResume() {
        super.onResume()
        checkAccessibilityAuto()
        if (cameraStartedForZone && ensureCameraPermission()) startCameraPreview()
    }

    override fun onPause() {
        stopCamera()
        super.onPause()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun cardBg(color: Int = Color.parseColor("#13203B"), radius: Float = 16f): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius * resources.displayMetrics.density
            setStroke(dp(1), Color.parseColor("#243B66"))
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        val expected = "$packageName/${SwipeAccessibilityService::class.java.name}"
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val accessEnabled = Settings.Secure.getInt(contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1
        if (!accessEnabled) return false
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private fun checkAccessibilityAuto() {
        if (isAccessibilityEnabled()) {
            accessibilityAutoPrompted = false
            return
        }
        if (!accessibilityAutoPrompted) {
            accessibilityAutoPrompted = true
            AlertDialog.Builder(this)
                .setTitle("Enable gesture controls")
                .setMessage("Doom Scroller needs its Accessibility service to perform swipes, seek gestures, and YouTube ad skipping.")
                .setNegativeButton("Not now", null)
                .setPositiveButton("Open settings") { _, _ ->
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
                .show()
        }
    }

    private fun startListenerServiceIfNeeded() {
        val svcIntent = Intent(this, SwipeServerService::class.java)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            startForegroundService(svcIntent)
        } else {
            startService(svcIntent)
        }
    }

    private fun ensureCameraPermission(): Boolean {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            return true
        }
        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        return false
    }

    private fun startCameraPreview() {
        val pv = previewView ?: return
        val generation = ++cameraGeneration
        cameraErrorShown = false
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                if (generation != cameraGeneration || !cameraStartedForZone || previewView !== pv) return@addListener
                val provider = providerFuture.get()
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(pv.surfaceProvider) }
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(640, 480))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                analysis.setAnalyzer(cameraExecutor) { image ->
                    try {
                        val bmp = image.toBitmap()
                        engine.processBitmap(bmp)
                    } catch (e: Exception) {
                        showCameraError("Camera frame failed", e)
                    } finally {
                        image.close()
                    }
                }
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis)
                cameraBound = true
            } catch (e: Exception) {
                showCameraError("Unable to start the front camera", e)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun stopCamera() {
        cameraGeneration++
        if (cameraBound) {
            try {
                ProcessCameraProvider.getInstance(this).get().unbindAll()
            } catch (e: Exception) {
                Log.e(TAG, "Unable to stop the camera cleanly", e)
            }
            cameraBound = false
        }
    }

    private fun showCameraError(message: String, error: Exception) {
        Log.e(TAG, message, error)
        runOnUiThread {
            if (!cameraErrorShown) {
                cameraErrorShown = true
                Toast.makeText(this, "$message: ${error.message ?: "unknown error"}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun createHeader(motto: Boolean = true): LinearLayout {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(8))
        }
        val title = TextView(this).apply {
            text = "Doom Scroller Pro Max"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#EAF2FF"))
        }
        header.addView(title)
        if (motto) {
            val sub = TextView(this).apply {
                text = "Expression to action on your screen"
                textSize = 13f
                setTextColor(Color.parseColor("#6BB8FF"))
            }
            header.addView(sub)
        }
        return header
    }

    private fun makeTabButton(label: String, active: Boolean, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 13f
            isAllCaps = false
            setTextColor(if (active) Color.parseColor("#0A1128") else Color.parseColor("#EAF2FF"))
            background = GradientDrawable().apply {
                setColor(if (active) Color.parseColor("#6BB8FF") else Color.parseColor("#13203B"))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#243B66"))
            }
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
    }

    private fun showHomeScreen() {
        cameraStartedForZone = false
        stopCamera()
        rootContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A1128"))
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        rootContainer.addView(createHeader())

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Zone buttons
        val calibBtn = Button(this).apply {
            text = "Calibration Zone"
            textSize = 18f
            isAllCaps = false
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#0A1128"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#6BB8FF"))
                cornerRadius = dp(18).toFloat()
            }
            setOnClickListener { showCalibrationZone() }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)).apply { bottomMargin = dp(12) }
        }
        val testBtn = Button(this).apply {
            text = "Test Zone"
            textSize = 18f
            isAllCaps = false
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#0A1128"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#3DDC97"))
                cornerRadius = dp(18).toFloat()
            }
            setOnClickListener { showTestZone() }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)).apply { bottomMargin = dp(18) }
        }
        content.addView(calibBtn)
        content.addView(testBtn)

        val bullets = TextView(this).apply {
            text = "• On-device front camera detection (no laptop needed)\n" +
                "• Eyebrow up / Gaze right → Next / +10s (OR-gate)\n" +
                "• Mouth pucker / Gaze left → Back / -10s (OR-gate)\n" +
                "• Multi-bursts: x2 → ±20s, x3 → ±30s, x4 → ±40s\n" +
                "• Auto YouTube ad Skip button clicking\n" +
                "• AD ON SCREEN mode → Skip on any gesture\n" +
                "• 5-step calibration & live landmark dots"
            textSize = 13f
            setTextColor(Color.parseColor("#8FA3C4"))
            setLineSpacing(4f, 1f)
            setPadding(dp(6), dp(6), dp(6), dp(20))
        }
        content.addView(bullets)
        scroll.addView(content)
        rootContainer.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(rootContainer)
    }

    private fun createZoneTabs(current: String): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(14), dp(6), dp(14), dp(10))
        }
        row.addView(makeTabButton("Calibration Zone", current == "calib") { showCalibrationZone() })
        row.addView(makeTabButton("Test Zone", current == "test") { showTestZone() })
        return row
    }

    private fun createCameraCard(): Pair<LinearLayout, FrameLayout> {
        val frame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(240)).apply {
                bottomMargin = dp(12)
            }
            background = cardBg()
        }
        val pv = PreviewView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        val ov = FaceOverlayView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        frame.addView(pv)
        frame.addView(ov)
        previewView = pv
        overlayView = ov
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        wrapper.addView(frame)
        return wrapper to frame
    }

    private fun showCalibrationZone() {
        cameraStartedForZone = true
        calibrationStatusViews.clear()
        rootContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A1128"))
        }
        rootContainer.addView(createZoneTabs("calib"))

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(20))
        }
        val (camCard, _) = createCameraCard()
        content.addView(camCard)

        val steps = listOf(
            Triple("neutral", "1. Neutral Face", { engine.calibUpdatedNeutral }),
            Triple("brow", "2. Eyebrow Up", { engine.calibUpdatedBrow }),
            Triple("pucker", "3. Mouth Pucker", { engine.calibUpdatedPucker }),
            Triple("gazeRight", "4. Gaze Right", { engine.calibUpdatedGazeRight }),
            Triple("gazeLeft", "5. Gaze Left", { engine.calibUpdatedGazeLeft })
        )
        for ((key, title, statusGetter) in steps) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = cardBg()
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }
            }
            val tv = TextView(this).apply {
                text = "$title\n${statusGetter()}"
                textSize = 14f
                setTextColor(Color.parseColor("#EAF2FF"))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            calibrationStatusViews[key] = title to tv
            val btn = Button(this).apply {
                text = "Calibrate"
                isAllCaps = false
                textSize = 12f
                setTextColor(Color.parseColor("#0A1128"))
                background = GradientDrawable().apply { setColor(Color.parseColor("#6BB8FF")); cornerRadius = dp(10).toFloat() }
                setOnClickListener {
                    engine.startCalibrationStep(key, 2000L)
                    tv.text = "$title\nCapturing 2s..."
                    tv.postDelayed({ tv.text = "$title\n${statusGetter()}" }, 2200L)
                }
            }
            row.addView(tv)
            row.addView(btn)
            content.addView(row)
        }

        // Mapping / OR-gate section
        val mapTitle = TextView(this).apply {
            text = "GESTURE → ACTION MAPPING (OR-GATES)"
            textSize = 12f
            setTextColor(Color.parseColor("#8FA3C4"))
            setPadding(0, dp(10), 0, dp(6))
        }
        content.addView(mapTitle)

        fun addToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(6), dp(8), dp(6))
            }
            val tv = TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(Color.parseColor("#EAF2FF"))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val btn = Button(this).apply {
                text = if (checked) "ON" else "OFF"
                isAllCaps = false
                setTextColor(if (checked) Color.parseColor("#0A1128") else Color.parseColor("#8FA3C4"))
                background = GradientDrawable().apply {
                    setColor(if (checked) Color.parseColor("#3DDC97") else Color.parseColor("#182A4A"))
                    cornerRadius = dp(8).toFloat()
                }
                setOnClickListener {
                    val next = !(text == "ON")
                    text = if (next) "ON" else "OFF"
                    background = GradientDrawable().apply {
                        setColor(if (next) Color.parseColor("#3DDC97") else Color.parseColor("#182A4A"))
                        cornerRadius = dp(8).toFloat()
                    }
                    setTextColor(if (next) Color.parseColor("#0A1128") else Color.parseColor("#8FA3C4"))
                    onChange(next)
                }
            }
            row.addView(tv)
            row.addView(btn)
            return row
        }

        val mapBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        mapBox.addView(addToggle("Forward: Eyebrow Up", engine.forwardBrow) { engine.forwardBrow = it; engine.savePrefs() })
        mapBox.addView(addToggle("Forward: Gaze Right", engine.forwardGazeRight) { engine.forwardGazeRight = it; engine.savePrefs() })
        mapBox.addView(addToggle("Backward: Mouth Pucker", engine.backwardPucker) { engine.backwardPucker = it; engine.savePrefs() })
        mapBox.addView(addToggle("Backward: Gaze Left", engine.backwardGazeLeft) { engine.backwardGazeLeft = it; engine.savePrefs() })
        content.addView(mapBox)

        // Mode row
        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        val shortBtn = makeTabButton("S · Short", engine.contentMode == "short") { engine.contentMode = "short"; engine.savePrefs(); showCalibrationZone() }
        val longBtn = makeTabButton("L · Long", engine.contentMode == "long") { engine.contentMode = "long"; engine.savePrefs(); showCalibrationZone() }
        val adBtn = makeTabButton("A · Ad: ${if (engine.adMode) "ON" else "OFF"}", engine.adMode) { engine.adMode = !engine.adMode; engine.savePrefs(); showCalibrationZone() }
        modeRow.addView(shortBtn); modeRow.addView(longBtn); modeRow.addView(adBtn)
        content.addView(modeRow)

        scroll.addView(content)
        rootContainer.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(rootContainer)
        if (ensureCameraPermission()) startCameraPreview()
    }

    private fun showTestZone() {
        cameraStartedForZone = true
        rootContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A1128"))
        }
        rootContainer.addView(createZoneTabs("test"))

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(20))
        }
        val (camCard, _) = createCameraCard()
        content.addView(camCard)

        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
        }
        liveStatusTv = TextView(this).apply {
            text = "Live values: wait for face..."
            textSize = 13f
            setTextColor(Color.parseColor("#8FA3C4"))
            setLineSpacing(3f, 1f)
        }
        flaggedTv = TextView(this).apply {
            text = "FLAGGED: none"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#6BB8FF"))
            setPadding(0, dp(8), 0, dp(4))
        }
        actionTv = TextView(this).apply {
            text = "Last action: —"
            textSize = 14f
            setTextColor(Color.parseColor("#3DDC97"))
        }
        statusCard.addView(liveStatusTv)
        statusCard.addView(flaggedTv)
        statusCard.addView(actionTv)
        content.addView(statusCard)

        modelStatusTv = TextView(this).apply {
            text = "Model: ${engine.modelStatus}"
            textSize = 12f
            setTextColor(if (engine.modelStatusIsError) Color.parseColor("#FF6B6B") else Color.parseColor("#3DDC97"))
        }
        content.addView(modelStatusTv)

        scroll.addView(content)
        rootContainer.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(rootContainer)
        if (ensureCameraPermission()) startCameraPreview()
    }

    override fun onSnapshot(snapshot: GestureEngine.EngineSnapshot) {
        runOnUiThread {
            overlayView?.setLandmarks(snapshot.landmarks)
            for ((key, entry) in calibrationStatusViews) {
                val (title, statusView) = entry
                if (!statusView.text.contains("Capturing 2s...")) {
                    val status = when (key) {
                        "neutral" -> engine.calibUpdatedNeutral
                        "brow" -> engine.calibUpdatedBrow
                        "pucker" -> engine.calibUpdatedPucker
                        "gazeRight" -> engine.calibUpdatedGazeRight
                        else -> engine.calibUpdatedGazeLeft
                    }
                    statusView.text = "$title\n$status"
                }
            }
            if (snapshot.faceDetected) {
                liveStatusTv?.text = "Brow %.2f · Pucker %.2f · GazeR %.2f · GazeL %.2f%s".format(
                    snapshot.browRaw, snapshot.puckerRaw, snapshot.gazeRightRaw, snapshot.gazeLeftRaw,
                    if (snapshot.lookingDownSuppressed) "\n(Looking down — eyebrow suppressed)" else ""
                )
                val flags = mutableListOf<String>()
                if (snapshot.browOn) flags.add("EYEBROW LIFTED")
                if (snapshot.puckerOn) flags.add("PUCKER DETECTED")
                if (snapshot.gazeRightOn) flags.add("GAZE RIGHT")
                if (snapshot.gazeLeftOn) flags.add("GAZE LEFT")
                snapshot.latchedGazeLabel?.let { if (!flags.contains(it.replace(" DETECTED!", ""))) flags.add(it) }
                flaggedTv?.text = if (flags.isEmpty()) "FLAGGED: none" else "FLAGGED: ${flags.joinToString(" · ")}"
                flaggedTv?.setTextColor(
                    when {
                        snapshot.latchedGazeLabel != null -> Color.parseColor("#38BDF8")
                        flags.isNotEmpty() -> Color.parseColor("#3DDC97")
                        else -> Color.parseColor("#8FA3C4")
                    }
                )
            } else {
                liveStatusTv?.text = "No face detected — check lighting/camera"
            }
            actionTv?.text = "Last action: ${snapshot.lastActionText ?: "—"}"
        }
    }

    override fun onModelStatus(status: String, isError: Boolean) {
        runOnUiThread {
            modelStatusTv?.text = "Model: $status"
            modelStatusTv?.setTextColor(if (isError) Color.parseColor("#FF6B6B") else Color.parseColor("#3DDC97"))
        }
    }

    override fun onDestroy() {
        stopCamera()
        engine.listener = null
        engine.release()
        cameraExecutor.shutdown()
        super.onDestroy()
    }
}