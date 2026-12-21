package com.dreamcolor.swipe

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent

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
        dispatchSwipe(startAtBottom = true)
    }

    fun swipeDown() {
        dispatchSwipe(startAtBottom = false)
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

    companion object {
        var instance: SwipeAccessibilityService? = null
            private set
    }
}
