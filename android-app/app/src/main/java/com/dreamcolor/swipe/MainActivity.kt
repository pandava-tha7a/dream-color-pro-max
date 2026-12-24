package com.dreamcolor.swipe

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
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
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity(), GestureEngine.Listener {
    private val engine: GestureEngine by lazy { GestureHub.engine(applicationContext) }

    private lateinit var rootContainer: LinearLayout
    private var overlayView: FaceOverlayView? = null
    private var accessibilityAutoPrompted = false
    private var currentTab = "test"

    private var liveStatusTv: TextView? = null
    private var flaggedTv: TextView? = null
    private var actionTv: TextView? = null
    private var modelStatusTv: TextView? = null

    private val calibRows = mutableMapOf<String, TextView>()

    private var lastStatusTextAt = 0L
    private var lastFlagsKey = ""
    private var lastActionShown: String? = null
    private var lastCalibTickAt = 0L

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.CAMERA] == true) {
            startCameraService()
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
    }

    override fun onResume() {
        super.onResume()
        checkAccessibilityAuto()
    }

    override fun onStop() {
        engine.listener = null
        overlayView?.clear()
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
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply {
                marginEnd = dp(4)
            }
        }

    private fun buildMainLayout() {
        rootContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#0A1128"))
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }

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
        val ov = FaceOverlayView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        camFrame.addView(ov)
        overlayView = ov
        leftPane.addView(camFrame)

        val leftBottom = TextView(this).apply {
            text = "Doom Scroller Pro Max · Expression to action on your screen"
            textSize = 11f
            setTextColor(Color.parseColor("#8FA3C4"))
            setPadding(dp(4), dp(4), dp(4), 0)
        }
        leftPane.addView(leftBottom)

        val rightPane = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)).apply {
                bottomMargin = dp(6)
            }
        }
        tabRow.addView(makeTabButton("Calibration", currentTab == "calib") { showTab("calib") })
        tabRow.addView(makeTabButton("Test", currentTab == "test") { showTab("test") })
        rightPane.addView(tabRow)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            tag = "rightScroll"
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            tag = "rightContent"
        }
        scroll.addView(content)
        rightPane.addView(scroll)

        rootContainer.addView(leftPane)
        rootContainer.addView(rightPane)
        setContentView(rootContainer)
    }

    private fun showTab(tab: String) {
        currentTab = tab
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
                setPadding(dp(10), dp(7), dp(10), dp(7))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(5)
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
            setPadding(dp(4), dp(6), dp(4), dp(3))
        }
        parent.addView(header)

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg(Color.parseColor("#13203B"), 10f)
            setPadding(dp(4), dp(3), dp(4), dp(3))
        }
        addToggleTo(box, "Forward: Eyebrow Up", engine.forwardBrow) { engine.forwardBrow = it; engine.savePrefs() }
        addToggleTo(box, "Forward: Gaze Right", engine.forwardGazeRight) { engine.forwardGazeRight = it; engine.savePrefs() }
        addToggleTo(box, "Backward: Mouth Pucker", engine.backwardPucker) { engine.backwardPucker = it; engine.savePrefs() }
        addToggleTo(box, "Backward: Gaze Left", engine.backwardGazeLeft) { engine.backwardGazeLeft = it; engine.savePrefs() }
        parent.addView(box)

        val modeHeader = TextView(this).apply {
            text = "MODE (AUTO switches Shorts ↔ Long automatically)"
            textSize = 10.5f
            setTextColor(Color.parseColor("#8FA3C4"))
            setPadding(dp(4), dp(8), dp(4), dp(3))
        }
        parent.addView(modeHeader)

        val modeRow1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(2), 0, dp(2))
        }
        modeRow1.addView(makeTabButton("AUTO", engine.contentMode == "auto") {
            engine.contentMode = "auto"; engine.savePrefs(); showTab(currentTab)
        })
        modeRow1.addView(makeTabButton("A · Ad: ${if (engine.adMode) "ON" else "OFF"}", engine.adMode) {
            engine.adMode = !engine.adMode; engine.savePrefs(); showTab(currentTab)
        })
        parent.addView(modeRow1)

        val modeRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(2), 0, dp(4))
        }
        modeRow2.addView(makeTabButton("S · Short", engine.contentMode == "short") {
            engine.contentMode = "short"; engine.savePrefs(); showTab(currentTab)
        })
        modeRow2.addView(makeTabButton("L · Long", engine.contentMode == "long") {
            engine.contentMode = "long"; engine.savePrefs(); showTab(currentTab)
        })
        parent.addView(modeRow2)

        val modeInfo = TextView(this).apply {
            text = when (engine.contentMode) {
                "auto" -> "Auto: Shorts/Reels → swipe · Video → ±10s · no manual switching"
                "short" -> "Forced SHORT: all gestures swipe"
                else -> "Forced LONG: all gestures seek ±10s"
            }
            textSize = 10.5f
            setTextColor(Color.parseColor("#6BB8FF"))
            setPadding(dp(4), dp(2), dp(4), dp(8))
        }
        parent.addView(modeInfo)
    }

    private fun addToggleTo(parent: LinearLayout, label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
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
            val bmp = snapshot.previewBitmap
            if (bmp != null) {
                if (isFinishing || isDestroyed || overlayView == null) {
                    if (!bmp.isRecycled) bmp.recycle()
                } else {
                    overlayView?.setFrame(bmp, snapshot.landmarks, snapshot.frameWidth, snapshot.frameHeight)
                }
            }
            if (currentTab != "test") return@runOnUiThread

            val flags = mutableListOf<String>()
            if (snapshot.browOn) flags.add("EYEBROW LIFTED")
            if (snapshot.puckerOn) flags.add("PUCKER DETECTED")
            if (snapshot.gazeRightOn) flags.add("GAZE RIGHT")
            if (snapshot.gazeLeftOn) flags.add("GAZE LEFT")
            snapshot.latchedGazeLabel?.let { label ->
                if (flags.none { it == label.replace(" DETECTED!", "") }) flags.add(label)
            }
            val flagsKey = flags.joinToString("|")
            val action = snapshot.lastActionText
            val now = SystemClock.uptimeMillis()
            val needUpdate = (now - lastStatusTextAt >= 120L) ||
                (flagsKey != lastFlagsKey) ||
                (action != lastActionShown)
            if (!needUpdate) return@runOnUiThread
            lastStatusTextAt = now
            lastFlagsKey = flagsKey
            lastActionShown = action

            if (snapshot.faceDetected) {
                liveStatusTv?.text = "Brow %.2f (thr %.2f) · Pucker %.2f (thr %.2f)\nGazeR %.2f · GazeL %.2f%s%s".format(
                    snapshot.browRaw, snapshot.browThresholdShown,
                    snapshot.puckerRaw, snapshot.puckerThresholdShown,
                    snapshot.gazeRightRaw, snapshot.gazeLeftRaw,
                    if (snapshot.lookingDownSuppressed) " · looking down" else "",
                    if (snapshot.mouthWideOpenSuppressed) " · mouth open" else ""
                )
                flaggedTv?.text = if (flags.isEmpty()) "FLAGGED: none" else "FLAGGED: ${flags.joinToString(" · ")}"
                flaggedTv?.setTextColor(
                    when {
                        snapshot.latchedGazeLabel != null -> Color.parseColor("#38BDF8")
                        flags.isNotEmpty() -> Color.parseColor("#3DDC97")
                        else -> Color.parseColor("#8FA3C4")
                    }
                )
            } else {
                liveStatusTv?.text = "No face detected — adjust angle/lighting"
            }
            actionTv?.text = "Last action: ${action ?: "—"}"
        }
    }

    override fun onModelStatus(status: String, isError: Boolean) {
        runOnUiThread {
            modelStatusTv?.text = "Model: $status"
            modelStatusTv?.setTextColor(if (isError) Color.parseColor("#FF6B6B") else Color.parseColor("#3DDC97"))
        }
    }

    override fun onCalibrationTick(step: String, remainingMs: Long, rawValue: Float) {
        val now = SystemClock.uptimeMillis()
        if (now - lastCalibTickAt < 80L) return
        lastCalibTickAt = now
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
