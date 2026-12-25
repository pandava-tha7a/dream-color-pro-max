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

    private lateinit var rightContainer: LinearLayout
    private var overlayView: FaceOverlayView? = null
    private var accessibilityAutoPrompted = false
    private var currentPage = "home"

    private var pauseBtn: Button? = null
    private var scoreTv: TextView? = null
    private var flagTv: TextView? = null
    private var actionTv: TextView? = null
    private var modelTv: TextView? = null
    private val calibRows = mutableMapOf<String, TextView>()
    private var lastUiAt = 0L
    private var lastFlagKey = ""
    private var lastActionShown: String? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.CAMERA] == true) startCameraService()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startListenerServiceIfNeeded()
        if (hasCameraPermission()) startCameraService() else requestNeededPermissions()
        buildMainLayout()
        showPage("home")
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
        overlayView?.setCountdown(null, null)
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

    private fun makeButton(label: String, bg: Int, fg: Int = Color.parseColor("#0A1128"), onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 15f
            isAllCaps = false
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(fg)
            background = GradientDrawable().apply {
                setColor(bg)
                cornerRadius = dp(14).toFloat()
            }
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)).apply {
                bottomMargin = dp(10)
            }
        }

    private fun buildMainLayout() {
        val root = LinearLayout(this).apply {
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
        leftPane.addView(TextView(this).apply {
            text = "Doom Scroller Pro Max"
            textSize = 11f
            setTextColor(Color.parseColor("#8FA3C4"))
            setPadding(dp(4), dp(4), dp(4), 0)
        })

        rightContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        root.addView(leftPane)
        root.addView(rightContainer)
        setContentView(root)
    }

    private fun showPage(page: String) {
        currentPage = page
        pauseBtn = null
        scoreTv = null
        flagTv = null
        actionTv = null
        modelTv = null
        calibRows.clear()
        lastFlagKey = ""
        lastActionShown = null
        overlayView?.setCountdown(null, null)
        rightContainer.removeAllViews()

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44))
        }
        if (page != "home") {
            header.addView(Button(this).apply {
                text = "← Back"
                textSize = 12f
                isAllCaps = false
                setTextColor(Color.parseColor("#0A1128"))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#6BB8FF"))
                    cornerRadius = dp(8).toFloat()
                }
                setOnClickListener { showPage("home") }
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply {
                    marginEnd = dp(10)
                }
            })
        }
        header.addView(TextView(this).apply {
            text = when (page) {
                "calib" -> "Calibration Zone"
                "test" -> "Test Zone"
                else -> "Doom Scroller Pro Max"
            }
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#EAF2FF"))
        })
        rightContainer.addView(header)

        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        when (page) {
            "home" -> buildHome(content)
            "calib" -> buildCalib(content)
            else -> buildTest(content)
        }
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(content)
        }
        rightContainer.addView(scroll)
        refreshPauseUi()
    }

    private fun togglePause() {
        engine.setPaused(!engine.paused)
        refreshPauseUi()
    }

    private fun refreshPauseUi() {
        val btn = pauseBtn ?: return
        if (engine.paused) {
            btn.text = "▶  RESUME GESTURES   (paused)"
            btn.background = GradientDrawable().apply {
                setColor(Color.parseColor("#FFB454"))
                cornerRadius = dp(14).toFloat()
            }
        } else {
            btn.text = "⏸  PAUSE GESTURES   (running)"
            btn.background = GradientDrawable().apply {
                setColor(Color.parseColor("#3DDC97"))
                cornerRadius = dp(14).toFloat()
            }
        }
    }

    private fun buildHome(parent: LinearLayout) {
        parent.addView(TextView(this).apply {
            text = "Expression on your face,\nactions on your screen"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#6BB8FF"))
            setLineSpacing(4f, 1f)
            setPadding(dp(4), dp(4), dp(4), dp(12))
        })
        pauseBtn = makeButton("", Color.parseColor("#3DDC97")) { togglePause() }
        parent.addView(pauseBtn)
        parent.addView(makeButton("Calibration Zone", Color.parseColor("#6BB8FF")) { showPage("calib") })
        parent.addView(makeButton("Test Zone", Color.parseColor("#8FA3C4")) { showPage("test") })

        parent.addView(cardBulletsView())

        parent.addView(TextView(this).apply {
            text = "ACTIONS (AUTO)"
            textSize = 11f
            setTextColor(Color.parseColor("#8FA3C4"))
            setPadding(dp(4), dp(10), dp(4), dp(4))
        })
        addToggle(parent, "Short-form scrolling (Shorts / Reels)", engine.scrollEnabled) {
            engine.scrollEnabled = it
            engine.savePrefs()
        }
        addToggle(parent, "Long-form ±10s seek (video)", engine.seekEnabled) {
            engine.seekEnabled = it
            engine.savePrefs()
        }
        parent.addView(TextView(this).apply {
            text = "YouTube ad Skip is always automatic."
            textSize = 11f
            setTextColor(Color.parseColor("#6BB8FF"))
            setPadding(dp(4), dp(6), dp(4), dp(8))
        })
    }

    private fun cardBulletsView(): TextView = TextView(this).apply {
        text = "• Eyebrow up → next Short, or +10s on a video\n" +
            "• Mouth pucker → previous Short, or −10s on a video\n" +
            "• Calibrate once, then check the live numbers in Test\n" +
            "• Ads are skipped automatically on YouTube\n" +
            "• Pause anytime with the big button"
        textSize = 12.5f
        setTextColor(Color.parseColor("#8FA3C4"))
        setLineSpacing(4f, 1f)
        background = cardBg()
        setPadding(dp(12), dp(10), dp(12), dp(10))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        }
    }

    private fun buildCalib(parent: LinearLayout) {
        val steps = listOf(
            Triple("neutral", "1. Neutral face") { engine.calibUpdatedNeutral },
            Triple("brow", "2. Eyebrow up") { engine.calibUpdatedBrow },
            Triple("pucker", "3. Mouth pucker") { engine.calibUpdatedPucker }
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
                textSize = 13f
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
                    tv.text = "$title\nStarting…"
                }
            }
            calibRows[key] = tv
            row.addView(tv)
            row.addView(btn)
            parent.addView(row)
        }
        parent.addView(TextView(this).apply {
            text = "Press Calibrate, then the camera shows 3-2-1. Do the gesture minimally during the countdown. " +
                "Do Neutral first."
            textSize = 11f
            setTextColor(Color.parseColor("#8FA3C4"))
            setPadding(dp(4), dp(8), dp(4), dp(8))
        })
    }

    private fun buildTest(parent: LinearLayout) {
        scoreTv = TextView(this).apply {
            text = "Waiting for face…"
            textSize = 13f
            setTextColor(Color.parseColor("#8FA3C4"))
            setLineSpacing(3f, 1f)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        flagTv = TextView(this).apply {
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
        modelTv = TextView(this).apply {
            text = "Model: ${if (engine.modelReady) "ready" else engine.modelStatusText}"
            textSize = 11f
            setTextColor(if (engine.modelReady) Color.parseColor("#3DDC97") else Color.parseColor("#FFB454"))
            setPadding(dp(4), dp(2), dp(4), dp(8))
        }
        pauseBtn = makeButton("", Color.parseColor("#3DDC97")) { togglePause() }
        parent.addView(scoreTv)
        parent.addView(flagTv)
        parent.addView(actionTv)
        parent.addView(modelTv)
        parent.addView(pauseBtn)
    }

    private fun addToggle(parent: LinearLayout, label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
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
        val btn = Button(this).apply { isAllCaps = false }
        fun paint() {
            btn.text = if (isOn) "ON" else "OFF"
            btn.setTextColor(if (isOn) Color.parseColor("#0A1128") else Color.parseColor("#8FA3C4"))
            btn.background = GradientDrawable().apply {
                setColor(if (isOn) Color.parseColor("#3DDC97") else Color.parseColor("#182A4A"))
                cornerRadius = dp(8).toFloat()
            }
        }
        paint()
        btn.setOnClickListener {
            isOn = !isOn
            paint()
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
            if (currentPage != "test") return@runOnUiThread

            val flags = mutableListOf<String>()
            if (snapshot.browOn) flags.add("EYEBROW LIFTED")
            if (snapshot.puckerOn) flags.add("PUCKER DETECTED")
            val flagKey = flags.joinToString("|") + "|" + snapshot.suppressed
            val action = snapshot.lastActionText
            val now = SystemClock.uptimeMillis()
            if (now - lastUiAt < 120L && flagKey == lastFlagKey && action == lastActionShown) return@runOnUiThread
            lastUiAt = now
            lastFlagKey = flagKey
            lastActionShown = action

            if (snapshot.faceDetected) {
                val note = snapshot.suppressed?.let { "  (ignored: $it)" } ?: ""
                scoreTv?.text = "Eyebrow %.2f / thr %.2f\nPucker %.2f / thr %.2f%s".format(
                    snapshot.browScore, snapshot.browThreshold,
                    snapshot.puckerScore, snapshot.puckerThreshold, note
                )
                flagTv?.text = if (flags.isEmpty()) "FLAGGED: none" else "FLAGGED: ${flags.joinToString(" · ")}"
                flagTv?.setTextColor(
                    if (flags.isNotEmpty()) Color.parseColor("#3DDC97") else Color.parseColor("#8FA3C4")
                )
            } else {
                scoreTv?.text = "No face detected — adjust angle or lighting"
            }
            actionTv?.text = "Last action: ${action ?: "—"}"
        }
    }

    override fun onModelStatus(status: String, isError: Boolean) {
        runOnUiThread {
            modelTv?.text = "Model: $status"
            modelTv?.setTextColor(if (isError) Color.parseColor("#FF6B6B") else Color.parseColor("#3DDC97"))
        }
    }

    override fun onCalibrationTick(step: String, big: String, small: String) {
        runOnUiThread { overlayView?.setCountdown(big, small) }
    }

    override fun onCalibrationDone(step: String, stamp: String, threshold: Float) {
        runOnUiThread {
            overlayView?.setCountdown(null, null)
            val tv = calibRows[step] ?: return@runOnUiThread
            val title = when (step) {
                "neutral" -> "1. Neutral face"
                "brow" -> "2. Eyebrow up"
                else -> "3. Mouth pucker"
            }
            val extra = if (threshold > 0f) " · thr %.2f".format(threshold) else ""
            tv.text = "$title\nDone · $stamp$extra"
        }
    }
}