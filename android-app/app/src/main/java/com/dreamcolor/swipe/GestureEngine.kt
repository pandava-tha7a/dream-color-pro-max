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
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.min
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

    var browThreshold = 0.26f
    var puckerThreshold = 0.30f
    var gazeRightThreshold = 0.40f
    var gazeLeftThreshold = 0.40f
    var browMinHoldMs = 50L
    var browMaxHoldMs = 1500L
    var puckerHoldMs = 120L
    var gazeHoldMs = 480L
    var multiWindowMs = 900L
    var cooldownMs = 150L

    var baselineBrow = 0f
    var baselinePucker = 0f
    var baselineGazeRight = 0f
    var baselineGazeLeft = 0f

    var forwardBrow = true
    var forwardGazeRight = true
    var backwardPucker = true
    var backwardGazeLeft = true

    var contentMode = "auto"
    var adMode = false

    var calibUpdatedNeutral: String = "Not calibrated"
    var calibUpdatedBrow: String = "Not calibrated"
    var calibUpdatedPucker: String = "Not calibrated"
    var calibUpdatedGazeRight: String = "Not calibrated"
    var calibUpdatedGazeLeft: String = "Not calibrated"

    @Volatile private var captureStep: String? = null
    @Volatile private var captureEndAt = 0L
    private var capN = 0
    private var capSum = floatArrayOf(0f, 0f, 0f, 0f)
    private var capMax = floatArrayOf(0f, 0f, 0f, 0f)
    private var capPeak = floatArrayOf(0f, 0f, 0f, 0f)

    private var browActive = false
    private var browStart = 0L
    private var browCandidateFrames = 0
    private var browReleaseFrames = 0
    private var browFired = false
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
        browThreshold = prefs.getFloat("browThreshold", 0.26f)
        puckerThreshold = prefs.getFloat("puckerThreshold", 0.30f)
        gazeRightThreshold = prefs.getFloat("gazeRightThreshold", 0.40f)
        gazeLeftThreshold = prefs.getFloat("gazeLeftThreshold", 0.40f)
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
                .build()
            val options = FaceLandmarker.FaceLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.IMAGE)
                .setOutputFaceBlendshapes(true)
                .setNumFaces(1)
                .build()
            faceLandmarker = FaceLandmarker.createFromOptions(context, options)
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
            capN = 0
            capSum = floatArrayOf(0f, 0f, 0f, 0f)
            capMax = floatArrayOf(0f, 0f, 0f, 0f)
            capPeak = floatArrayOf(0f, 0f, 0f, 0f)
        }
    }

    fun processBitmap(bitmap: Bitmap) {
        if (!modelReady || faceLandmarker == null || !busy.compareAndSet(false, true)) {
            bitmap.recycle()
            return
        }
        val frameW = bitmap.width
        val frameH = bitmap.height
        val hasListener = listener != null
        workerHandler.post {
            var previewCopy: Bitmap? = null
            try {
                val mpImage = BitmapImageBuilder(bitmap).build()
                val result = faceLandmarker?.detect(mpImage)
                val landmarks = result?.faceLandmarks()?.firstOrNull().orEmpty()
                val categories = result?.faceBlendshapes()?.orElse(null)?.firstOrNull().orEmpty()
                // The camera service already supplies a small analysis bitmap. Make an
                // independent preview copy: createScaledBitmap may return the input when
                // dimensions match, which would otherwise be recycled in finally below.
                if (hasListener && listener != null) {
                    previewCopy = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                }
                handleResult(landmarks, categories, frameW, frameH, previewCopy)
            } catch (e: Exception) {
                Log.e(TAG, "detect error", e)
                previewCopy?.recycle()
            } finally {
                bitmap.recycle()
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

    private fun handleResult(
        landmarks: List<NormalizedLandmark>,
        categories: List<Category>,
        frameW: Int,
        frameH: Int,
        previewBitmap: Bitmap?
    ) {
        val now = SystemClock.uptimeMillis()
        val points = landmarks.map { LandmarkPoint(it.x(), it.y()) }

        if (categories.isEmpty()) {
            listener?.onSnapshot(
                EngineSnapshot(
                    landmarks = points,
                    frameWidth = frameW,
                    frameHeight = frameH,
                    previewBitmap = previewBitmap,
                    lastActionText = lastActionText,
                    faceDetected = false
                )
            )
            return
        }

        val map = HashMap<String, Float>(categories.size)
        for (c in categories) map[c.categoryName()] = c.score()

        val jawOpen = map["jawOpen"] ?: 0f
        val mouthFunnel = map["mouthFunnel"] ?: 0f
        val browInner = map["browInnerUp"] ?: 0f
        val browOuterL = map["browOuterUpLeft"] ?: 0f
        val browOuterR = map["browOuterUpRight"] ?: 0f
        val outerBrow = (browOuterL + browOuterR) / 2f
        val jawPenalty = maxOf(0f, jawOpen - 0.20f) * 0.8f
        val rawBrow = ((browInner * 0.8f + browOuterL + browOuterR) / 2.8f - jawPenalty).coerceIn(0f, 1f)
        val rawPucker = map["mouthPucker"] ?: 0f
        val rawGazeRight = ((map["eyeLookInLeft"] ?: 0f) + (map["eyeLookOutRight"] ?: 0f)) / 2f
        val rawGazeLeft = ((map["eyeLookOutLeft"] ?: 0f) + (map["eyeLookInRight"] ?: 0f)) / 2f
        val rawEyeDown = ((map["eyeLookDownLeft"] ?: 0f) + (map["eyeLookDownRight"] ?: 0f)) / 2f

        val geo = headGeometry(landmarks)
        val headDown = geo != null && geo.verticalRatio > 0.70f
        val lookingDown = rawEyeDown > 0.55f || headDown
        val mouthWideOpen = jawOpen > 0.32f || mouthFunnel > 0.45f
        val headCentered = geo == null || geo.lateralRatio <= 0.25f

        val activeStep = captureStep
        if (activeStep != null) {
            val vals = floatArrayOf(rawBrow, rawPucker, rawGazeRight, rawGazeLeft)
            val idx = when (activeStep) {
                "neutral" -> -1
                "brow" -> 0
                "pucker" -> 1
                "gazeRight" -> 2
                else -> 3
            }
            if (activeStep == "neutral") {
                capN++
                for (i in 0..3) {
                    capSum[i] += vals[i]
                    capMax[i] = maxOf(capMax[i], vals[i])
                }
            } else {
                capPeak[idx] = maxOf(capPeak[idx], vals[idx])
            }
            val remaining = (captureEndAt - now).coerceAtLeast(0L)
            val rawShown = if (idx >= 0) vals[idx] else rawBrow
            listener?.onCalibrationTick(activeStep, remaining, rawShown)
            if (now >= captureEndAt) {
                finishCaptureStep(activeStep)
                captureStep = null
            }
        }

        val browScore = (rawBrow - baselineBrow).coerceIn(0f, 1f)
        val puckerScore = (rawPucker - baselinePucker).coerceIn(0f, 1f)
        val gazeRightScore = (rawGazeRight - baselineGazeRight).coerceIn(0f, 1f)
        val gazeLeftScore = (rawGazeLeft - baselineGazeLeft).coerceIn(0f, 1f)

        val browEligible = !lookingDown && !mouthWideOpen && outerBrow >= 0.08f
        val browReleaseThreshold = browThreshold * 0.58f
        if (!browEligible) {
            browActive = false
            browCandidateFrames = 0
            browReleaseFrames = 0
            browStart = 0L
            // A suppressed pose is not a valid release gesture; clear the activation
            // only after suppression, so returning upright cannot replay an old raise.
            browFired = false
        } else {
            browActive = if (browActive) browScore >= browReleaseThreshold
                         else browScore >= browThreshold
            if (browActive) {
                browReleaseFrames = 0
                if (!browFired) {
                    browCandidateFrames++
                    if (browCandidateFrames >= 2) {
                        browFired = true
                        browStart = now
                        if (forwardBrow) triggerDirection(true, "EYEBROW", now)
                    }
                }
            } else {
                browCandidateFrames = 0
                if (browFired) {
                    browReleaseFrames++
                    if (browReleaseFrames >= 2) {
                        browFired = false
                        browReleaseFrames = 0
                        browStart = 0L
                    }
                } else {
                    browReleaseFrames = 0
                    browStart = 0L
                }
            }
        }
        val browOn = browActive

        val puckerOn = !mouthWideOpen && (if (puckerActive) puckerScore >= puckerThreshold * 0.65f else puckerScore >= puckerThreshold)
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

        val forwardActive = (forwardBrow && browOn) || (forwardGazeRight && gazeRightOn)
        val backwardActive = (backwardPucker && puckerOn) || (backwardGazeLeft && gazeLeftOn)

        updateLatch(true, forwardActive, now)
        updateLatch(false, backwardActive, now)

        if (backwardPucker && puckerOn && !puckerFired && now - puckerStart >= puckerHoldMs) {
            puckerFired = true
            triggerDirection(false, "PUCKER", now)
        }

        if (forwardGazeRight) {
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
        }
        if (backwardGazeLeft) {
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
        }

        val latchedLabel = if (now < latchedGazeUntil) latchedGazeText else null
        listener?.onSnapshot(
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
    }

    private fun finishCaptureStep(step: String) {
        val stamp = android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis()).toString()
        var thresholdShown = 0f
        when (step) {
            "neutral" -> if (capN > 0) {
                baselineBrow = capSum[0] / capN
                baselinePucker = capSum[1] / capN
                baselineGazeRight = capSum[2] / capN
                baselineGazeLeft = capSum[3] / capN
                calibUpdatedNeutral = "Done · $stamp"
            }
            "brow" -> {
                val peak = maxOf(0f, capPeak[0] - baselineBrow)
                val noise = maxOf(0f, capMax[0] - baselineBrow)
                browThreshold = maxOf(noise + 0.02f, peak * 0.80f).coerceIn(0.18f, 0.85f)
                calibUpdatedBrow = "Done · $stamp"
                thresholdShown = browThreshold
            }
            "pucker" -> {
                val peak = maxOf(0f, capPeak[1] - baselinePucker)
                val noise = maxOf(0f, capMax[1] - baselinePucker)
                puckerThreshold = maxOf(noise + 0.02f, peak * 0.80f).coerceIn(0.22f, 0.85f)
                calibUpdatedPucker = "Done · $stamp"
                thresholdShown = puckerThreshold
            }
            "gazeRight" -> {
                val peak = maxOf(0f, capPeak[2] - baselineGazeRight)
                val noise = maxOf(0f, capMax[2] - baselineGazeRight)
                gazeRightThreshold = maxOf(noise + 0.03f, peak * 0.80f).coerceIn(0.28f, 0.85f)
                calibUpdatedGazeRight = "Done · $stamp"
                thresholdShown = gazeRightThreshold
            }
            "gazeLeft" -> {
                val peak = maxOf(0f, capPeak[3] - baselineGazeLeft)
                val noise = maxOf(0f, capMax[3] - baselineGazeLeft)
                gazeLeftThreshold = maxOf(noise + 0.03f, peak * 0.80f).coerceIn(0.28f, 0.85f)
                calibUpdatedGazeLeft = "Done · $stamp"
                thresholdShown = gazeLeftThreshold
            }
        }
        savePrefs()
        listener?.onCalibrationDone(step, stamp, thresholdShown)
    }

    private fun updateLatch(isForward: Boolean, active: Boolean, now: Long) {
        val latched = if (isForward) forwardLatched else backwardLatched
        val relAt = if (isForward) forwardReleaseAt else backwardReleaseAt
        if (!latched) return
        if (active) {
            if (isForward) forwardReleaseAt = 0L else backwardReleaseAt = 0L
        } else if (relAt == 0L) {
            if (isForward) forwardReleaseAt = now else backwardReleaseAt = now
        } else if (now - relAt >= 120L) {
            if (isForward) {
                forwardLatched = false
                forwardReleaseAt = 0L
            } else {
                backwardLatched = false
                backwardReleaseAt = 0L
            }
        }
    }

    private fun triggerDirection(isForward: Boolean, label: String, now: Long) {
        val latch = if (isForward) forwardLatched else backwardLatched
        if (latch) return
        if (isForward) {
            forwardLatched = true
            forwardReleaseAt = 0L
        } else {
            backwardLatched = true
            backwardReleaseAt = 0L
        }

        // Never accumulate short-form actions. One activation maps to one command.
        // The activation latch above handles hold/repeat; this small debounce only
        // protects against noisy opposing detections arriving on adjacent frames.
        if (now - lastCommandTime < cooldownMs) return
        lastCommandTime = now

        val svc = SwipeAccessibilityService.instance
        val mode = if (adMode) "ad" else contentMode
        val resultText = svc?.handleGestureDirection(isForward, 1, adMode, mode)
            ?: "$label → service unavailable"
        lastActionText = resultText
    }

    companion object {
        private const val TAG = "GestureEngine"
    }
}
