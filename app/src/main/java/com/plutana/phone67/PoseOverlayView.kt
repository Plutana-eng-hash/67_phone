package com.plutana.phone67

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

data class PosePoint(val x: Float, val y: Float, val confidence: Float)
data class DetectedPose(val points: List<PosePoint>, val confidence: Float)

/** Non-touchable screen guide: fixed purple drag origin and live green detected wrist target. */
class PoseOverlayView(context: Context) : View(context) {
    @Volatile private var dragX = .5f
    @Volatile private var dragY = .72f
    @Volatile private var moveX = .5f
    @Volatile private var moveY = .5f

    private val pathPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; alpha = 190; strokeWidth = 4f; style = Paint.Style.STROKE
    }
    private val dragPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(180, 105, 255); style = Paint.Style.FILL }
    private val movePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(60, 230, 160); style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f }

    fun setPoints(startX: Float, startY: Float, targetX: Float, targetY: Float) {
        dragX = startX.coerceIn(0f, 1f)
        dragY = startY.coerceIn(0f, 1f)
        moveX = targetX.coerceIn(0f, 1f)
        moveY = targetY.coerceIn(0f, 1f)
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val sx = dragX * width
        val sy = dragY * height
        val tx = moveX * width
        val ty = moveY * height
        canvas.drawLine(sx, sy, tx, ty, pathPaint)
        ringPaint.color = dragPaint.color
        canvas.drawCircle(sx, sy, 25f, ringPaint)
        canvas.drawCircle(sx, sy, 17f, dragPaint)
        ringPaint.color = movePaint.color
        canvas.drawCircle(tx, ty, 25f, ringPaint)
        canvas.drawCircle(tx, ty, 17f, movePaint)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 30f; setShadowLayer(5f, 1f, 1f, Color.BLACK) }
        canvas.drawText("DRAG", sx + 28f, sy - 20f, text)
        canvas.drawText("MOVE", tx + 28f, ty - 20f, text)
    }
}
