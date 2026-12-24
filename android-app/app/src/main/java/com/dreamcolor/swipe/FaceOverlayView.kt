package com.dreamcolor.swipe

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

class FaceOverlayView(context: Context) : View(context) {
    private var points: List<GestureEngine.LandmarkPoint> = emptyList()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3DDC97")
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6BB8FF")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    fun setLandmarks(pts: List<GestureEngine.LandmarkPoint>) {
        points = pts
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (points.isEmpty()) return
        val w = width.toFloat()
        val h = height.toFloat()
        for (p in points) {
            val x = p.x * w
            val y = p.y * h
            canvas.drawCircle(x, y, 2.4f, paint)
        }
        // Highlight key brow/eye/mouth points
        val keyIdx = intArrayOf(1, 33, 263, 152, 105, 334, 61, 291, 13, 14)
        for (i in keyIdx) {
            val p = points.getOrNull(i) ?: continue
            canvas.drawCircle(p.x * w, p.y * h, 6f, ringPaint)
        }
    }
}