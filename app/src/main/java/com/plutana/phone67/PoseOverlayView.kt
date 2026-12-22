package com.plutana.phone67

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

data class PosePoint(val x: Float, val y: Float, val confidence: Float)
data class DetectedPose(val points: List<PosePoint>, val confidence: Float, val boxTop: Float = 0f, val boxLeft: Float = 0f, val boxBottom: Float = 0f, val boxRight: Float = 0f)

/** Lightweight, non-touchable live pose HUD. Coordinates are normalized to the captured display. */
class PoseOverlayView(context: Context) : View(context) {
    @Volatile private var dragX = .5f
    @Volatile private var dragY = .72f
    @Volatile private var moveX = .5f
    @Volatile private var moveY = .5f
    private var renderedMoveX = .5f
    private var renderedMoveY = .5f
    private var moveInitialized = false
    @Volatile private var showMarkers = true
    @Volatile private var showBoxes = false
    @Volatile private var showSkeleton = true
    @Volatile private var fps = 0f
    @Volatile private var showFps = true
    @Volatile private var showDragLabel = true
    @Volatile private var showMoveLabel = true
    @Volatile private var poses: List<DetectedPose> = emptyList()
    // Short-term history prevents one bad inference from flinging a joint across the screen.
    private val trackedX = Array(6) { FloatArray(17) { Float.NaN } }
    private val trackedY = Array(6) { FloatArray(17) { Float.NaN } }
    private var emptyPoseFrames = 0

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(194, 194, 194); style = Paint.Style.STROKE; strokeWidth = 4f; strokeCap = Paint.Cap.ROUND
    }
    private val jointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.FILL
    }
    private val dragPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(132, 132, 132); style = Paint.Style.FILL }
    private val movePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(189, 189, 189); style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3.5f }
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(191, 191, 191); style = Paint.Style.STROKE; strokeWidth = 3f
    }
    private val boxFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(191, 191, 191); style = Paint.Style.FILL; alpha = 22
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 25f; setShadowLayer(4f, 1f, 1f, Color.BLACK)
    }
    private val hudPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(185, 28, 28, 28); style = Paint.Style.FILL
    }
    private val fpsPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 25f; typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
    }

    // MoveNet keypoint index pairs.
    private val bones = arrayOf(
        // Minimal high-value skeleton: shoulder bar, torso, arms and legs.
        intArrayOf(5,6),
        intArrayOf(5,7), intArrayOf(7,9),
        intArrayOf(6,8), intArrayOf(8,10),
        intArrayOf(5,11), intArrayOf(6,12), intArrayOf(11,12),
        intArrayOf(11,13), intArrayOf(13,15),
        intArrayOf(12,14), intArrayOf(14,16)
    )

    fun setPoints(startX: Float, startY: Float, targetX: Float, targetY: Float) {
        dragX = startX.coerceIn(0f, 1f)
        dragY = startY.coerceIn(0f, 1f)
        moveX = targetX.coerceIn(0f, 1f)
        moveY = targetY.coerceIn(0f, 1f)
        if (!moveInitialized) {
            renderedMoveX = moveX
            renderedMoveY = moveY
            moveInitialized = true
        }
        postInvalidateOnAnimation()
    }

    fun setOptions(markers: Boolean, boxes: Boolean, skeleton: Boolean = true, detected: List<DetectedPose> = poses, fpsVisible: Boolean = true, dragLabelVisible: Boolean = true, moveLabelVisible: Boolean = true) {
        showMarkers = markers
        showBoxes = boxes
        showSkeleton = skeleton
        showFps = fpsVisible
        showDragLabel = dragLabelVisible
        showMoveLabel = moveLabelVisible
        if (detected.isEmpty()) {
            emptyPoseFrames++
            if (emptyPoseFrames >= 5) {
                for (slot in 0 until 6) for (joint in 0 until 17) {
                    trackedX[slot][joint] = Float.NaN
                    trackedY[slot][joint] = Float.NaN
                }
            }
            poses = emptyList()
        } else {
            emptyPoseFrames = 0
            poses = detected.take(6).mapIndexed { slot, pose ->
                val bodyHeight = (pose.boxBottom - pose.boxTop).coerceIn(.10f, 1f)
                val filtered = pose.points.mapIndexed { joint, point ->
                    val oldX = trackedX[slot][joint]
                    val oldY = trackedY[slot][joint]
                    if (point.confidence < .28f) {
                        PosePoint(if (oldX.isNaN()) point.x else oldX,
                            if (oldY.isNaN()) point.y else oldY, 0f)
                    } else if (oldX.isNaN() || oldY.isNaN()) {
                        trackedX[slot][joint] = point.x
                        trackedY[slot][joint] = point.y
                        point
                    } else {
                        val jump = kotlin.math.hypot(point.x - oldX, point.y - oldY)
                        if (jump > maxOf(.10f, bodyHeight * .42f)) {
                            PosePoint(oldX, oldY, 0f)
                        } else {
                            val alpha = if (jump > bodyHeight * .12f) .62f else .38f
                            val x = oldX + (point.x - oldX) * alpha
                            val y = oldY + (point.y - oldY) * alpha
                            trackedX[slot][joint] = x
                            trackedY[slot][joint] = y
                            PosePoint(x, y, point.confidence)
                        }
                    }
                }
                pose.copy(points = filtered)
            }
        }
        postInvalidateOnAnimation()
    }

    fun setFps(value: Float) {
        fps = value.coerceIn(0f, 120f)
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val currentPoses = poses
        currentPoses.forEachIndexed { index, pose ->
            val visible = pose.points.filter { it.confidence >= .16f }
            val hasModelBox = pose.boxRight > pose.boxLeft && pose.boxBottom > pose.boxTop
            if (showBoxes && (visible.size >= 4 || hasModelBox)) {
                val left = ((if (hasModelBox) pose.boxLeft else visible.minOf { it.x }) * w).coerceIn(0f, w)
                val top = ((if (hasModelBox) pose.boxTop else visible.minOf { it.y }) * h).coerceIn(0f, h)
                val right = ((if (hasModelBox) pose.boxRight else visible.maxOf { it.x }) * w).coerceIn(0f, w)
                val bottom = ((if (hasModelBox) pose.boxBottom else visible.maxOf { it.y }) * h).coerceIn(0f, h)
                if (right - left > 8f && bottom - top > 8f) {
                    val rect = RectF(left, top, right, bottom)
                    canvas.drawRoundRect(rect, 12f, 12f, boxFill)
                    canvas.drawRoundRect(rect, 12f, 12f, boxPaint)
                    canvas.drawText("PERSON ${index + 1}", left + 7f, (top - 8f).coerceAtLeast(28f), textPaint)
                }
            }
            if (showSkeleton) {
                val bodyHeight = (pose.boxBottom - pose.boxTop).coerceIn(.10f, 1f)
                bones.forEach { pair ->
                    val a = pose.points[pair[0]]
                    val b = pose.points[pair[1]]
                    val segmentPixels = kotlin.math.hypot((a.x - b.x) * w, (a.y - b.y) * h)
                    val segmentNorm = kotlin.math.hypot(a.x - b.x, b.y - a.y)
                    val maxBodyFraction = when {
                        pair[0] == 5 && pair[1] == 6 -> .58f
                        pair[0] == 5 || pair[0] == 6 -> .78f
                        pair[0] == 7 || pair[0] == 8 || pair[0] == 13 || pair[0] == 14 -> .72f
                        else -> .78f
                    }
                    if (a.confidence >= .34f && b.confidence >= .34f &&
                        segmentPixels > 3f && segmentNorm <= bodyHeight * maxBodyFraction) {
                        canvas.drawLine(a.x * w, a.y * h, b.x * w, b.y * h, linePaint)
                    }
                }
                pose.points.forEach { point ->
                    if (point.confidence >= .34f) {
                        canvas.drawCircle(point.x * w, point.y * h, 5f, jointPaint)
                        canvas.drawCircle(point.x * w, point.y * h, 7.5f, linePaint)
                    }
                }
            }
        }

        if (showMarkers) {
            val sx = dragX * w
            val sy = dragY * h
            // Animate the MOVE marker on each VSYNC instead of visibly jumping between
            // inference results. The actual touch target still uses the newest detector result.
            val targetX = moveX
            val targetY = moveY
            val dx = targetX - renderedMoveX
            val dy = targetY - renderedMoveY
            if (kotlin.math.abs(dx) * w > 0.35f || kotlin.math.abs(dy) * h > 0.35f) {
                renderedMoveX += dx * 0.48f
                renderedMoveY += dy * 0.48f
                postInvalidateOnAnimation()
            } else {
                renderedMoveX = targetX
                renderedMoveY = targetY
            }
            val tx = renderedMoveX * w
            val ty = renderedMoveY * h
            if (showDragLabel && showMoveLabel) {
                canvas.drawLine(sx, sy, tx, ty, textPaint.apply { alpha = 135; strokeWidth = 2f })
            }
            val dragRadius = if (showDragLabel) 22f else 10f
            val moveRadius = if (showMoveLabel) 22f else 10f
            ringPaint.color = dragPaint.color
            canvas.drawCircle(sx, sy, dragRadius + 7f, ringPaint)
            canvas.drawCircle(sx, sy, dragRadius, dragPaint)
            ringPaint.color = movePaint.color
            canvas.drawCircle(tx, ty, moveRadius + 7f, ringPaint)
            canvas.drawCircle(tx, ty, moveRadius, movePaint)
            textPaint.alpha = 255
            if (showDragLabel) canvas.drawText("DRAG", sx + dragRadius + 9f, sy - dragRadius, textPaint)
            if (showMoveLabel) canvas.drawText("MOVE", tx + moveRadius + 9f, ty - moveRadius, textPaint)
        }

        if (showFps) {
            val label = " ${fps.toInt()} FPS "
            val labelWidth = fpsPaint.measureText(label)
            val rect = RectF(12f, 12f, 24f + labelWidth, 52f)
            canvas.drawRoundRect(rect, 16f, 16f, hudPaint)
            canvas.drawText(label, 18f, 40f, fpsPaint)
        }
    }
}
