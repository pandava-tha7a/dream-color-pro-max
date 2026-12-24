package com.dreamcolor.swipe

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

class GestureEngine(private val context: Context) {
    data class LandmarkPoint(val x: Float, val y: Float)
    data class EngineSnapshot(
        val landmarks: List<LandmarkPoint> = emptyList(),
        val browRaw: Float = 0f,
        val puckerRaw: Float = 0f,
        val gazeRightRaw: Float = 0f,
        val gazeLeftRaw: Float = 0f,
        val browOn: Boolean = false,
        val puckerOn: Boolean = false,
        val gazeRightOn: Boolean = false,
        val gazeLeftOn: Boolean = false,
        val latchedGazeLabel: String? = null,
        val lastActionText: String? = null,
        val lookingDownSuppressed: Boolean = false,
        val faceDetected: Boolean = false
    )

    interface Listener {
        fun onSnapshot(snapshot: EngineSnapshot)
        fun onModelStatus(status: String, isError: Boolean)
    }

    var listener: Listener? = null
    @Volatile var modelStatus = "Loading model..."
        private set
    @Volatile var modelStatusIsError = false
        private set

    private val prefs: SharedPreferences = context.getSharedPreferences("doom_scroller_prefs", Context.MODE_PRIVATE)
    private val workerThread = HandlerThread("FaceEngine").apply { start() }
    private val workerHandler = Handler(workerThread.looper)
    private val busy = AtomicBoolean(false)

    private var faceLandmarker: FaceLandmarker? = null
    @Volatile private var modelReady = false

    // Settings
    var browThreshold = 0.50f
    var puckerThreshold = 0.50f
    var gazeRightThreshold = 0.50f
    var gazeLeftThreshold = 0.50f
    var browMinHoldMs = 65L
    var browMaxHoldMs = 1000L
    var puckerHoldMs = 140L
    var gazeHoldMs = 550L
    var multiWindowMs = 900L
    var cooldownMs = 610L

    var baselineBrow = 0f
    var baselinePucker = 0f
    var baselineGazeRight = 0f
    var baselineGazeLeft = 0f

    var forwardBrow = true
    var forwardGazeRight = true
    var backwardPucker = true
    var backwardGazeLeft = true

    var contentMode = "long" // "short" | "long"
    var adMode = false

    var calibUpdatedNeutral: String = "Not calibrated"
    var calibUpdatedBrow: String = "Not calibrated"
    var calibUpdatedPucker: String = "Not calibrated"
    var calibUpdatedGazeRight: String = "Not calibrated"
    var calibUpdatedGazeLeft: String = "Not calibrated"

    // Calibration capture state
    @Volatile private var captureStep: String? = null // "neutral","brow","pucker","gazeRight","gazeLeft"
    @Volatile private var captureEndAt = 0L
    private var capN = 0
    private var capSum = floatArrayOf(0f, 0f, 0f, 0f)
    private var capMax = floatArrayOf(0f, 0f, 0f, 0f)
    private var capPeak = floatArrayOf(0f, 0f, 0f, 0f)

    // Runtime gesture state
    private var browActive = false
    private var browStart = 0L
    private var browOverlong = false
    private var puckerActive = false
    private var puckerStart = 0L
    private var puckerFired = false
    private var gazeRightHolding = false
    private var gazeRightStart = 0L
    private var gazeRightFired = false
    private var gazeLeftHolding = false
    private var gazeLeftStart = 0L
    private var gazeLeftFired = false

    private var forwardLatched = false
    private var forwardReleaseAt = 0L
    private var backwardLatched = false
    private var backwardReleaseAt = 0L
    private var forwardBurst = 0
    private var lastForwardTime = -999999L
    private var backwardBurst = 0
    private var lastBackwardTime = -999999L
    private var lastCommandTime = -999999L
    private var latchedGazeUntil = 0L
    private var latchedGazeText: String? = null
    private var lastActionText: String? = null

    init {
        loadPrefs()
        workerHandler.post { ensureModelLoaded() }
    }

    fun loadPrefs() {
        browThreshold = prefs.getFloat("browThreshold", 0.50f)
        puckerThreshold = prefs.getFloat("puckerThreshold", 0.50f)
        gazeRightThreshold = prefs.getFloat("gazeRightThreshold", 0.50f)
        gazeLeftThreshold = prefs.getFloat("gazeLeftThreshold", 0.50f)
        baselineBrow = prefs.getFloat("baselineBrow", 0f)
        baselinePucker = prefs.getFloat("baselinePucker", 0f)
        baselineGazeRight = prefs.getFloat("baselineGazeRight", 0f)
        baselineGazeLeft = prefs.getFloat("baselineGazeLeft", 0f)
        forwardBrow = prefs.getBoolean("forwardBrow", true)
        forwardGazeRight = prefs.getBoolean("forwardGazeRight", true)
        backwardPucker = prefs.getBoolean("backwardPucker", true)
        backwardGazeLeft = prefs.getBoolean("backwardGazeLeft", true)
        contentMode = prefs.getString("contentMode", "long") ?: "long"
        adMode = prefs.getBoolean("adMode", false)
        calibUpdatedNeutral = prefs.getString("upd_neutral", "Not calibrated") ?: "Not calibrated"
        calibUpdatedBrow = prefs.getString("upd_brow", "Not calibrated") ?: "Not calibrated"
        calibUpdatedPucker = prefs.getString("upd_pucker", "Not calibrated") ?: "Not calibrated"
        calibUpdatedGazeRight = prefs.getString("upd_gazeRight", "Not calibrated") ?: "Not calibrated"
        calibUpdatedGazeLeft = prefs.getString("upd_gazeLeft", "Not calibrated") ?: "Not calibrated"
    }

    fun savePrefs() {
        prefs.edit()
            .putFloat("browThreshold", browThreshold)
            .putFloat("puckerThreshold", puckerThreshold)
            .putFloat("gazeRightThreshold", gazeRightThreshold)
            .putFloat("gazeLeftThreshold", gazeLeftThreshold)
            .putFloat("baselineBrow", baselineBrow)
            .putFloat("baselinePucker", baselinePucker)
            .putFloat("baselineGazeRight", baselineGazeRight)
            .putFloat("baselineGazeLeft", baselineGazeLeft)
            .putBoolean("forwardBrow", forwardBrow)
            .putBoolean("forwardGazeRight", forwardGazeRight)
            .putBoolean("backwardPucker", backwardPucker)
            .putBoolean("backwardGazeLeft", backwardGazeLeft)
            .putString("contentMode", contentMode)
            .putBoolean("adMode", adMode)
            .putString("upd_neutral", calibUpdatedNeutral)
            .putString("upd_brow", calibUpdatedBrow)
            .putString("upd_pucker", calibUpdatedPucker)
            .putString("upd_gazeRight", calibUpdatedGazeRight)
            .putString("upd_gazeLeft", calibUpdatedGazeLeft)
            .apply()
    }

    private fun ensureModelLoaded() {
        var connection: HttpURLConnection? = null
        val modelFile = File(context.filesDir, "face_landmarker.task")
        val temporaryFile = File(context.filesDir, "face_landmarker.task.download")
        try {
            if (!modelFile.exists() || modelFile.length() < 500_000) {
                val url = URL("https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000; readTimeout = 30000
                }
                connection = conn
                if (conn.responseCode !in 200..299) {
                    error("Model download returned HTTP ${conn.responseCode}")
                }
                conn.inputStream.use { input ->
                    temporaryFile.outputStream().use { output -> input.copyTo(output) }
                }
                if (temporaryFile.length() < 500_000) error("Downloaded model is incomplete")
                if (!temporaryFile.renameTo(modelFile)) {
                    temporaryFile.copyTo(modelFile, overwrite = true)
                    temporaryFile.delete()
                }
            }
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath(modelFile.absolutePath)
                .build()
            val options = FaceLandmarker.FaceLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.IMAGE)
                .setOutputFaceBlendshapes(true)
                .setNumFaces(1)
                .build()
            faceLandmarker = FaceLandmarker.createFromOptions(context, options)
            modelReady = true
            modelStatus = "Model ready"
            modelStatusIsError = false
            workerHandler.post { listener?.onModelStatus("Model ready", false) }
        } catch (e: Exception) {
            Log.e("GestureEngine", "Model load failed", e)
            modelStatus = "Model load failed: ${e.message}"
            modelStatusIsError = true
            workerHandler.post { listener?.onModelStatus(modelStatus, true) }
        } finally {
            connection?.disconnect()
            if (temporaryFile.exists()) temporaryFile.delete()
        }
    }

    fun startCalibrationStep(step: String, durationMs: Long = 2000L) {
        workerHandler.post {
            captureStep = step
            captureEndAt = SystemClock.uptimeMillis() + durationMs
            capN = 0
            capSum = floatArrayOf(0f, 0f, 0f, 0f)
            capMax = floatArrayOf(0f, 0f, 0f, 0f)
            capPeak = floatArrayOf(0f, 0f, 0f, 0f)
        }
    }

    fun cancelCalibration() {
        workerHandler.post { captureStep = null }
    }

    fun processBitmap(bitmap: Bitmap) {
        if (!modelReady || faceLandmarker == null) { bitmap.recycle(); return }
        if (!busy.compareAndSet(false, true)) { bitmap.recycle(); return }
        val posted = workerHandler.post {
            try {
                val mpImage = BitmapImageBuilder(bitmap).build()
                try {
                    val result = faceLandmarker?.detect(mpImage)
                    val landmarks = result?.faceLandmarks()?.firstOrNull().orEmpty()
                    val categories = result?.faceBlendshapes()
                        ?.orElse(null)
                        ?.firstOrNull()
                        ?.categories()
                        .orEmpty()
                    handleResult(landmarks, categories)
                } finally {
                    mpImage.close()
                }
            } catch (e: Exception) {
                Log.e("GestureEngine", "detect error", e)
            } finally {
                bitmap.recycle()
                busy.set(false)
            }
        }
        if (!posted) {
            bitmap.recycle()
            busy.set(false)
            Log.e("GestureEngine", "Detection worker is not accepting frames")
        }
    }

    private fun handleResult(
        landmarks: List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark>,
        categories: List<com.google.mediapipe.tasks.components.containers.Category>
    ) {
        val now = SystemClock.uptimeMillis()
        val points = landmarks.map { LandmarkPoint(1f - it.x(), it.y()) } // mirrored for front camera

        if (categories.isEmpty()) {
            listener?.onSnapshot(EngineSnapshot(landmarks = points, faceDetected = false, lastActionText = lastActionText))
            return
        }
        val map = HashMap<String, Float>(categories.size)
        for (c in categories) map[c.categoryName()] = c.score()

        val rawBrow = ((map["browInnerUp"] ?: 0f) + (map["browOuterUpLeft"] ?: 0f) + (map["browOuterUpRight"] ?: 0f)) / 3f
        val rawPucker = map["mouthPucker"] ?: 0f
        val rawGazeRight = ((map["eyeLookInLeft"] ?: 0f) + (map["eyeLookOutRight"] ?: 0f)) / 2f
        val rawGazeLeft = ((map["eyeLookOutLeft"] ?: 0f) + (map["eyeLookInRight"] ?: 0f)) / 2f
        val rawEyeDown = ((map["eyeLookDownLeft"] ?: 0f) + (map["eyeLookDownRight"] ?: 0f)) / 2f

        // Head down detection via landmarks
        val leftEye = landmarks.getOrNull(33)
        val rightEye = landmarks.getOrNull(263)
        val nose = landmarks.getOrNull(1)
        val chin = landmarks.getOrNull(152)
        var headDown = false
        if (leftEye != null && rightEye != null && nose != null && chin != null) {
            val eyeMidY = (leftEye.y() + rightEye.y()) / 2f
            val faceH = chin.y() - eyeMidY
            val ratio = if (faceH > 0.01f) (nose.y() - eyeMidY) / faceH else 0f
            headDown = ratio > 0.58f
        }
        val lookingDown = rawEyeDown > 0.28f || headDown

        // Calibration capture
        val activeStep = captureStep
        if (activeStep != null) {
            val vals = floatArrayOf(rawBrow, rawPucker, rawGazeRight, rawGazeLeft)
            if (activeStep == "neutral") {
                capN++
                for (i in 0..3) { capSum[i] += vals[i]; capMax[i] = maxOf(capMax[i], vals[i]) }
            } else {
                val idx = when (activeStep) {
                    "brow" -> 0; "pucker" -> 1; "gazeRight" -> 2; else -> 3
                }
                capPeak[idx] = maxOf(capPeak[idx], vals[idx])
            }
            if (now >= captureEndAt) {
                finishCaptureStep(activeStep)
                captureStep = null
            }
        }

        // Scores
        val browScore = (rawBrow - baselineBrow).coerceIn(0f, 1f)
        val puckerScore = (rawPucker - baselinePucker).coerceIn(0f, 1f)
        val gazeRightScore = (rawGazeRight - baselineGazeRight).coerceIn(0f, 1f)
        val gazeLeftScore = (rawGazeLeft - baselineGazeLeft).coerceIn(0f, 1f)

        // Head centered check for gaze (nose offset)
        var headCentered = true
        if (leftEye != null && rightEye != null && nose != null) {
            val eyeW = kotlin.math.abs(leftEye.x() - rightEye.x())
            if (eyeW > 0.01f) {
                val eyeMidX = (leftEye.x() + rightEye.x()) / 2f
                val offset = kotlin.math.abs(nose.x() - eyeMidX) / eyeW
                if (offset > 0.22f) headCentered = false
            }
        }

        // Hysteresis & states
        if (lookingDown) {
            browActive = false; browStart = 0L; browOverlong = false
        } else {
            browActive = if (browActive) browScore >= browThreshold * 0.65f else browScore >= browThreshold
        }
        val puckerOn = if (puckerActive) puckerScore >= puckerThreshold * 0.65f else puckerScore >= puckerThreshold
        if (puckerOn && !puckerActive) { puckerStart = now; puckerFired = false }
        else if (!puckerOn) { puckerStart = 0L; puckerFired = false }
        puckerActive = puckerOn

        val gazeRightOn = gazeRightScore >= gazeRightThreshold && headCentered
        val gazeLeftOn = gazeLeftScore >= gazeLeftThreshold && headCentered && browScore < browThreshold * 0.75f

        val browOn = browActive
        val forwardActive = (forwardBrow && browOn) || (forwardGazeRight && gazeRightOn)
        val backwardActive = (backwardPucker && puckerOn) || (backwardGazeLeft && gazeLeftOn)

        // Latches
        updateLatch(true, forwardActive, now)
        updateLatch(false, backwardActive, now)

        // Release brow gesture
        if (forwardBrow) {
            if (!browOn) {
                if (browStart > 0L) {
                    val dur = now - browStart
                    val wasOverlong = browOverlong
                    browStart = 0L
                    browOverlong = false
                    if (!wasOverlong && !lookingDown && dur >= browMinHoldMs && dur <= browMaxHoldMs) {
                        triggerDirection(true, "EYEBROW", now)
                    }
                }
            } else if (browStart == 0L) {
                browStart = now
                browOverlong = false
            } else if (now - browStart > browMaxHoldMs) {
                browOverlong = true
            }
        }

        // Pucker hold
        if (backwardPucker && puckerOn && !puckerFired && now - puckerStart >= puckerHoldMs) {
            puckerFired = true
            triggerDirection(false, "PUCKER", now)
        }

        // Gaze right hold
        if (forwardGazeRight) {
            if (gazeRightOn) {
                if (!gazeRightHolding) { gazeRightHolding = true; gazeRightStart = now; gazeRightFired = false }
                else if (!gazeRightFired && now - gazeRightStart >= gazeHoldMs) {
                    gazeRightFired = true
                    latchedGazeText = "GAZE RIGHT DETECTED!"
                    latchedGazeUntil = now + 2500L
                    triggerDirection(true, "GAZE RIGHT", now)
                }
            } else {
                gazeRightHolding = false; gazeRightFired = false
            }
        }
        // Gaze left hold
        if (backwardGazeLeft) {
            if (gazeLeftOn) {
                if (!gazeLeftHolding) { gazeLeftHolding = true; gazeLeftStart = now; gazeLeftFired = false }
                else if (!gazeLeftFired && now - gazeLeftStart >= gazeHoldMs) {
                    gazeLeftFired = true
                    latchedGazeText = "GAZE LEFT DETECTED!"
                    latchedGazeUntil = now + 2500L
                    triggerDirection(false, "GAZE LEFT", now)
                }
            } else {
                gazeLeftHolding = false; gazeLeftFired = false
            }
        }

        val latchedLabel = if (now < latchedGazeUntil) latchedGazeText else null
        val snap = EngineSnapshot(
            landmarks = points,
            browRaw = browScore,
            puckerRaw = puckerScore,
            gazeRightRaw = gazeRightScore,
            gazeLeftRaw = gazeLeftScore,
            browOn = browOn,
            puckerOn = puckerOn,
            gazeRightOn = gazeRightOn,
            gazeLeftOn = gazeLeftOn,
            latchedGazeLabel = latchedLabel,
            lastActionText = lastActionText,
            lookingDownSuppressed = lookingDown,
            faceDetected = true
        )
        listener?.onSnapshot(snap)
    }

    private fun finishCaptureStep(step: String) {
        val stamp = android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis()).toString()
        when (step) {
            "neutral" -> {
                if (capN > 0) {
                    baselineBrow = capSum[0] / capN
                    baselinePucker = capSum[1] / capN
                    baselineGazeRight = capSum[2] / capN
                    baselineGazeLeft = capSum[3] / capN
                    calibUpdatedNeutral = "Done · $stamp"
                }
            }
            "brow" -> {
                val peak = maxOf(0f, capPeak[0] - baselineBrow)
                val noise = maxOf(0f, capMax[0] - baselineBrow)
                browThreshold = maxOf(noise + 0.02f, peak * 0.85f).coerceIn(0.35f, 0.95f)
                calibUpdatedBrow = "Done · $stamp"
            }
            "pucker" -> {
                val peak = maxOf(0f, capPeak[1] - baselinePucker)
                val noise = maxOf(0f, capMax[1] - baselinePucker)
                puckerThreshold = maxOf(noise + 0.02f, peak * 0.85f).coerceIn(0.40f, 0.95f)
                calibUpdatedPucker = "Done · $stamp"
            }
            "gazeRight" -> {
                val peak = maxOf(0f, capPeak[2] - baselineGazeRight)
                val noise = maxOf(0f, capMax[2] - baselineGazeRight)
                gazeRightThreshold = maxOf(noise + 0.03f, peak * 0.82f).coerceIn(0.32f, 0.90f)
                calibUpdatedGazeRight = "Done · $stamp"
            }
            "gazeLeft" -> {
                val peak = maxOf(0f, capPeak[3] - baselineGazeLeft)
                val noise = maxOf(0f, capMax[3] - baselineGazeLeft)
                gazeLeftThreshold = maxOf(noise + 0.03f, peak * 0.82f).coerceIn(0.32f, 0.90f)
                calibUpdatedGazeLeft = "Done · $stamp"
            }
        }
        savePrefs()
    }

    private fun updateLatch(isForward: Boolean, active: Boolean, now: Long) {
        val latched = if (isForward) forwardLatched else backwardLatched
        val relAt = if (isForward) forwardReleaseAt else backwardReleaseAt
        if (!latched) return
        if (active) {
            if (isForward) forwardReleaseAt = 0L else backwardReleaseAt = 0L
        } else {
            if (relAt == 0L) {
                if (isForward) forwardReleaseAt = now else backwardReleaseAt = now
            } else if (now - relAt >= 120L) {
                if (isForward) forwardLatched = false else backwardLatched = false
                if (isForward) forwardReleaseAt = 0L else backwardReleaseAt = 0L
            }
        }
    }

    private fun triggerDirection(isForward: Boolean, label: String, now: Long) {
        val latch = if (isForward) forwardLatched else backwardLatched
        if (latch) return
        if (isForward) forwardLatched = true else backwardLatched = true
        if (isForward) forwardReleaseAt = 0L else backwardReleaseAt = 0L

        val within = now - (if (isForward) lastForwardTime else lastBackwardTime) <= multiWindowMs
        if (isForward) {
            forwardBurst = if (within) forwardBurst + 1 else 1
            lastForwardTime = now
        } else {
            backwardBurst = if (within) backwardBurst + 1 else 1
            lastBackwardTime = now
        }
        val count = if (isForward) forwardBurst else backwardBurst
        if (now - lastCommandTime < cooldownMs) return
        lastCommandTime = now

        val svc = SwipeAccessibilityService.instance
        val burstLabel = if (count > 1) "$label x$count" else label
        if (adMode) {
            svc?.triggerAutoSkipNow()
            lastActionText = "$burstLabel → SKIP (AD)"
        } else if (contentMode == "short") {
            if (isForward) svc?.swipeUp() else svc?.swipeDown()
            lastActionText = "$burstLabel → ${if (isForward) "NEXT / SWIPE UP" else "BACK / SWIPE DOWN"}"
        } else {
            val steps = count
            svc?.doubleTapSeekSteps(isForward, steps)
            val amt = (if (isForward) 1 else -1) * steps * 10
            lastActionText = "$burstLabel → SEEK ${if (amt > 0) "+" else ""}${amt}s"
        }
    }

    fun release() {
        workerHandler.post {
            faceLandmarker?.close()
            faceLandmarker = null
        }
        workerThread.quitSafely()
    }
}