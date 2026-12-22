package com.plutana.phone67

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

data class PosePoint(val x: Float, val y: Float, val confidence: Float)
data class DetectedPose(val points: List<PosePoint>, val confidence: Float)

class PoseOverlayView(context: Context) : View(context) {
    @Volatile var poses: List<DetectedPose> = emptyList()
        set(value) { field = value; postInvalidateOnAnimation() }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(170, 110, 255); strokeWidth = 5f; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val joint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(90, 235, 190); style = Paint.Style.FILL }
    private val links = arrayOf(0 to 1, 0 to 2, 1 to 3, 2 to 4, 0 to 5, 0 to 6, 5 to 7, 7 to 9, 6 to 8, 8 to 10, 5 to 6, 5 to 11, 6 to 12, 11 to 12, 11 to 13, 13 to 15, 12 to 14, 14 to 16)
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        for (pose in poses) {
            for ((a, b) in links) {
                if (a < pose.points.size && b < pose.points.size) {
                    val p = pose.points[a]; val q = pose.points[b]
                    if (p.confidence > .25f && q.confidence > .25f) canvas.drawLine(p.x * width, p.y * height, q.x * width, q.y * height, line)
                }
            }
            pose.points.forEach { p -> if (p.confidence > .25f) canvas.drawCircle(p.x * width, p.y * height, 6f, joint) }
        }
    }
}
