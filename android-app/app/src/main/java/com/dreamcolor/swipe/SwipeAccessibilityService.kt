package com.dreamcolor.swipe

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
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
        return containsAnyMarker(root, LONG_FORM_MARKERS)
    }

    fun doubleTapSeek(forward: Boolean): Boolean {
        if (!isLongFormVideoActive()) {
            Log.i(TAG, "IGNORED seek: not in long-form player")
            return false
        }

        val metrics = resources.displayMetrics
        val x = metrics.widthPixels * if (forward) 0.85f else 0.15f
        val y = metrics.heightPixels * 0.5f
        val gesture = GestureDescription.Builder()
            .addStroke(createTapStroke(x, y, startTime = 0))
            .addStroke(createTapStroke(x, y, startTime = 130))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun statusText(): String {
        val packageName = getActiveRoot()?.packageName?.toString() ?: "unknown"
        return "OK shortForm=${isShortFormActive()} " +
            "longForm=${isLongFormVideoActive()} pkg=$packageName"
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
        private const val TAP_DURATION_MS = 50L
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
            "video_view",
            "surfaceview",
            "textureview",
            "player_view"
        )

        var instance: SwipeAccessibilityService? = null
            private set
    }
}
