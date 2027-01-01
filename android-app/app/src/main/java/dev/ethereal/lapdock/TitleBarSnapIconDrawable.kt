package dev.ethereal.lapdock

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import kotlin.math.min

fun TitleBarButton.isSnapIcon(): Boolean = when (this) {
    TitleBarButton.SNAP_LEFT,
    TitleBarButton.SNAP_RIGHT,
    TitleBarButton.SNAP_TOP_LEFT,
    TitleBarButton.SNAP_BOTTOM_LEFT,
    TitleBarButton.SNAP_TOP_RIGHT,
    TitleBarButton.SNAP_BOTTOM_RIGHT,
    -> true
    else -> false
}

class TitleBarSnapIconDrawable(
    private val button: TitleBarButton,
    color: Int,
    private val density: Float,
) : Drawable() {

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = (1.3f * density).coerceAtLeast(1.5f)
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.FILL
    }

    private val outerRect = RectF()
    private val fillRect = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return

        val iconSize = min(b.width().toFloat() * 0.62f, b.height().toFloat() * 0.48f)
            .coerceAtLeast(10f * density)
            .coerceAtMost(16f * density)
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val half = iconSize / 2f
        val left = cx - half
        val top = cy - half
        val right = cx + half
        val bottom = cy + half
        val radius = 1.5f * density

        outerRect.set(left, top, right, bottom)
        canvas.drawRoundRect(outerRect, radius, radius, strokePaint)

        val inset = strokePaint.strokeWidth * 0.75f
        val innerL = left + inset
        val innerT = top + inset
        val innerR = right - inset
        val innerB = bottom - inset
        val midX = (innerL + innerR) / 2f
        val midY = (innerT + innerB) / 2f

        when (button) {
            TitleBarButton.SNAP_LEFT -> fillRect.set(innerL, innerT, midX, innerB)
            TitleBarButton.SNAP_RIGHT -> fillRect.set(midX, innerT, innerR, innerB)
            TitleBarButton.SNAP_TOP_LEFT -> fillRect.set(innerL, innerT, midX, midY)
            TitleBarButton.SNAP_BOTTOM_LEFT -> fillRect.set(innerL, midY, midX, innerB)
            TitleBarButton.SNAP_TOP_RIGHT -> fillRect.set(midX, innerT, innerR, midY)
            TitleBarButton.SNAP_BOTTOM_RIGHT -> fillRect.set(midX, midY, innerR, innerB)
            else -> return
        }
        canvas.drawRect(fillRect, fillPaint)
    }

    override fun setAlpha(alpha: Int) {
        strokePaint.alpha = alpha
        fillPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        strokePaint.colorFilter = colorFilter
        fillPaint.colorFilter = colorFilter
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}