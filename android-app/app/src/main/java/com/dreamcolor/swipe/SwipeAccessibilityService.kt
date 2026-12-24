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

    private class ScreenScan {
        var shortForm = false
        var playerBounds: Rect? = null
        var playerArea = 0L
    }

    private data class ScreenState(
        val packageName: String,
        val shortForm: Boolean,
        val playerBounds: Rect?,
        val updatedAt: Long
    )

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
    private var screenState: ScreenState? = null

    @Volatile
    private var lastScreenRefreshRequest = 0L

    private val screenRefreshRunning = AtomicBoolean(false)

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
        scheduleScreenRefresh(force = true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val accessibilityEvent = event ?: return
        val pkg = accessibilityEvent.packageName?.toString() ?: return
        val relevantType =
            accessibilityEvent.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                accessibilityEvent.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (!relevantType) return
        if (pkg in SHORT_FORM_PACKAGES || pkg in LONG_FORM_PACKAGES) {
            scheduleScreenRefresh(force = false)
        }
        if (pkg == YOUTUBE_PACKAGE && autoSkipEnabled && !seekInProgress) {
            requestSkipScan(force = false) {}
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) instance = null
        mainHandler.removeCallbacksAndMessages(null)
        seekInProgress = false
        screenState = null
        autoSkipHandler?.removeCallbacksAndMessages(null)
        autoSkipThread?.quitSafely()
        autoSkipHandler = null
        autoSkipThread = null
        super.onDestroy()
    }

    fun swipeUp() {
        if (!mainHandler.post { performSwipe(startAtBottom = true) }) {
            Log.e(TAG, "Unable to schedule swipe-up gesture")
        }
    }

    fun swipeDown() {
        if (!mainHandler.post { performSwipe(startAtBottom = false) }) {
            Log.e(TAG, "Unable to schedule swipe-down gesture")
        }
    }

    private fun performSwipe(startAtBottom: Boolean) {
        if (currentPackage() !in SHORT_FORM_PACKAGES) {
            Log.i(TAG, "IGNORED: swipe outside a short-form app")
            return
        }
        dispatchSwipe(startAtBottom)
    }

    private fun getActiveRoot(): AccessibilityNodeInfo? = rootInActiveWindow

    private fun currentPackage(): String {
        val root = getActiveRoot() ?: return ""
        return try { root.packageName?.toString().orEmpty() } finally { root.recycle() }
    }

    private fun freshScreenState(pkg: String): ScreenState? {
        val state = screenState
        val now = SystemClock.uptimeMillis()
        if (state != null && state.packageName == pkg && now - state.updatedAt <= SCREEN_STATE_MAX_AGE_MS) return state
        scheduleScreenRefresh(force = true)
        return null
    }

    private fun cachedPlayerBounds(): Rect? {
        val state = screenState ?: return null
        if (
            state.packageName != currentPackage() ||
            SystemClock.uptimeMillis() - state.updatedAt > SCREEN_STATE_MAX_AGE_MS
        ) {
            return null
        }
        return state.playerBounds?.let { Rect(it) }
    }

    fun isShortFormActive(): Boolean {
        val pkg = currentPackage()
        if (pkg !in SHORT_FORM_PACKAGES) return false
        return freshScreenState(pkg)?.shortForm ?: false
    }

    fun isLongFormVideoActive(): Boolean {
        val pkg = currentPackage()
        if (pkg !in LONG_FORM_PACKAGES) return false
        if (pkg !in SHORT_FORM_PACKAGES) return true
        return !(freshScreenState(pkg)?.shortForm ?: false)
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
            val bounds = cachedPlayerBounds() ?: Rect(
                0,
                (metrics.heightPixels * FALLBACK_TOP_RATIO).toInt(),
                metrics.widthPixels,
                (metrics.heightPixels * FALLBACK_BOTTOM_RATIO).toInt()
            )
            val x = bounds.left + bounds.width() * ratio
            val y = bounds.centerY().toFloat()
            dispatchSeekDoubleTap(x, y, forward) { method, completed, reason ->
                if (method == "mediaKey") usedMediaKey = true
                lastSeekMethod = if (usedMediaKey) "mediaKey" else method
                if (!completed) {
                    finishSeekSequence(completed = false, reason = reason)
                    return@dispatchSeekDoubleTap
                }
                completedSteps++
                if (completedSteps >= steps) {
                    finishSeekSequence(completed = true, reason = reason)
                } else if (!mainHandler.postDelayed({ dispatchNextStep() }, SEEK_STEP_SPACING_MS)) {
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
                if (!accepted) completed.countDown()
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
        cachedPlayerBounds()?.let { "${it.left},${it.top},${it.right},${it.bottom}" } ?: "none"

    fun statusText(): String {
        val pkg = currentPackage().ifEmpty { "unknown" }
        return "OK shortForm=${isShortFormActive()} " +
            "longForm=${isLongFormVideoActive()} pkg=$pkg " +
            "playerBounds=${playerBoundsText()} lastSeek=$lastSeekAction " +
            "steps=$lastSeekSteps method=$lastSeekMethod " +
            "completed=$lastSeekCompleted reason=$lastSeekReason " +
            "autoSkips=$autoSkipCount"
    }

    private fun scheduleScreenRefresh(force: Boolean) {
        val handler = autoSkipHandler ?: return
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastScreenRefreshRequest < SCREEN_REFRESH_INTERVAL_MS) return
        if (!screenRefreshRunning.compareAndSet(false, true)) return
        lastScreenRefreshRequest = now
        if (!handler.post {
                try { computeScreenState() }
                catch (exception: Exception) { Log.e(TAG, "Screen state refresh failed", exception) }
                finally { screenRefreshRunning.set(false) }
            }
        ) {
            screenRefreshRunning.set(false)
        }
    }

    private fun computeScreenState() {
        val root = getActiveRoot() ?: return
        try {
            val pkg = root.packageName?.toString().orEmpty()
            val metrics = resources.displayMetrics
            val scan = ScreenScan()
            scanState(root, 0, TraversalBudget(), scan, metrics.widthPixels, metrics.heightPixels)
            val shortForm = scan.shortForm && pkg in SHORT_FORM_PACKAGES
            screenState = ScreenState(pkg, shortForm, scan.playerBounds, SystemClock.uptimeMillis())
        } finally { root.recycle() }
    }

    private fun scanState(
        node: AccessibilityNodeInfo,
        depth: Int,
        budget: TraversalBudget,
        scan: ScreenScan,
        screenWidth: Int,
        screenHeight: Int
    ) {
        if (depth > MAX_STATE_DEPTH || budget.visitedNodes >= MAX_STATE_NODES) return
        budget.visitedNodes++

        if (node.isVisibleToUser) {
            val viewId = node.viewIdResourceName?.lowercase().orEmpty()
            val className = node.className?.toString()?.lowercase().orEmpty()
            val bounds = Rect()
            node.getBoundsInScreen(bounds)

            val fullScreenVertical =
                bounds.height() >= screenHeight * SHORT_FORM_MIN_HEIGHT_RATIO &&
                    bounds.width() >= screenWidth * SHORT_FORM_MIN_WIDTH_RATIO &&
                    bounds.height() > bounds.width()
            if (!scan.shortForm && fullScreenVertical && SHORT_FORM_MARKERS.any { viewId.contains(it) }) {
                scan.shortForm = true
            }

            val isPlayer = PLAYER_VIEW_CLASSES.contains(className) ||
                PLAYER_BOUNDS_MARKERS.any { viewId.contains(it) || className.contains(it) }
            val area = bounds.width().toLong() * bounds.height()
            if (isPlayer &&
                bounds.width() >= screenWidth * PLAYER_MIN_WIDTH_RATIO &&
                bounds.height() >= screenHeight * PLAYER_MIN_HEIGHT_RATIO &&
                area > scan.playerArea
            ) {
                scan.playerArea = area
                scan.playerBounds = Rect(bounds)
            }
        }

        for (index in 0 until node.childCount) {
            if (budget.visitedNodes >= MAX_STATE_NODES) break
            val child = node.getChild(index) ?: continue
            try { scanState(child, depth + 1, budget, scan, screenWidth, screenHeight) }
            finally { child.recycle() }
        }
    }

    private fun requestSkipScan(force: Boolean, onComplete: (Boolean) -> Unit): Boolean {
        if (seekInProgress) { lastAutoSkipResult = "seek_in_progress"; onComplete(false); return false }
        if (skipScanInProgress || autoSkipClickInProgress) { onComplete(false); return false }
        val now = SystemClock.uptimeMillis()
        if (!force && lastSkipScanTime > 0L && now - lastSkipScanTime < SKIP_SCAN_INTERVAL_MS) {
            onComplete(false); return false
        }
        val root = getActiveRoot()
        if (root == null) { lastAutoSkipResult = "window_unavailable"; onComplete(false); return false }
        if (root.packageName?.toString() != YOUTUBE_PACKAGE) {
            lastAutoSkipResult = "not_youtube"; root.recycle(); onComplete(false); return false
        }
        val handler = autoSkipHandler
        if (handler == null) {
            root.recycle(); lastAutoSkipResult = "scan_unavailable"; onComplete(false); return false
        }
        lastSkipScanTime = now
        skipScanInProgress = true
        if (!handler.post {
                var clicked = false
                try { clicked = scanForSkip(root) }
                catch (exception: Exception) {
                    Log.e(TAG, "YouTube auto-skip scan failed", exception)
                    autoSkipClickInProgress = false
                    lastAutoSkipResult = "scan_failed"
                } finally { root.recycle(); skipScanInProgress = false }
                onComplete(clicked)
            }
        ) {
            root.recycle(); skipScanInProgress = false; lastAutoSkipResult = "scan_unavailable"; onComplete(false); return false
        }
        return true
    }

    private fun scanForSkip(root: AccessibilityNodeInfo): Boolean {
        if (seekInProgress) { lastAutoSkipResult = "seek_in_progress"; return false }
        if (autoSkipClickInProgress) return false
        if (lastAutoSkipTime > 0L && SystemClock.uptimeMillis() - lastAutoSkipTime < AUTO_SKIP_COOLDOWN_MS) {
            lastAutoSkipResult = "cooldown"; return false
        }
        if (root.packageName?.toString() != YOUTUBE_PACKAGE) { lastAutoSkipResult = "not_youtube"; return false }
        val clicked = findAndClickSkip(root, 0)
        if (!clicked && !autoSkipClickInProgress) lastAutoSkipResult = "not_found"
        return clicked
    }

    private fun findAndClickSkip(root: AccessibilityNodeInfo, depth: Int): Boolean =
        findAndClickSkip(root, depth, TraversalBudget())

    private fun findAndClickSkip(node: AccessibilityNodeInfo, depth: Int, budget: TraversalBudget): Boolean {
        if (depth > MAX_SKIP_SCAN_DEPTH || budget.visitedNodes >= MAX_SKIP_SCAN_NODES) return false
        budget.visitedNodes++
        val nodeBounds = Rect()
        node.getBoundsInScreen(nodeBounds)
        if (node.isVisibleToUser && nodeBounds.width() > 0 && nodeBounds.height() > 0 &&
            !isHugeContainer(nodeBounds) && matchesSkipNode(node)
        ) {
            if (!autoSkipClickInProgress) {
                autoSkipClickInProgress = true
                val clickableNode = findClickableSkipAncestor(node)
                if (clickableNode != null) {
                    val clicked = try { clickableNode.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                    catch (exception: Exception) { Log.e(TAG, "Unable to click YouTube skip node", exception); false }
                    finally { if (clickableNode !== node) clickableNode.recycle() }
                    if (clicked) { recordAutoSkip(); return true }
                }
                autoSkipClickInProgress = true
                if (dispatchSkipTap(nodeBounds)) return true
                autoSkipClickInProgress = false
            }
        }
        for (index in 0 until node.childCount) {
            if (budget.visitedNodes >= MAX_SKIP_SCAN_NODES) break
            val child = node.getChild(index) ?: continue
            try { if (findAndClickSkip(child, depth + 1, budget)) return true }
            finally { child.recycle() }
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
            if (current.isVisibleToUser && current.isClickable && bounds.width() > 0 && bounds.height() > 0 && !isHugeContainer(bounds)) {
                return current
            }
            val parent = current.parent
            if (ownsCandidate) current.recycle()
            candidate = parent
            ownsCandidate = parent != null
        }
        if (ownsCandidate) candidate?.recycle()
        return null
    }

    private fun matchesSkipNode(node: AccessibilityNodeInfo): Boolean {
        val viewId = node.viewIdResourceName?.lowercase().orEmpty()
        if (viewId.contains("skip_ad") || viewId.contains("skip_button")) return true
        return listOf(node.text?.toString(), node.contentDescription?.toString()).filterNotNull().any { value ->
            val normalized = value.trim().replace(WHITESPACE_REGEX, " ")
            normalized.equals("skip", ignoreCase = true) || SKIP_LABEL_REGEX.containsMatchIn(normalized)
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
            .addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y); lineTo(x, y) }, 0L, SKIP_TAP_DURATION_MS))
            .build()
        val completed = CountDownLatch(1)
        val clicked = AtomicBoolean(false)
        return if (!mainHandler.post {
                if (seekInProgress) { autoSkipClickInProgress = false; completed.countDown(); return@post }
                try {
                    val accepted = dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription) {
                            clicked.set(true); recordAutoSkip(); completed.countDown()
                        }
                        override fun onCancelled(gestureDescription: GestureDescription) {
                            Log.w(TAG, "YouTube skip fallback tap was cancelled")
                            autoSkipClickInProgress = false; completed.countDown()
                        }
                    }, mainHandler)
                    if (!accepted) { autoSkipClickInProgress = false; completed.countDown() }
                } catch (exception: Exception) {
                    Log.e(TAG, "Unable to dispatch YouTube skip tap", exception)
                    autoSkipClickInProgress = false; completed.countDown()
                }
            }
        ) {
            autoSkipClickInProgress = false; false
        } else {
            if (!completed.await(SKIP_TAP_WAIT_MS, TimeUnit.MILLISECONDS)) {
                lastAutoSkipResult = "tap_timeout"; autoSkipClickInProgress = false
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
            .addStroke(GestureDescription.StrokeDescription(path, 0, 250)).build()
        dispatchGesture(gesture, null, null)
    }

    private fun dispatchSeekDoubleTap(x: Float, y: Float, forward: Boolean, onDone: (method: String, completed: Boolean, reason: String) -> Unit) {
        var finished = false
        fun complete(method: String, completed: Boolean, reason: String) {
            if (!finished) { finished = true; onDone(method, completed, reason) }
        }
        fun fallback(reason: String) {
            val completed = dispatchMediaKeyFallback(forward)
            complete("mediaKey", completed, if (completed) "ok" else "${reason}_mediaKey_failed")
        }
        fun dispatchTap(isSecondTap: Boolean) {
            if (finished) return
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y); lineTo(x, y) }, 0L, TAP_DURATION_MS))
                .build()
            val callback = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription) {
                    if (finished) return
                    if (isSecondTap) complete("doubleTap", completed = true, reason = "ok")
                    else if (!mainHandler.postDelayed({ dispatchTap(isSecondTap = true) }, TAP_GAP_MS)) {
                        complete("none", completed = false, reason = "tap_schedule_failed")
                    }
                }
                override fun onCancelled(gestureDescription: GestureDescription) {
                    if (!finished) { Log.w(TAG, "Seek tap was cancelled"); fallback("tap_cancelled") }
                }
            }
            try {
                if (!dispatchGesture(gesture, callback, mainHandler)) {
                    Log.w(TAG, "Seek tap was rejected"); fallback("tap_rejected")
                }
            } catch (exception: Exception) {
                Log.e(TAG, "Unable to dispatch seek tap", exception)
                complete("none", completed = false, reason = "tap_dispatch_failed")
            }
        }
        dispatchTap(isSecondTap = false)
    }

    private fun dispatchMediaKeyFallback(forward: Boolean): Boolean {
        val keyCode = if (forward) KeyEvent.KEYCODE_MEDIA_FAST_FORWARD else KeyEvent.KEYCODE_MEDIA_REWIND
        var dispatchFailed = false
        try {
            val audioManager = getSystemService(AudioManager::class.java) ?: throw IllegalStateException("AudioManager is unavailable")
            try { audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode)) }
            catch (exception: Exception) { dispatchFailed = true; Log.e(TAG, "Unable to dispatch media key down event", exception) }
            try { audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode)) }
            catch (exception: Exception) { dispatchFailed = true; Log.e(TAG, "Unable to dispatch media key up event", exception) }
        } catch (exception: Exception) {
            dispatchFailed = true; Log.e(TAG, "Unable to access AudioManager for seek fallback", exception)
        }
        return !dispatchFailed
    }

    private fun finishSeekSequence(completed: Boolean, reason: String) {
        seekInProgress = false
        lastSeekCompleted = completed
        lastSeekReason = reason
    }

    companion object {
        private const val TAG = "SwipeAccessibilityService"
        private const val MAX_STATE_NODES = 220
        private const val MAX_STATE_DEPTH = 18
        private const val SCREEN_STATE_MAX_AGE_MS = 1500L
        private const val SCREEN_REFRESH_INTERVAL_MS = 400L
        private const val MAX_SKIP_SCAN_DEPTH = 25
        private const val MAX_SKIP_SCAN_NODES = 500
        private const val TAP_DURATION_MS = 40L
        private const val TAP_GAP_MS = 100L
        private const val SEEK_STEP_SPACING_MS = 250L
        private const val SKIP_TAP_DURATION_MS = 45L
        private const val SKIP_SCAN_INTERVAL_MS = 500L
        private const val AUTO_SKIP_COOLDOWN_MS = 1500L
        private const val SKIP_REQUEST_WAIT_MS = 2500L
        private const val SKIP_TAP_WAIT_MS = 1500L
        private const val MAX_CLICK_ANCESTOR_DEPTH = 8
        private const val MAX_SKIP_CONTAINER_WIDTH_RATIO = 0.85f
        private const val MAX_SKIP_CONTAINER_HEIGHT_RATIO = 0.70f
        private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val SKIP_LABEL_REGEX = Regex("(?i)(skip ads?|skip video|skip in \\d+s?)")
        private const val FORWARD_SEEK_RATIO = 0.75f
        private const val BACKWARD_SEEK_RATIO = 0.25f
        private const val FALLBACK_TOP_RATIO = 0.25
        private const val FALLBACK_BOTTOM_RATIO = 0.75
        private const val PLAYER_MIN_WIDTH_RATIO = 0.35f
        private const val PLAYER_MIN_HEIGHT_RATIO = 0.20f
        private const val SHORT_FORM_MIN_WIDTH_RATIO = 0.80f
        private const val SHORT_FORM_MIN_HEIGHT_RATIO = 0.75f
        private val SHORT_FORM_PACKAGES = setOf(
            "com.google.android.youtube", "com.instagram.android", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill"
        )
        private val LONG_FORM_PACKAGES = setOf(
            "com.google.android.youtube", "com.instagram.android", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill",
            "in.startv.hotstar", "com.jiostar.android"
        )
        private val SHORT_FORM_MARKERS = setOf(
            "reel_watch", "reel_player", "reel_recycler", "shorts_player", "shorts_container", "clips_viewer", "short_form"
        )
        private val PLAYER_BOUNDS_MARKERS = setOf(
            "player_view", "watch_player", "video_view", "player_controls", "player_fragment"
        )
        private val PLAYER_VIEW_CLASSES = setOf(
            "android.view.surfaceview", "android.view.textureview", "androidx.media3.ui.playerview",
            "com.google.android.exoplayer2.ui.playerview", "android.widget.videoview"
        )
        var instance: SwipeAccessibilityService? = null
            private set
    }
}