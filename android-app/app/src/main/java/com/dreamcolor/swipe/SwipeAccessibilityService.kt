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
        var hasShortMarker = false
        var hasLongPlayerMarker = false
        var hasLongControlsMarker = false
        var largestPlayerBounds: Rect? = null
        var largestPlayerArea = 0L
    }

    private data class ScreenState(
        val packageName: String,
        val shortForm: Boolean,
        val longForm: Boolean,
        val playerBounds: Rect?,
        val updatedAt: Long
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var workerHandler: Handler? = null
    private var workerThread: HandlerThread? = null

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
        if (workerThread == null) {
            val thread = HandlerThread("AutoSkip").apply { start() }
            workerThread = thread
            workerHandler = Handler(thread.looper)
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
        workerHandler?.removeCallbacksAndMessages(null)
        workerThread?.quitSafely()
        workerHandler = null
        workerThread = null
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
        val pkg = currentPackage()
        if (pkg !in SHORT_FORM_PACKAGES) {
            Log.i(TAG, "IGNORED swipe: unsupported pkg $pkg")
            return
        }
        val state = freshScreenState(pkg)
        if (state != null && state.longForm && !state.shortForm) {
            Log.i(TAG, "IGNORED swipe: long-form player active")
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
        if (state != null && state.packageName == pkg && now - state.updatedAt <= SCREEN_STATE_MAX_AGE_MS) {
            return state
        }
        scheduleScreenRefresh(force = true)
        return state?.takeIf { it.packageName == pkg }
    }

    private fun cachedPlayerBounds(): Rect? {
        val state = screenState ?: return null
        if (state.packageName != currentPackage()) return null
        return state.playerBounds?.let { Rect(it) }
    }

    fun isShortFormActive(): Boolean {
        val pkg = currentPackage()
        if (pkg !in SHORT_FORM_PACKAGES) return false
        val state = freshScreenState(pkg) ?: return false
        return state.shortForm
    }

    fun isLongFormVideoActive(): Boolean {
        val pkg = currentPackage()
        if (pkg !in LONG_FORM_PACKAGES) return false
        val state = freshScreenState(pkg) ?: return false
        return state.longForm
    }

    fun debugSummary(): String {
        val pkg = currentPackage().ifEmpty { "none" }
        return "pkg=$pkg short=${isShortFormActive()} long=${isLongFormVideoActive()}"
    }

    /**
     * Central seamless routing for face gestures.
     * @param mode "auto" | "short" | "long" | "ad"
     * Returns a human-readable diagnostic string and fires ONE notification.
     */
    fun handleGestureDirection(isForward: Boolean, count: Int, adMode: Boolean, mode: String): String {
        val pkg = currentPackage().ifEmpty { "none" }
        val short = isShortFormActive()
        val long = isLongFormVideoActive()
        val effective = when {
            adMode || mode == "ad" -> "ad"
            mode == "short" -> "short"
            mode == "long" -> "long"
            else -> {
                // Strong Shorts/Reels evidence always wins over generic player evidence.
                when {
                    short -> "short"
                    long -> "long"
                    else -> "none"
                }
            }
        }
        val directionLabel = if (isForward) "UP" else "DOWN"
        val msg: String
        when (effective) {
            "ad" -> {
                triggerAutoSkipNow()
                msg = "GESTURE $directionLabel → SKIP (AD) · pkg=$pkg short=$short long=$long"
            }
            "short" -> {
                if (isForward) swipeUp() else swipeDown()
                val label = if (isForward) "SWIPE UP SENT" else "SWIPE DOWN SENT"
                msg = "$label · auto(short=$short long=$long) pkg=$pkg"
            }
            "long" -> {
                doubleTapSeekSteps(isForward, maxOf(1, count))
                val amt = (if (isForward) 1 else -1) * maxOf(1, count) * 10
                msg = "SEEK ${if (amt > 0) "+" else ""}${amt}s SENT · auto(short=$short long=$long) pkg=$pkg"
            }
            else -> {
                msg = "IGNORED · short=$short long=$long pkg=$pkg (open Shorts or a video)"
            }
        }
        Notifier.gesture(this, msg)
        return msg
    }

    fun doubleTapSeek(forward: Boolean): Boolean =
        mainHandler.post { startSeekSequence(forward, 1) }

    fun doubleTapSeekSteps(forward: Boolean, steps: Int) {
        if (!mainHandler.post { startSeekSequence(forward, maxOf(1, steps)) }) {
            Log.e(TAG, "Unable to schedule multi-step seek")
        }
    }

    private fun startSeekSequence(forward: Boolean, steps: Int) {
        if (seekInProgress) return
        lastSeekAction = if (forward) "forward" else "backward"
        lastSeekSteps = steps
        lastSeekMethod = "none"
        lastSeekCompleted = false
        lastSeekReason = "in_progress"
        val pkg = currentPackage()
        if (!isLongFormVideoActive()) {
            Log.i(TAG, "IGNORED seek: not in long-form player")
            lastSeekReason = "not_long_form"
            Notifier.gesture(this, "SEEK IGNORED · not long-form · pkg=$pkg")
            return
        }
        seekInProgress = true
        val ratio = if (forward) FORWARD_SEEK_RATIO else BACKWARD_SEEK_RATIO
        var completedSteps = 0
        var usedMediaKey = false

        fun dispatchNextStep() {
            if (!isLongFormVideoActive()) {
                finishSeekSequence(false, "not_long_form")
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
                    finishSeekSequence(false, reason)
                    return@dispatchSeekDoubleTap
                }
                completedSteps++
                if (completedSteps >= steps) {
                    finishSeekSequence(true, reason)
                } else if (!mainHandler.postDelayed({ dispatchNextStep() }, SEEK_STEP_SPACING_MS)) {
                    finishSeekSequence(false, "step_schedule_failed")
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
        return "OK shortForm=${isShortFormActive()} longForm=${isLongFormVideoActive()} pkg=$pkg " +
            "playerBounds=${playerBoundsText()} lastSeek=$lastSeekAction steps=$lastSeekSteps " +
            "method=$lastSeekMethod completed=$lastSeekCompleted reason=$lastSeekReason autoSkips=$autoSkipCount"
    }

    private fun scheduleScreenRefresh(force: Boolean) {
        val handler = workerHandler ?: return
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastScreenRefreshRequest < SCREEN_REFRESH_INTERVAL_MS) return
        if (!screenRefreshRunning.compareAndSet(false, true)) return
        lastScreenRefreshRequest = now
        if (!handler.post {
                try { computeScreenState() } catch (e: Exception) { Log.e(TAG, "refresh failed", e) }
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

            var shortForm = false
            var longForm = false
            if (pkg in SHORT_FORM_PACKAGES || pkg in LONG_FORM_PACKAGES) {
                val pb = scan.largestPlayerBounds
                val verticalPlayer = pb != null &&
                    pb.height() >= metrics.heightPixels * 0.50f &&
                    pb.height() > pb.width() * 1.12f &&
                    pb.width() >= metrics.widthPixels * 0.30f
                val landscapeOrWidePlayer = pb != null &&
                    pb.width() >= metrics.widthPixels * 0.55f &&
                    pb.width() > pb.height() * 1.12f
                val substantialPlayer = pb != null &&
                    pb.width() >= metrics.widthPixels * 0.45f &&
                    pb.height() >= metrics.heightPixels * 0.20f

                when {
                    // Shorts/Reels IDs and vertical full-screen player geometry outrank
                    // watch-player descendants and all generic rendering surfaces.
                    scan.hasShortMarker -> shortForm = true
                    verticalPlayer -> shortForm = true
                    scan.hasLongPlayerMarker && substantialPlayer -> longForm = true
                    landscapeOrWidePlayer && (scan.hasLongControlsMarker || scan.hasLongPlayerMarker) -> longForm = true
                    // Instagram/TikTok open on their vertical feed by default. Do not
                    // apply this fallback to YouTube, where home and watch screens differ.
                    pkg == "com.instagram.android" || pkg == "com.zhiliaoapp.musically" ||
                        pkg == "com.ss.android.ugc.trill" -> shortForm = true
                }
            }
            screenState = ScreenState(pkg, shortForm, longForm, scan.largestPlayerBounds, SystemClock.uptimeMillis())
        } finally {
            root.recycle()
        }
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
            val area = bounds.width().toLong() * bounds.height()

            val shortId = listOf(
                "reel_watch_fragment_root", "reel_recycler", "reel_player", "shorts_player",
                "shorts_container", "shorts_feed", "clips_viewer", "short_form", "shorts"
            ).any { viewId.contains(it) } || className.contains("reel") || className.contains("shorts")
            if (shortId && (bounds.height() >= screenHeight * 0.30f ||
                    area >= (screenWidth.toLong() * screenHeight * 0.20f))) {
                scan.hasShortMarker = true
            }

            // SurfaceView/TextureView are only rendering primitives. They occur in
            // Shorts too and must never independently classify a screen as long-form.
            val longPlayerId = viewId.contains("watch_player") ||
                viewId.contains("watch_fragment") || viewId.contains("player_fragment") ||
                viewId.contains("video_player") || viewId.contains("player_view_container")
            val longControlsId = viewId.contains("player_controls") || viewId.contains("player_control") ||
                viewId.contains("progress_bar") || viewId.contains("seek_bar") ||
                viewId.contains("time_bar") || viewId.contains("video_progress") ||
                viewId.contains("watch_controls") || className.contains("playercontrol")
            if (longPlayerId && bounds.width() >= screenWidth * 0.25f &&
                bounds.height() >= screenHeight * 0.18f) {
                scan.hasLongPlayerMarker = true
            }
            if (longControlsId && bounds.width() >= screenWidth * 0.20f &&
                bounds.height() >= screenHeight * 0.015f) {
                scan.hasLongControlsMarker = true
            }
            val isVideoSurface = className.contains("surfaceview") ||
                className.contains("textureview") || className.contains("playerview") ||
                viewId.contains("player") || viewId.contains("video") ||
                viewId.contains("reel") || viewId.contains("shorts")
            if (isVideoSurface && bounds.width() >= screenWidth * 0.25f &&
                bounds.height() >= screenHeight * 0.15f && area > scan.largestPlayerArea) {
                scan.largestPlayerArea = area
                scan.largestPlayerBounds = Rect(bounds)
            }
        }
        for (i in 0 until node.childCount) {
            if (budget.visitedNodes >= MAX_STATE_NODES) break
            val child = node.getChild(i) ?: continue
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
        val handler = workerHandler
        if (handler == null) { root.recycle(); lastAutoSkipResult = "scan_unavailable"; onComplete(false); return false }
        lastSkipScanTime = now
        skipScanInProgress = true
        if (!handler.post {
                var clicked = false
                try { clicked = scanForSkip(root) }
                catch (e: Exception) { autoSkipClickInProgress = false; lastAutoSkipResult = "scan_failed" }
                finally { root.recycle(); skipScanInProgress = false }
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
                    catch (e: Exception) { false }
                    finally { if (clickableNode !== node) clickableNode.recycle() }
                    if (clicked) { recordAutoSkip(); return true }
                }
                autoSkipClickInProgress = true
                if (dispatchSkipTap(nodeBounds)) return true
                autoSkipClickInProgress = false
            }
        }
        for (i in 0 until node.childCount) {
            if (budget.visitedNodes >= MAX_SKIP_SCAN_NODES) break
            val child = node.getChild(i) ?: continue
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
        val m = resources.displayMetrics
        return bounds.width() >= m.widthPixels * 0.85f && bounds.height() >= m.heightPixels * 0.70f
    }

    private fun dispatchSkipTap(bounds: Rect): Boolean {
        val x = bounds.exactCenterX(); val y = bounds.exactCenterY()
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y); lineTo(x, y) }, 0L, 45L))
            .build()
        val completed = CountDownLatch(1)
        val clicked = AtomicBoolean(false)
        return if (!mainHandler.post {
                if (seekInProgress) { autoSkipClickInProgress = false; completed.countDown(); return@post }
                try {
                    val accepted = dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(g: GestureDescription) { clicked.set(true); recordAutoSkip(); completed.countDown() }
                        override fun onCancelled(g: GestureDescription) { autoSkipClickInProgress = false; completed.countDown() }
                    }, mainHandler)
                    if (!accepted) { autoSkipClickInProgress = false; completed.countDown() }
                } catch (e: Exception) { autoSkipClickInProgress = false; completed.countDown() }
            }
        ) { autoSkipClickInProgress = false; false } else {
            if (!completed.await(1500L, TimeUnit.MILLISECONDS)) autoSkipClickInProgress = false
            clicked.get()
        }
    }

    private fun recordAutoSkip() {
        lastAutoSkipTime = SystemClock.uptimeMillis()
        autoSkipCount++
        autoSkipClickInProgress = false
        lastAutoSkipResult = "clicked"
        Notifier.gesture(this, "AD SKIP CLICKED · pkg=${currentPackage().ifEmpty { "unknown" }}")
    }

    private fun dispatchSwipe(startAtBottom: Boolean) {
        val m = resources.displayMetrics
        // Stay well left of YouTube's right-side Like rail. A long, fast stroke
        // is much less likely to be interpreted as a tap than the old center swipe.
        val x = m.widthPixels * 0.35f
        val top = m.heightPixels * 0.15f
        val bottom = m.heightPixels * 0.85f
        val path = Path().apply {
            moveTo(x, if (startAtBottom) bottom else top)
            lineTo(x, if (startAtBottom) top else bottom)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 120L)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, mainHandler)
    }

    private fun dispatchSeekDoubleTap(x: Float, y: Float, forward: Boolean, onDone: (String, Boolean, String) -> Unit) {
        var finished = false
        fun complete(method: String, completed: Boolean, reason: String) {
            if (!finished) { finished = true; onDone(method, completed, reason) }
        }
        fun fallback(reason: String) {
            val ok = dispatchMediaKeyFallback(forward)
            complete("mediaKey", ok, if (ok) "ok" else "${reason}_mediaKey_failed")
        }
        fun dispatchTap(isSecondTap: Boolean) {
            if (finished) return
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y); lineTo(x, y) }, 0L, 40L))
                .build()
            val cb = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(g: GestureDescription) {
                    if (finished) return
                    if (isSecondTap) complete("doubleTap", true, "ok")
                    else if (!mainHandler.postDelayed({ dispatchTap(true) }, 95L)) complete("none", false, "tap_schedule_failed")
                }
                override fun onCancelled(g: GestureDescription) { if (!finished) fallback("tap_cancelled") }
            }
            try {
                if (!dispatchGesture(gesture, cb, mainHandler)) fallback("tap_rejected")
            } catch (e: Exception) { complete("none", false, "tap_dispatch_failed") }
        }
        dispatchTap(false)
    }

    private fun dispatchMediaKeyFallback(forward: Boolean): Boolean {
        val keyCode = if (forward) KeyEvent.KEYCODE_MEDIA_FAST_FORWARD else KeyEvent.KEYCODE_MEDIA_REWIND
        return try {
            val am = getSystemService(AudioManager::class.java) ?: return false
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            true
        } catch (e: Exception) { false }
    }

    private fun finishSeekSequence(completed: Boolean, reason: String) {
        seekInProgress = false
        lastSeekCompleted = completed
        lastSeekReason = reason
        if (!completed) Notifier.gesture(this, "SEEK FAILED · $reason")
    }

    companion object {
        private const val TAG = "SwipeAccessibilityService"
        private const val MAX_STATE_NODES = 220
        private const val MAX_STATE_DEPTH = 18
        private const val SCREEN_STATE_MAX_AGE_MS = 1500L
        private const val SCREEN_REFRESH_INTERVAL_MS = 400L
        private const val MAX_SKIP_SCAN_DEPTH = 25
        private const val MAX_SKIP_SCAN_NODES = 500
        private const val SEEK_STEP_SPACING_MS = 250L
        private const val SKIP_SCAN_INTERVAL_MS = 500L
        private const val AUTO_SKIP_COOLDOWN_MS = 1500L
        private const val SKIP_REQUEST_WAIT_MS = 2500L
        private const val MAX_CLICK_ANCESTOR_DEPTH = 8
        private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val SKIP_LABEL_REGEX = Regex("(?i)(skip ads?|skip video|skip in \\d+s?)")
        private const val FORWARD_SEEK_RATIO = 0.75f
        private const val BACKWARD_SEEK_RATIO = 0.25f
        private const val FALLBACK_TOP_RATIO = 0.25
        private const val FALLBACK_BOTTOM_RATIO = 0.75
        private val SHORT_FORM_PACKAGES = setOf(
            "com.google.android.youtube", "com.instagram.android", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill"
        )
        private val LONG_FORM_PACKAGES = setOf(
            "com.google.android.youtube", "com.instagram.android", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill",
            "in.startv.hotstar", "com.jiostar.android"
        )
        var instance: SwipeAccessibilityService? = null
            private set
    }
}
