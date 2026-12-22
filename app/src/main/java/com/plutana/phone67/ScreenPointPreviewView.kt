package com.plutana.phone67

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/** In-app editor for the fixed Drag start point. Move is supplied by live pose detection. */
class ScreenPointPreviewView(context: Context) : View(context) {
    private val prefs = context.getSharedPreferences("screen_points", Context.MODE_PRIVATE)
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(70, 75, 88); strokeWidth = 1.5f }
    private val dragPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(180, 105, 255); style = Paint.Style.FILL }
    private val movePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(60, 230, 160); style = Paint.Style.FILL }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; alpha = 150; strokeWidth = 3f }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 28f; textAlign = Paint.Align.CENTER }
    private var dragX = prefs.getFloat("drag_x", .5f)
    private var dragY = prefs.getFloat("drag_y", .72f)
    private var moveX = .5f
    private var moveY = .5f
    private var draggingMarker = false

    fun updateDetectedPoint(x: Float, y: Float) {
        moveX = x.coerceIn(0f, 1f)
        moveY = y.coerceIn(0f, 1f)
        postInvalidateOnAnimation()
    }

    fun dragPointX() = dragX
    fun dragPointY() = dragY

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.rgb(24, 27, 35))
        val w = width.toFloat(); val h = height.toFloat()
        for (i in 1..3) {
            canvas.drawLine(w * i / 4f, 0f, w * i / 4f, h, grid)
            canvas.drawLine(0f, h * i / 4f, w, h * i / 4f, grid)
        }
        val sx = dragX * w; val sy = dragY * h
        val tx = moveX * w; val ty = moveY * h
        canvas.drawLine(sx, sy, tx, ty, linePaint)
        canvas.drawCircle(sx, sy, 19f, dragPaint)
        canvas.drawCircle(sx, sy, 27f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = dragPaint.color; style = Paint.Style.STROKE; strokeWidth = 3f })
        canvas.drawCircle(tx, ty, 16f, movePaint)
        canvas.drawCircle(tx, ty, 25f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = movePaint.color; style = Paint.Style.STROKE; strokeWidth = 3f })
        canvas.drawText("DRAG", sx, (sy - 34f).coerceAtLeast(30f), label)
        canvas.drawText("MOVE", tx, (ty - 34f).coerceAtLeast(30f), label)
        canvas.drawText("Drag the purple point to set the start", w / 2f, h - 14f, label.apply { textSize = 20f })
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                draggingMarker = hypot(event.x - dragX * width, event.y - dragY * height) < 70f
                if (draggingMarker) updateDrag(event.x, event.y)
                return true
            }
            MotionEvent.ACTION_MOVE -> { if (draggingMarker) updateDrag(event.x, event.y); return true }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (draggingMarker) updateDrag(event.x, event.y)
                draggingMarker = false
                return true
            }
        }
        return true
    }

    private fun updateDrag(x: Float, y: Float) {
        dragX = (x / width.coerceAtLeast(1)).coerceIn(0f, 1f)
        dragY = (y / height.coerceAtLeast(1)).coerceIn(0f, 1f)
        prefs.edit().putFloat("drag_x", dragX).putFloat("drag_y", dragY).apply()
        invalidate()
    }
}
