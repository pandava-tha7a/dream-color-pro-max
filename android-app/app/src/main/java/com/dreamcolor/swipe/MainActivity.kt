package com.dreamcolor.swipe

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity(), GestureEngine.Listener {
    private val engine: GestureEngine by lazy { GestureHub.engine(applicationContext) }

    private lateinit var rootContainer: LinearLayout
    private var previewView: PreviewView? = null
    private var overlayView: FaceOverlayView? = null
    private var accessibilityAutoPrompted = false
    private var currentTab = "test"

    private var liveStatusTv: TextView? = null
    private var flaggedTv: TextView? = null
    private var actionTv: TextView? = null
    private var modelStatusTv: TextView? = null
    private var flagUntil = 0L

    private val calibRows = mutableMapOf<String, TextView>()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.CAMERA] == true) {
            startCameraService()
            GestureHub.setPreview(previewView)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startListenerServiceIfNeeded()
        if (hasCameraPermission()) startCameraService() else requestNeededPermissions()
        buildMainLayout()
        showTab("test")
    }

    override fun onStart() {
        super.onStart()
        engine.listener = this
        GestureHub.setPreview(previewView)
    }

    override fun onResume() {
        super.onResume()
        checkAccessibilityAuto()
    }

    override fun onStop() {
        engine.listener = null
        GestureHub.setPreview(null)
        super.onStop()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun cardBg(color: Int = Color.parseColor("#13203B"), radius: Float = 14f): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius * resources.displayMetrics.density
            setStroke(dp(1), Color.parseColor("#243B66"))
        }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun requestNeededPermissions() {
        val perms = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    private fun startCameraService() {
        ContextCompat.startForegroundService(this, Intent(this, CameraGestureService::class.java))
    }

    private fun startListenerServiceIfNeeded() {
        ContextCompat.startForegroundService(this, Intent(this, SwipeServerService::class.java))
    }

    private fun isAccessibilityEnabled(): Boolean {
        val expected = "$packageName/${SwipeAccessibilityService::class.java.name}"
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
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
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
    }

    private fun makeTabButton(label: String, active: Boolean, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 12f
            isAllCaps = false
            setTextColor(if (active) Color.parseColor("#0A1128") else Color.parseColor("#EAF2FF"))
            background = GradientDrawable().apply {
                setColor(if (active) Color.parseColor("#6BB8FF") else Color.parseColor("#13203B"))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.parseColor("#243B66"))
            }
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                marginEnd = dp(6)
            }
        }

    private fun buildMainLayout() {
        rootContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#0A1128"))
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }

        // LEFT PANE: big camera preview (4:3 letterboxed, uncropped)
        val leftPane = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.35f).apply {
                marginEnd = dp(10)
            }
        }
        val camFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            background = cardBg(Color.parseColor("#050914"), 14f)
        }
        val pv = PreviewView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            scaleType = PreviewView.ScaleType.FIT_CENTER
        }
        val ov = FaceOverlayView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        camFrame.addView(pv)
        camFrame.addView(ov)
        previewView = pv
        overlayView = ov
        leftPane.addView(camFrame)

        val leftBottom = TextView(this).apply {
            text = "Doom Scroller Pro Max · Expression to action on your screen"
            textSize = 11f
            setTextColor(Color.parseColor("#8FA3C4"))
            setPadding(dp(4), dp(4), dp(4), 0)
        }
        leftPane.addView(leftBottom)

        // RIGHT PANE: scrollable controls
        val rightPane = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)).apply {
                bottomMargin = dp(8)
            }
        }
        tabRow.addView(makeTabButton("Calibration", currentTab == "calib") { showTab("calib") })
        tabRow.addView(makeTabButton("Test", currentTab == "test") { showTab("test") })
        rightPane.addView(tabRow)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        buildTestPanel(content)
        rightPane.addView(scroll)

        // We'll fill scroll content dynamically in showTab; store scroll & content via tags
        scroll.tag = "rightScroll"
        content.tag = "rightContent"
        scroll.addView(content)

        rootContainer.addView(leftPane)
        rootContainer.addView(rightPane)
        setContentView(rootContainer)

        if (hasCameraPermission()) GestureHub.setPreview(previewView)
    }

    private fun rightContent(): LinearLayout? =
        rootContainer.findViewWithTag<ScrollView>("rightScroll")?.findViewWithTag("rightContent")

    private fun showTab(tab: String) {
        currentTab = tab
        // update tab row buttons text/colors via re-build? simplest: rebuild right scroll content
        val scroll = rootContainer.findViewWithTag<ScrollView>("rightScroll") ?: return
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (tab == "calib") buildCalibPanel(content) else buildTestPanel(content)
        scroll.removeAllViews()
        scroll.addView(content)
    }

    private fun buildTestPanel(parent: LinearLayout) {
        liveStatusTv = TextView(this).apply {
            text = "Waiting for face..."
            textSize = 12f
            setTextColor(Color.parseColor("#8FA3C4"))
            setLineSpacing(2f, 1f)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        flaggedTv = TextView(this).apply {
            text = "FLAGGED: none"
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#6BB8FF"))
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }
        actionTv = TextView(this).apply {
            text = "Last action: —"
            textSize = 14f
            setTextColor(Color.parseColor("#3DDC97"))
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        modelStatusTv = TextView(this).apply {
            text = "Model: ${if (engine.modelReady) "ready" else engine.modelStatusText}"
            textSize = 11f
            setTextColor(if (engine.modelReady) Color.parseColor("#3DDC97") else Color.parseColor("#FFB454"))
            setPadding(dp(4), dp(2), dp(4), dp(6))
        }
        parent.addView(liveStatusTv)
        parent.addView(flaggedTv)
        parent.addView(actionTv)
        parent.addView(modelStatusTv)
        addModeAndGates(parent)
    }

    private fun buildCalibPanel(parent: LinearLayout) {
        calibRows.clear()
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
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(6)
                }
            }
            val tv = TextView(this).apply {
                text = "$title\n${statusGetter()}"
                textSize = 12.5f
                setTextColor(Color.parseColor("#EAF2FF"))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val btn = Button(this).apply {
                text = "Calibrate"
                isAllCaps = false
                textSize = 11f
                setTextColor(Color.parseColor("#0A1128"))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#6BB8FF"))
                    cornerRadius = dp(8).toFloat()
                }
                setOnClickListener {
                    engine.startCalibrationStep(key, 2000L)
                    tv.text = "$title\nStarting..."
                }
            }
            calibRows[key] = tv
            row.addView(tv)
            row.addView(btn)
            parent.addView(row)
        }
        addModeAndGates(parent)
    }

    private fun addModeAndGates(parent: LinearLayout) {
        val header = TextView(this).apply {
            text = "GESTURE → ACTION (OR-GATES)"
            textSize = 11f
            setTextColor(Color.parseColor("#8FA3C4"))
            setPadding(dp(4), dp(8), dp(4), dp(4))
        }
        parent.addView(header)

        fun addToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(5), dp(6), dp(5))
            }
            val tv = TextView(this).apply {
                text = label
                textSize = 13f
                setTextColor(Color.parseColor("#EAF2FF"))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            var isOn = checked
            val btn = Button(this).apply {
                text = if (isOn) "ON" else "OFF"
                isAllCaps = false
                setTextColor(if (isOn) Color.parseColor("#0A1128") else Color.parseColor("#8FA3C4"))
                background = GradientDrawable().apply {
                    setColor(if (isOn) Color.parseColor("#3DDC97") else Color.parseColor("#182A4A"))
                    cornerRadius = dp(8).toFloat()
                }
            }
            btn.setOnClickListener {
                isOn = !isOn
                btn.text = if (isOn) "ON" else "OFF"
                btn.setTextColor(if (isOn) Color.parseColor("#0A1128") else Color.parseColor("#8FA3C4"))
                btn.background = GradientDrawable().apply {
                    setColor(if (isOn) Color.parseColor("#3DDC97") else Color.parseColor("#182A4A"))
                    cornerRadius = dp(8).toFloat()
                }
                onChange(isOn)
            }
            row.addView(tv)
            row.addView(btn)
            parent.addView(row)
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg(Color.parseColor("#13203B"), 10f)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        addToggleTo(box, "Forward: Eyebrow Up", engine.forwardBrow) { engine.forwardBrow = it; engine.savePrefs() }
        addToggleTo(box, "Forward: Gaze Right", engine.forwardGazeRight) { engine.forwardGazeRight = it; engine.savePrefs() }
        addToggleTo(box, "Backward: Mouth Pucker", engine.backwardPucker) { engine.backwardPucker = it; engine.savePrefs() }
        addToggleTo(box, "Backward: Gaze Left", engine.backwardGazeLeft) { engine.backwardGazeLeft = it; engine.savePrefs() }
        parent.addView(box)

        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(4))
        }
        modeRow.addView(makeTabButton("S · Short", engine.contentMode == "short") {
            engine.contentMode = "short"; engine.savePrefs(); showTab(currentTab)
        })
        modeRow.addView(makeTabButton("L · Long", engine.contentMode == "long") {
            engine.contentMode = "long"; engine.savePrefs(); showTab(currentTab)
        })
        modeRow.addView(makeTabButton("A · Ad: ${if (engine.adMode) "ON" else "OFF"}", engine.adMode) {
            engine.adMode = !engine.adMode; engine.savePrefs(); showTab(currentTab)
        })
        parent.addView(modeRow)
    }

    private fun addToggleTo(parent: LinearLayout, label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(5), dp(6), dp(5))
        }
        val tv = TextView(this).apply {
            text = label
            textSize = 13f
            setTextColor(Color.parseColor("#EAF2FF"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        var isOn = checked
        val btn = Button(this).apply {
            text = if (isOn) "ON" else "OFF"
            isAllCaps = false
            setTextColor(if (isOn) Color.parseColor("#0A1128") else Color.parseColor("#8FA3C4"))
            background = GradientDrawable().apply {
                setColor(if (isOn) Color.parseColor("#3DDC97") else Color.parseColor("#182A4A"))
                cornerRadius = dp(8).toFloat()
            }
        }
        btn.setOnClickListener {
            isOn = !isOn
            btn.text = if (isOn) "ON" else "OFF"
            btn.setTextColor(if (isOn) Color.parseColor("#0A1128") else Color.parseColor("#8FA3C4"))
            btn.background = GradientDrawable().apply {
                setColor(if (isOn) Color.parseColor("#3DDC97") else Color.parseColor("#182A4A"))
                cornerRadius = dp(8).toFloat()
            }
            onChange(isOn)
        }
        row.addView(tv)
        row.addView(btn)
        parent.addView(row)
    }

    override fun onSnapshot(snapshot: GestureEngine.EngineSnapshot) {
        runOnUiThread {
            overlayView?.setFrame(snapshot.landmarks, snapshot.frameWidth, snapshot.frameHeight)
            if (currentTab != "test") return@runOnUiThread
            val now = System.currentTimeMillis()
            if (snapshot.browOn || snapshot.puckerOn || snapshot.gazeRightOn || snapshot.gazeLeftOn || snapshot.latchedGazeLabel != null) {
                flagUntil = now + 1200L
            }
            if (snapshot.faceDetected) {
                liveStatusTv?.text = "Brow %.2f (thr %.2f) · Pucker %.2f (thr %.2f)\nGazeR %.2f · GazeL %.2f%s".format(
                    snapshot.browRaw, snapshot.browThresholdShown,
                    snapshot.puckerRaw, snapshot.puckerThresholdShown,
                    snapshot.gazeRightRaw, snapshot.gazeLeftRaw,
                    if (snapshot.lookingDownSuppressed) " · looking down" else ""
                )
                val flags = mutableListOf<String>()
                if (snapshot.browOn || now < flagUntil && snapshot.browRaw >= snapshot.browThresholdShown) flags.add("EYEBROW LIFTED")
                if (snapshot.puckerOn) flags.add("PUCKER DETECTED")
                if (snapshot.gazeRightOn) flags.add("GAZE RIGHT")
                if (snapshot.gazeLeftOn) flags.add("GAZE LEFT")
                snapshot.latchedGazeLabel?.let { label ->
                    if (flags.none { it == label.replace(" DETECTED!", "") }) flags.add(label)
                }
                if (flags.isEmpty()) {
                    flaggedTv?.text = "FLAGGED: none"
                    flaggedTv?.setTextColor(Color.parseColor("#8FA3C4"))
                } else {
                    flaggedTv?.text = "FLAGGED: ${flags.joinToString(" · ")}"
                    flaggedTv?.setTextColor(if (snapshot.latchedGazeLabel != null) Color.parseColor("#38BDF8") else Color.parseColor("#3DDC97"))
                }
            } else {
                liveStatusTv?.text = "No face detected — adjust angle/lighting"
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

    override fun onCalibrationTick(step: String, remainingMs: Long, rawValue: Float) {
        runOnUiThread {
            val tv = calibRows[step] ?: return@runOnUiThread
            val title = when (step) {
                "neutral" -> "1. Neutral Face"
                "brow" -> "2. Eyebrow Up"
                "pucker" -> "3. Mouth Pucker"
                "gazeRight" -> "4. Gaze Right"
                else -> "5. Gaze Left"
            }
            tv.text = "$title\nCapturing %.1fs · raw %.2f".format(remainingMs / 1000f, rawValue)
        }
    }

    override fun onCalibrationDone(step: String, stamp: String, threshold: Float) {
        runOnUiThread {
            val tv = calibRows[step] ?: return@runOnUiThread
            val title = when (step) {
                "neutral" -> "1. Neutral Face"
                "brow" -> "2. Eyebrow Up"
                "pucker" -> "3. Mouth Pucker"
                "gazeRight" -> "4. Gaze Right"
                else -> "5. Gaze Left"
            }
            val extra = if (threshold > 0f) " · thr %.2f".format(threshold) else ""
            tv.text = "$title\nDone · $stamp$extra"
        }
    }
}
