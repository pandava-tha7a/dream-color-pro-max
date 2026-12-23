package com.dreamcolor.swipe

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class SwipeAccessibilityService : AccessibilityService() {
    private data class TraversalBudget(var visitedNodes: Int = 0)

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var autoSkipHandler: Handler? = null

    private var autoSkipThread: HandlerThread? = null

    @Volatile
    private var seekInProgress = false

    @Volatile
    private var autoSkipEnabled = true

    @Volatile
    var autoSkipCount = 0
        private set

    @Volatile
    private var lastAutoSkipTime = 0L

    @Volatile
    private var lastSkipScanTime = 0L

    @Volatile
    private var autoSkipClickInProgress = false

    @Volatile
    private var skipScanInProgress = false

    @Volatile
    var lastAutoSkipResult = "never"
        private set

    @Volatile
    var lastSeekAction = "none"
        private set

    @Volatile
    var lastSeekSteps = 0
        private set

    @Volatile
    var lastSeekMethod = "none"
        private set

    @Volatile
    var lastSeekCompleted = false
        private set

    @Volatile
    var lastSeekReason = "none"
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        if (autoSkipThread == null) {
            val thread = HandlerThread("AutoSkip").apply { start() }
            autoSkipThread = thread
            autoSkipHandler = Handler(thread.looper)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val accessibilityEvent = event ?: return
        if (
            !autoSkipEnabled ||
            accessibilityEvent.packageName?.toString() != YOUTUBE_PACKAGE ||
            (
                accessibilityEvent.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
                    accessibilityEvent.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                ) ||
            seekInProgress
        ) {
            return
        }
        requestSkipScan(force = false) {}
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        mainHandler.removeCallbacksAndMessages(null)
        seekInProgress = false
        autoSkipHandler?.removeCallbacksAndMessages(null)
        autoSkipThread?.quitSafely()
        autoSkipHandler = null
        autoSkipThread = null
        super.onDestroy()
    }

    fun swipeUp() {
        if (!mainHandler.post {
                if (!isShortFormActive()) {
                    Log.i(TAG, "IGNORED: active screen is not Shorts/Reels")
                } else {
                    dispatchSwipe(startAtBottom = true)
                }
            }
        ) {
            Log.e(TAG, "Unable to schedule swipe-up gesture")
        }
    }

    fun swipeDown() {
        if (!mainHandler.post {
                if (!isShortFormActive()) {
                    Log.i(TAG, "IGNORED: active screen is not Shorts/Reels")
                } else {
                    dispatchSwipe(startAtBottom = false)
                }
            }
        ) {
            Log.e(TAG, "Unable to schedule swipe-down gesture")
        }
    }

    private fun getActiveRoot(): AccessibilityNodeInfo? = rootInActiveWindow

    fun isShortFormActive(): Boolean {
        val root = getActiveRoot() ?: return false
        val packageName = root.packageName?.toString() ?: return false
        return packageName in SHORT_FORM_PACKAGES &&
            containsAnyMarker(root, SHORT_FORM_MARKERS)
    }

    fun isLongFormVideoActive(): Boolean {
        val root = getActiveRoot() ?: return false
        val packageName = root.packageName?.toString() ?: return false
        return packageName in LONG_FORM_PACKAGES && !isShortFormActive()
    }

    fun doubleTapSeek(forward: Boolean): Boolean =
        mainHandler.post { startSeekSequence(forward, 1) }

    fun doubleTapSeekSteps(forward: Boolean, steps: Int) {
        if (!mainHandler.post { startSeekSequence(forward, maxOf(1, steps)) }) {
            Log.e(TAG, "Unable to schedule multi-step seek")
        }
    }

    private fun startSeekSequence(forward: Boolean, steps: Int) {
        if (seekInProgress) {
            Log.i(TAG, "IGNORED seek: another seek is in progress")
            return
        }
        lastSeekAction = if (forward) "forward" else "backward"
        lastSeekSteps = steps
        lastSeekMethod = "none"
        lastSeekCompleted = false
        lastSeekReason = "in_progress"
        if (!isLongFormVideoActive()) {
            Log.i(TAG, "IGNORED seek: not in long-form player")
            lastSeekReason = "not_long_form"
            return
        }

        seekInProgress = true
        val ratio = if (forward) FORWARD_SEEK_RATIO else BACKWARD_SEEK_RATIO
        var completedSteps = 0
        var usedMediaKey = false

        fun dispatchNextStep() {
            if (!isLongFormVideoActive()) {
                Log.i(TAG, "IGNORED seek step: no longer in a long-form player")
                finishSeekSequence(completed = false, reason = "not_long_form")
                return
            }
            val metrics = resources.displayMetrics
            val bounds = findPlayerBounds() ?: Rect(
                0,
                (metrics.heightPixels * FALLBACK_TOP_RATIO).toInt(),
                metrics.widthPixels,
                (metrics.heightPixels * FALLBACK_BOTTOM_RATIO).toInt()
            )
            val x = bounds.left + bounds.width() * ratio
            val y = bounds.centerY().toFloat()
            dispatchSeekDoubleTap(x, y, forward) { method, completed, reason ->
                if (method == "mediaKey") {
                    usedMediaKey = true
                }
                lastSeekMethod = if (usedMediaKey) "mediaKey" else method
                if (!completed) {
                    finishSeekSequence(completed = false, reason = reason)
                    return@dispatchSeekDoubleTap
                }

                completedSteps++
                if (completedSteps >= steps) {
                    finishSeekSequence(completed = true, reason = reason)
                } else if (!mainHandler.postDelayed(
                        { dispatchNextStep() },
                        SEEK_STEP_SPACING_MS
                    )
                ) {
                    finishSeekSequence(completed = false, reason = "step_schedule_failed")
                }
            }
        }

        dispatchNextStep()
    }

    fun triggerAutoSkipNow(): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return requestSkipScan(force = true) {}
        }

        val completed = CountDownLatch(1)
        val result = AtomicBoolean(false)
        if (!mainHandler.post {
                val accepted = requestSkipScan(force = true) { clicked ->
                    result.set(clicked)
                    completed.countDown()
                }
                if (!accepted) {
                    completed.countDown()
                }
            }
        ) {
            Log.e(TAG, "Unable to schedule an immediate YouTube skip scan")
            lastAutoSkipResult = "scan_unavailable"
            return false
        }
        if (!completed.await(SKIP_REQUEST_WAIT_MS, TimeUnit.MILLISECONDS)) {
            lastAutoSkipResult = "scan_timeout"
            return false
        }
        return result.get()
    }

    fun playerBoundsText(): String =
        findPlayerBounds()?.let {
            "${it.left},${it.top},${it.right},${it.bottom}"
        } ?: "none"

    fun statusText(): String {
        val packageName = getActiveRoot()?.packageName?.toString() ?: "unknown"
        return "OK shortForm=${isShortFormActive()} " +
            "longForm=${isLongFormVideoActive()} pkg=$packageName " +
            "playerBounds=${playerBoundsText()} lastSeek=$lastSeekAction " +
            "steps=$lastSeekSteps method=$lastSeekMethod " +
            "completed=$lastSeekCompleted reason=$lastSeekReason " +
            "autoSkips=$autoSkipCount"
    }

    private fun requestSkipScan(
        force: Boolean,
        onComplete: (Boolean) -> Unit
    ): Boolean {
        if (seekInProgress) {
            lastAutoSkipResult = "seek_in_progress"
            onComplete(false)
            return false
        }
        if (skipScanInProgress || autoSkipClickInProgress) {
            onComplete(false)
            return false
        }
        val now = SystemClock.uptimeMillis()
        if (
            !force &&
            lastSkipScanTime > 0L &&
            now - lastSkipScanTime < SKIP_SCAN_INTERVAL_MS
        ) {
            onComplete(false)
            return false
        }

        val root = getActiveRoot()
        if (root == null) {
            lastAutoSkipResult = "window_unavailable"
            onComplete(false)
            return false
        }
        if (root.packageName?.toString() != YOUTUBE_PACKAGE) {
            lastAutoSkipResult = "not_youtube"
            root.recycle()
            onComplete(false)
            return false
        }
        val handler = autoSkipHandler
        if (handler == null) {
            root.recycle()
            lastAutoSkipResult = "scan_unavailable"
            onComplete(false)
            return false
        }
        lastSkipScanTime = now
        skipScanInProgress = true
        if (!handler.post {
                var clicked = false
                try {
                    clicked = scanForSkip(root)
                } catch (exception: Exception) {
                    Log.e(TAG, "YouTube auto-skip scan failed", exception)
                    autoSkipClickInProgress = false
                    lastAutoSkipResult = "scan_failed"
                } finally {
                    root.recycle()
                    skipScanInProgress = false
                }
                onComplete(clicked)
            }
        ) {
            root.recycle()
            skipScanInProgress = false
            lastAutoSkipResult = "scan_unavailable"
            onComplete(false)
            return false
        }
        return true
    }

    private fun scanForSkip(root: AccessibilityNodeInfo): Boolean {
        if (seekInProgress) {
            lastAutoSkipResult = "seek_in_progress"
            return false
        }
        if (autoSkipClickInProgress) {
            return false
        }
        if (lastAutoSkipTime > 0L && SystemClock.uptimeMillis() - lastAutoSkipTime <
            AUTO_SKIP_COOLDOWN_MS
        ) {
            lastAutoSkipResult = "cooldown"
            return false
        }
        if (root.packageName?.toString() != YOUTUBE_PACKAGE) {
            lastAutoSkipResult = "not_youtube"
            return false
        }
        val clicked = findAndClickSkip(root, 0)
        if (!clicked && !autoSkipClickInProgress) {
            lastAutoSkipResult = "not_found"
        }
        return clicked
    }

    private fun findAndClickSkip(root: AccessibilityNodeInfo, depth: Int): Boolean =
        findAndClickSkip(root, depth, TraversalBudget())

    private fun findAndClickSkip(
        node: AccessibilityNodeInfo,
        depth: Int,
        budget: TraversalBudget
    ): Boolean {
        if (depth > MAX_SKIP_SCAN_DEPTH || budget.visitedNodes >= MAX_SKIP_SCAN_NODES) {
            return false
        }
        budget.visitedNodes++

        val nodeBounds = Rect()
        node.getBoundsInScreen(nodeBounds)
        if (
            node.isVisibleToUser &&
            nodeBounds.width() > 0 &&
            nodeBounds.height() > 0 &&
            !isHugeContainer(nodeBounds) &&
            matchesSkipNode(node)
        ) {
            if (!autoSkipClickInProgress) {
                autoSkipClickInProgress = true
                val clickableNode = findClickableSkipAncestor(node)
                if (clickableNode != null) {
                    val clicked = try {
                        clickableNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    } catch (exception: Exception) {
                        Log.e(TAG, "Unable to click YouTube skip node", exception)
                        false
                    } finally {
                        if (clickableNode !== node) {
                            clickableNode.recycle()
                        }
                    }
                    if (clicked) {
                        recordAutoSkip()
                        return true
                    }
                }
                autoSkipClickInProgress = true
                if (dispatchSkipTap(nodeBounds)) {
                    return true
                }
                autoSkipClickInProgress = false
            }
        }

        for (index in 0 until node.childCount) {
            if (budget.visitedNodes >= MAX_SKIP_SCAN_NODES) {
                break
            }
            val child = node.getChild(index) ?: continue
            try {
                if (findAndClickSkip(child, depth + 1, budget)) {
                    return true
                }
            } finally {
                child.recycle()
            }
        }
        return false
    }

    private fun findClickableSkipAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var candidate: AccessibilityNodeInfo? = node
        var ownsCandidate = false
        repeat(MAX_CLICK_ANCESTOR_DEPTH) {
            val current = candidate ?: return null
            val bounds = Rect()
            current.getBoundsInScreen(bounds)
            if (
                current.isVisibleToUser &&
                current.isClickable &&
                bounds.width() > 0 &&
                bounds.height() > 0 &&
                !isHugeContainer(bounds)
            ) {
                return current
            }
            val parent = current.parent
            if (ownsCandidate) {
                current.recycle()
            }
            candidate = parent
            ownsCandidate = parent != null
        }
        if (ownsCandidate) {
            candidate?.recycle()
        }
        return null
    }

    private fun matchesSkipNode(node: AccessibilityNodeInfo): Boolean {
        val viewId = node.viewIdResourceName?.lowercase().orEmpty()
        if (viewId.contains("skip")) {
            return true
        }

        return listOf(node.text?.toString(), node.contentDescription?.toString())
            .filterNotNull()
            .any { value ->
                val normalized = value.trim().replace(WHITESPACE_REGEX, " ")
                SKIP_LABEL_REGEX.matches(normalized) ||
                    normalized.contains("skip ad", ignoreCase = true) ||
                    normalized.contains("skip ads", ignoreCase = true) ||
                    normalized.contains("skip video", ignoreCase = true)
            }
    }

    private fun isHugeContainer(bounds: Rect): Boolean {
        val metrics = resources.displayMetrics
        return bounds.width() >= metrics.widthPixels * MAX_SKIP_CONTAINER_WIDTH_RATIO &&
            bounds.height() >= metrics.heightPixels * MAX_SKIP_CONTAINER_HEIGHT_RATIO
    }

    private fun dispatchSkipTap(bounds: Rect): Boolean {
        val x = bounds.exactCenterX()
        val y = bounds.exactCenterY()
        val gesture = GestureDescription.Builder()
            .addStroke(
                GestureDescription.StrokeDescription(
                    Path().apply {
                        moveTo(x, y)
                        lineTo(x, y)
                    },
                    0L,
                    SKIP_TAP_DURATION_MS
                )
            )
            .build()
        val completed = CountDownLatch(1)
        val clicked = AtomicBoolean(false)
        return if (!mainHandler.post {
                if (seekInProgress) {
                    autoSkipClickInProgress = false
                    completed.countDown()
                    return@post
                }
                try {
                    val accepted = dispatchGesture(
                        gesture,
                        object : AccessibilityService.GestureResultCallback() {
                            override fun onCompleted(gestureDescription: GestureDescription) {
                                clicked.set(true)
                                recordAutoSkip()
                                completed.countDown()
                            }

                            override fun onCancelled(gestureDescription: GestureDescription) {
                                Log.w(TAG, "YouTube skip fallback tap was cancelled")
                                autoSkipClickInProgress = false
                                completed.countDown()
                            }
                        },
                        mainHandler
                    )
                    if (!accepted) {
                        autoSkipClickInProgress = false
                        completed.countDown()
                    }
                } catch (exception: Exception) {
                    Log.e(TAG, "Unable to dispatch YouTube skip tap", exception)
                    autoSkipClickInProgress = false
                    completed.countDown()
                }
            }
        ) {
            autoSkipClickInProgress = false
            false
        } else {
            if (!completed.await(SKIP_TAP_WAIT_MS, TimeUnit.MILLISECONDS)) {
                lastAutoSkipResult = "tap_timeout"
                autoSkipClickInProgress = false
            }
            clicked.get()
        }
    }

    private fun recordAutoSkip() {
        lastAutoSkipTime = SystemClock.uptimeMillis()
        autoSkipCount++
        autoSkipClickInProgress = false
        lastAutoSkipResult = "clicked"
        Log.i(TAG, "AutoSkip clicked")
    }

    private fun dispatchSwipe(startAtBottom: Boolean) {
        val metrics = resources.displayMetrics
        val centerX = metrics.widthPixels * 0.5f
        val upperY = metrics.heightPixels * 0.25f
        val lowerY = metrics.heightPixels * 0.75f
        val path = Path().apply {
            moveTo(centerX, if (startAtBottom) lowerY else upperY)
            lineTo(centerX, if (startAtBottom) upperY else lowerY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 250))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun dispatchSeekDoubleTap(
        x: Float,
        y: Float,
        forward: Boolean,
        onDone: (method: String, completed: Boolean, reason: String) -> Unit
    ) {
        var finished = false

        fun complete(method: String, completed: Boolean, reason: String) {
            if (!finished) {
                finished = true
                onDone(method, completed, reason)
            }
        }

        fun fallback(reason: String) {
            val completed = dispatchMediaKeyFallback(forward)
            complete(
                "mediaKey",
                completed,
                if (completed) "ok" else "${reason}_mediaKey_failed"
            )
        }

        fun dispatchTap(isSecondTap: Boolean) {
            if (finished) {
                return
            }
            val gesture = GestureDescription.Builder()
                .addStroke(
                    GestureDescription.StrokeDescription(
                        Path().apply {
                            moveTo(x, y)
                            lineTo(x, y)
                        },
                        0L,
                        TAP_DURATION_MS
                    )
                )
                .build()
            val callback = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription) {
                    if (finished) {
                        return
                    }
                    if (isSecondTap) {
                        complete("doubleTap", completed = true, reason = "ok")
                    } else if (!mainHandler.postDelayed(
                            { dispatchTap(isSecondTap = true) },
                            TAP_GAP_MS
                        )
                    ) {
                        complete("none", completed = false, reason = "tap_schedule_failed")
                    }
                }

                override fun onCancelled(gestureDescription: GestureDescription) {
                    if (!finished) {
                        Log.w(TAG, "Seek tap was cancelled")
                        fallback("tap_cancelled")
                    }
                }
            }
            try {
                if (!dispatchGesture(gesture, callback, mainHandler)) {
                    Log.w(TAG, "Seek tap was rejected")
                    fallback("tap_rejected")
                }
            } catch (exception: Exception) {
                Log.e(TAG, "Unable to dispatch seek tap", exception)
                complete("none", completed = false, reason = "tap_dispatch_failed")
            }
        }

        dispatchTap(isSecondTap = false)
    }

    private fun dispatchMediaKeyFallback(forward: Boolean): Boolean {
        val keyCode = if (forward) {
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
        } else {
            KeyEvent.KEYCODE_MEDIA_REWIND
        }
        var dispatchFailed = false
        try {
            val audioManager = getSystemService(AudioManager::class.java)
                ?: throw IllegalStateException("AudioManager is unavailable")
            try {
                audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            } catch (exception: Exception) {
                dispatchFailed = true
                Log.e(TAG, "Unable to dispatch media key down event", exception)
            }
            try {
                audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            } catch (exception: Exception) {
                dispatchFailed = true
                Log.e(TAG, "Unable to dispatch media key up event", exception)
            }
        } catch (exception: Exception) {
            dispatchFailed = true
            Log.e(TAG, "Unable to access AudioManager for seek fallback", exception)
        }
        return !dispatchFailed
    }

    private fun finishSeekSequence(completed: Boolean, reason: String) {
        seekInProgress = false
        lastSeekCompleted = completed
        lastSeekReason = reason
    }

    private fun findPlayerBounds(): Rect? {
        val root = getActiveRoot() ?: return null
        val metrics = resources.displayMetrics
        var bestNamedPlayerBounds: Rect? = null
        var largestFallbackPlayerBounds: Rect? = null

        fun scan(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > MAX_NODE_DEPTH) {
                return
            }

            if (node.isVisibleToUser) {
                val viewId = node.viewIdResourceName?.lowercase().orEmpty()
                val className = node.className?.toString()?.lowercase().orEmpty()
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                val isNamedPlayerNode = PLAYER_BOUNDS_MARKERS.any {
                    viewId.contains(it) || className.contains(it)
                } || PLAYER_BOUNDS_VIEW_ID_MARKERS.any { viewId.contains(it) }
                val meetsMinimumSize =
                    bounds.width() >= metrics.widthPixels * PLAYER_MIN_WIDTH_RATIO &&
                        bounds.height() >= metrics.heightPixels * PLAYER_MIN_HEIGHT_RATIO

                if (
                    isNamedPlayerNode &&
                    meetsMinimumSize &&
                    (bestNamedPlayerBounds == null || bounds.width() * bounds.height() >
                        bestNamedPlayerBounds!!.width() * bestNamedPlayerBounds!!.height())
                ) {
                    bestNamedPlayerBounds = Rect(bounds)
                }

                if (
                    PLAYER_VIEW_CLASSES.contains(className) &&
                    meetsMinimumSize &&
                    (largestFallbackPlayerBounds == null || bounds.width() * bounds.height() >
                        largestFallbackPlayerBounds!!.width() *
                        largestFallbackPlayerBounds!!.height())
                ) {
                    largestFallbackPlayerBounds = Rect(bounds)
                }
            }

            for (index in 0 until node.childCount) {
                val child = node.getChild(index) ?: continue
                scan(child, depth + 1)
            }
        }

        scan(root, 0)
        return bestNamedPlayerBounds ?: largestFallbackPlayerBounds
    }

    private fun containsAnyMarker(
        node: AccessibilityNodeInfo,
        markers: Set<String>,
        depth: Int = 0
    ): Boolean {
        if (depth > MAX_NODE_DEPTH) {
            return false
        }

        val viewId = node.viewIdResourceName?.lowercase().orEmpty()
        val className = node.className?.toString()?.lowercase().orEmpty()
        if (markers.any { viewId.contains(it) || className.contains(it) }) {
            return true
        }

        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            if (containsAnyMarker(child, markers, depth + 1)) {
                return true
            }
        }
        return false
    }

    companion object {
        private const val TAG = "SwipeAccessibilityService"
        private const val MAX_NODE_DEPTH = 20
        private const val MAX_SKIP_SCAN_DEPTH = 25
        private const val MAX_SKIP_SCAN_NODES = 500
        private const val TAP_DURATION_MS = 40L
        private const val TAP_GAP_MS = 85L
        private const val SEEK_STEP_SPACING_MS = 550L
        private const val SKIP_TAP_DURATION_MS = 45L
        private const val SKIP_SCAN_INTERVAL_MS = 400L
        private const val AUTO_SKIP_COOLDOWN_MS = 1500L
        private const val SKIP_REQUEST_WAIT_MS = 2500L
        private const val SKIP_TAP_WAIT_MS = 1500L
        private const val MAX_CLICK_ANCESTOR_DEPTH = 8
        private const val MAX_SKIP_CONTAINER_WIDTH_RATIO = 0.85f
        private const val MAX_SKIP_CONTAINER_HEIGHT_RATIO = 0.70f
        private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val SKIP_LABEL_REGEX = Regex(
            "^(skip(?:\\s+ads?)?|skip\\s+in\\s+\\d+\\s*s?|skip\\s+ad\\s+in\\s+\\d+\\s*s?|skip\\s+video)$",
            RegexOption.IGNORE_CASE
        )
        private const val FORWARD_SEEK_RATIO = 0.75f
        private const val BACKWARD_SEEK_RATIO = 0.25f
        private const val FALLBACK_TOP_RATIO = 0.25
        private const val FALLBACK_BOTTOM_RATIO = 0.75
        private const val PLAYER_MIN_WIDTH_RATIO = 0.35f
        private const val PLAYER_MIN_HEIGHT_RATIO = 0.20f
        private val SHORT_FORM_PACKAGES = setOf(
            "com.google.android.youtube",
            "com.instagram.android",
            "com.zhiliaoapp.musically",
            "com.ss.android.ugc.trill"
        )
        private val LONG_FORM_PACKAGES = setOf(
            "com.google.android.youtube",
            "com.instagram.android",
            "com.zhiliaoapp.musically",
            "com.ss.android.ugc.trill",
            "in.startv.hotstar",
            "com.jiostar.android"
        )
        private val SHORT_FORM_MARKERS = setOf(
            "reel",
            "shorts",
            "short_form",
            "clips",
            "reel_watch",
            "reel_recycler",
            "clips_viewer",
            "reel_player"
        )
        private val PLAYER_BOUNDS_MARKERS = setOf(
            "player_view",
            "watch_player",
            "video_view",
            "player_controls",
            "player_fragment"
        )
        private val LONG_FORM_VIEW_ID_MARKERS = setOf("surfaceview", "textureview")
        private val PLAYER_BOUNDS_VIEW_ID_MARKERS = LONG_FORM_VIEW_ID_MARKERS
        private val PLAYER_VIEW_CLASSES = setOf(
            "android.view.surfaceview",
            "android.view.textureview",
            "androidx.media3.ui.playerview",
            "com.google.android.exoplayer2.ui.playerview",
            "android.widget.videoview"
        )
        var instance: SwipeAccessibilityService? = null
            private set
    }
}
