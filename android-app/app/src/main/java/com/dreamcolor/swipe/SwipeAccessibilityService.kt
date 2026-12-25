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
    private var lastSwipeDispatchAt = 0L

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
        if (paused) return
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
        dispatchSwipe(startAtBottom)
    }

    private fun getActiveRoot(): AccessibilityNodeInfo? = rootInActiveWindow

    private fun currentPackage(): String {
        val root = getActiveRoot() ?: return ""
        return try {
            root.packageName?.toString().orEmpty()
        } finally {
            root.recycle()
        }
    }

    private fun freshScreenState(pkg: String): ScreenState? {
        val state = screenState
        val now = SystemClock.uptimeMillis()
        if (state != null && state.packageName == pkg && now - state.updatedAt <= SCREEN_STATE_MAX_AGE_MS) {
            return state
        }
        val fresh = computeScreenStateNow()
        if (fresh != null && fresh.packageName == pkg) return fresh
        scheduleScreenRefresh(force = true)
        return state?.takeIf { it.packageName == pkg }
    }

    private fun cachedPlayerBounds(): Rect? {
        val state = screenState ?: return null
        if (state.packageName != currentPackage()) return null
        return state.playerBounds?.let { Rect(it) }
    }

    enum class ScreenKind { SHORT_FORM, LONG_VIDEO, UNKNOWN }

    @Volatile
    private var lastVideoRect: Rect? = null

    private class KindScan {
        var shortId = false
        var videoArea = 0L
        var videoRect: Rect? = null
    }

    private fun scanKind(node: AccessibilityNodeInfo, depth: Int, budget: TraversalBudget, s: KindScan, sw: Int, sh: Int) {
        if (depth > MAX_STATE_DEPTH || budget.visitedNodes >= MAX_STATE_NODES) return
        budget.visitedNodes++
        if (node.isVisibleToUser) {
            val id = node.viewIdResourceName?.lowercase().orEmpty()
            val cls = node.className?.toString()?.lowercase().orEmpty()
            val r = Rect()
            node.getBoundsInScreen(r)
            if (id.contains("reel") || id.contains("shorts") || id.contains("clips_viewer")) s.shortId = true
            val isVideo = cls.contains("surfaceview") || cls.contains("textureview") ||
                cls.contains("playerview") || cls.contains("videoview") ||
                id.contains("player") || id.contains("video_surface")
            val big = r.width() >= sw * 0.20f && r.height() >= sh * 0.15f
            if (isVideo && big) {
                val area = r.width().toLong() * r.height()
                if (area > s.videoArea) {
                    s.videoArea = area
                    s.videoRect = Rect(r)
                }
            }
        }
        for (i in 0 until node.childCount) {
            if (budget.visitedNodes >= MAX_STATE_NODES) break
            val child = node.getChild(i) ?: continue
            try {
                scanKind(child, depth + 1, budget, s, sw, sh)
            } finally {
                child.recycle()
            }
        }
    }

    fun screenKind(): ScreenKind {
        val root = rootInActiveWindow ?: return ScreenKind.UNKNOWN
        try {
            val pkg = root.packageName?.toString().orEmpty()
            if (pkg !in SHORT_FORM_PACKAGES && pkg !in LONG_FORM_PACKAGES) return ScreenKind.UNKNOWN
            val m = resources.displayMetrics
            val s = KindScan()
            scanKind(root, 0, TraversalBudget(), s, m.widthPixels, m.heightPixels)
            val rect = s.videoRect
            if (rect != null) {
                if (rect.height() >= rect.width() * 1.3f) {
                    lastVideoRect = null
                    return ScreenKind.SHORT_FORM
                }
                if (rect.width() > rect.height() * 1.15f) {
                    lastVideoRect = Rect(rect)
                    return ScreenKind.LONG_VIDEO
                }
            }
            lastVideoRect = null
            return if (s.shortId) ScreenKind.SHORT_FORM else ScreenKind.UNKNOWN
        } finally {
            root.recycle()
        }
    }

    fun isShortFormActive(): Boolean = screenKind() == ScreenKind.SHORT_FORM

    fun isLongFormVideoActive(): Boolean = screenKind() == ScreenKind.LONG_VIDEO

    fun debugSummary(): String {
        val pkg = currentPackage().ifEmpty { "none" }
        return "pkg=$pkg short=${isShortFormActive()} long=${isLongFormVideoActive()}"
    }

    fun handleGestureDirection(isForward: Boolean, count: Int, adMode: Boolean, mode: String): String {
        val pkg = currentPackage().ifEmpty { "none" }
        val short = isShortFormActive()
        val long = isLongFormVideoActive()
        val effective = when {
            adMode || mode == "ad" -> "ad"
            mode == "short" -> "short"
            mode == "long" -> "long"
            else -> when {
                short && !long -> "short"
                long && !short -> "long"
                short && long -> "short"
                else -> "none"
            }
        }
        val directionLabel = if (isForward) "UP" else "DOWN"
        val msg: String
        when (effective) {
            "ad" -> {
                mainHandler.post { triggerAutoSkipNow() }
                msg = "GESTURE $directionLabel → SKIP (AD) · pkg=$pkg short=$short long=$long"
            }
            "short" -> {
                if (isForward) swipeUp() else swipeDown()
                msg = "${if (isForward) "SWIPE UP" else "SWIPE DOWN"} SENT · auto(short=$short long=$long) pkg=$pkg"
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
        val metrics = resources.displayMetrics
        val bounds = lastVideoRect?.let { Rect(it) } ?: cachedPlayerBounds()
        if (
            bounds == null ||
            bounds.width() < metrics.widthPixels * 0.35f ||
            bounds.height() < metrics.heightPixels * 0.22f
        ) {
            Log.i(TAG, "Seek fallback: player bounds missing/small")
            seekInProgress = true
            val ok = dispatchMediaKeyFallback(forward)
            finishSeekSequence(ok, if (ok) "media_key" else "media_key_failed")
            return
        }
        seekInProgress = true
        var completedSteps = 0
        var usedMediaKey = false
        val safeBounds = Rect(bounds)

        fun dispatchNextStep() {
            if (!isLongFormVideoActive()) {
                finishSeekSequence(false, "not_long_form")
                return
            }
            val x = safeBounds.left + safeBounds.width() * (if (forward) 0.68f else 0.32f)
            val y = safeBounds.top + safeBounds.height() * 0.50f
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
                try {
                    computeScreenStateNow()
                } catch (e: Exception) {
                    Log.e(TAG, "refresh failed", e)
                } finally {
                    screenRefreshRunning.set(false)
                }
            }
        ) {
            screenRefreshRunning.set(false)
        }
    }

    private fun computeScreenStateNow(): ScreenState? {
        val root = getActiveRoot() ?: return null
        try {
            val pkg = root.packageName?.toString().orEmpty()
            if (pkg !in SHORT_FORM_PACKAGES && pkg !in LONG_FORM_PACKAGES) {
                val state = ScreenState(pkg, false, false, null, SystemClock.uptimeMillis())
                screenState = state
                return state
            }
            val metrics = resources.displayMetrics
            val scan = ScreenScan()
            scanState(root, 0, TraversalBudget(), scan, metrics.widthPixels, metrics.heightPixels)
            var shortForm = false
            var longForm = false
            val pb = scan.largestPlayerBounds
            val pbVertical = pb != null &&
                pb.height() >= metrics.heightPixels * 0.50f &&
                pb.height() > pb.width() * 1.05f &&
                pb.width() >= metrics.widthPixels * 0.30f
            val pbLandscape = pb != null &&
                pb.width() >= metrics.widthPixels * 0.35f &&
                pb.width() > pb.height() * 1.05f

            if (pbVertical && pkg in SHORT_FORM_PACKAGES) {
                shortForm = true
            } else if (scan.hasShortMarker) {
                shortForm = true
            } else if (pbLandscape && scan.hasLongPlayerMarker) {
                longForm = true
            } else if (scan.hasLongPlayerMarker && pb != null) {
                when (pkg) {
                    "com.google.android.youtube" -> longForm = true
                    "com.instagram.android" -> longForm = true
                    "com.zhiliaoapp.musically", "com.ss.android.ugc.trill" -> shortForm = true
                    else -> longForm = true
                }
            } else if (pkg in listOf("com.instagram.android", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill")) {
                shortForm = true
            } else if (pkg in LONG_FORM_PACKAGES && pkg !in SHORT_FORM_PACKAGES) {
                longForm = true
            }
            val state = ScreenState(pkg, shortForm, longForm, pb, SystemClock.uptimeMillis())
            screenState = state
            return state
        } catch (e: Exception) {
            Log.e(TAG, "computeScreenStateNow failed", e)
            return null
        } finally {
            try { root.recycle() } catch (_: Exception) {}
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
            val cls = node.className?.toString()?.lowercase().orEmpty()
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            val w = bounds.width()
            val h = bounds.height()
            val area = w.toLong() * h

            val strongShortId =
                viewId.contains("reel_watch_fragment_root") ||
                    viewId.contains("reel_recycler") ||
                    viewId.contains("reel_player") ||
                    viewId.contains("shorts_player") ||
                    viewId.contains("shorts_container") ||
                    viewId.contains("shorts_feed") ||
                    viewId.contains("clips_viewer") ||
                    viewId.contains("short_form") ||
                    viewId.contains("reel_watch_fragment") ||
                    cls.contains("reel")
            val verticalFullScreen =
                h >= screenHeight * 0.55f &&
                    h > w * 1.05f &&
                    w >= screenWidth * 0.30f
            if (strongShortId && verticalFullScreen) {
                scan.hasShortMarker = true
            }

            val isSurfaceClass =
                cls == "android.view.surfaceview" ||
                    cls == "android.view.textureview" ||
                    cls.contains("playerview") ||
                    cls == "android.widget.videoview"
            val isPlayerViewId =
                viewId.contains("player_view") ||
                    viewId.contains("watch_player") ||
                    viewId.contains("video_view") ||
                    viewId.contains("exo_content_frame") ||
                    viewId.contains("surface_view") ||
                    viewId.contains("video_surface") ||
                    viewId.contains("player_surface")
            val isVideoSurface = (isSurfaceClass || isPlayerViewId) &&
                w >= screenWidth * 0.25f &&
                h >= screenHeight * 0.15f
            if (isVideoSurface) {
                if (area > scan.largestPlayerArea) {
                    scan.largestPlayerArea = area
                    scan.largestPlayerBounds = Rect(bounds)
                }
                if (w >= screenWidth * 0.30f && h >= screenHeight * 0.18f) {
                    scan.hasLongPlayerMarker = true
                }
            }
            if (
                (viewId.contains("watch_player") || viewId.contains("player_fragment") ||
                    viewId.contains("watch_fragment")) &&
                w >= screenWidth * 0.35f && h >= screenHeight * 0.22f
            ) {
                scan.hasLongPlayerMarker = true
            }
        }
        for (i in 0 until node.childCount) {
            if (budget.visitedNodes >= MAX_STATE_NODES) break
            val child = node.getChild(i) ?: continue
            try {
                scanState(child, depth + 1, budget, scan, screenWidth, screenHeight)
            } finally {
                child.recycle()
            }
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
        val x = bounds.exactCenterX()
        val y = bounds.exactCenterY()
        val gesture = GestureDescription.Builder()
            .addStroke(
                GestureDescription.StrokeDescription(
                    Path().apply { moveTo(x, y); lineTo(x, y) },
                    0L,
                    45L
                )
            )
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
                } catch (e: Exception) {
                    autoSkipClickInProgress = false
                    completed.countDown()
                }
            }
        ) {
            autoSkipClickInProgress = false
            false
        } else {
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
        val now = SystemClock.uptimeMillis()
        if (now - lastSwipeDispatchAt < 450L) {
            Log.i(TAG, "Swipe de-dup: ignoring rapid swipe")
            return
        }
        lastSwipeDispatchAt = now
        val m = resources.displayMetrics
        val x = m.widthPixels * 0.38f
        val startY = m.heightPixels * (if (startAtBottom) 0.72f else 0.22f)
        val endY = m.heightPixels * (if (startAtBottom) 0.22f else 0.72f)
        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 220L))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun dispatchSeekDoubleTap(x: Float, y: Float, forward: Boolean, onDone: (String, Boolean, String) -> Unit) {
        var finished = false
        fun complete(method: String, completed: Boolean, reason: String) {
            if (!finished) {
                finished = true
                onDone(method, completed, reason)
            }
        }
        fun fallback(reason: String) {
            val ok = dispatchMediaKeyFallback(forward)
            complete("mediaKey", ok, if (ok) "ok" else "${reason}_mediaKey_failed")
        }
        fun dispatchTap(isSecondTap: Boolean) {
            if (finished) return
            val gesture = GestureDescription.Builder()
                .addStroke(
                    GestureDescription.StrokeDescription(
                        Path().apply { moveTo(x, y); lineTo(x, y) },
                        0L,
                        40L
                    )
                )
                .build()
            val cb = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(g: GestureDescription) {
                    if (finished) return
                    if (isSecondTap) complete("doubleTap", true, "ok")
                    else if (!mainHandler.postDelayed({ dispatchTap(true) }, 90L)) {
                        complete("none", false, "tap_schedule_failed")
                    }
                }
                override fun onCancelled(g: GestureDescription) {
                    if (!finished) fallback("tap_cancelled")
                }
            }
            try {
                if (!dispatchGesture(gesture, cb, mainHandler)) fallback("tap_rejected")
            } catch (e: Exception) {
                complete("none", false, "tap_dispatch_failed")
            }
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
        } catch (e: Exception) {
            false
        }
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
        var instance: SwipeAccessibilityService? = null
            private set
        @Volatile
        var paused: Boolean = false
    }
}
