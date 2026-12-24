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
    private var inZoneWithPreview = false
    private var accessibilityAutoPrompted = false

    private var liveStatusTv: TextView? = null
    private var flaggedTv: TextView? = null
    private var actionTv: TextView? = null
    private var modelStatusTv: TextView? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.CAMERA] == true) {
            startCameraService()
            if (inZoneWithPreview) GestureHub.setPreview(previewView)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startListenerServiceIfNeeded()
        if (hasCameraPermission()) startCameraService() else requestNeededPermissions()
        showHomeScreen()
    }

    override fun onStart() {
        super.onStart()
        engine.listener = this
        if (inZoneWithPreview) GestureHub.setPreview(previewView)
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

    private fun cardBg(color: Int = Color.parseColor("#13203B"), radius: Float = 16f): GradientDrawable =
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

    private fun ensureCameraPermission(): Boolean {
        if (hasCameraPermission()) {
            startCameraService()
            return true
        }
        requestNeededPermissions()
        return false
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

    private fun createHeader(): LinearLayout {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(8))
        }
        header.addView(TextView(this).apply {
            text = "Doom Scroller Pro Max"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#EAF2FF"))
        })
        header.addView(TextView(this).apply {
            text = "Expression to action on your screen"
            textSize = 13f
            setTextColor(Color.parseColor("#6BB8FF"))
        })
        return header
    }

    private fun showHomeScreen() {
        inZoneWithPreview = false
        GestureHub.setPreview(null)
        rootContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A1128"))
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        rootContainer.addView(createHeader())

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        content.addView(Button(this).apply {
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
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)).apply {
                bottomMargin = dp(12)
            }
        })
        content.addView(Button(this).apply {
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
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)).apply {
                bottomMargin = dp(18)
            }
        })
        content.addView(TextView(this).apply {
            text = "• Front camera runs in the background, so YouTube and Instagram stay controllable\n" +
                "• Eyebrow up / Gaze right → Next / +10s (OR-gate)\n" +
                "• Mouth pucker / Gaze left → Back / -10s (OR-gate)\n" +
                "• Multi-bursts: x2 → ±20s, x3 → ±30s, x4 → ±40s\n" +
                "• Auto YouTube ad Skip button clicking\n" +
                "• AD ON SCREEN mode → Skip on any gesture"
            textSize = 13f
            setTextColor(Color.parseColor("#8FA3C4"))
            setLineSpacing(4f, 1f)
            setPadding(dp(6), dp(6), dp(6), dp(20))
        })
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

    private fun createCameraCard(): LinearLayout {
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
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(frame)
        }
    }

    private fun showCalibrationZone() {
        inZoneWithPreview = true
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
        content.addView(createCameraCard())

        val steps = listOf(
            Triple("neutral", "1. Neutral Face") { engine.calibUpdatedNeutral },
            Triple("brow", "2. Eyebrow Up") { engine.calibUpdatedBrow },
            Triple("pucker", "3. Mouth Pucker") { engine.calibUpdatedPucker },
            Triple("gazeRight", "4. Gaze Right") { engine.calibUpdatedGazeRight },
            Triple("gazeLeft", "5. Gaze Left") { engine.calibUpdatedGazeLeft }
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
            val btn = Button(this).apply {
                text = "Calibrate"
                isAllCaps = false
                textSize = 12f
                setTextColor(Color.parseColor("#0A1128"))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#6BB8FF"))
                    cornerRadius = dp(10).toFloat()
                }
                setOnClickListener {
                    engine.startCalibrationStep(key, 2000L)
                    tv.text = "$title\nCapturing 2s..."
                }
            }
            row.addView(tv)
            row.addView(btn)
            content.addView(row)
        }

        content.addView(TextView(this).apply {
            text = "GESTURE → ACTION MAPPING (OR-GATES)"
            textSize = 12f
            setTextColor(Color.parseColor("#8FA3C4"))
            setPadding(0, dp(10), 0, dp(6))
        })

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

        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        modeRow.addView(makeTabButton("S · Short", engine.contentMode == "short") {
            engine.contentMode = "short"; engine.savePrefs(); showCalibrationZone()
        })
        modeRow.addView(makeTabButton("L · Long", engine.contentMode == "long") {
            engine.contentMode = "long"; engine.savePrefs(); showCalibrationZone()
        })
        modeRow.addView(makeTabButton("A · Ad: ${if (engine.adMode) "ON" else "OFF"}", engine.adMode) {
            engine.adMode = !engine.adMode; engine.savePrefs(); showCalibrationZone()
        })
        content.addView(modeRow)

        scroll.addView(content)
        rootContainer.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(rootContainer)
        if (ensureCameraPermission()) GestureHub.setPreview(previewView)
    }

    private fun showTestZone() {
        inZoneWithPreview = true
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
        content.addView(createCameraCard())

        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        liveStatusTv = TextView(this).apply {
            text = "Live values: waiting for face..."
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
            text = "Model: loading..."
            textSize = 12f
            setTextColor(Color.parseColor("#8FA3C4"))
        }
        content.addView(modelStatusTv)

        scroll.addView(content)
        rootContainer.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(rootContainer)
        if (ensureCameraPermission()) GestureHub.setPreview(previewView)
    }

    override fun onSnapshot(snapshot: GestureEngine.EngineSnapshot) {
        runOnUiThread {
            overlayView?.setFrame(snapshot.landmarks, snapshot.frameWidth, snapshot.frameHeight)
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
                snapshot.latchedGazeLabel?.let { label ->
                    if (flags.none { it == label.replace(" DETECTED!", "") }) flags.add(label)
                }
                flaggedTv?.text = if (flags.isEmpty()) "FLAGGED: none" else "FLAGGED: ${flags.joinToString(" · ")}"
                flaggedTv?.setTextColor(
                    when {
                        snapshot.latchedGazeLabel != null -> Color.parseColor("#38BDF8")
                        flags.isNotEmpty() -> Color.parseColor("#3DDC97")
                        else -> Color.parseColor("#8FA3C4")
                    }
                )
            } else {
                liveStatusTv?.text = "No face detected — check lighting and camera"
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
}
