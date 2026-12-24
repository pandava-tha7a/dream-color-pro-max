package com.dreamcolor.swipe

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.components.containers.Category
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.sqrt

class GestureEngine(private val context: Context) {
    data class LandmarkPoint(val x: Float, val y: Float)

    data class EngineSnapshot(
        val landmarks: List<LandmarkPoint> = emptyList(),
        val frameWidth: Int = 0,
        val frameHeight: Int = 0,
        val previewBitmap: Bitmap? = null,
        val browRaw: Float = 0f,
        val puckerRaw: Float = 0f,
        val gazeRightRaw: Float = 0f,
        val gazeLeftRaw: Float = 0f,
        val browThresholdShown: Float = 0f,
        val puckerThresholdShown: Float = 0f,
        val browOn: Boolean = false,
        val puckerOn: Boolean = false,
        val gazeRightOn: Boolean = false,
        val gazeLeftOn: Boolean = false,
        val latchedGazeLabel: String? = null,
        val lastActionText: String? = null,
        val lookingDownSuppressed: Boolean = false,
        val mouthWideOpenSuppressed: Boolean = false,
        val faceDetected: Boolean = false
    )

    interface Listener {
        fun onSnapshot(snapshot: EngineSnapshot)
        fun onModelStatus(status: String, isError: Boolean)
        fun onCalibrationTick(step: String, remainingMs: Long, rawValue: Float) {}
        fun onCalibrationDone(step: String, stamp: String, threshold: Float) {}
    }

    @Volatile
    var listener: Listener? = null

    @Volatile
    var modelStatusText: String = "loading..."
        private set
    @Volatile
    var modelReady: Boolean = false
        private set

    private val prefs: SharedPreferences =
        context.getSharedPreferences("doom_scroller_prefs", Context.MODE_PRIVATE)
    private val workerThread = HandlerThread("FaceEngine").apply { start() }
    private val workerHandler = Handler(workerThread.looper)
    private val busy = AtomicBoolean(false)

    private var faceLandmarker: FaceLandmarker? = null

    @Volatile var browThreshold = 0.22f
    @Volatile var puckerThreshold = 0.28f
    @Volatile var gazeRightThreshold = 0.35f
    @Volatile var gazeLeftThreshold = 0.35f

    @Volatile var browMinHoldMs = 40L
    @Volatile var browMaxHoldMs = 1500L
    @Volatile var puckerHoldMs = 80L
    @Volatile var gazeHoldMs = 420L
    @Volatile var multiWindowMs = 900L
    @Volatile var cooldownMs = 160L

    @Volatile var baselineBrow = 0f
    @Volatile var baselinePucker = 0f
    @Volatile var baselineGazeRight = 0f
    @Volatile var baselineGazeLeft = 0f

    @Volatile var forwardBrow = true
    @Volatile var forwardGazeRight = true
    @Volatile var backwardPucker = true
    @Volatile var backwardGazeLeft = true

    @Volatile var contentMode = "auto"
    @Volatile var adMode = false

    @Volatile var calibUpdatedNeutral: String = "Not calibrated"
    @Volatile var calibUpdatedBrow: String = "Not calibrated"
    @Volatile var calibUpdatedPucker: String = "Not calibrated"
    @Volatile var calibUpdatedGazeRight: String = "Not calibrated"
    @Volatile var calibUpdatedGazeLeft: String = "Not calibrated"

    @Volatile private var captureStep: String? = null
    @Volatile private var captureEndAt = 0L
    private val capSamples = Array(4) { mutableListOf<Float>() }
    private val capPeakSamples = Array(4) { mutableListOf<Float>() }
    private val neutralMax = floatArrayOf(0f, 0f, 0f, 0f)
    private var neutralNoiseBrow = 0f
    private var neutralNoisePucker = 0f
    private var neutralNoiseGazeRight = 0f
    private var neutralNoiseGazeLeft = 0f

    private var smoothInit = false
    private var sBrow = 0f
    private var sPucker = 0f
    private var sGazeRight = 0f
    private var sGazeLeft = 0f
    private var sJaw = 0f
    private var sFunnel = 0f
    private var sEyeDown = 0f

    private var browActive = false
    private var browLatched = false
    private var puckerActive = false
    private var puckerLatched = false
    private var gazeRightHolding = false
    private var gazeRightStart = 0L
    private var gazeRightFired = false
    private var gazeLeftHolding = false
    private var gazeLeftStart = 0L
    private var gazeLeftFired = false

    private var lastCommandTime = -999999L
    private var lastSnapshotSentAt = 0L
    private var latchedGazeUntil = 0L
    private var latchedGazeText: String? = null
    private var lastActionText: String? = null

    init {
        loadPrefs()
        workerHandler.post { ensureModelLoaded() }
    }

    fun loadPrefs() {
        browThreshold = prefs.getFloat("browThreshold", 0.22f)
        puckerThreshold = prefs.getFloat("puckerThreshold", 0.28f)
        gazeRightThreshold = prefs.getFloat("gazeRightThreshold", 0.35f)
        gazeLeftThreshold = prefs.getFloat("gazeLeftThreshold", 0.35f)
        baselineBrow = prefs.getFloat("baselineBrow", 0f)
        baselinePucker = prefs.getFloat("baselinePucker", 0f)
        baselineGazeRight = prefs.getFloat("baselineGazeRight", 0f)
        baselineGazeLeft = prefs.getFloat("baselineGazeLeft", 0f)
        forwardBrow = prefs.getBoolean("forwardBrow", true)
        forwardGazeRight = prefs.getBoolean("forwardGazeRight", true)
        backwardPucker = prefs.getBoolean("backwardPucker", true)
        backwardGazeLeft = prefs.getBoolean("backwardGazeLeft", true)
        contentMode = prefs.getString("contentModeV2", "auto") ?: "auto"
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
            .putString("contentModeV2", contentMode)
            .putBoolean("adMode", adMode)
            .putString("upd_neutral", calibUpdatedNeutral)
            .putString("upd_brow", calibUpdatedBrow)
            .putString("upd_pucker", calibUpdatedPucker)
            .putString("upd_gazeRight", calibUpdatedGazeRight)
            .putString("upd_gazeLeft", calibUpdatedGazeLeft)
            .apply()
    }

    private fun setModelStatus(text: String, isError: Boolean) {
        modelStatusText = text
        workerHandler.post { listener?.onModelStatus(text, isError) }
    }

    private fun ensureModelLoaded() {
        try {
            val modelFile = File(context.filesDir, "face_landmarker.task")
            if (!modelFile.exists() || modelFile.length() < 500_000) {
                val url = URL(
                    "https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task"
                )
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 30000
                }
                conn.inputStream.use { input -> modelFile.outputStream().use { output -> input.copyTo(output) } }
                conn.disconnect()
            }
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath(modelFile.absolutePath)
                .setDelegate(Delegate.GPU)
                .build()
            val options = FaceLandmarker.FaceLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.IMAGE)
                .setOutputFaceBlendshapes(true)
                .setNumFaces(1)
                .build()
            faceLandmarker = try {
                FaceLandmarker.createFromOptions(context, options)
            } catch (gpuError: Exception) {
                Log.w(TAG, "GPU delegate failed, fallback CPU", gpuError)
                val cpuBase = BaseOptions.builder()
                    .setModelAssetPath(modelFile.absolutePath)
                    .setDelegate(Delegate.CPU)
                    .build()
                val cpuOptions = FaceLandmarker.FaceLandmarkerOptions.builder()
                    .setBaseOptions(cpuBase)
                    .setRunningMode(RunningMode.IMAGE)
                    .setOutputFaceBlendshapes(true)
                    .setNumFaces(1)
                    .build()
                FaceLandmarker.createFromOptions(context, cpuOptions)
            }
            modelReady = true
            setModelStatus("ready", false)
        } catch (e: Exception) {
            Log.e(TAG, "Model load failed", e)
            modelReady = false
            setModelStatus("load failed: ${e.message}", true)
        }
    }

    fun startCalibrationStep(step: String, durationMs: Long = 2000L) {
        workerHandler.post {
            captureStep = step
            captureEndAt = SystemClock.uptimeMillis() + durationMs
            capSamples.forEach { it.clear() }
            capPeakSamples.forEach { it.clear() }
            neutralMax.fill(0f)
            browActive = false
            browLatched = false
            puckerActive = false
            puckerLatched = false
            gazeRightHolding = false
            gazeRightFired = false
            gazeLeftHolding = false
            gazeLeftFired = false
        }
    }

    fun processBitmap(bitmap: Bitmap) {
        if (!modelReady || faceLandmarker == null) {
            bitmap.recycle()
            return
        }
        if (!busy.compareAndSet(false, true)) {
            bitmap.recycle()
            return
        }
        val frameW = bitmap.width
        val frameH = bitmap.height
        workerHandler.post {
            var transferred = false
            try {
                val mpImage = BitmapImageBuilder(bitmap).build()
                val result = faceLandmarker?.detect(mpImage)
                val landmarks = result?.faceLandmarks()?.orElse(null)?.firstOrNull().orEmpty()
                val categories = result?.faceBlendshapes()?.orElse(null)?.firstOrNull()?.categories().orEmpty()
                val now = SystemClock.uptimeMillis()
                val activeListener = listener
                val sendPreview = activeListener != null && (now - lastSnapshotSentAt >= SNAPSHOT_INTERVAL_MS)
                if (sendPreview) lastSnapshotSentAt = now
                transferred = handleResult(
                    landmarks = landmarks,
                    categories = categories,
                    frameW = frameW,
                    frameH = frameH,
                    previewBitmap = if (sendPreview) bitmap else null,
                    snapshotListener = if (sendPreview) activeListener else null
                )
            } catch (e: Exception) {
                Log.e(TAG, "detect error", e)
                transferred = false
            } finally {
                if (!transferred && !bitmap.isRecycled) bitmap.recycle()
                busy.set(false)
            }
        }
    }

    private class HeadGeometry(val verticalRatio: Float, val lateralRatio: Float)

    private fun headGeometry(lm: List<NormalizedLandmark>): HeadGeometry? {
        val l = lm.getOrNull(33) ?: return null
        val r = lm.getOrNull(263) ?: return null
        val nose = lm.getOrNull(1) ?: return null
        val chin = lm.getOrNull(152) ?: return null
        val eyeMidX = (l.x() + r.x()) / 2f
        val eyeMidY = (l.y() + r.y()) / 2f
        val eyeVX = r.x() - l.x()
        val eyeVY = r.y() - l.y()
        val eyeW = sqrt(eyeVX * eyeVX + eyeVY * eyeVY)
        if (eyeW < 0.01f) return null
        val faceVX = chin.x() - eyeMidX
        val faceVY = chin.y() - eyeMidY
        val faceH2 = faceVX * faceVX + faceVY * faceVY
        if (faceH2 < 0.0001f) return null
        val noseVX = nose.x() - eyeMidX
        val noseVY = nose.y() - eyeMidY
        val vertical = (noseVX * faceVX + noseVY * faceVY) / faceH2
        val lateral = abs(noseVX * eyeVX + noseVY * eyeVY) / (eyeW * eyeW)
        return HeadGeometry(vertical, lateral)
    }

    private fun ema(prev: Float, raw: Float, up: Float, down: Float): Float =
        if (raw > prev) prev + (raw - prev) * up else prev + (raw - prev) * down

    private fun handleResult(
        landmarks: List<NormalizedLandmark>,
        categories: List<Category>,
        frameW: Int,
        frameH: Int,
        previewBitmap: Bitmap?,
        snapshotListener: Listener?
    ): Boolean {
        val now = SystemClock.uptimeMillis()

        if (categories.isEmpty()) {
            if (snapshotListener != null && previewBitmap != null) {
                val points = landmarks.map { LandmarkPoint(it.x(), it.y()) }
                snapshotListener.onSnapshot(
                    EngineSnapshot(
                        landmarks = points,
                        frameWidth = frameW,
                        frameHeight = frameH,
                        previewBitmap = previewBitmap,
                        lastActionText = lastActionText,
                        faceDetected = false
                    )
                )
                return true
            }
            return false
        }

        val map = HashMap<String, Float>(categories.size)
        for (c in categories) map[c.categoryName()] = c.score()

        val rawJaw = map["jawOpen"] ?: 0f
        val rawFunnel = map["mouthFunnel"] ?: 0f
        val rawEyeDown = ((map["eyeLookDownLeft"] ?: 0f) + (map["eyeLookDownRight"] ?: 0f)) / 2f
        val browInner = map["browInnerUp"] ?: 0f
        val browOuterL = map["browOuterUpLeft"] ?: 0f
        val browOuterR = map["browOuterUpRight"] ?: 0f
        val browDownL = map["browDownLeft"] ?: 0f
        val browDownR = map["browDownRight"] ?: 0f
        val rawBrow = (
            0.40f * browInner +
                0.30f * browOuterL +
                0.30f * browOuterR -
                0.20f * maxOf(browDownL, browDownR) -
                maxOf(0f, rawJaw - 0.20f) * 0.6f
            ).coerceIn(0f, 1f)
        val rawPucker = map["mouthPucker"] ?: 0f
        val rawGazeRight = ((map["eyeLookInLeft"] ?: 0f) + (map["eyeLookOutRight"] ?: 0f)) / 2f
        val rawGazeLeft = ((map["eyeLookOutLeft"] ?: 0f) + (map["eyeLookInRight"] ?: 0f)) / 2f

        if (!smoothInit) {
            sBrow = rawBrow
            sPucker = rawPucker
            sGazeRight = rawGazeRight
            sGazeLeft = rawGazeLeft
            sJaw = rawJaw
            sFunnel = rawFunnel
            sEyeDown = rawEyeDown
            smoothInit = true
        } else {
            sBrow = ema(sBrow, rawBrow, 0.75f, 0.35f)
            sPucker = ema(sPucker, rawPucker, 0.75f, 0.35f)
            sGazeRight = ema(sGazeRight, rawGazeRight, 0.70f, 0.35f)
            sGazeLeft = ema(sGazeLeft, rawGazeLeft, 0.70f, 0.35f)
            sJaw = ema(sJaw, rawJaw, 0.70f, 0.35f)
            sFunnel = ema(sFunnel, rawFunnel, 0.70f, 0.35f)
            sEyeDown = ema(sEyeDown, rawEyeDown, 0.70f, 0.35f)
        }

        val activeStep = captureStep
        val calibratingFrame = activeStep != null
        if (activeStep != null) {
            val vals = floatArrayOf(sBrow, sPucker, sGazeRight, sGazeLeft)
            val idx = when (activeStep) {
                "neutral" -> -1
                "brow" -> 0
                "pucker" -> 1
                "gazeRight" -> 2
                else -> 3
            }
            if (activeStep == "neutral") {
                for (i in 0..3) {
                    capSamples[i].add(vals[i])
                    if (vals[i] > neutralMax[i]) neutralMax[i] = vals[i]
                }
            } else if (idx >= 0) {
                capPeakSamples[idx].add(vals[idx])
            }
            val remaining = (captureEndAt - now).coerceAtLeast(0L)
            val rawShown = if (idx >= 0) vals[idx] else sBrow
            if (snapshotListener != null) {
                snapshotListener.onCalibrationTick(activeStep, remaining, rawShown)
            }
            if (now >= captureEndAt) {
                finishCaptureStep(activeStep)
                captureStep = null
            }
        }

        val browScore = (sBrow - baselineBrow).coerceIn(0f, 1f)
        val puckerScore = (sPucker - baselinePucker).coerceIn(0f, 1f)
        val gazeRightScore = (sGazeRight - baselineGazeRight).coerceIn(0f, 1f)
        val gazeLeftScore = (sGazeLeft - baselineGazeLeft).coerceIn(0f, 1f)

        val geo = headGeometry(landmarks)
        val headDown = geo != null && geo.verticalRatio > 0.72f
        val lookingDown = sEyeDown > 0.55f || headDown
        val mouthWideOpen = sJaw > 0.32f || sFunnel > 0.45f
        val headCentered = geo == null || geo.lateralRatio <= 0.26f

        var browOn = false
        var puckerOn = false
        var gazeRightOn = false
        var gazeLeftOn = false

        if (!calibratingFrame) {
            val browEligible = !lookingDown && !mouthWideOpen
            if (!browEligible) {
                browActive = false
                browLatched = false
            } else {
                if (browActive) {
                    if (browScore < browThreshold * 0.58f) browActive = false
                } else {
                    if (browScore >= browThreshold) browActive = true
                }
            }
            browOn = browActive
            if (browOn && !browLatched) {
                browLatched = true
                triggerDirection(true, "EYEBROW", now)
            }
            if (!browOn && browLatched && browScore < browThreshold * 0.50f) {
                browLatched = false
            }

            val puckerEligible = !mouthWideOpen && sJaw < 0.35f
            if (!puckerEligible) {
                puckerActive = false
                puckerLatched = false
            } else {
                if (puckerActive) {
                    if (puckerScore < puckerThreshold * 0.58f) puckerActive = false
                } else {
                    if (puckerScore >= puckerThreshold) puckerActive = true
                }
            }
            puckerOn = puckerActive
            if (puckerOn && !puckerLatched) {
                puckerLatched = true
                triggerDirection(false, "PUCKER", now)
            }
            if (!puckerOn && puckerLatched && puckerScore < puckerThreshold * 0.50f) {
                puckerLatched = false
            }

            gazeRightOn = gazeRightScore >= gazeRightThreshold && headCentered && !mouthWideOpen
            gazeLeftOn = gazeLeftScore >= gazeLeftThreshold && headCentered && !mouthWideOpen && browScore < browThreshold * 0.75f

            if (gazeRightOn) {
                if (!gazeRightHolding) {
                    gazeRightHolding = true
                    gazeRightStart = now
                    gazeRightFired = false
                } else if (!gazeRightFired && now - gazeRightStart >= gazeHoldMs) {
                    gazeRightFired = true
                    latchedGazeText = "GAZE RIGHT DETECTED!"
                    latchedGazeUntil = now + 2500L
                    triggerDirection(true, "GAZE RIGHT", now)
                }
            } else {
                gazeRightHolding = false
                gazeRightFired = false
            }

            if (gazeLeftOn) {
                if (!gazeLeftHolding) {
                    gazeLeftHolding = true
                    gazeLeftStart = now
                    gazeLeftFired = false
                } else if (!gazeLeftFired && now - gazeLeftStart >= gazeHoldMs) {
                    gazeLeftFired = true
                    latchedGazeText = "GAZE LEFT DETECTED!"
                    latchedGazeUntil = now + 2500L
                    triggerDirection(false, "GAZE LEFT", now)
                }
            } else {
                gazeLeftHolding = false
                gazeLeftFired = false
            }
        } else {
            browActive = false
            puckerActive = false
            gazeRightHolding = false
            gazeRightFired = false
            gazeLeftHolding = false
            gazeLeftFired = false
        }

        if (snapshotListener != null && previewBitmap != null) {
            val points = landmarks.map { LandmarkPoint(it.x(), it.y()) }
            val latchedLabel = if (now < latchedGazeUntil) latchedGazeText else null
            snapshotListener.onSnapshot(
                EngineSnapshot(
                    landmarks = points,
                    frameWidth = frameW,
                    frameHeight = frameH,
                    previewBitmap = previewBitmap,
                    browRaw = browScore,
                    puckerRaw = puckerScore,
                    gazeRightRaw = gazeRightScore,
                    gazeLeftRaw = gazeLeftScore,
                    browThresholdShown = browThreshold,
                    puckerThresholdShown = puckerThreshold,
                    browOn = browOn,
                    puckerOn = puckerOn,
                    gazeRightOn = gazeRightOn,
                    gazeLeftOn = gazeLeftOn,
                    latchedGazeLabel = latchedLabel,
                    lastActionText = lastActionText,
                    lookingDownSuppressed = lookingDown,
                    mouthWideOpenSuppressed = mouthWideOpen,
                    faceDetected = true
                )
            )
            return true
        }
        return false
    }

    private fun median(list: List<Float>): Float {
        if (list.isEmpty()) return 0f
        val sorted = list.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2f
    }

    private fun percentile(list: List<Float>, p: Float): Float {
        if (list.isEmpty()) return 0f
        val sorted = list.sorted()
        val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.size - 1)
        return sorted[idx]
    }

    private fun finishCaptureStep(step: String) {
        val stamp = android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis()).toString()
        var thresholdShown = 0f
        when (step) {
            "neutral" -> {
                if (capSamples[0].isNotEmpty()) {
                    baselineBrow = median(capSamples[0])
                    baselinePucker = median(capSamples[1])
                    baselineGazeRight = median(capSamples[2])
                    baselineGazeLeft = median(capSamples[3])
                    neutralNoiseBrow = maxOf(0f, neutralMax[0] - baselineBrow)
                    neutralNoisePucker = maxOf(0f, neutralMax[1] - baselinePucker)
                    neutralNoiseGazeRight = maxOf(0f, neutralMax[2] - baselineGazeRight)
                    neutralNoiseGazeLeft = maxOf(0f, neutralMax[3] - baselineGazeLeft)
                    calibUpdatedNeutral = "Done · $stamp"
                } else {
                    calibUpdatedNeutral = "No face · $stamp"
                }
            }
            "brow" -> {
                if (capPeakSamples[0].isNotEmpty()) {
                    val peak = maxOf(0f, percentile(capPeakSamples[0], 0.95f) - baselineBrow)
                    val noise = maxOf(0f, neutralNoiseBrow)
                    browThreshold = maxOf(noise + 0.015f, peak * 0.55f).coerceIn(0.10f, 0.80f)
                    calibUpdatedBrow = "Done · $stamp"
                    thresholdShown = browThreshold
                } else {
                    calibUpdatedBrow = "No face · $stamp"
                }
            }
            "pucker" -> {
                if (capPeakSamples[1].isNotEmpty()) {
                    val peak = maxOf(0f, percentile(capPeakSamples[1], 0.95f) - baselinePucker)
                    val noise = maxOf(0f, neutralNoisePucker)
                    puckerThreshold = maxOf(noise + 0.015f, peak * 0.55f).coerceIn(0.12f, 0.80f)
                    calibUpdatedPucker = "Done · $stamp"
                    thresholdShown = puckerThreshold
                } else {
                    calibUpdatedPucker = "No face · $stamp"
                }
            }
            "gazeRight" -> {
                if (capPeakSamples[2].isNotEmpty()) {
                    val peak = maxOf(0f, percentile(capPeakSamples[2], 0.95f) - baselineGazeRight)
                    val noise = maxOf(0f, neutralNoiseGazeRight)
                    gazeRightThreshold = maxOf(noise + 0.025f, peak * 0.55f).coerceIn(0.18f, 0.80f)
                    calibUpdatedGazeRight = "Done · $stamp"
                    thresholdShown = gazeRightThreshold
                } else {
                    calibUpdatedGazeRight = "No face · $stamp"
                }
            }
            "gazeLeft" -> {
                if (capPeakSamples[3].isNotEmpty()) {
                    val peak = maxOf(0f, percentile(capPeakSamples[3], 0.95f) - baselineGazeLeft)
                    val noise = maxOf(0f, neutralNoiseGazeLeft)
                    gazeLeftThreshold = maxOf(noise + 0.025f, peak * 0.55f).coerceIn(0.18f, 0.80f)
                    calibUpdatedGazeLeft = "Done · $stamp"
                    thresholdShown = gazeLeftThreshold
                } else {
                    calibUpdatedGazeLeft = "No face · $stamp"
                }
            }
        }
        savePrefs()
        listener?.onCalibrationDone(step, stamp, thresholdShown)
    }

    private fun triggerDirection(isForward: Boolean, label: String, now: Long) {
        if (now - lastCommandTime < COMMAND_COOLDOWN_MS) return
        lastCommandTime = now
        val svc = SwipeAccessibilityService.instance
        val mode = if (adMode) "ad" else contentMode
        lastActionText = svc?.handleGestureDirection(isForward, 1, adMode, mode)
            ?: "$label → service unavailable"
    }

    companion object {
        private const val TAG = "GestureEngine"
        private const val SNAPSHOT_INTERVAL_MS = 40L
        private const val COMMAND_COOLDOWN_MS = 160L
    }
}
