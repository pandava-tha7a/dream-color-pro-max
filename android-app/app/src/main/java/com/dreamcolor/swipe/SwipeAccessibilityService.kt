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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class SwipeAccessibilityService : AccessibilityService() {
    private data class SeekRequest(val forward: Boolean, val steps: Int)
    private data class TraversalBudget(var visitedNodes: Int = 0)

    private val mainHandler = Handler(Looper.getMainLooper())
    private var seekInProgress = false
    private var seekSequenceId = 0L
    private var seekTapId = 0L
    private var seekTimeoutRunnable: Runnable? = null
    private var lastSeekRequestTime = 0L
    private var totalSeekSteps = 0
    private var completedSeekSteps = 0
    private var allSeekStepsSucceeded = true
    private var seekUsedMediaKey = false
    private val queuedSeekRequests = ArrayDeque<SeekRequest>()

    @Volatile
    private var autoSkipEnabled = true

    @Volatile
    var autoSkipCount = 0
        private set

    @Volatile
    private var lastAutoSkipTime = 0L

    private var lastSkipScanTime = 0L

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
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val accessibilityEvent = event ?: return
        if (!autoSkipEnabled || accessibilityEvent.packageName?.toString() != YOUTUBE_PACKAGE) {
            return
        }

        val now = SystemClock.uptimeMillis()
        val shouldScan =
            accessibilityEvent.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            (
                accessibilityEvent.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
                    (lastSkipScanTime == 0L ||
                        now - lastSkipScanTime >= CONTENT_SCAN_INTERVAL_MS)
                )
        if (
            shouldScan &&
            !seekInProgress &&
            (lastSeekRequestTime == 0L ||
                now - lastSeekRequestTime >= SEEK_SKIP_QUIET_PERIOD_MS)
        ) {
            scanForSkip(force = false)
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        mainHandler.removeCallbacksAndMessages(null)
        seekTimeoutRunnable = null
        seekInProgress = false
        queuedSeekRequests.clear()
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
        if (packageName !in LONG_FORM_PACKAGES || isShortFormActive()) {
            return false
        }
        return containsLongFormMarker(root) ||
            hasLargeVisiblePlayerClass(root) ||
            hasLargeCenteredPlayerBounds(root)
    }

    fun doubleTapSeek(forward: Boolean): Boolean =
        mainHandler.post { enqueueSeek(forward, 1) }

    fun doubleTapSeekSteps(forward: Boolean, steps: Int) {
        if (!mainHandler.post { enqueueSeek(forward, maxOf(1, steps)) }) {
            Log.e(TAG, "Unable to schedule multi-step seek")
        }
    }

    private fun enqueueSeek(forward: Boolean, steps: Int) {
        lastSeekRequestTime = SystemClock.uptimeMillis()
        if (seekInProgress) {
            queuedSeekRequests.addLast(SeekRequest(forward, steps))
            return
        }
        startSeekSequence(forward, steps)
    }

    private fun startSeekSequence(forward: Boolean, steps: Int) {
        seekInProgress = true
        seekSequenceId++
        totalSeekSteps = steps
        completedSeekSteps = 0
        allSeekStepsSucceeded = true
        seekUsedMediaKey = false
        lastSeekAction = if (forward) "forward" else "backward"
        lastSeekSteps = steps
        lastSeekMethod = "none"
        lastSeekCompleted = false
        lastSeekReason = "in_progress"
        dispatchNextSeekStep(seekSequenceId, forward)
    }

    private fun dispatchNextSeekStep(sequenceId: Long, forward: Boolean) {
        if (!isSeekSequenceActive(sequenceId)) {
            return
        }
        if (!isLongFormVideoActive()) {
            Log.i(TAG, "IGNORED seek: not in long-form player")
            lastSeekReason = "not_long_form"
            allSeekStepsSucceeded = false
            finishSeekSequence(sequenceId)
            return
        }

        val metrics = resources.displayMetrics
        val bounds = findPlayerBounds()?.takeIf {
            it.width() > 0 && it.height() > 0
        } ?: Rect(
            0,
            (metrics.heightPixels * FALLBACK_TOP_RATIO).toInt(),
            metrics.widthPixels,
            (metrics.heightPixels * FALLBACK_BOTTOM_RATIO).toInt()
        )
        val ratio = if (forward) FORWARD_SEEK_RATIO else BACKWARD_SEEK_RATIO
        val x = (bounds.left + bounds.width() * ratio)
            .coerceIn(bounds.left.toFloat(), bounds.right.toFloat())
        val y = bounds.centerY().toFloat().coerceIn(bounds.top.toFloat(), bounds.bottom.toFloat())
        val stepsRemaining = totalSeekSteps - completedSeekSteps
        if (stepsRemaining <= 0) {
            finishSeekSequence(sequenceId)
            return
        }
        dispatchSeekTap(
            sequenceId,
            x,
            y,
            isSecondTap = false,
            forward = forward,
            stepsRemaining = stepsRemaining
        )
    }

    fun triggerAutoSkipNow(): Boolean {
        if (!autoSkipEnabled) {
            lastAutoSkipResult = "disabled"
            return false
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return scanForSkip(force = true)
        }

        val completed = CountDownLatch(1)
        val result = AtomicBoolean(false)
        if (!mainHandler.post {
                result.set(scanForSkip(force = true))
                completed.countDown()
            }
        ) {
            Log.e(TAG, "Unable to schedule an immediate YouTube skip scan")
            lastAutoSkipResult = "scan_unavailable"
            return false
        }
        if (!completed.await(SKIP_TEST_WAIT_MS, TimeUnit.MILLISECONDS)) {
            lastAutoSkipResult = "scan_timeout"
            return false
        }
        return result.get()
    }

    fun statusText(): String {
        val packageName = getActiveRoot()?.packageName?.toString() ?: "unknown"
        val playerBounds = findPlayerBounds()?.let {
            "${it.left},${it.top},${it.right},${it.bottom}"
        } ?: "none"
        return "OK shortForm=${isShortFormActive()} " +
            "longForm=${isLongFormVideoActive()} pkg=$packageName " +
            "playerBounds=$playerBounds lastSeek=$lastSeekAction " +
            "steps=$lastSeekSteps method=$lastSeekMethod " +
            "completed=$lastSeekCompleted reason=$lastSeekReason " +
            "autoSkips=$autoSkipCount"
    }

    private fun scanForSkip(force: Boolean): Boolean {
        val now = SystemClock.uptimeMillis()
        if (seekInProgress) {
            lastAutoSkipResult = "seek_in_progress"
            return false
        }
        if (
            !force &&
            lastSkipScanTime > 0L &&
            now - lastSkipScanTime < SKIP_SCAN_INTERVAL_MS
        ) {
            return false
        }
        lastSkipScanTime = now
        if (lastAutoSkipTime > 0L && now - lastAutoSkipTime < AUTO_SKIP_COOLDOWN_MS) {
            lastAutoSkipResult = "cooldown"
            return false
        }

        val root = getActiveRoot()
        if (root == null) {
            lastAutoSkipResult = "window_unavailable"
            return false
        }
        if (root.packageName?.toString() != YOUTUBE_PACKAGE) {
            lastAutoSkipResult = "not_youtube"
            return false
        }
        val clicked = findAndClickSkip(root, 0, TraversalBudget())
        if (!clicked) {
            lastAutoSkipResult = "not_found"
        }
        return clicked
    }

    private fun findAndClickSkip(
        node: AccessibilityNodeInfo,
        depth: Int,
        budget: TraversalBudget
    ): Boolean {
        if (depth > MAX_SKIP_SCAN_DEPTH || budget.visitedNodes >= MAX_SKIP_SCAN_NODES) {
            return false
        }
        budget.visitedNodes++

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
            if (budget.visitedNodes >= MAX_SKIP_SCAN_NODES) {
                break
            }
            val child = node.getChild(index) ?: continue
            if (findAndClickSkip(child, depth + 1, budget)) {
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
        if (
            viewId.contains("skip_ad") ||
            viewId.contains("skip_button") ||
            viewId.contains("close_ad") ||
            viewId.contains("close_button")
        ) {
            return true
        }

        return listOf(node.text?.toString(), node.contentDescription?.toString())
            .filterNotNull()
            .any { value ->
                val normalized = value.trim().replace(WHITESPACE_REGEX, " ")
                SKIP_LABEL_REGEX.matches(normalized) ||
                    CLOSE_LABEL_REGEX.matches(normalized) ||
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

    private fun dispatchSeekTap(
        sequenceId: Long,
        x: Float,
        y: Float,
        isSecondTap: Boolean,
        forward: Boolean,
        stepsRemaining: Int
    ) {
        if (!isSeekSequenceActive(sequenceId)) {
            return
        }
        val tapId = ++seekTapId

        seekTimeoutRunnable?.let(mainHandler::removeCallbacks)
        val timeout = Runnable {
            if (isSeekTapActive(sequenceId, tapId)) {
                Log.w(TAG, "Seek tap callback did not arrive before safety timeout")
                seekTapId++
                dispatchMediaKeyFallback(sequenceId, forward, "callback_timeout")
            }
        }
        seekTimeoutRunnable = timeout
        if (!mainHandler.postDelayed(timeout, SEEK_SAFETY_TIMEOUT_MS)) {
            dispatchMediaKeyFallback(sequenceId, forward, "timeout_schedule_failed")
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
                if (!isSeekTapActive(sequenceId, tapId)) {
                    return
                }
                seekTimeoutRunnable?.let(mainHandler::removeCallbacks)
                seekTimeoutRunnable = null
                seekTapId++
                if (isSecondTap) {
                    completeSeekStep(sequenceId, succeeded = true)
                } else {
                    val posted = mainHandler.postDelayed({
                        if (isSeekSequenceActive(sequenceId)) {
                            dispatchSeekTap(
                                sequenceId,
                                x,
                                y,
                                isSecondTap = true,
                                forward = forward,
                                stepsRemaining = stepsRemaining
                            )
                        }
                    }, TAP_GAP_MS)
                    if (!posted && isSeekSequenceActive(sequenceId)) {
                        dispatchMediaKeyFallback(sequenceId, forward, "tap_gap_schedule_failed")
                    }
                }
            }

            override fun onCancelled(gestureDescription: GestureDescription) {
                if (isSeekTapActive(sequenceId, tapId)) {
                    Log.w(TAG, "Seek tap was cancelled")
                    dispatchMediaKeyFallback(sequenceId, forward, "tap_cancelled")
                }
            }
        }

        try {
            val accepted = dispatchGesture(gesture, callback, mainHandler)
            if (!accepted && isSeekTapActive(sequenceId, tapId)) {
                Log.w(TAG, "Seek tap was rejected")
                dispatchMediaKeyFallback(sequenceId, forward, "tap_rejected")
            }
        } catch (exception: Exception) {
            Log.e(TAG, "Unable to dispatch seek tap", exception)
            dispatchMediaKeyFallback(sequenceId, forward, "tap_exception")
        }
    }

    private fun dispatchMediaKeyFallback(
        sequenceId: Long,
        forward: Boolean,
        reason: String
    ) {
        if (!isSeekSequenceActive(sequenceId)) {
            return
        }
        seekTimeoutRunnable?.let(mainHandler::removeCallbacks)
        seekTimeoutRunnable = null
        seekTapId++
        seekUsedMediaKey = true
        lastSeekMethod = "mediaKey"
        lastSeekReason = "${reason}_mediaKey"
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
        completeSeekStep(sequenceId, succeeded = !dispatchFailed)
    }

    private fun completeSeekStep(sequenceId: Long, succeeded: Boolean) {
        if (!isSeekSequenceActive(sequenceId)) {
            return
        }
        seekTimeoutRunnable?.let(mainHandler::removeCallbacks)
        seekTimeoutRunnable = null
        if (!succeeded) {
            allSeekStepsSucceeded = false
        }
        completedSeekSteps++
        if (completedSeekSteps >= totalSeekSteps) {
            finishSeekSequence(sequenceId)
            return
        }

        if (!mainHandler.postDelayed(
                { dispatchNextSeekStep(sequenceId, lastSeekAction == "forward") },
                SEEK_STEP_SPACING_MS
            )
        ) {
            lastSeekReason = "next_step_schedule_failed"
            allSeekStepsSucceeded = false
            finishSeekSequence(sequenceId)
        }
    }

    private fun finishSeekSequence(sequenceId: Long) {
        if (!isSeekSequenceActive(sequenceId)) {
            return
        }
        seekTimeoutRunnable?.let(mainHandler::removeCallbacks)
        seekTimeoutRunnable = null
        seekInProgress = false
        lastSeekCompleted = allSeekStepsSucceeded
        if (lastSeekReason == "in_progress") {
            lastSeekReason = "doubleTap"
        }
        if (seekUsedMediaKey) {
            lastSeekMethod = "mediaKey"
        } else if (allSeekStepsSucceeded) {
            lastSeekMethod = "doubleTap"
        }

        if (queuedSeekRequests.isNotEmpty()) {
            val next = queuedSeekRequests.removeFirst()
            startSeekSequence(next.forward, next.steps)
        }
    }

    private fun isSeekSequenceActive(sequenceId: Long): Boolean =
        seekInProgress && seekSequenceId == sequenceId

    private fun isSeekTapActive(sequenceId: Long, tapId: Long): Boolean =
        isSeekSequenceActive(sequenceId) && seekTapId == tapId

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
        private const val MAX_NODE_DEPTH = 20
        private const val MAX_SKIP_SCAN_DEPTH = 20
        private const val MAX_SKIP_SCAN_NODES = 120
        private const val TAP_DURATION_MS = 40L
        private const val TAP_GAP_MS = 85L
        private const val SEEK_SAFETY_TIMEOUT_MS = 900L
        private const val SEEK_STEP_SPACING_MS = 600L
        private const val SKIP_SCAN_INTERVAL_MS = 350L
        private const val CONTENT_SCAN_INTERVAL_MS = 1500L
        private const val SEEK_SKIP_QUIET_PERIOD_MS = 1000L
        private const val AUTO_SKIP_COOLDOWN_MS = 1200L
        private const val SKIP_TEST_WAIT_MS = 1200L
        private const val MAX_CLICK_ANCESTOR_DEPTH = 8
        private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val SKIP_LABEL_REGEX = Regex(
            "^(skip(?:\\s+ads?)?|skip\\s+in\\s+\\d+\\s*s?|skip\\s+ad\\s+in\\s+\\d+\\s*s?|skip\\s+video)$",
            RegexOption.IGNORE_CASE
        )
        private val CLOSE_LABEL_REGEX = Regex("^(close|close\\s+ad|dismiss\\s+ad)$", RegexOption.IGNORE_CASE)
        private const val FORWARD_SEEK_RATIO = 0.75f
        private const val BACKWARD_SEEK_RATIO = 0.25f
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
