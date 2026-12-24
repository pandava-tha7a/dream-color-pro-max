package com.dreamcolor.swipe

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import kotlin.math.min

class FaceOverlayView(context: Context) : View(context) {
    companion object {
        const val MIRROR_FOR_FRONT_CAMERA = true
        private val KEY_POINTS = intArrayOf(1, 33, 263, 152, 105, 334, 61, 291, 13, 14)
    }

    private var bitmap: Bitmap? = null
    private var points: List<GestureEngine.LandmarkPoint> = emptyList()
    private var fallbackW = 0
    private var fallbackH = 0

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3DDC97")
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6BB8FF")
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
    }

    fun setFrame(bmp: Bitmap?, pts: List<GestureEngine.LandmarkPoint>, frameW: Int, frameH: Int) {
        val old = bitmap
        bitmap = bmp
        if (old != null && old !== bmp && !old.isRecycled) old.recycle()
        points = pts
        fallbackW = frameW
        fallbackH = frameH
        invalidate()
    }

    fun clear() {
        val old = bitmap
        bitmap = null
        if (old != null && !old.isRecycled) old.recycle()
        points = emptyList()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        clear()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return

        val bmp = bitmap
        val bw = (bmp?.width ?: fallbackW).toFloat()
        val bh = (bmp?.height ?: fallbackH).toFloat()
        if (bw <= 0f || bh <= 0f) return

        val scale = min(vw / bw, vh / bh)
        val dw = bw * scale
        val dh = bh * scale
        val dx = (vw - dw) / 2f
        val dy = (vh - dh) / 2f

        if (bmp != null && !bmp.isRecycled) {
            val dst = RectF(dx, dy, dx + dw, dy + dh)
            canvas.save()
            if (MIRROR_FOR_FRONT_CAMERA) {
                canvas.scale(-1f, 1f, vw / 2f, 0f)
            }
            canvas.drawBitmap(bmp, null, dst, null)
            canvas.restore()
        }

        fun mapX(nx: Float): Float {
            val rel = if (MIRROR_FOR_FRONT_CAMERA) (1f - nx) else nx
            return dx + rel * dw
        }
        fun mapY(ny: Float): Float = dy + ny * dh

        for (p in points) {
            canvas.drawCircle(mapX(p.x), mapY(p.y), 2.4f, dotPaint)
        }
        for (i in KEY_POINTS) {
            val p = points.getOrNull(i) ?: continue
            canvas.drawCircle(mapX(p.x), mapY(p.y), 6.5f, ringPaint)
        }
    }
}
