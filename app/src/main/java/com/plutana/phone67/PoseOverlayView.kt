package com.plutana.phone67

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

data class PosePoint(val x: Float, val y: Float, val confidence: Float)
data class DetectedPose(val points: List<PosePoint>, val confidence: Float)

/** Non-touchable screen guide: configurable markers and optional person boxes. */
class PoseOverlayView(context: Context) : View(context) {
    @Volatile private var dragX = .5f
    @Volatile private var dragY = .72f
    @Volatile private var moveX = .5f
    @Volatile private var moveY = .5f
    @Volatile private var showMarkers = true
    @Volatile private var showBoxes = false
    @Volatile private var poses: List<DetectedPose> = emptyList()

    private val pathPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; alpha = 185; strokeWidth = 3.5f; style = Paint.Style.STROKE
    }
    private val dragPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(180, 105, 255); style = Paint.Style.FILL }
    private val movePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(60, 230, 160); style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3.5f }
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(91, 214, 255); style = Paint.Style.STROKE; strokeWidth = 3f
    }
    private val boxFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(91, 214, 255); style = Paint.Style.FILL; alpha = 24
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 27f; setShadowLayer(5f, 1f, 1f, Color.BLACK)
    }

    fun setPoints(startX: Float, startY: Float, targetX: Float, targetY: Float) {
        dragX = startX.coerceIn(0f, 1f)
        dragY = startY.coerceIn(0f, 1f)
        moveX = targetX.coerceIn(0f, 1f)
        moveY = targetY.coerceIn(0f, 1f)
        postInvalidateOnAnimation()
    }

    fun setOptions(markers: Boolean, boxes: Boolean, detected: List<DetectedPose> = poses) {
        showMarkers = markers
        showBoxes = boxes
        poses = detected
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (showBoxes) {
            poses.forEachIndexed { index, pose ->
                val visible = pose.points.filter { it.confidence >= .22f }
                if (visible.size >= 4) {
                    val left = (visible.minOf { it.x } * w).coerceIn(0f, w)
                    val top = (visible.minOf { it.y } * h).coerceIn(0f, h)
                    val right = (visible.maxOf { it.x } * w).coerceIn(0f, w)
                    val bottom = (visible.maxOf { it.y } * h).coerceIn(0f, h)
                    if (right - left > 8f && bottom - top > 8f) {
                        val rect = RectF(left, top, right, bottom)
                        canvas.drawRoundRect(rect, 12f, 12f, boxFill)
                        canvas.drawRoundRect(rect, 12f, 12f, boxPaint)
                        canvas.drawText("PERSON ${index + 1}", left + 7f, (top - 8f).coerceAtLeast(28f), textPaint)
                    }
                }
            }
        }
        if (!showMarkers) return
        val sx = dragX * w
        val sy = dragY * h
        val tx = moveX * w
        val ty = moveY * h
        canvas.drawLine(sx, sy, tx, ty, pathPaint)
        ringPaint.color = dragPaint.color
        canvas.drawCircle(sx, sy, 25f, ringPaint)
        canvas.drawCircle(sx, sy, 17f, dragPaint)
        ringPaint.color = movePaint.color
        canvas.drawCircle(tx, ty, 25f, ringPaint)
        canvas.drawCircle(tx, ty, 17f, movePaint)
        canvas.drawText("DRAG", sx + 28f, sy - 20f, textPaint)
        canvas.drawText("MOVE", tx + 28f, ty - 20f, textPaint)
    }
}
