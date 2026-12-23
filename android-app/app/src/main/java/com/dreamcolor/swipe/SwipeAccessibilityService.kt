package com.dreamcolor.swipe

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.atomic.AtomicLong

class SwipeAccessibilityService : AccessibilityService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val seekAttemptCounter = AtomicLong()

    @Volatile
    private var activeSeekAttemptId = 0L

    private var mediaFallbackAttemptId = -1L
    private var seekTimeoutRunnable: Runnable? = null
    private var seekCompletionCallback: (() -> Unit)? = null

    @Volatile
    private var autoSkipEnabled = true

    @Volatile
    var autoSkipCount = 0
        private set

    @Volatile
    private var lastAutoSkipTime = 0L

    private var lastSkipScanTime = 0L

    @Volatile
    var lastSeekAction = "none"
        private set

    @Volatile
    var lastSeekMethod = "none"
        private set

    @Volatile
    var lastSeekCompleted = false
        private set

    @Volatile
    var lastSeekTime = 0L
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (
            autoSkipEnabled &&
            event?.packageName?.toString() == YOUTUBE_PACKAGE
        ) {
            scanForSkip(force = false)
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        activeSeekAttemptId = seekAttemptCounter.incrementAndGet()
        mainHandler.removeCallbacksAndMessages(null)
        seekTimeoutRunnable = null
        seekCompletionCallback = null
        super.onDestroy()
    }

    fun swipeUp() {
        if (!isShortFormActive()) {
            Log.i(TAG, "IGNORED: active screen is not Shorts/Reels")
            return
        }
        dispatchSwipe(startAtBottom = true)
    }

    fun swipeDown() {
        if (!isShortFormActive()) {
            Log.i(TAG, "IGNORED: active screen is not Shorts/Reels")
            return
        }
        dispatchSwipe(startAtBottom = false)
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
        if (packageName !in LONG_FORM_PACKAGES || isShortFormActive()) {
            return false
        }
        return containsLongFormMarker(root) ||
            hasLargeVisiblePlayerClass(root) ||
            hasLargeCenteredPlayerBounds(root)
    }

    @Synchronized
    fun doubleTapSeek(forward: Boolean): Boolean =
        startDoubleTapSeek(forward, onCompleted = null)

    fun doubleTapSeekSteps(forward: Boolean, steps: Int) {
        val stepCount = maxOf(1, steps)
        var completedSteps = 0

        fun dispatchNextStep() {
            if (completedSteps >= stepCount) {
                return
            }
            val accepted = startDoubleTapSeek(forward) {
                completedSteps++
                if (completedSteps < stepCount) {
                    val posted = mainHandler.postDelayed(
                        { dispatchNextStep() },
                        SEEK_STEP_DELAY_MS
                    )
                    if (!posted) {
                        Log.e(TAG, "Unable to schedule the next multi-step seek")
                    }
                }
            }
            if (!accepted) {
                completedSteps = stepCount
            }
        }

        if (!mainHandler.post { dispatchNextStep() }) {
            Log.e(TAG, "Unable to schedule multi-step seek")
        }
    }

    @Synchronized
    private fun startDoubleTapSeek(
        forward: Boolean,
        onCompleted: (() -> Unit)?
    ): Boolean {
        val attemptId = seekAttemptCounter.incrementAndGet()
        activeSeekAttemptId = attemptId
        seekCompletionCallback = onCompleted
        lastSeekAction = if (forward) "forward" else "backward"
        lastSeekMethod = "none"
        lastSeekCompleted = false
        lastSeekTime = System.currentTimeMillis()

        if (!isLongFormVideoActive()) {
            Log.i(TAG, "IGNORED seek: not in long-form player")
            seekCompletionCallback = null
            return false
        }

        val metrics = resources.displayMetrics
        val bounds = findPlayerBounds()
            ?: Rect(
                0,
                (metrics.heightPixels * FALLBACK_TOP_RATIO).toInt(),
                metrics.widthPixels,
                (metrics.heightPixels * FALLBACK_BOTTOM_RATIO).toInt()
            )
        val x = bounds.left +
            (bounds.width() * if (forward) FORWARD_SEEK_RATIO else BACKWARD_SEEK_RATIO).toInt()
        val y = bounds.centerY()
        val posted = mainHandler.post {
            dispatchSeekTap(attemptId, forward, x.toFloat(), y.toFloat(), isSecondTap = false)
        }
        if (!posted) {
            Log.e(TAG, "Unable to schedule seek gesture on the main thread")
            seekCompletionCallback = null
        }
        return posted
    }

    fun triggerAutoSkipNow() {
        if (!autoSkipEnabled) {
            return
        }
        if (!mainHandler.post { scanForSkip(force = true) }) {
            Log.e(TAG, "Unable to schedule an immediate YouTube skip scan")
        }
    }

    fun statusText(): String {
        val packageName = getActiveRoot()?.packageName?.toString() ?: "unknown"
        val playerBounds = findPlayerBounds()?.let {
            "${it.left},${it.top},${it.right},${it.bottom}"
        } ?: "none"
        return "OK shortForm=${isShortFormActive()} " +
            "longForm=${isLongFormVideoActive()} pkg=$packageName " +
            "playerBounds=$playerBounds lastSeek=$lastSeekAction " +
            "method=$lastSeekMethod completed=$lastSeekCompleted autoSkips=$autoSkipCount"
    }

    private fun scanForSkip(force: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (
            !force &&
            lastSkipScanTime > 0L &&
            now - lastSkipScanTime < SKIP_SCAN_INTERVAL_MS
        ) {
            return
        }
        lastSkipScanTime = now
        if (lastAutoSkipTime > 0L && now - lastAutoSkipTime < AUTO_SKIP_COOLDOWN_MS) {
            return
        }

        val root = getActiveRoot() ?: return
        if (root.packageName?.toString() != YOUTUBE_PACKAGE) {
            return
        }
        findAndClickSkip(root, 0)
    }

    private fun findAndClickSkip(node: AccessibilityNodeInfo, depth: Int): Boolean {
        if (depth > MAX_NODE_DEPTH) {
            return false
        }

        if (node.isVisibleToUser && matchesSkipNode(node)) {
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (bounds.width() > 0 && bounds.height() > 0) {
                val clickableNode = findClickableSkipAncestor(node)
                if (clickableNode != null) {
                    try {
                        if (clickableNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                            recordAutoSkip()
                            return true
                        }
                    } catch (exception: Exception) {
                        Log.e(TAG, "Unable to click YouTube skip node", exception)
                    }
                }

                if (dispatchSkipTap(bounds)) {
                    recordAutoSkip()
                    return true
                }
            }
        }

        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            if (findAndClickSkip(child, depth + 1)) {
                return true
            }
        }
        return false
    }

    private fun findClickableSkipAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var candidate: AccessibilityNodeInfo? = node
        repeat(MAX_CLICK_ANCESTOR_DEPTH) {
            val current = candidate ?: return null
            val bounds = Rect()
            current.getBoundsInScreen(bounds)
            if (
                current.isVisibleToUser &&
                current.isClickable &&
                bounds.width() > 0 &&
                bounds.height() > 0
            ) {
                return current
            }
            candidate = current.parent
        }
        return null
    }

    private fun matchesSkipNode(node: AccessibilityNodeInfo): Boolean {
        val viewId = node.viewIdResourceName?.lowercase().orEmpty()
        if (viewId.contains("skip_ad") || viewId.contains("skip_button")) {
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
                    TAP_DURATION_MS
                )
            )
            .build()
        return try {
            dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription) = Unit

                    override fun onCancelled(gestureDescription: GestureDescription) {
                        Log.w(TAG, "YouTube skip fallback tap was cancelled")
                    }
                },
                mainHandler
            )
        } catch (exception: Exception) {
            Log.e(TAG, "Unable to dispatch YouTube skip tap", exception)
            false
        }
    }

    private fun recordAutoSkip() {
        lastAutoSkipTime = SystemClock.uptimeMillis()
        autoSkipCount++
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

    private fun dispatchSeekTap(
        attemptId: Long,
        forward: Boolean,
        x: Float,
        y: Float,
        isSecondTap: Boolean
    ) {
        if (!isSeekPending(attemptId)) {
            return
        }

        if (!isSecondTap) {
            seekTimeoutRunnable?.let(mainHandler::removeCallbacks)
            val timeout = Runnable {
                if (isSeekPending(attemptId)) {
                    Log.w(TAG, "Double-tap seek did not complete before timeout")
                    dispatchMediaKeyFallback(attemptId, forward)
                }
            }
            seekTimeoutRunnable = timeout
            mainHandler.postDelayed(timeout, SEEK_TIMEOUT_MS)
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
                if (!isSeekPending(attemptId)) {
                    return
                }
                if (isSecondTap) {
                    completeDoubleTapSeek(attemptId)
                } else {
                    val posted = mainHandler.postDelayed({
                        if (isSeekPending(attemptId)) {
                            dispatchSeekTap(attemptId, forward, x, y, isSecondTap = true)
                        }
                    }, TAP_GAP_MS)
                    if (!posted && isSeekPending(attemptId)) {
                        dispatchMediaKeyFallback(attemptId, forward)
                    }
                }
            }

            override fun onCancelled(gestureDescription: GestureDescription) {
                if (isSeekPending(attemptId)) {
                    Log.w(TAG, "Double-tap seek gesture was cancelled")
                    dispatchMediaKeyFallback(attemptId, forward)
                }
            }
        }

        try {
            val accepted = dispatchGesture(gesture, callback, mainHandler)
            if (!accepted && isSeekPending(attemptId)) {
                Log.w(TAG, "Double-tap seek gesture was rejected")
                dispatchMediaKeyFallback(attemptId, forward)
            }
        } catch (exception: Exception) {
            Log.e(TAG, "Unable to dispatch double-tap seek gesture", exception)
            dispatchMediaKeyFallback(attemptId, forward)
        }
    }

    private fun completeDoubleTapSeek(attemptId: Long) {
        if (!isSeekPending(attemptId)) {
            return
        }
        seekTimeoutRunnable?.let(mainHandler::removeCallbacks)
        seekTimeoutRunnable = null
        lastSeekMethod = "doubleTap"
        lastSeekCompleted = true
        lastSeekTime = System.currentTimeMillis()
        val callback = seekCompletionCallback
        seekCompletionCallback = null
        callback?.invoke()
    }

    private fun dispatchMediaKeyFallback(attemptId: Long, forward: Boolean) {
        if (!isSeekPending(attemptId)) {
            return
        }
        mediaFallbackAttemptId = attemptId
        seekTimeoutRunnable?.let(mainHandler::removeCallbacks)
        seekTimeoutRunnable = null
        lastSeekMethod = "mediaKey"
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
        lastSeekCompleted = !dispatchFailed
        lastSeekTime = System.currentTimeMillis()
        val callback = seekCompletionCallback
        seekCompletionCallback = null
        callback?.invoke()
    }

    private fun isSeekPending(attemptId: Long): Boolean =
        activeSeekAttemptId == attemptId &&
            mediaFallbackAttemptId != attemptId &&
            !lastSeekCompleted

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

    private fun hasLargeVisiblePlayerClass(root: AccessibilityNodeInfo): Boolean {
        val metrics = resources.displayMetrics
        fun scan(node: AccessibilityNodeInfo, depth: Int): Boolean {
            if (depth > MAX_NODE_DEPTH) {
                return false
            }

            if (node.isVisibleToUser) {
                val className = node.className?.toString()?.lowercase().orEmpty()
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                if (
                    PLAYER_VIEW_CLASSES.contains(className) &&
                    bounds.width() >= metrics.widthPixels * PLAYER_MIN_WIDTH_RATIO &&
                    bounds.height() >= metrics.heightPixels * PLAYER_MIN_HEIGHT_RATIO
                ) {
                    return true
                }
            }

            for (index in 0 until node.childCount) {
                val child = node.getChild(index) ?: continue
                if (scan(child, depth + 1)) {
                    return true
                }
            }
            return false
        }

        return scan(root, 0)
    }

    private fun hasLargeCenteredPlayerBounds(root: AccessibilityNodeInfo): Boolean {
        val metrics = resources.displayMetrics
        fun scan(node: AccessibilityNodeInfo, depth: Int): Boolean {
            if (depth > MAX_NODE_DEPTH) {
                return false
            }

            if (node.isVisibleToUser) {
                val viewId = node.viewIdResourceName?.lowercase().orEmpty()
                val className = node.className?.toString()?.lowercase().orEmpty()
                val isPlayerNode = CENTERED_PLAYER_MARKERS.any {
                    viewId.contains(it) || className.contains(it)
                }
                if (isPlayerNode) {
                    val bounds = Rect()
                    node.getBoundsInScreen(bounds)
                    val centeredX = kotlin.math.abs(bounds.centerX() - metrics.widthPixels / 2f)
                    val centeredY = kotlin.math.abs(bounds.centerY() - metrics.heightPixels / 2f)
                    if (
                        bounds.width() >= metrics.widthPixels * PLAYER_MIN_WIDTH_RATIO &&
                        bounds.height() >= metrics.heightPixels * PLAYER_MIN_HEIGHT_RATIO &&
                        centeredX <= metrics.widthPixels * CENTER_TOLERANCE_RATIO &&
                        centeredY <= metrics.heightPixels * CENTER_TOLERANCE_RATIO
                    ) {
                        return true
                    }
                }
            }

            for (index in 0 until node.childCount) {
                val child = node.getChild(index) ?: continue
                if (scan(child, depth + 1)) {
                    return true
                }
            }
            return false
        }

        return scan(root, 0)
    }

    private fun containsLongFormMarker(
        node: AccessibilityNodeInfo,
        depth: Int = 0
    ): Boolean {
        if (depth > MAX_NODE_DEPTH) {
            return false
        }

        val viewId = node.viewIdResourceName?.lowercase().orEmpty()
        val className = node.className?.toString()?.lowercase().orEmpty()
        if (
            LONG_FORM_MARKERS.any { viewId.contains(it) || className.contains(it) } ||
            LONG_FORM_VIEW_ID_MARKERS.any { viewId.contains(it) }
        ) {
            return true
        }

        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            if (containsLongFormMarker(child, depth + 1)) {
                return true
            }
        }
        return false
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
        private const val MAX_NODE_DEPTH = 25
        private const val TAP_DURATION_MS = 40L
        private const val TAP_GAP_MS = 90L
        private const val SEEK_TIMEOUT_MS = 400L
        private const val SEEK_STEP_DELAY_MS = 350L
        private const val SKIP_SCAN_INTERVAL_MS = 350L
        private const val AUTO_SKIP_COOLDOWN_MS = 1200L
        private const val MAX_CLICK_ANCESTOR_DEPTH = 8
        private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val SKIP_LABEL_REGEX = Regex(
            "^(skip(?:\\s+ads?)?|skip\\s+in\\s+\\d+\\s*s?|skip\\s+ad\\s+in\\s+\\d+\\s*s?|skip\\s+video)$",
            RegexOption.IGNORE_CASE
        )
        private const val FORWARD_SEEK_RATIO = 0.72
        private const val BACKWARD_SEEK_RATIO = 0.28
        private const val FALLBACK_TOP_RATIO = 0.25
        private const val FALLBACK_BOTTOM_RATIO = 0.75
        private const val PLAYER_MIN_WIDTH_RATIO = 0.35f
        private const val PLAYER_MIN_HEIGHT_RATIO = 0.20f
        private const val CENTER_TOLERANCE_RATIO = 0.25f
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
            "com.jio.media.jiobeats",
            "com.jiostar.android",
            "com.hotstar.android"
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
        private val LONG_FORM_MARKERS = setOf(
            "watch_player",
            "player_controls",
            "player_view",
            "video_view",
            "player_fragment",
            "watch_fragment",
            "media_controller"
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
        private val CENTERED_PLAYER_MARKERS =
            LONG_FORM_MARKERS + LONG_FORM_VIEW_ID_MARKERS + setOf("player", "video")

        var instance: SwipeAccessibilityService? = null
            private set
    }
}
