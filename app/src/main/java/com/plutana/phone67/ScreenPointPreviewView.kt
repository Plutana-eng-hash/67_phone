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
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(135, 135, 135); style = Paint.Style.STROKE; strokeWidth = 3f }
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(95, 220, 220, 220); style = Paint.Style.STROKE; strokeWidth = 2f }
    private val markerRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f }
    private val dragPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(180, 105, 255); style = Paint.Style.FILL }
    private val movePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(60, 230, 160); style = Paint.Style.FILL }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; alpha = 150; strokeWidth = 3f }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 22f; textAlign = Paint.Align.CENTER }
    private var dragX = prefs.getFloat("drag_x", .5f)
    private var dragY = prefs.getFloat("drag_y", .5f)
    private var moveX = .5f
    private var moveY = .5f
    private var draggingMarker = false
    private var mouseVisible = false
    private var mouseX = 0f
    private var mouseY = 0f
    private val mousePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 2.5f }

    fun updateDetectedPoint(x: Float, y: Float) {
        moveX = x.coerceIn(0f, 1f)
        moveY = y.coerceIn(0f, 1f)
        postInvalidateOnAnimation()
    }

    fun dragPointX() = dragX
    fun dragPointY() = dragY

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.rgb(15, 15, 15))
        val w = width.toFloat(); val h = height.toFloat()
        val inset = 5f
        canvas.drawRoundRect(inset, inset, w - inset, h - inset, 22f, 22f, framePaint)
        val circleRadius = minOf(w, h) * .43f
        canvas.drawCircle(w / 2f, h / 2f, circleRadius, guidePaint)
        canvas.drawLine(w / 2f, 12f, w / 2f, h - 12f, guidePaint.apply { alpha = 45 })
        guidePaint.alpha = 95
        canvas.drawLine(12f, h / 2f, w - 12f, h / 2f, guidePaint)
        for (i in 1..3) {
            canvas.drawLine(w * i / 4f, 0f, w * i / 4f, h, grid)
            canvas.drawLine(0f, h * i / 4f, w, h * i / 4f, grid)
        }
        val sx = dragX * w; val sy = dragY * h
        val tx = moveX * w; val ty = moveY * h
        canvas.drawLine(sx, sy, tx, ty, linePaint)
        canvas.drawCircle(sx, sy, 19f, dragPaint)
        markerRing.color = dragPaint.color
        canvas.drawCircle(sx, sy, 29f, markerRing)
        canvas.drawCircle(tx, ty, 16f, movePaint)
        markerRing.color = movePaint.color
        canvas.drawCircle(tx, ty, 28f, markerRing)
        canvas.drawCircle(tx, ty, 36f, guidePaint)
        canvas.drawText("DRAG", sx, (sy - 34f).coerceAtLeast(30f), label)
        canvas.drawText("MOVE", tx, (ty - 34f).coerceAtLeast(30f), label)
        canvas.drawText("320 × 320  ·  DRAG START / LIVE TARGET", w / 2f, h - 16f, label.apply { textSize = 13f })
        if (mouseVisible && prefs.getBoolean("mouse_preview_enabled", true)) {
            canvas.drawCircle(mouseX, mouseY, 13f, mousePaint)
            canvas.drawLine(mouseX - 19f, mouseY, mouseX + 19f, mouseY, mousePaint)
            canvas.drawLine(mouseX, mouseY - 19f, mouseX, mouseY + 19f, mousePaint)
        }
    }

    fun updateMousePointer(x: Float, y: Float) {
        mouseX = x.coerceIn(0f, width.toFloat())
        mouseY = y.coerceIn(0f, height.toFloat())
        mouseVisible = true
        postInvalidateOnAnimation()
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_HOVER_MOVE || event.actionMasked == MotionEvent.ACTION_HOVER_ENTER) {
            updateMousePointer(event.x, event.y)
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) { mouseVisible = false; invalidate(); return true }
        return super.onHoverEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val mouseInput = event.isFromSource(android.view.InputDevice.SOURCE_MOUSE)
                draggingMarker = if (mouseInput) prefs.getBoolean("mouse_preview_enabled", true) else hypot(event.x - dragX * width, event.y - dragY * height) < 70f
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
