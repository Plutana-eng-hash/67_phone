package com.plutana.phone67

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View

data class PosePoint(val x: Float, val y: Float, val confidence: Float)
data class DetectedPose(val points: List<PosePoint>, val confidence: Float, val boxTop: Float = 0f, val boxLeft: Float = 0f, val boxBottom: Float = 0f, val boxRight: Float = 0f, val trackId: Int = 0)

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
    @Volatile private var showMouseGuideLine = true
    @Volatile private var showCenterMarker = true
    @Volatile private var showJointDots = true
    @Volatile private var showPersonNames = true
    @Volatile private var showBoxCorners = true
    @Volatile private var showBoxFill = false
    @Volatile private var showTargetMarker = true
    @Volatile private var showLabelBackground = true
    @Volatile private var showEnemyClass = true
    @Volatile private var showTrackIds = true
    @Volatile private var showJointLabels = false
    private val stylePrefs = context.getSharedPreferences("screen_points", Context.MODE_PRIVATE)
    @Volatile private var poses: List<DetectedPose> = emptyList()
    // Short-term history prevents one bad inference from flinging a joint across the screen.
    private val trackedX = Array(6) { FloatArray(17) { Float.NaN } }
    private val trackedY = Array(6) { FloatArray(17) { Float.NaN } }
    // Keep person identity stable when detector result order changes.
    private val trackCenterX = FloatArray(6) { Float.NaN }
    private val trackCenterY = FloatArray(6) { Float.NaN }
    private val trackVelocityX = FloatArray(6)
    private val trackVelocityY = FloatArray(6)
    private val trackLeft = FloatArray(6) { Float.NaN }
    private val trackTop = FloatArray(6) { Float.NaN }
    private val trackRight = FloatArray(6) { Float.NaN }
    private val trackBottom = FloatArray(6) { Float.NaN }
    private val trackMisses = IntArray(6)
    private var emptyPoseFrames = 0
    private val skeletonPath = Path()
    private val meshPath = Path()
    @Volatile private var showMesh = false
    @Volatile private var meshConfidence = .28f
    @Volatile private var detectionBoxScale = 1f
    @Volatile private var showConfidence = false
    @Volatile private var showDetectionCount = true
    @Volatile private var showModuleStatus = true
    @Volatile private var mousePointerVisible = false
    @Volatile private var mouseAimHeld = false
    @Volatile private var mousePointerX = .5f
    @Volatile private var mousePointerY = .5f
    @Volatile private var moduleLabel = "MOVENET"
    @Volatile private var moduleLoaded = false
    @Volatile private var moduleSettingsPrefix = "module_movenet_multipose_lightning"

    private val density = context.resources.displayMetrics.density
    private val meshFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(32, 183, 112, 255)
        style = Paint.Style.FILL
    }
    private val meshPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 183, 112, 255)
        style = Paint.Style.STROKE
        strokeWidth = 1.05f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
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
    private val annotationPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(190, 150, 255); style = Paint.Style.STROKE
        strokeWidth = 2.2f * density; strokeCap = Paint.Cap.ROUND
    }
    private val labelBackgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(218, 18, 18, 18); style = Paint.Style.FILL
    }
    private val targetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(83, 238, 177); style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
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
    private val mouseAimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 2.2f * density
    }
    private val mouseAimFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(225, 18, 18, 18); style = Paint.Style.FILL
    }

    // MoveNet keypoint index pairs.
    private val annotatedJointIndices = intArrayOf(0, 5, 6, 11, 12)
    private val annotatedJointNames = arrayOf("HEAD", "L-SHOULDER", "R-SHOULDER", "L-HIP", "R-HIP")

    private val bones = arrayOf(
        // Fine, single-pass skeleton lines following the body's joints.
        intArrayOf(5, 6),
        intArrayOf(5, 7), intArrayOf(7, 9),
        intArrayOf(6, 8), intArrayOf(8, 10),
        intArrayOf(11, 12),
        intArrayOf(11, 13), intArrayOf(13, 15),
        intArrayOf(12, 14), intArrayOf(14, 16)
    )

    fun setModuleStatus(label: String, loaded: Boolean, settingsPrefix: String = "module_movenet_multipose_lightning") {
        moduleLabel = label.substringBeforeLast('.').replace('_', ' ').trim().ifBlank { "Model" }
        moduleLoaded = loaded
        moduleSettingsPrefix = settingsPrefix
        postInvalidateOnAnimation()
    }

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
        val modulePrefix = moduleSettingsPrefix
        val enemyModule = !modulePrefix.contains("movenet")
        showMarkers = markers
        showBoxes = stylePrefs.getBoolean("${modulePrefix}_show_boxes", boxes || enemyModule)
        showSkeleton = skeleton && stylePrefs.getBoolean("${modulePrefix}_show_skeleton", true)
        showFps = fpsVisible
        showDragLabel = dragLabelVisible
        showMoveLabel = moveLabelVisible
        showJointDots = stylePrefs.getBoolean("${modulePrefix}_show_joints", stylePrefs.getBoolean("draw_show_joints", true))
        showPersonNames = stylePrefs.getBoolean("${modulePrefix}_show_names", stylePrefs.getBoolean("draw_show_names", true))
        showMesh = stylePrefs.getBoolean("${modulePrefix}_show_mesh", stylePrefs.getBoolean("show_mesh", false))
        meshConfidence = stylePrefs.getInt("mesh_confidence_percent", 28).coerceIn(10, 95) / 100f
        detectionBoxScale = stylePrefs.getInt("detection_box_scale_percent", 100).coerceIn(50, 180) / 100f
        showConfidence = stylePrefs.getBoolean("${modulePrefix}_show_confidence", stylePrefs.getBoolean("show_confidence", enemyModule))
        showBoxCorners = stylePrefs.getBoolean("${modulePrefix}_show_box_corners", stylePrefs.getBoolean("show_box_corners", true))
        showBoxFill = stylePrefs.getBoolean("${modulePrefix}_show_box_fill", stylePrefs.getBoolean("show_box_fill", false))
        showTargetMarker = stylePrefs.getBoolean("${modulePrefix}_show_target_marker", stylePrefs.getBoolean("show_target_marker", true))
        showLabelBackground = stylePrefs.getBoolean("show_label_background", true)
        showEnemyClass = stylePrefs.getBoolean("show_enemy_class", true)
        showTrackIds = stylePrefs.getBoolean("show_track_id", true)
        showJointLabels = stylePrefs.getBoolean("${modulePrefix}_show_joint_labels", stylePrefs.getBoolean("show_joint_labels", false))
        showDetectionCount = stylePrefs.getBoolean("show_detection_count", true)
        showModuleStatus = stylePrefs.getBoolean("show_module_status", true)
        showMouseGuideLine = stylePrefs.getBoolean("mouse_line_enabled", true)
        showCenterMarker = stylePrefs.getBoolean("show_center_marker", true)
        val colors = intArrayOf(Color.rgb(238,238,238), Color.rgb(183,112,255), Color.rgb(83,238,177), Color.rgb(255,104,104))
        val drawColor = if (stylePrefs.contains("draw_color_custom")) stylePrefs.getInt("draw_color_custom", Color.WHITE)
            else colors[stylePrefs.getInt("draw_color", 0).coerceIn(0, colors.lastIndex)]
        val thickness = floatArrayOf(.9f, 1.25f, 1.75f, 2.35f)[stylePrefs.getInt("draw_thickness", 1).coerceIn(1, 4) - 1] * density
        linePaint.color = drawColor
        linePaint.strokeWidth = thickness
        jointPaint.color = drawColor
        boneOutlinePaint.strokeWidth = thickness * 2.8f
        if (fpsValue != null) fps = fpsValue.coerceIn(0f, 120f)
        if (detected.isEmpty()) {
            emptyPoseFrames++
            if (emptyPoseFrames >= 5) {
                for (slot in 0 until 6) {
                    trackCenterX[slot] = Float.NaN
                    trackCenterY[slot] = Float.NaN
                    trackMisses[slot] = 0
                    trackVelocityX[slot] = 0f
                    trackVelocityY[slot] = 0f
                    trackLeft[slot] = Float.NaN
                    trackTop[slot] = Float.NaN
                    trackRight[slot] = Float.NaN
                    trackBottom[slot] = Float.NaN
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
            val poseCenters = detected.take(6).map { pose ->
                val cx = if (pose.boxRight > pose.boxLeft) (pose.boxLeft + pose.boxRight) * .5f
                    else pose.points.getOrNull(5)?.takeIf { it.confidence > .15f }?.x
                        ?: pose.points.getOrNull(11)?.x ?: .5f
                val cy = if (pose.boxBottom > pose.boxTop) (pose.boxTop + pose.boxBottom) * .5f
                    else pose.points.getOrNull(5)?.takeIf { it.confidence > .15f }?.y
                        ?: pose.points.getOrNull(11)?.y ?: .5f
                cx to cy
            }
            // Build all candidate matches first, then assign the globally cheapest pairs.
            // This avoids the detector's changing row order stealing another person's joints.
            val candidates = ArrayList<Triple<Float, Int, Int>>(36)
            for (poseIndex in poseCenters.indices) {
                val (cx, cy) = poseCenters[poseIndex]
                val pose = detected[poseIndex]
                for (slot in 0 until 6) {
                    if (trackCenterX[slot].isNaN() || trackMisses[slot] > 8) continue
                    val predictionFrames = (trackMisses[slot] + 1).coerceAtMost(3)
                    val predictedX = trackCenterX[slot] + trackVelocityX[slot] * predictionFrames
                    val predictedY = trackCenterY[slot] + trackVelocityY[slot] * predictionFrames
                    val distance = kotlin.math.hypot(cx - predictedX, cy - predictedY)
                    val overlap = trackIoU(slot, pose)
                    val oldArea = ((trackRight[slot] - trackLeft[slot]).coerceAtLeast(.001f) *
                        (trackBottom[slot] - trackTop[slot]).coerceAtLeast(.001f))
                    val newArea = ((pose.boxRight - pose.boxLeft).coerceAtLeast(.001f) *
                        (pose.boxBottom - pose.boxTop).coerceAtLeast(.001f))
                    val sizeDelta = kotlin.math.abs(kotlin.math.ln(newArea / oldArea))
                    val gate = .22f + trackMisses[slot] * .018f
                    if (distance <= gate || overlap > .01f) {
                        val cost = distance + (1f - overlap) * .12f + sizeDelta * .035f
                        candidates.add(Triple(cost, poseIndex, slot))
                    }
                }
            }
            candidates.sortBy { it.first }
            val poseSlots = IntArray(poseCenters.size) { -1 }
            for ((cost, poseIndex, slot) in candidates) {
                if (cost > .48f || poseSlots[poseIndex] >= 0 || usedSlots[slot]) continue
                poseSlots[poseIndex] = slot
                usedSlots[slot] = true
            }
            for (poseIndex in poseCenters.indices) {
                if (poseSlots[poseIndex] >= 0) continue
                val slot = (0 until 6).firstOrNull {
                    !usedSlots[it] && (trackCenterX[it].isNaN() || trackMisses[it] > 8)
                } ?: continue
                // A reused slot starts a new identity: never blend its joints with the old person.
                for (joint in 0 until 17) {
                    trackedX[slot][joint] = Float.NaN
                    trackedY[slot][joint] = Float.NaN
                }
                trackVelocityX[slot] = 0f
                trackVelocityY[slot] = 0f
                poseSlots[poseIndex] = slot
                usedSlots[slot] = true
            }
            val assigned = detected.take(poseCenters.size).mapIndexedNotNull { poseIndex, pose ->
                val slot = poseSlots[poseIndex]
                if (slot < 0) return@mapIndexedNotNull null
                val (cx, cy) = poseCenters[poseIndex]
                if (!trackCenterX[slot].isNaN()) {
                    val deltaX = cx - trackCenterX[slot]
                    val deltaY = cy - trackCenterY[slot]
                    trackVelocityX[slot] = trackVelocityX[slot] * .35f + deltaX * .65f
                    trackVelocityY[slot] = trackVelocityY[slot] * .35f + deltaY * .65f
                    trackCenterX[slot] = trackCenterX[slot] * .25f + cx * .75f
                    trackCenterY[slot] = trackCenterY[slot] * .25f + cy * .75f
                } else {
                    trackCenterX[slot] = cx
                    trackCenterY[slot] = cy
                }
                trackLeft[slot] = pose.boxLeft
                trackTop[slot] = pose.boxTop
                trackRight[slot] = pose.boxRight
                trackBottom[slot] = pose.boxBottom
                trackMisses[slot] = 0
                slot to pose
            }
            poses = assigned.map { (slot, pose) ->
                val bodyHeight = (pose.boxBottom - pose.boxTop).coerceIn(.10f, 1f)
                val filtered = pose.points.mapIndexed { joint, point ->
                    val oldX = trackedX[slot][joint]
                    val oldY = trackedY[slot][joint]
                    if (point.confidence < .42f) {
                        PosePoint(if (oldX.isNaN()) point.x else oldX,
                            if (oldY.isNaN()) point.y else oldY,
                            if (oldX.isNaN() || oldY.isNaN()) point.confidence else point.confidence)
                    } else if (oldX.isNaN() || oldY.isNaN()) {
                        trackedX[slot][joint] = point.x
                        trackedY[slot][joint] = point.y
                        point
                    } else {
                        val jump = kotlin.math.hypot(point.x - oldX, point.y - oldY)
                        // Adaptive smoothing follows fast movement instead of freezing a joint.
                        val alpha = when {
                            jump > maxOf(.18f, bodyHeight * .72f) -> .92f
                            jump > bodyHeight * .12f -> .82f
                            jump > bodyHeight * .035f -> .68f
                            else -> .56f
                        }
                        val x = oldX + (point.x - oldX) * alpha
                        val y = oldY + (point.y - oldY) * alpha
                        trackedX[slot][joint] = x
                        trackedY[slot][joint] = y
                        PosePoint(x, y, point.confidence)
                    }
                }
                pose.copy(points = filtered, trackId = slot + 1)
            }
        }
        postInvalidateOnAnimation()
    }

    private fun trackIoU(slot: Int, pose: DetectedPose): Float {
        val left = trackLeft[slot]
        val top = trackTop[slot]
        val right = trackRight[slot]
        val bottom = trackBottom[slot]
        if (left.isNaN() || top.isNaN() || right.isNaN() || bottom.isNaN() ||
            pose.boxRight <= pose.boxLeft || pose.boxBottom <= pose.boxTop) return 0f
        val iw = (minOf(right, pose.boxRight) - maxOf(left, pose.boxLeft)).coerceAtLeast(0f)
        val ih = (minOf(bottom, pose.boxBottom) - maxOf(top, pose.boxTop)).coerceAtLeast(0f)
        val intersection = iw * ih
        val union = (right - left).coerceAtLeast(0f) * (bottom - top).coerceAtLeast(0f) +
            (pose.boxRight - pose.boxLeft) * (pose.boxBottom - pose.boxTop) - intersection
        return if (union > 0f) intersection / union else 0f
    }

    fun setMousePointer(x: Float, y: Float, visible: Boolean, aiming: Boolean) {
        mousePointerX = x.coerceIn(0f, 1f)
        mousePointerY = y.coerceIn(0f, 1f)
        mousePointerVisible = visible
        mouseAimHeld = aiming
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
                val rawLeft = if (hasModelBox) pose.boxLeft else minX
                val rawTop = if (hasModelBox) pose.boxTop else minY
                val rawRight = if (hasModelBox) pose.boxRight else maxX
                val rawBottom = if (hasModelBox) pose.boxBottom else maxY
                val boxCx = (rawLeft + rawRight) * .5f
                val boxCy = (rawTop + rawBottom) * .5f
                val halfW = (rawRight - rawLeft) * detectionBoxScale * .5f
                val halfH = (rawBottom - rawTop) * detectionBoxScale * .5f
                val left = ((boxCx - halfW) * w).coerceIn(0f, w)
                val top = ((boxCy - halfH) * h).coerceIn(0f, h)
                val right = ((boxCx + halfW) * w).coerceIn(0f, w)
                val bottom = ((boxCy + halfH) * h).coerceIn(0f, h)
                if (right - left > 8f * density && bottom - top > 8f * density) {
                    if (showBoxFill) {
                        boxFill.color = Color.argb(24, Color.red(linePaint.color), Color.green(linePaint.color), Color.blue(linePaint.color))
                        canvas.drawRoundRect(left, top, right, bottom, boxRadius, boxRadius, boxFill)
                    }
                    boxPaint.color = linePaint.color
                    canvas.drawRoundRect(left, top, right, bottom, boxRadius, boxRadius, boxPaint)
                    if (showBoxCorners) {
                        val corner = minOf((right - left) * .22f, (bottom - top) * .16f, 18f * density).coerceAtLeast(5f * density)
                        annotationPaint.color = linePaint.color
                        annotationPaint.strokeWidth = maxOf(2f * density, linePaint.strokeWidth * 1.45f)
                        canvas.drawLine(left, top + corner, left, top, annotationPaint)
                        canvas.drawLine(left, top, left + corner, top, annotationPaint)
                        canvas.drawLine(right - corner, top, right, top, annotationPaint)
                        canvas.drawLine(right, top, right, top + corner, annotationPaint)
                        canvas.drawLine(left, bottom - corner, left, bottom, annotationPaint)
                        canvas.drawLine(left, bottom, left + corner, bottom, annotationPaint)
                        canvas.drawLine(right - corner, bottom, right, bottom, annotationPaint)
                        canvas.drawLine(right, bottom - corner, right, bottom, annotationPaint)
                    }
                    if (showTargetMarker && points.isEmpty()) {
                        val tx = (left + right) * .5f
                        val ty = top + (bottom - top) * .28f
                        targetPaint.color = Color.rgb(83, 238, 177)
                        canvas.drawCircle(tx, ty, 7f * density, targetPaint)
                        canvas.drawLine(tx - 11f * density, ty, tx - 4f * density, ty, targetPaint)
                        canvas.drawLine(tx + 4f * density, ty, tx + 11f * density, ty, targetPaint)
                        canvas.drawLine(tx, ty - 11f * density, tx, ty - 4f * density, targetPaint)
                        canvas.drawLine(tx, ty + 4f * density, tx, ty + 11f * density, targetPaint)
                    }
                    if (showPersonNames) {
                        val label = if (points.isEmpty()) {
                            if (showEnemyClass) "ENEMY" else "OBJECT"
                        } else {
                            "PERSON" + if (showTrackIds && pose.trackId > 0) " #${pose.trackId}" else if (showTrackIds) " #${poseIndex + 1}" else ""
                        }
                        val labelWidth = textPaint.measureText(label) + 12f * density
                        val labelLeft = left.coerceAtMost((w - labelWidth).coerceAtLeast(0f))
                        val labelTop = (top - 23f * density).coerceAtLeast(2f * density)
                        if (showLabelBackground) canvas.drawRoundRect(labelLeft, labelTop, labelLeft + labelWidth, labelTop + 19f * density, 5f * density, 5f * density, labelBackgroundPaint)
                        textPaint.color = linePaint.color
                        canvas.drawText(label, labelLeft + 6f * density, labelTop + 13.5f * density, textPaint)
                        textPaint.color = Color.WHITE
                    }
                }
            }

            if (showConfidence && hasModelBox && pose.confidence >= stylePrefs.getInt("prediction_confidence_percent", 25).coerceIn(10, 95) / 100f) {
                val confidenceLabel = "${if (points.isEmpty()) "ENEMY" else "PERSON"}  ${(pose.confidence * 100f).toInt().coerceIn(0, 100)}%"
                canvas.drawText(confidenceLabel, (pose.boxLeft * w).coerceIn(2f, w - 2f),
                    ((pose.boxTop * h) - 7f * density).coerceAtLeast(14f * density), textPaint)
            }

            if (showSkeleton && points.size >= 17) {
                // One connected body path: head/neck, shoulders, torso, hips,
                // with arms and legs branching from the same body structure.
                skeletonPath.reset()
                fun valid(i: Int) = points[i].confidence >= .32f
                fun meshValid(i: Int): Boolean {
                    val point = points[i]
                    if (point.confidence < meshConfidence || !hasModelBox) return false
                    val marginX = (pose.boxRight - pose.boxLeft) * .08f
                    val marginY = (pose.boxBottom - pose.boxTop) * .08f
                    return point.x >= pose.boxLeft - marginX && point.x <= pose.boxRight + marginX &&
                        point.y >= pose.boxTop - marginY && point.y <= pose.boxBottom + marginY
                }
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
                if (showMesh && hasModelBox && pose.confidence >= stylePrefs.getInt("prediction_confidence_percent", 25).coerceIn(10, 95) / 100f) {
                    meshPath.reset()
                    fun triangle(a: Int, b: Int, c: Int) {
                        if (!meshValid(a) || !meshValid(b) || !meshValid(c)) return
                        val p = points[a]; val q = points[b]; val r = points[c]
                        meshPath.moveTo(p.x * w, p.y * h)
                        meshPath.lineTo(q.x * w, q.y * h)
                        meshPath.lineTo(r.x * w, r.y * h)
                        meshPath.close()
                    }
                    // Draw a compact triangulated body surface only between confident joints belonging to this detection.
                    triangle(5, 6, 11); triangle(6, 12, 11)
                    triangle(5, 7, 6); triangle(7, 8, 6)
                    triangle(7, 9, 8); triangle(8, 10, 9)
                    triangle(11, 13, 12); triangle(13, 14, 12)
                    triangle(13, 15, 14); triangle(14, 16, 15)
                    meshFillPaint.color = Color.argb(42, Color.red(linePaint.color), Color.green(linePaint.color), Color.blue(linePaint.color))
                    meshPaint.color = Color.argb(230, Color.red(linePaint.color), Color.green(linePaint.color), Color.blue(linePaint.color))
                    meshPaint.strokeWidth = maxOf(1.4f * density, linePaint.strokeWidth * 1.15f)
                    canvas.drawPath(meshPath, meshFillPaint)
                    canvas.drawPath(meshPath, meshPaint)
                }
                // Thin light bones with a subtle dark edge remain visible over bright game scenes.
                boneOutlinePaint.strokeWidth = linePaint.strokeWidth * 2.8f
                canvas.drawPath(skeletonPath, boneOutlinePaint)
                canvas.drawPath(skeletonPath, linePaint)
                // Mark shoulders, elbows, wrists, hips, knees and ankles.
                if (showJointDots) {
                    for (joint in intArrayOf(5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16)) {
                        if (valid(joint)) {
                            val point = points[joint]
                            canvas.drawCircle(point.x * w, point.y * h, jointRadius, jointPaint)
                        }
                    }
                    if (valid(0)) canvas.drawCircle(points[0].x*w, points[0].y*h, jointRadius * 1.25f, jointPaint)
                    if (showJointLabels) {
                        textPaint.textSize = 8.5f * density
                        textPaint.color = linePaint.color
                        for (i in annotatedJointIndices.indices) {
                            val point = points[annotatedJointIndices[i]]
                            if (point.confidence >= .55f) {
                                canvas.drawText(annotatedJointNames[i], (point.x * w + 5f * density).coerceAtMost(w - 55f * density),
                                    (point.y * h - 5f * density).coerceAtLeast(10f * density), textPaint)
                            }
                        }
                        textPaint.textSize = 11f * density
                        textPaint.color = Color.WHITE
                    }
                }
            }
        }

        if (showCenterMarker) {
            val cx = w * .5f
            val cy = h * .5f
            val centerSize = stylePrefs.getInt("center_marker_size_dp", 18).coerceIn(4, 80) * density
            val centerPaint = mouseAimPaint
            centerPaint.color = Color.argb(190, 230, 230, 230)
            centerPaint.strokeWidth = 1.5f * density
            canvas.drawCircle(cx, cy, centerSize, centerPaint)
            canvas.drawLine(cx - centerSize * 1.45f, cy, cx - centerSize * .55f, cy, centerPaint)
            canvas.drawLine(cx + centerSize * .55f, cy, cx + centerSize * 1.45f, cy, centerPaint)
            canvas.drawLine(cx, cy - centerSize * 1.45f, cx, cy - centerSize * .55f, centerPaint)
            canvas.drawLine(cx, cy + centerSize * .55f, cx, cy + centerSize * 1.45f, centerPaint)
        }

        if (showMarkers) {
            val sx = dragX * w
            val sy = dragY * h
            val targetX = moveX
            val targetY = moveY
            val dx = targetX - renderedMoveX
            val dy = targetY - renderedMoveY
            if (kotlin.math.abs(dx) * w > .35f || kotlin.math.abs(dy) * h > .35f) {
                renderedMoveX += dx * .76f
                renderedMoveY += dy * .76f
                postInvalidateOnAnimation()
            } else {
                renderedMoveX = targetX
                renderedMoveY = targetY
            }
            val tx = renderedMoveX * w
            val ty = renderedMoveY * h
            if (showDragLabel && showMoveLabel) canvas.drawLine(sx, sy, tx, ty, connectorPaint)
            val dragRadius = stylePrefs.getInt("drag_dot_size_dp", 13).coerceIn(3, 60) * density
            val moveRadius = stylePrefs.getInt("move_dot_size_dp", 13).coerceIn(3, 60) * density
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

        if (mousePointerVisible) {
            val mx = mousePointerX * w
            val my = mousePointerY * h
            val radius = 12f * density
            val aimColor = if (mouseAimHeld) Color.rgb(83, 238, 177) else Color.WHITE
            mouseAimPaint.color = aimColor
            mouseAimPaint.strokeWidth = if (mouseAimHeld) 2.8f * density else 2.0f * density

            // During RMB hold, visibly connect the physical cursor to the live MOVE
            // target and pulse a second reticle around that exact target. This is
            // guidance only: Android does not expose a supported cursor-warp API.
            if (mouseAimHeld && showMarkers && showMouseGuideLine) {
                val targetX = renderedMoveX * w
                val targetY = renderedMoveY * h
                val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(220, 83, 238, 177)
                    style = Paint.Style.STROKE
                    strokeWidth = 2f * density
                    pathEffect = android.graphics.DashPathEffect(floatArrayOf(7f * density, 5f * density), 0f)
                }
                canvas.drawLine(mx, my, targetX, targetY, guidePaint)
                canvas.drawCircle(targetX, targetY, 21f * density, guidePaint)
                canvas.drawCircle(targetX, targetY, 7f * density, mouseAimFill)
                canvas.drawCircle(targetX, targetY, 4f * density, mouseAimPaint)
            }

            canvas.drawCircle(mx, my, radius, mouseAimPaint)
            canvas.drawLine(mx - radius * 1.8f, my, mx - radius * .55f, my, mouseAimPaint)
            canvas.drawLine(mx + radius * .55f, my, mx + radius * 1.8f, my, mouseAimPaint)
            canvas.drawLine(mx, my - radius * 1.8f, mx, my - radius * .55f, mouseAimPaint)
            canvas.drawLine(mx, my + radius * .55f, mx, my + radius * 1.8f, mouseAimPaint)
            val tag = if (mouseAimHeld) "RMB AIM → DOT" else "MOUSE"
            val tagWidth = fpsPaint.measureText(tag) + 10f * density
            val tagLeft = (mx + 17f * density).coerceAtMost(w - tagWidth - 3f * density)
            val tagTop = (my - 26f * density).coerceAtLeast(3f * density)
            canvas.drawRoundRect(tagLeft, tagTop, tagLeft + tagWidth, tagTop + 20f * density, 5f * density, 5f * density, mouseAimFill)
            fpsPaint.color = aimColor
            canvas.drawText(tag, tagLeft + 5f * density, tagTop + 14f * density, fpsPaint)
            fpsPaint.color = Color.WHITE
        }

        var hudTop = 6f * density
        fun drawHudLine(label: String, top: Float, tint: Int = Color.WHITE) {
            val width = fpsPaint.measureText(label)
            val left = 6f * density
            val right = left + width + 10f * density
            val bottom = top + 20f * density
            hudPaint.color = Color.argb(190, 18, 18, 18)
            canvas.drawRoundRect(left, top, right, bottom, 6f * density, 6f * density, hudPaint)
            fpsPaint.color = tint
            canvas.drawText(label, left + 4f * density, top + 14f * density, fpsPaint)
            fpsPaint.color = Color.WHITE
        }
        if (showModuleStatus && moduleLoaded) {
            drawHudLine(moduleLabel, hudTop, Color.rgb(190, 150, 255))
            hudTop += 23f * density
        }
        if (showDetectionCount) {
            drawHudLine("DETECTED  ${currentPoses.size}", hudTop)
            hudTop += 23f * density
        }
        if (showFps) {
            val label = " ${fps.toInt()} FPS "
            val labelWidth = fpsPaint.measureText(label)
            val left = 6f * density
            val top = hudTop
            val right = left + labelWidth + 10f * density
            val bottom = top + 22f * density
            canvas.drawRoundRect(left, top, right, bottom, 8f * density, 8f * density, hudPaint)
            canvas.drawText(label, left + 4f * density, top + 15.5f * density, fpsPaint)
        }
    }
}
