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
        private val KEY_BROW = intArrayOf(70, 63, 105, 66, 107, 300, 293, 334, 296, 336)
        private val KEY_EYES = intArrayOf(33, 133, 159, 145, 263, 362, 386, 374)
        private val KEY_MOUTH = intArrayOf(61, 291, 13, 14, 1, 152)
    }

    private var bitmap: Bitmap? = null
    private var points: List<GestureEngine.LandmarkPoint> = emptyList()
    private var fallbackW = 0
    private var fallbackH = 0
    private var countdownBig: String? = null
    private var countdownSmall: String? = null

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3DDC97")
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6BB8FF")
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
    }
    private val browPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val countdownPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        setShadowLayer(10f, 0f, 0f, Color.BLACK)
    }

    fun setFrame(bmp: Bitmap?, pts: List<GestureEngine.LandmarkPoint>, frameW: Int, frameH: Int) {
        val old = bitmap
        bitmap = bmp
        points = pts
        fallbackW = frameW
        fallbackH = frameH
        if (old != null && old !== bmp && !old.isRecycled) old.recycle()
        invalidate()
    }

    fun setCountdown(big: String?, small: String?) {
        countdownBig = big
        countdownSmall = small
        invalidate()
    }

    fun clear() {
        val old = bitmap
        bitmap = null
        points = emptyList()
        if (old != null && !old.isRecycled) old.recycle()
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
            canvas.drawCircle(mapX(p.x), mapY(p.y), 2.3f, dotPaint)
        }
        for (i in KEY_BROW) {
            val p = points.getOrNull(i) ?: continue
            canvas.drawCircle(mapX(p.x), mapY(p.y), 7f, browPaint)
        }
        for (i in KEY_EYES) {
            val p = points.getOrNull(i) ?: continue
            canvas.drawCircle(mapX(p.x), mapY(p.y), 5.5f, ringPaint)
        }
        for (i in KEY_MOUTH) {
            val p = points.getOrNull(i) ?: continue
            canvas.drawCircle(mapX(p.x), mapY(p.y), 5.5f, ringPaint)
        }
        countdownBig?.let { big ->
            countdownPaint.textSize = vh * 0.16f
            canvas.drawText(big, vw / 2f, vh * 0.50f, countdownPaint)
            countdownSmall?.let { small ->
                countdownPaint.textSize = vh * 0.07f
                canvas.drawText(small, vw / 2f, vh * 0.62f, countdownPaint)
            }
        }
    }
}
