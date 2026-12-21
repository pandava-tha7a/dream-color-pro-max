package com.dreamcolor.swipe

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class SwipeAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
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
        return containsAnyMarker(root, LONG_FORM_MARKERS) ||
            hasLargeVisibleSurface(root) ||
            hasLargeCenteredPlayerBounds(root)
    }

    fun doubleTapSeek(forward: Boolean): Boolean {
        if (!isLongFormVideoActive()) {
            Log.i(TAG, "IGNORED seek: not in long-form player")
            return false
        }

        val metrics = resources.displayMetrics
        val bounds = findPlayerBounds()
            ?: Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        val x = bounds.left + bounds.width() * if (forward) 0.82f else 0.18f
        val y = bounds.top + bounds.height() * 0.5f
        val gesture = GestureDescription.Builder()
            .addStroke(createTapStroke(x, y, startTime = 0))
            .addStroke(createTapStroke(x, y, startTime = TAP_DURATION_MS + TAP_DELAY_MS))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun statusText(): String {
        val packageName = getActiveRoot()?.packageName?.toString() ?: "unknown"
        val playerBounds = findPlayerBounds()?.let {
            "${it.left},${it.top},${it.right},${it.bottom}"
        } ?: "none"
        return "OK shortForm=${isShortFormActive()} " +
            "longForm=${isLongFormVideoActive()} pkg=$packageName " +
            "playerBounds=$playerBounds"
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

    private fun createTapStroke(x: Float, y: Float, startTime: Long) =
        GestureDescription.StrokeDescription(
            Path().apply {
                moveTo(x, y)
                lineTo(x, y)
            },
            startTime,
            TAP_DURATION_MS
        )

    private fun findPlayerBounds(): Rect? {
        val root = getActiveRoot() ?: return null
        val metrics = resources.displayMetrics
        var bestPlayerBounds: Rect? = null
        var largestSurfaceBounds: Rect? = null

        fun scan(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > MAX_NODE_DEPTH) {
                return
            }

            if (node.isVisibleToUser) {
                val viewId = node.viewIdResourceName?.lowercase().orEmpty()
                val className = node.className?.toString()?.lowercase().orEmpty()
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                val isPlayerNode = PLAYER_BOUNDS_MARKERS.any {
                    viewId.contains(it) || className.contains(it)
                }

                if (
                    isPlayerNode &&
                    bounds.width() >= metrics.widthPixels * PLAYER_MIN_WIDTH_RATIO &&
                    bounds.height() >= metrics.heightPixels * PLAYER_MIN_HEIGHT_RATIO &&
                    (bestPlayerBounds == null || bounds.width() * bounds.height() >
                        bestPlayerBounds!!.width() * bestPlayerBounds!!.height())
                ) {
                    bestPlayerBounds = Rect(bounds)
                }

                if (
                    isSurfaceOrTextureView(className) &&
                    (largestSurfaceBounds == null || bounds.width() * bounds.height() >
                        largestSurfaceBounds!!.width() * largestSurfaceBounds!!.height())
                ) {
                    largestSurfaceBounds = Rect(bounds)
                }
            }

            for (index in 0 until node.childCount) {
                val child = node.getChild(index) ?: continue
                scan(child, depth + 1)
            }
        }

        scan(root, 0)
        return bestPlayerBounds ?: largestSurfaceBounds
    }

    private fun hasLargeVisibleSurface(root: AccessibilityNodeInfo): Boolean {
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
                    isSurfaceOrTextureView(className) &&
                    bounds.width() > metrics.widthPixels * LARGE_SURFACE_MIN_WIDTH_RATIO &&
                    bounds.height() > metrics.heightPixels * LARGE_SURFACE_MIN_HEIGHT_RATIO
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

    private fun isSurfaceOrTextureView(className: String): Boolean =
        "surfaceview" in className || "textureview" in className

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
        private const val TAP_DELAY_MS = 90L
        private const val PLAYER_MIN_WIDTH_RATIO = 0.35f
        private const val PLAYER_MIN_HEIGHT_RATIO = 0.20f
        private const val LARGE_SURFACE_MIN_WIDTH_RATIO = 0.40f
        private const val LARGE_SURFACE_MIN_HEIGHT_RATIO = 0.25f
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
            "com.ss.android.ugc.trill"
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
            "surfaceview",
            "textureview",
            "video_view",
            "player_fragment",
            "watch_fragment",
            "media_controller"
        )
        private val PLAYER_BOUNDS_MARKERS = setOf(
            "player_view",
            "watch_player",
            "surfaceview",
            "textureview",
            "video_view",
            "player_controls",
            "player_fragment"
        )
        private val CENTERED_PLAYER_MARKERS = LONG_FORM_MARKERS + setOf("player", "video")

        var instance: SwipeAccessibilityService? = null
            private set
    }
}
