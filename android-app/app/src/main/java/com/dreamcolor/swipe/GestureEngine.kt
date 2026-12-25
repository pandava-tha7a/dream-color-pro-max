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
import kotlin.math.max

class GestureEngine(private val context: Context) {

    data class LandmarkPoint(val x: Float, val y: Float)

    data class EngineSnapshot(
        val landmarks: List<LandmarkPoint> = emptyList(),
        val frameWidth: Int = 0,
        val frameHeight: Int = 0,
        val previewBitmap: Bitmap? = null,
        val browScore: Float = 0f,
        val puckerScore: Float = 0f,
        val browThreshold: Float = 0f,
        val puckerThreshold: Float = 0f,
        val browOn: Boolean = false,
        val puckerOn: Boolean = false,
        val suppressed: String? = null,
        val lastActionText: String? = null,
        val paused: Boolean = false,
        val faceDetected: Boolean = false
    )

    interface Listener {
        fun onSnapshot(snapshot: EngineSnapshot)
        fun onModelStatus(status: String, isError: Boolean)
        fun onCalibrationTick(step: String, big: String, small: String) {}
        fun onCalibrationDone(step: String, stamp: String, threshold: Float) {}
    }

    @Volatile var listener: Listener? = null

    @Volatile var modelReady: Boolean = false
        private set
    @Volatile var modelStatusText: String = "loading..."
        private set
    @Volatile var paused: Boolean = false
        private set

    private val prefs: SharedPreferences =
        context.getSharedPreferences("engine_v5", Context.MODE_PRIVATE)
    private val workerThread = HandlerThread("FaceEngine").apply { start() }
    private val workerHandler = Handler(workerThread.looper)
    private val busy = AtomicBoolean(false)
    private var faceLandmarker: FaceLandmarker? = null
    private var lastTimestampMs = 0L

    @Volatile var browThreshold = 0.30f
    @Volatile var puckerThreshold = 0.30f
    @Volatile var baseBrow = 0f
    @Volatile var basePucker = 0f
    @Volatile var baseEyeDown = 0f
    @Volatile var noiseBrow = 0.02f
    @Volatile var noisePucker = 0.02f

    @Volatile var scrollEnabled = true
    @Volatile var seekEnabled = true

    @Volatile var calibUpdatedNeutral: String = "Not calibrated"
    @Volatile var calibUpdatedBrow: String = "Not calibrated"
    @Volatile var calibUpdatedPucker: String = "Not calibrated"

    @Volatile private var captureStep: String? = null
    @Volatile private var captureEndAt = 0L
    @Volatile private var captureReadyUntil = 0L
    private val neutralBrow = ArrayList<Float>()
    private val neutralPucker = ArrayList<Float>()
    private val neutralEye = ArrayList<Float>()
    private var peakBrow = 0f
    private var peakPucker = 0f

    private val browT = Trigger()
    private val puckerT = Trigger()

    private var lastActionText: String? = null
    private var lastSnapshotSentAt = 0L

    private class Trigger {
        var above = 0
        var active = false
        var lastFireAt = -1_000_000L

        fun reset() {
            above = 0
            active = false
        }

        fun update(delta: Float, threshold: Float, blocked: Boolean, now: Long): Boolean {
            if (blocked) {
                above = 0
                if (delta < threshold * RELEASE_RATIO) active = false
                return false
            }
            if (delta >= threshold) {
                above++
                if (!active && above >= ONSET_FRAMES) {
                    active = true
                    if (now - lastFireAt >= COOLDOWN_MS) {
                        lastFireAt = now
                        return true
                    }
                }
            } else {
                above = 0
                if (delta < threshold * RELEASE_RATIO) active = false
            }
            return false
        }

        companion object {
            const val ONSET_FRAMES = 2
            const val COOLDOWN_MS = 450L
            const val RELEASE_RATIO = 0.6f
        }
    }

    init {
        loadPrefs()
        workerHandler.post { loadModel() }
    }

    fun loadPrefs() {
        browThreshold = prefs.getFloat("browThreshold", 0.30f)
        puckerThreshold = prefs.getFloat("puckerThreshold", 0.30f)
        baseBrow = prefs.getFloat("baseBrow", 0f)
        basePucker = prefs.getFloat("basePucker", 0f)
        baseEyeDown = prefs.getFloat("baseEyeDown", 0f)
        noiseBrow = prefs.getFloat("noiseBrow", 0.02f)
        noisePucker = prefs.getFloat("noisePucker", 0.02f)
        scrollEnabled = prefs.getBoolean("scrollEnabled", true)
        seekEnabled = prefs.getBoolean("seekEnabled", true)
        calibUpdatedNeutral = prefs.getString("upd_neutral", "Not calibrated") ?: "Not calibrated"
        calibUpdatedBrow = prefs.getString("upd_brow", "Not calibrated") ?: "Not calibrated"
        calibUpdatedPucker = prefs.getString("upd_pucker", "Not calibrated") ?: "Not calibrated"
    }

    fun savePrefs() {
        prefs.edit()
            .putFloat("browThreshold", browThreshold)
            .putFloat("puckerThreshold", puckerThreshold)
            .putFloat("baseBrow", baseBrow)
            .putFloat("basePucker", basePucker)
            .putFloat("baseEyeDown", baseEyeDown)
            .putFloat("noiseBrow", noiseBrow)
            .putFloat("noisePucker", noisePucker)
            .putBoolean("scrollEnabled", scrollEnabled)
            .putBoolean("seekEnabled", seekEnabled)
            .putString("upd_neutral", calibUpdatedNeutral)
            .putString("upd_brow", calibUpdatedBrow)
            .putString("upd_pucker", calibUpdatedPucker)
            .apply()
    }

    fun setPaused(value: Boolean) {
        paused = value
        SwipeAccessibilityService.paused = value
        browT.reset()
        puckerT.reset()
        lastActionText = if (value) "paused" else "resumed"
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
                neutralBrow.clear()
                neutralPucker.clear()
                neutralEye.clear()
            }
            peakBrow = 0f
            peakPucker = 0f
            browT.reset()
            puckerT.reset()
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
            browT.reset()
            puckerT.reset()
            return emit(sink, preview, points, frameW, frameH, false, 0f, 0f, false, false, null)
        }

        val m = HashMap<String, Float>(categories.size)
        for (c in categories) m[c.categoryName()] = c.score()
        fun g(key: String): Float = m[key] ?: 0f

        val rawBrow = (g("browInnerUp") + g("browOuterUpLeft") + g("browOuterUpRight")) / 3f
        val rawPucker = g("mouthPucker")
        val rawEyeDown = (g("eyeLookDownLeft") + g("eyeLookDownRight")) / 2f
        val jaw = g("jawOpen")

        val calibrating = captureStep != null
        if (calibrating) accumulateCalibration(rawBrow, rawPucker, rawEyeDown, now)

        val browDelta = rawBrow - baseBrow
        val puckerDelta = rawPucker - basePucker
        val lookingDown = (rawEyeDown - baseEyeDown) > LOOK_DOWN_MARGIN
        val mouthOpen = jaw > MOUTH_OPEN_LIMIT

        if (!calibrating) {
            val browFire = browT.update(browDelta, browThreshold, lookingDown || mouthOpen, now)
            val puckerFire = puckerT.update(puckerDelta, puckerThreshold, mouthOpen, now)
            if (browFire && !paused) onGesture(true)
            if (puckerFire && !paused) onGesture(false)
        }

        val suppressed = when {
            lookingDown -> "looking down"
            mouthOpen -> "mouth open"
            else -> null
        }
        return emit(
            sink, preview, points, frameW, frameH, true,
            browDelta.coerceIn(0f, 1f), puckerDelta.coerceIn(0f, 1f),
            browT.active, puckerT.active, suppressed
        )
    }

    private fun emit(
        sink: Listener?,
        preview: Bitmap?,
        points: List<LandmarkPoint>,
        frameW: Int,
        frameH: Int,
        faceDetected: Boolean,
        browScore: Float,
        puckerScore: Float,
        browOn: Boolean,
        puckerOn: Boolean,
        suppressed: String?
    ): Boolean {
        if (sink == null || preview == null) return false
        sink.onSnapshot(
            EngineSnapshot(
                landmarks = points,
                frameWidth = frameW,
                frameHeight = frameH,
                previewBitmap = preview,
                browScore = browScore,
                puckerScore = puckerScore,
                browThreshold = browThreshold,
                puckerThreshold = puckerThreshold,
                browOn = browOn,
                puckerOn = puckerOn,
                suppressed = suppressed,
                lastActionText = lastActionText,
                paused = paused,
                faceDetected = faceDetected
            )
        )
        return true
    }

    private fun accumulateCalibration(rawBrow: Float, rawPucker: Float, rawEye: Float, now: Long) {
        val step = captureStep ?: return
        if (now < captureReadyUntil) {
            val secs = (captureReadyUntil - now) / 1000L + 1L
            listener?.onCalibrationTick(step, secs.toString(), "Get ready")
            return
        }
        when (step) {
            "neutral" -> {
                neutralBrow.add(rawBrow)
                neutralPucker.add(rawPucker)
                neutralEye.add(rawEye)
            }
            "brow" -> peakBrow = max(peakBrow, rawBrow)
            "pucker" -> peakPucker = max(peakPucker, rawPucker)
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
        else -> "Pucker lips minimally"
    }

    private fun median(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val s = values.sorted()
        return s[s.size / 2]
    }

    private fun percentile(values: List<Float>, p: Float): Float {
        if (values.isEmpty()) return 0f
        val s = values.sorted()
        return s[((s.size - 1) * p).toInt().coerceIn(0, s.size - 1)]
    }

    private fun finishCalibrationStep(step: String) {
        val stamp = android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis()).toString()
        var threshold = 0f
        when (step) {
            "neutral" -> {
                if (neutralBrow.isNotEmpty()) {
                    baseBrow = median(neutralBrow)
                    basePucker = median(neutralPucker)
                    baseEyeDown = median(neutralEye)
                    noiseBrow = max(0.02f, percentile(neutralBrow, 0.95f) - baseBrow)
                    noisePucker = max(0.02f, percentile(neutralPucker, 0.95f) - basePucker)
                    calibUpdatedNeutral = "Done · $stamp"
                } else {
                    calibUpdatedNeutral = "No face · $stamp"
                }
            }
            "brow" -> {
                val peak = peakBrow - baseBrow
                if (peak >= noiseBrow + 0.04f) {
                    browThreshold = max(noiseBrow + 0.03f, peak * 0.65f).coerceIn(0.08f, 0.90f)
                    threshold = browThreshold
                    calibUpdatedBrow = "Done · $stamp"
                } else {
                    calibUpdatedBrow = "Raise a little more · $stamp"
                }
            }
            "pucker" -> {
                val peak = peakPucker - basePucker
                if (peak >= noisePucker + 0.04f) {
                    puckerThreshold = max(noisePucker + 0.03f, peak * 0.65f).coerceIn(0.08f, 0.90f)
                    threshold = puckerThreshold
                    calibUpdatedPucker = "Done · $stamp"
                } else {
                    calibUpdatedPucker = "Pucker a little more · $stamp"
                }
            }
        }
        savePrefs()
        listener?.onCalibrationDone(step, stamp, threshold)
    }

    private fun onGesture(forward: Boolean) {
        val label = if (forward) "EYEBROW" else "PUCKER"
        val svc = SwipeAccessibilityService.instance
        if (svc == null) {
            lastActionText = "$label → accessibility service is off"
            Notifier.gesture(context, lastActionText ?: label)
            return
        }
        val kind = svc.screenKind()
        lastActionText = when (kind) {
            SwipeAccessibilityService.ScreenKind.LONG_VIDEO -> {
                if (!seekEnabled) {
                    "$label → seek is off"
                } else {
                    svc.doubleTapSeekSteps(forward, 1)
                    if (forward) "$label → SEEK +10s" else "$label → SEEK -10s"
                }
            }
            else -> {
                if (!scrollEnabled) {
                    "$label → scroll is off"
                } else {
                    if (forward) svc.swipeUp() else svc.swipeDown()
                    if (forward) "$label → NEXT" else "$label → BACK"
                }
            }
        }
        Notifier.gesture(context, lastActionText ?: label)
    }

    fun release() {
        faceLandmarker?.close()
        faceLandmarker = null
        workerThread.quitSafely()
    }

    companion object {
        private const val TAG = "GestureEngine"
        private const val SNAPSHOT_INTERVAL_MS = 40L
        private const val LOOK_DOWN_MARGIN = 0.22f
        private const val MOUTH_OPEN_LIMIT = 0.35f
    }
}