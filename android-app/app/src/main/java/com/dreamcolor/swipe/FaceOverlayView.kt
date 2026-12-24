package com.dreamcolor.swipe

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.min

class FaceOverlayView(context: Context) : View(context) {
    companion object {
        const val MIRROR_FOR_FRONT_CAMERA = true
        private val KEY_POINTS = intArrayOf(1, 33, 263, 152, 105, 334, 61, 291, 13, 14)
    }

    private var points: List<GestureEngine.LandmarkPoint> = emptyList()
    private var frameW = 0
    private var frameH = 0

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3DDC97")
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6BB8FF")
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
    }

    fun setFrame(pts: List<GestureEngine.LandmarkPoint>, width: Int, height: Int) {
        points = pts
        frameW = width
        frameH = height
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (points.isEmpty() || frameW <= 0 || frameH <= 0 || width == 0 || height == 0) return

        val vw = width.toFloat()
        val vh = height.toFloat()
        val scale = min(vw / frameW, vh / frameH)
        val drawnW = frameW * scale
        val drawnH = frameH * scale
        val offX = (vw - drawnW) / 2f
        val offY = (vh - drawnH) / 2f

        fun mapX(nx: Float): Float {
            val x = offX + nx * drawnW
            return if (MIRROR_FOR_FRONT_CAMERA) vw - x else x
        }
        fun mapY(ny: Float): Float = offY + ny * drawnH

        for (p in points) {
            canvas.drawCircle(mapX(p.x), mapY(p.y), 2.4f, dotPaint)
        }
        for (i in KEY_POINTS) {
            val p = points.getOrNull(i) ?: continue
            canvas.drawCircle(mapX(p.x), mapY(p.y), 6.5f, ringPaint)
        }
    }
}
