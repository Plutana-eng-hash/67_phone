package com.plutana.phone67

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.os.Handler
import android.os.Looper
import kotlin.math.max

/**
 * A real, user-held touch drag. Android requires the user to enable this
 * Accessibility service; the app never attempts to grant that permission itself.
 */
class GestureAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile var instance: GestureAccessibilityService? = null
            private set
    }

    private val main = Handler(Looper.getMainLooper())
    private val segmentDuration = 40L
    @Volatile private var holding = false
    @Volatile private var dispatching = false
    @Volatile private var stroke: GestureDescription.StrokeDescription? = null
    @Volatile private var currentX = 0f
    @Volatile private var currentY = 0f
    @Volatile private var targetX = 0f
    @Volatile private var targetY = 0f
    @Volatile private var sessionId = 0
    @Volatile private var cachedDisplayWidth = 1
    @Volatile private var cachedDisplayHeight = 1

    private fun refreshDisplaySize() {
        val size = displaySize()
        cachedDisplayWidth = size.first
        cachedDisplayHeight = size.second
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        refreshDisplaySize()
        instance = this
        val canGesture = (serviceInfo?.capabilities ?: 0) and
            AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES != 0
        DebugLog.info("Accessibility drag service connected; canPerformGestures=$canGesture")
        if (!canGesture) DebugLog.error("Accessibility service is enabled but Android did not grant gesture capability; check gesture_accessibility_config.xml and re-enable the service")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() {
        stopDrag()
    }

    private fun displaySize(): Pair<Int, Int> {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        return Pair(metrics.widthPixels.coerceAtLeast(1), metrics.heightPixels.coerceAtLeast(1))
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshDisplaySize()
    }

    fun startDrag(startX: Float, startY: Float, destinationX: Float, destinationY: Float) {
        main.post {
            if (holding || dispatching) return@post
            refreshDisplaySize()
            val w = cachedDisplayWidth
            val h = cachedDisplayHeight
            currentX = startX.coerceIn(0f, w - 1f)
            currentY = startY.coerceIn(0f, h - 1f)
            targetX = destinationX.coerceIn(0f, w - 1f)
            targetY = destinationY.coerceIn(0f, h - 1f)
            holding = true
            stroke = null
            sessionId++
            DebugLog.info("HOLD drag started: start=(${currentX.toInt()},${currentY.toInt()}), target=(${targetX.toInt()},${targetY.toInt()}), display=${w}x${h}")
            dispatchNext(sessionId, first = true)
        }
    }

    /** Detector coordinates are scaled from the captured frame to physical display pixels. */
    fun updateTarget(x: Float, y: Float, sourceWidth: Int, sourceHeight: Int) {
        if (sourceWidth <= 0 || sourceHeight <= 0) return
        // Cache physical display dimensions; this method runs once per inference frame.
        // Avoid querying WindowManager and allocating DisplayMetrics/Pair on the hot path.
        val w = cachedDisplayWidth.coerceAtLeast(1)
        val h = cachedDisplayHeight.coerceAtLeast(1)
        targetX = (x * w / sourceWidth).coerceIn(0f, w - 1f)
        targetY = (y * h / sourceHeight).coerceIn(0f, h - 1f)
    }

    private fun updateTargetPixels(x: Float, y: Float, width: Int, height: Int) {
        targetX = x.coerceIn(0f, width - 1f)
        targetY = y.coerceIn(0f, height - 1f)
    }

    fun stopDrag() {
        main.post {
            if (!holding && stroke == null) return@post
            holding = false
            DebugLog.info("HOLD released; ending the active touch at the latest point")
            // If a continued stroke is in flight, its completion callback sends
            // one final non-continuing segment so Android receives ACTION_UP.
            if (!dispatching && stroke?.willContinue() == true) dispatchNext(sessionId, first = false)
        }
    }

    private fun dispatchNext(id: Int, first: Boolean) {
        if (dispatching || id != sessionId) return
        val previous = stroke
        if (!first && previous == null) return
        dispatching = true

        // Snapshot latest target on the main thread for each short segment.
        val requestedX = if (holding) targetX else currentX
        val requestedY = if (holding) targetY else currentY
        val dx = requestedX - currentX
        val dy = requestedY - currentY
        val distance = kotlin.math.hypot(dx, dy)
        // Gesture paths cannot be edited after dispatch. Advance toward the latest
        // target in bounded steps, then read the newest target in the next callback.
        val maxStep = (minOf(cachedDisplayWidth, cachedDisplayHeight) * .12f).coerceAtLeast(64f)
        val fraction = if (distance > maxStep) maxStep / distance else 1f
        val endX = currentX + dx * fraction
        val endY = currentY + dy * fraction
        val path = Path().apply {
            moveTo(currentX, currentY)
            lineTo(endX, endY)
        }
        val keepDown = holding
        // Short continued strokes keep the pointer responsive without screen-wide jumps.
        val nextStroke = try {
            if (first) GestureDescription.StrokeDescription(path, 0L, segmentDuration, true)
            else previous!!.continueStroke(path, 0L, segmentDuration, keepDown)
        } catch (e: Exception) {
            dispatching = false
            holding = false
            stroke = null
            DebugLog.error("Could not create continued drag segment", e)
            return
        }

        val accepted = try {
            dispatchGesture(
                GestureDescription.Builder().addStroke(nextStroke).build(),
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription) {
                        if (id != sessionId) return
                        currentX = endX
                        currentY = endY
                        stroke = nextStroke
                        dispatching = false
                        if (holding) {
                            dispatchNext(id, first = false)
                        } else if (nextStroke.willContinue()) {
                            // Release the same pointer; never leave the game touch held.
                            dispatchNext(id, first = false)
                        } else {
                            stroke = null
                            DebugLog.info("HOLD drag ended; Android received final pointer-up")
                        }
                    }

                    override fun onCancelled(gestureDescription: GestureDescription) {
                        if (id != sessionId) return
                        dispatching = false
                        stroke = null
                        holding = false
                        DebugLog.warn("Android cancelled the active drag; pointer state cleared")
                    }
                },
                main
            )
        } catch (e: Exception) {
            DebugLog.error("dispatchGesture threw an exception", e)
            false
        }

        if (!accepted) {
            dispatching = false
            stroke = null
            holding = false
            DebugLog.error("Android rejected the accessibility drag dispatch; check service gesture capability and active system gestures")
        }
    }

    override fun onDestroy() {
        holding = false
        sessionId++
        stroke = null
        dispatching = false
        if (instance === this) instance = null
        DebugLog.warn("Accessibility drag service disconnected")
        super.onDestroy()
    }
}
