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
import kotlin.math.max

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
        fun onCalibrationTick(step: String, big: String, small: String) {}
        fun onCalibrationDone(step: String, stamp: String, threshold: Float) {}
    }

    @Volatile
    var listener: Listener? = null
    @Volatile
    var modelReady: Boolean = false
        private set
    @Volatile
    var modelStatusText: String = "loading..."
        private set

    private val prefs: SharedPreferences =
        context.getSharedPreferences("engine_v4", Context.MODE_PRIVATE)
    private val workerThread = HandlerThread("FaceEngine").apply { start() }
    private val workerHandler = Handler(workerThread.looper)
    private val busy = AtomicBoolean(false)
    private var faceLandmarker: FaceLandmarker? = null
    private var lastTimestampMs = 0L

    @Volatile var browThreshold = 0.55f
    @Volatile var puckerThreshold = 0.55f
    @Volatile var gazeRightThreshold = 0.55f
    @Volatile var gazeLeftThreshold = 0.55f
    @Volatile var browMinHoldMs = 120L
    @Volatile var browMaxHoldMs = 1000L
    @Volatile var puckerHoldMs = 140L
    @Volatile var puckerMinHoldMs = 120L
    @Volatile var gazeHoldMs = 550L
    @Volatile var multiWindowMs = 900L

    @Volatile var baseBrow = 0f
    @Volatile var basePucker = 0f
    @Volatile var baseGazeRight = 0f
    @Volatile var baseGazeLeft = 0f
    @Volatile var baseEyeDown = 0f
    @Volatile var baseNoseRatio = 0f
    @Volatile var headCalibrated = false

    @Volatile var forwardBrow = true
    @Volatile var forwardGazeRight = true
    @Volatile var backwardPucker = true
    @Volatile var backwardGazeLeft = true

    @Volatile var scrollEnabled = true
    @Volatile var seekEnabled = true

    @Volatile var contentMode = "auto"
    @Volatile var adMode = false

    @Volatile var calibUpdatedNeutral: String = "Not calibrated"
    @Volatile var calibUpdatedBrow: String = "Not calibrated"
    @Volatile var calibUpdatedPucker: String = "Not calibrated"
    @Volatile var calibUpdatedGazeRight: String = "Not calibrated"
    @Volatile var calibUpdatedGazeLeft: String = "Not calibrated"

    @Volatile private var captureStep: String? = null
    @Volatile private var captureEndAt = 0L
    @Volatile private var captureReadyUntil = 0L
    private var neutralCount = 0
    private val neutralSum = FloatArray(4)
    private val neutralMax = FloatArray(4)
    private val neutralNoise = FloatArray(4)
    private val peakMax = FloatArray(4)
    private var neutralEyeDownSum = 0f
    private var neutralEyeDownMax = 0f
    private var neutralNoseSum = 0f
    private var neutralNoseMax = 0f
    private var neutralHeadCount = 0

    private var browActive = false
    private var browActiveFrames = 0
    private val browTimer = Timer()
    private var puckerActive = false
    private var puckerStart = 0L
    private var puckerFired = false
    private val gazeRightTimer = Timer()
    private val gazeLeftTimer = Timer()

    private var forwardLatched = false
    private var forwardReleaseAt = -1L
    private var forwardBurst = 0
    private var lastForwardTime = -1_000_000L
    private var lastForwardFireAt = -1_000_000L
    private var backwardLatched = false
    private var backwardReleaseAt = -1L
    private var backwardBurst = 0
    private var lastBackwardTime = -1_000_000L
    private var lastBackwardFireAt = -1_000_000L

    private var latchedGazeUntil = 0L
    private var latchedGazeText: String? = null
    private var multiFlashUntil = 0L
    private var lastActionText: String? = null
    private var lastSnapshotSentAt = 0L

    private class Timer {
        var state = 0
        var start = 0L
        var fired = false
        fun reset() {
            state = 0
            start = 0L
            fired = false
        }
    }

    init {
        loadPrefs()
        workerHandler.post { loadModel() }
    }

    fun loadPrefs() {
        browThreshold = prefs.getFloat("browThreshold", 0.55f)
        puckerThreshold = prefs.getFloat("puckerThreshold", 0.55f)
        gazeRightThreshold = prefs.getFloat("gazeRightThreshold", 0.55f)
        gazeLeftThreshold = prefs.getFloat("gazeLeftThreshold", 0.55f)
        baseBrow = prefs.getFloat("baseBrow", 0f)
        basePucker = prefs.getFloat("basePucker", 0f)
        baseGazeRight = prefs.getFloat("baseGazeRight", 0f)
        baseGazeLeft = prefs.getFloat("baseGazeLeft", 0f)
        baseEyeDown = prefs.getFloat("baseEyeDown", 0f)
        baseNoseRatio = prefs.getFloat("baseNoseRatio", 0f)
        headCalibrated = prefs.getBoolean("headCalibrated", false)
        forwardBrow = prefs.getBoolean("forwardBrow", true)
        forwardGazeRight = prefs.getBoolean("forwardGazeRight", true)
        backwardPucker = prefs.getBoolean("backwardPucker", true)
        backwardGazeLeft = prefs.getBoolean("backwardGazeLeft", true)
        scrollEnabled = prefs.getBoolean("scrollEnabled", true)
        seekEnabled = prefs.getBoolean("seekEnabled", true)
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
            .putFloat("baseBrow", baseBrow)
            .putFloat("basePucker", basePucker)
            .putFloat("baseGazeRight", baseGazeRight)
            .putFloat("baseGazeLeft", baseGazeLeft)
            .putFloat("baseEyeDown", baseEyeDown)
            .putFloat("baseNoseRatio", baseNoseRatio)
            .putBoolean("headCalibrated", headCalibrated)
            .putBoolean("forwardBrow", forwardBrow)
            .putBoolean("forwardGazeRight", forwardGazeRight)
            .putBoolean("backwardPucker", backwardPucker)
            .putBoolean("backwardGazeLeft", backwardGazeLeft)
            .putBoolean("scrollEnabled", scrollEnabled)
            .putBoolean("seekEnabled", seekEnabled)
            .putString("upd_neutral", calibUpdatedNeutral)
            .putString("upd_brow", calibUpdatedBrow)
            .putString("upd_pucker", calibUpdatedPucker)
            .putString("upd_gazeRight", calibUpdatedGazeRight)
            .putString("upd_gazeLeft", calibUpdatedGazeLeft)
            .apply()
    }

    private fun setModelStatus(text: String, isError: Boolean) {
        modelStatusText = text
        listener?.onModelStatus(text, isError)
    }

    private fun loadModel() {
        try {
            val modelFile = File(context.filesDir, "face_landmarker.task")
            if (!modelFile.exists() || modelFile.length() < 500_000L) downloadModel(modelFile)
            faceLandmarker = try {
                buildLandmarker(modelFile.absolutePath, Delegate.GPU)
            } catch (gpuError: Exception) {
                Log.w(TAG, "GPU failed, CPU fallback", gpuError)
                buildLandmarker(modelFile.absolutePath, Delegate.CPU)
            }
            modelReady = true
            setModelStatus("ready", false)
        } catch (e: Exception) {
            Log.e(TAG, "Model load failed", e)
            modelReady = false
            setModelStatus("load failed: ${e.message}", true)
        }
    }

    private fun downloadModel(target: File) {
        val url = URL(
            "https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task"
        )
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
        }
        try {
            conn.inputStream.use { input -> target.outputStream().use { output -> input.copyTo(output) } }
        } finally {
            conn.disconnect()
        }
    }

    private fun buildLandmarker(modelPath: String, delegate: Delegate): FaceLandmarker {
        val base = BaseOptions.builder()
            .setModelAssetPath(modelPath)
            .setDelegate(delegate)
            .build()
        val options = FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(base)
            .setRunningMode(RunningMode.VIDEO)
            .setOutputFaceBlendshapes(true)
            .setNumFaces(1)
            .build()
        return FaceLandmarker.createFromOptions(context, options)
    }

    fun startCalibrationStep(step: String, durationMs: Long = 2000L) {
        workerHandler.post {
            val now = SystemClock.uptimeMillis()
            captureStep = step
            captureReadyUntil = now + 3000L
            captureEndAt = captureReadyUntil + durationMs
            if (step == "neutral") {
                neutralCount = 0
                neutralSum.fill(0f)
                neutralMax.fill(0f)
                neutralEyeDownSum = 0f
                neutralEyeDownMax = 0f
                neutralNoseSum = 0f
                neutralNoseMax = 0f
                neutralHeadCount = 0
            }
            peakMax.fill(0f)
            browTimer.reset()
            gazeRightTimer.reset()
            gazeLeftTimer.reset()
            browActive = false
            browActiveFrames = 0
            puckerActive = false
            puckerFired = false
            forwardLatched = false
            forwardReleaseAt = -1L
            backwardLatched = false
            backwardReleaseAt = -1L
        }
    }

    fun processBitmap(bitmap: Bitmap) {
        if (!modelReady || faceLandmarker == null || !busy.compareAndSet(false, true)) {
            bitmap.recycle()
            return
        }
        val frameW = bitmap.width
        val frameH = bitmap.height
        workerHandler.post {
            var transferred = false
            try {
                val landmarker = faceLandmarker ?: return@post
                var ts = SystemClock.uptimeMillis()
                if (ts <= lastTimestampMs) ts = lastTimestampMs + 1
                lastTimestampMs = ts
                val result = landmarker.detectForVideo(BitmapImageBuilder(bitmap).build(), ts)
                val landmarks = result.faceLandmarks().firstOrNull().orEmpty()
                val categories = result.faceBlendshapes().orElse(null)?.firstOrNull().orEmpty()

                val now = SystemClock.uptimeMillis()
                val sink = listener
                val wantPreview = sink != null && now - lastSnapshotSentAt >= SNAPSHOT_INTERVAL_MS
                if (wantPreview) lastSnapshotSentAt = now
                transferred = handleFrame(
                    landmarks,
                    categories,
                    now,
                    frameW,
                    frameH,
                    if (wantPreview) bitmap else null,
                    if (wantPreview) sink else null
                )
            } catch (e: Exception) {
                Log.e(TAG, "detect error", e)
            } finally {
                if (!transferred && !bitmap.isRecycled) bitmap.recycle()
                busy.set(false)
            }
        }
    }

    private fun handleFrame(
        landmarks: List<NormalizedLandmark>,
        categories: List<Category>,
        now: Long,
        frameW: Int,
        frameH: Int,
        preview: Bitmap?,
        sink: Listener?
    ): Boolean {
        val points = landmarks.map { LandmarkPoint(it.x(), it.y()) }

        if (categories.isEmpty()) {
            browTimer.reset(); gazeRightTimer.reset(); gazeLeftTimer.reset()
            browActive = false; browActiveFrames = 0
            puckerActive = false; puckerFired = false
            updateDirectionLatch(true, false, now)
            updateDirectionLatch(false, false, now)
            return emitSnapshot(
                sink, preview, points, frameW, frameH, false,
                0f, 0f, 0f, 0f, false, false, false, false, false, false
            )
        }

        val m = HashMap<String, Float>(categories.size)
        for (c in categories) m[c.categoryName()] = c.score()
        fun g(key: String): Float = m[key] ?: 0f

        val rawBrow = (g("browInnerUp") + g("browOuterUpLeft") + g("browOuterUpRight")) / 3f
        val rawPucker = g("mouthPucker")
        val rawGazeRight = (g("eyeLookInLeft") + g("eyeLookOutRight")) / 2f
        val rawGazeLeft = (g("eyeLookOutLeft") + g("eyeLookInRight")) / 2f
        val rawEyeDown = (g("eyeLookDownLeft") + g("eyeLookDownRight")) / 2f

        var headLookingDown = false
        var headCentered = true
        var noseRatio = 0f
        var hasNoseRatio = false
        val l = landmarks.getOrNull(33)
        val r = landmarks.getOrNull(263)
        val nose = landmarks.getOrNull(1)
        val chin = landmarks.getOrNull(152)
        if (l != null && r != null && nose != null && chin != null) {
            val eyeMidY = (l.y() + r.y()) / 2f
            val eyeMidX = (l.x() + r.x()) / 2f
            val faceH = chin.y() - eyeMidY
            if (faceH > 0.01f) {
                noseRatio = (nose.y() - eyeMidY) / faceH
                hasNoseRatio = true
            }
            val eyeW = abs(l.x() - r.x())
            if (eyeW > 0.01f) headCentered = abs(nose.x() - eyeMidX) / eyeW < 0.20f
        }

        val calibrating = captureStep != null
        if (calibrating) {
            accumulateCalibration(rawBrow, rawPucker, rawGazeRight, rawGazeLeft, rawEyeDown, if (hasNoseRatio) noseRatio else null, now)
        }

        val browScore = (rawBrow - baseBrow).coerceIn(0f, 1f)
        val puckerScore = (rawPucker - basePucker).coerceIn(0f, 1f)
        val gazeRightScore = (rawGazeRight - baseGazeRight).coerceIn(0f, 1f)
        val gazeLeftScore = (rawGazeLeft - baseGazeLeft).coerceIn(0f, 1f)

        val lookingDown = if (headCalibrated) {
            val eyeDev = rawEyeDown - baseEyeDown
            val noseDev = if (hasNoseRatio) noseRatio - baseNoseRatio else 0f
            eyeDev > 0.28f || (hasNoseRatio && noseDev > 0.12f)
        } else {
            rawEyeDown > 0.42f || (hasNoseRatio && noseRatio > 0.66f)
        }

        if (lookingDown) {
            browActive = false
            browActiveFrames = 0
            browTimer.reset()
        } else {
            browActive = if (browActive) browScore >= browThreshold * 0.65f else browScore >= browThreshold
            browActiveFrames = if (browActive) browActiveFrames + 1 else 0
        }
        val browOn = browActive

        val puckerOn = if (puckerActive) puckerScore >= puckerThreshold * 0.65f else puckerScore >= puckerThreshold
        if (puckerOn && !puckerActive) {
            puckerStart = now
            puckerFired = false
        } else if (!puckerOn) {
            puckerStart = 0L
            puckerFired = false
        }
        puckerActive = puckerOn

        val gazeRightOn = gazeRightScore >= gazeRightThreshold && headCentered
        val gazeLeftOn = gazeLeftScore >= gazeLeftThreshold && headCentered && browScore < browThreshold * 0.75f

        if (!calibrating) {
            val forwardActive = (forwardBrow && browOn) || (forwardGazeRight && gazeRightOn)
            val backwardActive = (backwardPucker && puckerOn) || (backwardGazeLeft && gazeLeftOn)
            updateDirectionLatch(true, forwardActive, now)
            updateDirectionLatch(false, backwardActive, now)

            updateBrowTimer(forwardBrow && browOn, now)

            if (backwardPucker && puckerOn && !puckerFired &&
                now - puckerStart >= maxOf(puckerHoldMs, puckerMinHoldMs, 120L)
            ) {
                puckerFired = true
                fire(false, "PUCKER", now)
            }

            updateGazeTimer(gazeRightTimer, forwardGazeRight && gazeRightOn, now, true, "GAZE RIGHT")
            updateGazeTimer(gazeLeftTimer, backwardGazeLeft && gazeLeftOn, now, false, "GAZE LEFT")
        }

        val latched = if (now < latchedGazeUntil) latchedGazeText else null
        return emitSnapshot(
            sink, preview, points, frameW, frameH, true,
            browScore, puckerScore, gazeRightScore, gazeLeftScore,
            browOn, puckerOn, gazeRightOn, gazeLeftOn, lookingDown, false, latched
        )
    }

    private fun emitSnapshot(
        sink: Listener?,
        preview: Bitmap?,
        points: List<LandmarkPoint>,
        frameW: Int,
        frameH: Int,
        faceDetected: Boolean,
        browRaw: Float,
        puckerRaw: Float,
        gazeRightRaw: Float,
        gazeLeftRaw: Float,
        browOn: Boolean,
        puckerOn: Boolean,
        gazeRightOn: Boolean,
        gazeLeftOn: Boolean,
        lookingDown: Boolean,
        mouthOpen: Boolean,
        latchedLabel: String? = null
    ): Boolean {
        if (sink == null || preview == null) return false
        sink.onSnapshot(
            EngineSnapshot(
                landmarks = points,
                frameWidth = frameW,
                frameHeight = frameH,
                previewBitmap = preview,
                browRaw = browRaw,
                puckerRaw = puckerRaw,
                gazeRightRaw = gazeRightRaw,
                gazeLeftRaw = gazeLeftRaw,
                browThresholdShown = browThreshold,
                puckerThresholdShown = puckerThreshold,
                browOn = browOn,
                puckerOn = puckerOn,
                gazeRightOn = gazeRightOn,
                gazeLeftOn = gazeLeftOn,
                latchedGazeLabel = latchedLabel,
                lastActionText = lastActionText,
                lookingDownSuppressed = lookingDown,
                mouthWideOpenSuppressed = mouthOpen,
                faceDetected = faceDetected
            )
        )
        return true
    }

    private fun accumulateCalibration(
        brow: Float,
        pucker: Float,
        gazeR: Float,
        gazeL: Float,
        eyeDown: Float,
        noseRatio: Float?,
        now: Long
    ) {
        val step = captureStep ?: return
        if (now < captureReadyUntil) {
            val secs = (captureReadyUntil - now) / 1000L + 1L
            listener?.onCalibrationTick(step, secs.toString(), "Get ready")
            return
        }
        val vals = floatArrayOf(brow, pucker, gazeR, gazeL)
        if (step == "neutral") {
            neutralCount++
            for (i in 0..3) {
                neutralSum[i] += vals[i]
                neutralMax[i] = max(neutralMax[i], vals[i])
            }
            neutralEyeDownSum += eyeDown
            neutralEyeDownMax = max(neutralEyeDownMax, eyeDown)
            if (noseRatio != null) {
                neutralHeadCount++
                neutralNoseSum += noseRatio
                neutralNoseMax = max(neutralNoseMax, noseRatio)
            }
        } else {
            val idx = stepIndex(step)
            if (idx >= 0) peakMax[idx] = max(peakMax[idx], vals[idx])
        }
        val secs = ((captureEndAt - now) / 1000L + 1L).coerceAtLeast(1L)
        listener?.onCalibrationTick(step, "Calibrating… $secs", promptFor(step))
        if (now >= captureEndAt) {
            finishCalibrationStep(step)
            captureStep = null
        }
    }

    private fun promptFor(step: String): String = when (step) {
        "neutral" -> "Keep your face neutral"
        "brow" -> "Raise eyebrows minimally"
        "pucker" -> "Pucker lips minimally"
        "gazeRight" -> "Look right minimally"
        else -> "Look left minimally"
    }

    private fun stepIndex(step: String): Int = when (step) {
        "brow" -> 0
        "pucker" -> 1
        "gazeRight" -> 2
        "gazeLeft" -> 3
        else -> -1
    }

    private fun finishCalibrationStep(step: String) {
        val stamp = android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis()).toString()
        var threshold = 0f
        when (step) {
            "neutral" -> {
                if (neutralCount > 0) {
                    baseBrow = neutralSum[0] / neutralCount
                    basePucker = neutralSum[1] / neutralCount
                    baseGazeRight = neutralSum[2] / neutralCount
                    baseGazeLeft = neutralSum[3] / neutralCount
                    neutralNoise[0] = max(0f, neutralMax[0] - baseBrow)
                    neutralNoise[1] = max(0f, neutralMax[1] - basePucker)
                    neutralNoise[2] = max(0f, neutralMax[2] - baseGazeRight)
                    neutralNoise[3] = max(0f, neutralMax[3] - baseGazeLeft)
                    baseEyeDown = neutralEyeDownSum / neutralCount
                    if (neutralHeadCount > 0) baseNoseRatio = neutralNoseSum / neutralHeadCount
                    headCalibrated = neutralHeadCount > 0
                    calibUpdatedNeutral = "Done · $stamp"
                } else {
                    calibUpdatedNeutral = "No face · $stamp"
                }
            }
            "brow" -> {
                val peak = max(0f, peakMax[0] - baseBrow)
                if (peak >= neutralNoise[0] + 0.02f) {
                    browThreshold = max(neutralNoise[0] + 0.015f, peak * 0.75f).coerceIn(0.10f, 0.90f)
                    threshold = browThreshold
                    calibUpdatedBrow = "Done · $stamp"
                } else calibUpdatedBrow = "No clear peak · $stamp"
            }
            "pucker" -> {
                val peak = max(0f, peakMax[1] - basePucker)
                if (peak >= neutralNoise[1] + 0.02f) {
                    puckerThreshold = max(neutralNoise[1] + 0.015f, peak * 0.75f).coerceIn(0.10f, 0.90f)
                    threshold = puckerThreshold
                    calibUpdatedPucker = "Done · $stamp"
                } else calibUpdatedPucker = "No clear peak · $stamp"
            }
            "gazeRight" -> {
                val peak = max(0f, peakMax[2] - baseGazeRight)
                if (peak >= neutralNoise[2] + 0.03f) {
                    gazeRightThreshold = max(neutralNoise[2] + 0.025f, peak * 0.75f).coerceIn(0.12f, 0.90f)
                    threshold = gazeRightThreshold
                    calibUpdatedGazeRight = "Done · $stamp"
                } else calibUpdatedGazeRight = "No clear peak · $stamp"
            }
            "gazeLeft" -> {
                val peak = max(0f, peakMax[3] - baseGazeLeft)
                if (peak >= neutralNoise[3] + 0.03f) {
                    gazeLeftThreshold = max(neutralNoise[3] + 0.025f, peak * 0.75f).coerceIn(0.12f, 0.90f)
                    threshold = gazeLeftThreshold
                    calibUpdatedGazeLeft = "Done · $stamp"
                } else calibUpdatedGazeLeft = "No clear peak · $stamp"
            }
        }
        savePrefs()
        listener?.onCalibrationDone(step, stamp, threshold)
    }

    private fun updateBrowTimer(isOn: Boolean, now: Long) {
        when (browTimer.state) {
            0 -> if (isOn) {
                browTimer.state = 1
                browTimer.start = now
            }
            1 -> if (!isOn) {
                val duration = now - browTimer.start
                val frames = browActiveFrames
                browTimer.state = 0
                browTimer.start = 0L
                if (duration >= browMinHoldMs && frames >= 2 && duration <= browMaxHoldMs) {
                    fire(true, "EYEBROW LIFT", now)
                }
            } else if (now - browTimer.start > browMaxHoldMs) {
                browTimer.state = 2
            }
            2 -> if (!isOn) browTimer.state = 0
        }
    }

    private fun updateGazeTimer(t: Timer, isOn: Boolean, now: Long, isForward: Boolean, label: String) {
        if (t.state == 0) {
            if (isOn) { t.state = 1; t.start = now; t.fired = false }
        } else if (!isOn) {
            t.reset()
        } else if (!t.fired && now - t.start >= gazeHoldMs) {
            t.fired = true
            latchedGazeText = "$label DETECTED!"
            latchedGazeUntil = now + 500L
            fire(isForward, label, now)
        }
    }

    private fun updateDirectionLatch(isForward: Boolean, anyOn: Boolean, now: Long) {
        val latched = if (isForward) forwardLatched else backwardLatched
        if (!latched) return
        if (anyOn) {
            if (isForward) forwardReleaseAt = -1L else backwardReleaseAt = -1L
            return
        }
        val releaseAt = if (isForward) forwardReleaseAt else backwardReleaseAt
        if (releaseAt < 0L) {
            if (isForward) forwardReleaseAt = now else backwardReleaseAt = now
        } else if (now - releaseAt >= 120L) {
            if (isForward) { forwardLatched = false; forwardReleaseAt = -1L }
            else { backwardLatched = false; backwardReleaseAt = -1L }
        }
    }

    private fun fire(isForward: Boolean, label: String, now: Long) {
        if (captureStep != null) return
        if (isForward) {
            if (now - lastForwardFireAt < 400L) return
            if (forwardLatched) return
            forwardLatched = true
            forwardReleaseAt = -1L
            lastForwardFireAt = now
            val within = now - lastForwardTime <= multiWindowMs
            forwardBurst = if (within) forwardBurst + 1 else 1
            lastForwardTime = now
            if (forwardBurst > 1) multiFlashUntil = now + 650L
            dispatch(true, forwardBurst, label)
        } else {
            if (now - lastBackwardFireAt < 400L) return
            if (backwardLatched) return
            backwardLatched = true
            backwardReleaseAt = -1L
            lastBackwardFireAt = now
            val within = now - lastBackwardTime <= multiWindowMs
            backwardBurst = if (within) backwardBurst + 1 else 1
            lastBackwardTime = now
            if (backwardBurst > 1) multiFlashUntil = now + 650L
            dispatch(false, backwardBurst, label)
        }
    }

    private fun dispatch(isForward: Boolean, count: Int, label: String) {
        val burstLabel = if (count > 1) "$label x$count" else label
        val svc = SwipeAccessibilityService.instance
        if (svc == null) {
            lastActionText = "$burstLabel → accessibility service is off"
            Notifier.gesture(context, lastActionText ?: burstLabel)
            return
        }
        val short = svc.isShortFormActive()
        val long = !short && svc.isLongFormVideoActive()
        lastActionText = when {
            short && scrollEnabled -> {
                if (isForward) svc.swipeUp() else svc.swipeDown()
                "$burstLabel → ${if (isForward) "NEXT" else "BACK"}"
            }
            long && seekEnabled -> {
                val amount = (if (isForward) 1 else -1) * count * 10
                svc.doubleTapSeekSteps(isForward, count)
                "$burstLabel → SEEK ${if (amount > 0) "+" else ""}${amount}s"
            }
            short -> "$burstLabel → scrolling is off"
            long -> "$burstLabel → seeking is off"
            else -> "$burstLabel → ignored (no Shorts or video)"
        }
        Notifier.gesture(context, lastActionText ?: burstLabel)
    }

    fun release() {
        faceLandmarker?.close()
        faceLandmarker = null
        workerThread.quitSafely()
    }

    companion object {
        private const val TAG = "GestureEngine"
        private const val SNAPSHOT_INTERVAL_MS = 40L
    }
}