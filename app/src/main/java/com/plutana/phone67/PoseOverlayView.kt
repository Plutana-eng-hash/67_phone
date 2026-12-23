package com.plutana.phone67

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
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
    // Keep person identity stable when detector result order changes.
    private val trackCenterX = FloatArray(6) { Float.NaN }
    private val trackCenterY = FloatArray(6) { Float.NaN }
    private val trackMisses = IntArray(6)
    private var emptyPoseFrames = 0
    private val skeletonPath = Path()

    private val density = context.resources.displayMetrics.density
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
        color = Color.rgb(232, 232, 232); style = Paint.Style.STROKE
        strokeWidth = 1.15f * density; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val boneOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 12, 12, 12); style = Paint.Style.STROKE
        strokeWidth = 5.2f * density; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val jointOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 18, 18, 18); style = Paint.Style.FILL
    }
    private val connectorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 235, 235, 235); style = Paint.Style.STROKE
        strokeWidth = 1.4f * density; strokeCap = Paint.Cap.ROUND
    }
    private val jointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.FILL
    }
    private val dragPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(132, 132, 132); style = Paint.Style.FILL }
    private val movePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(189, 189, 189); style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3.5f }
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(220, 220, 220); style = Paint.Style.STROKE; strokeWidth = 1.5f * density
    }
    private val boxFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(220, 220, 220); style = Paint.Style.FILL; alpha = 15
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 11f * density; typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
    }
    private val hudPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(185, 28, 28, 28); style = Paint.Style.FILL
    }
    private val fpsPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 11f * density; typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
    }

    // MoveNet keypoint index pairs.
    private val bones = arrayOf(
        // Fine, single-pass skeleton lines following the body's joints.
        intArrayOf(5, 6),
        intArrayOf(5, 7), intArrayOf(7, 9),
        intArrayOf(6, 8), intArrayOf(8, 10),
        intArrayOf(11, 12),
        intArrayOf(11, 13), intArrayOf(13, 15),
        intArrayOf(12, 14), intArrayOf(14, 16)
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

    fun setOptions(markers: Boolean, boxes: Boolean, skeleton: Boolean = true, detected: List<DetectedPose> = poses, fpsVisible: Boolean = true, dragLabelVisible: Boolean = true, moveLabelVisible: Boolean = true, fpsValue: Float? = null) {
        showMarkers = markers
        showBoxes = boxes
        showSkeleton = skeleton
        showFps = fpsVisible
        showDragLabel = dragLabelVisible
        showMoveLabel = moveLabelVisible
        if (fpsValue != null) fps = fpsValue.coerceIn(0f, 120f)
        if (detected.isEmpty()) {
            emptyPoseFrames++
            if (emptyPoseFrames >= 5) {
                for (slot in 0 until 6) {
                    trackCenterX[slot] = Float.NaN
                    trackCenterY[slot] = Float.NaN
                    trackMisses[slot] = 0
                    for (joint in 0 until 17) {
                        trackedX[slot][joint] = Float.NaN
                        trackedY[slot][joint] = Float.NaN
                    }
                }
                poses = emptyList()
            }
            // Keep the last stable skeleton briefly during a dropped inference frame.
            // Clearing it immediately makes the lines visibly blink at low frame rates.
        } else {
            emptyPoseFrames = 0
            for (slot in 0 until 6) trackMisses[slot]++
            val usedSlots = BooleanArray(6)
            val assigned = detected.take(6).map { pose ->
                val centerX = if (pose.boxRight > pose.boxLeft) (pose.boxLeft + pose.boxRight) * .5f
                    else pose.points.getOrNull(5)?.takeIf { it.confidence > .15f }?.x
                        ?: pose.points.getOrNull(11)?.x ?: .5f
                val centerY = if (pose.boxBottom > pose.boxTop) (pose.boxTop + pose.boxBottom) * .5f
                    else pose.points.getOrNull(5)?.takeIf { it.confidence > .15f }?.y
                        ?: pose.points.getOrNull(11)?.y ?: .5f
                var bestSlot = -1
                var bestDistance = Float.MAX_VALUE
                for (slot in 0 until 6) {
                    if (usedSlots[slot] || trackCenterX[slot].isNaN() || trackMisses[slot] > 8) continue
                    val distance = kotlin.math.hypot(centerX - trackCenterX[slot], centerY - trackCenterY[slot])
                    if (distance < bestDistance && distance < .28f) {
                        bestDistance = distance
                        bestSlot = slot
                    }
                }
                if (bestSlot < 0) {
                    bestSlot = (0 until 6).firstOrNull { !usedSlots[it] && (trackCenterX[it].isNaN() || trackMisses[it] > 8) }
                        ?: (0 until 6).filter { !usedSlots[it] }.minByOrNull { trackMisses[it] } ?: 0
                    if (!trackCenterX[bestSlot].isNaN() && trackMisses[bestSlot] > 8) {
                        for (joint in 0 until 17) {
                            trackedX[bestSlot][joint] = Float.NaN
                            trackedY[bestSlot][joint] = Float.NaN
                        }
                    }
                }
                usedSlots[bestSlot] = true
                trackMisses[bestSlot] = 0
                trackCenterX[bestSlot] = if (trackCenterX[bestSlot].isNaN()) centerX else trackCenterX[bestSlot] * .35f + centerX * .65f
                trackCenterY[bestSlot] = if (trackCenterY[bestSlot].isNaN()) centerY else trackCenterY[bestSlot] * .35f + centerY * .65f
                bestSlot to pose
            }
            poses = assigned.map { (slot, pose) ->
                val bodyHeight = (pose.boxBottom - pose.boxTop).coerceIn(.10f, 1f)
                val filtered = pose.points.mapIndexed { joint, point ->
                    val oldX = trackedX[slot][joint]
                    val oldY = trackedY[slot][joint]
                    if (point.confidence < .42f) {
                        PosePoint(if (oldX.isNaN()) point.x else oldX,
                            if (oldY.isNaN()) point.y else oldY,
                            if (oldX.isNaN() || oldY.isNaN()) 0f else .52f)
                    } else if (oldX.isNaN() || oldY.isNaN()) {
                        trackedX[slot][joint] = point.x
                        trackedY[slot][joint] = point.y
                        point
                    } else {
                        val jump = kotlin.math.hypot(point.x - oldX, point.y - oldY)
                        // Adaptive smoothing follows fast movement instead of freezing a joint.
                        val alpha = when {
                            jump > maxOf(.18f, bodyHeight * .72f) -> .82f
                            jump > bodyHeight * .12f -> .66f
                            else -> .42f
                        }
                        val x = oldX + (point.x - oldX) * alpha
                        val y = oldY + (point.y - oldY) * alpha
                        trackedX[slot][joint] = x
                        trackedY[slot][joint] = y
                        PosePoint(x, y, point.confidence)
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
        if (w <= 0f || h <= 0f) return
        val currentPoses = poses
        val jointRadius = 1.9f * density
        val jointOutlineRadius = 0f
        val boxRadius = 7f * density
        val markerLabelGap = 6f * density

        // Keep this hot path allocation-free: no filtered lists, RectF objects, or new Paints.
        for (poseIndex in currentPoses.indices) {
            val pose = currentPoses[poseIndex]
            val points = pose.points
            val hasModelBox = pose.boxRight > pose.boxLeft && pose.boxBottom > pose.boxTop
            var visibleCount = 0
            var minX = 1f
            var minY = 1f
            var maxX = 0f
            var maxY = 0f
            for (pointIndex in points.indices) {
                val point = points[pointIndex]
                if (point.confidence >= .16f) {
                    visibleCount++
                    if (point.x < minX) minX = point.x
                    if (point.y < minY) minY = point.y
                    if (point.x > maxX) maxX = point.x
                    if (point.y > maxY) maxY = point.y
                }
            }

            if (showBoxes && (visibleCount >= 4 || hasModelBox)) {
                val left = ((if (hasModelBox) pose.boxLeft else minX) * w).coerceIn(0f, w)
                val top = ((if (hasModelBox) pose.boxTop else minY) * h).coerceIn(0f, h)
                val right = ((if (hasModelBox) pose.boxRight else maxX) * w).coerceIn(0f, w)
                val bottom = ((if (hasModelBox) pose.boxBottom else maxY) * h).coerceIn(0f, h)
                if (right - left > 8f * density && bottom - top > 8f * density) {
                    canvas.drawRoundRect(left, top, right, bottom, boxRadius, boxRadius, boxFill)
                    canvas.drawRoundRect(left, top, right, bottom, boxRadius, boxRadius, boxPaint)
                    canvas.drawText(if (points.isEmpty()) "ENEMY" else "PERSON ${poseIndex + 1}", left + 6f * density,
                        (top - 5f * density).coerceAtLeast(14f * density), textPaint)
                }
            }

            if (showSkeleton && points.size >= 17) {
                // One connected body path: head/neck, shoulders, torso, hips,
                // with arms and legs branching from the same body structure.
                skeletonPath.reset()
                fun valid(i: Int) = points[i].confidence >= .32f
                fun connect(a: Int, b: Int) {
                    if (!valid(a) || !valid(b)) return
                    val p = points[a]; val q = points[b]
                    if (kotlin.math.hypot((p.x-q.x)*w, (p.y-q.y)*h) > 4f*density) {
                        skeletonPath.moveTo(p.x*w, p.y*h)
                        skeletonPath.lineTo(q.x*w, q.y*h)
                    }
                }
                if (valid(5) && valid(6)) {
                    val ls = points[5]; val rs = points[6]
                    val sx = (ls.x + rs.x) * .5f; val sy = (ls.y + rs.y) * .5f
                    skeletonPath.moveTo(ls.x*w, ls.y*h); skeletonPath.lineTo(rs.x*w, rs.y*h)
                    if (valid(0)) {
                        val nose = points[0]
                        skeletonPath.moveTo(nose.x*w, nose.y*h); skeletonPath.lineTo(sx*w, sy*h)
                    }
                    if (valid(11) && valid(12)) {
                        val lh = points[11]; val rh = points[12]
                        val hx = (lh.x + rh.x) * .5f; val hy = (lh.y + rh.y) * .5f
                        skeletonPath.moveTo(sx*w, sy*h); skeletonPath.lineTo(hx*w, hy*h)
                        skeletonPath.moveTo(lh.x*w, lh.y*h); skeletonPath.lineTo(rh.x*w, rh.y*h)
                    }
                }
                connect(5,7); connect(7,9); connect(6,8); connect(8,10)
                connect(11,13); connect(13,15); connect(12,14); connect(14,16)
                // Thin light bones with a subtle dark edge remain visible over bright game scenes.
                boneOutlinePaint.strokeWidth = 2.8f * density
                canvas.drawPath(skeletonPath, boneOutlinePaint)
                canvas.drawPath(skeletonPath, linePaint)
                // Mark shoulders, elbows, wrists, hips, knees and ankles.
                for (joint in intArrayOf(5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16)) {
                    if (valid(joint)) {
                        val point = points[joint]
                        canvas.drawCircle(point.x * w, point.y * h, jointRadius, jointPaint)
                    }
                }
                if (valid(0)) canvas.drawCircle(points[0].x*w, points[0].y*h, jointRadius * 1.25f, jointPaint)
            }
        }

        if (showMarkers) {
            val sx = dragX * w
            val sy = dragY * h
            val targetX = moveX
            val targetY = moveY
            val dx = targetX - renderedMoveX
            val dy = targetY - renderedMoveY
            if (kotlin.math.abs(dx) * w > .35f || kotlin.math.abs(dy) * h > .35f) {
                renderedMoveX += dx * .48f
                renderedMoveY += dy * .48f
                postInvalidateOnAnimation()
            } else {
                renderedMoveX = targetX
                renderedMoveY = targetY
            }
            val tx = renderedMoveX * w
            val ty = renderedMoveY * h
            if (showDragLabel && showMoveLabel) canvas.drawLine(sx, sy, tx, ty, connectorPaint)
            val dragRadius = (if (showDragLabel) 13f else 8f) * density
            val moveRadius = (if (showMoveLabel) 13f else 8f) * density
            ringPaint.strokeWidth = 1.8f * density
            ringPaint.color = dragPaint.color
            canvas.drawCircle(sx, sy, dragRadius + 4f * density, ringPaint)
            canvas.drawCircle(sx, sy, dragRadius, dragPaint)
            ringPaint.color = movePaint.color
            canvas.drawCircle(tx, ty, moveRadius + 4f * density, ringPaint)
            canvas.drawCircle(tx, ty, moveRadius, movePaint)
            if (showDragLabel) canvas.drawText("DRAG", sx + dragRadius + markerLabelGap, sy - dragRadius, textPaint)
            if (showMoveLabel) canvas.drawText("MOVE", tx + moveRadius + markerLabelGap, ty - moveRadius, textPaint)
        }

        if (showFps) {
            val label = " ${fps.toInt()} FPS "
            val labelWidth = fpsPaint.measureText(label)
            val left = 6f * density
            val top = 6f * density
            val right = left + labelWidth + 10f * density
            val bottom = top + 22f * density
            canvas.drawRoundRect(left, top, right, bottom, 8f * density, 8f * density, hudPaint)
            canvas.drawText(label, left + 4f * density, top + 15.5f * density, fpsPaint)
        }
    }
}
