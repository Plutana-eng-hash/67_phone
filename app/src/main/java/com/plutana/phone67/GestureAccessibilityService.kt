package com.plutana.phone67

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import android.os.Handler
import android.os.Looper

/**
 * Gesture injection is intentionally limited to a user-held drag.
 * The user must explicitly enable this service in Android Settings.
 */
class GestureAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile var instance: GestureAccessibilityService? = null
            private set
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var holding = false
    @Volatile private var stroke: GestureDescription.StrokeDescription? = null
    @Volatile private var currentX = 0f
    @Volatile private var currentY = 0f
    @Volatile private var targetX = 0f
    @Volatile private var targetY = 0f
    @Volatile private var dispatching = false
    @Volatile private var lastStrokeContinues = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        DebugLog.info("Accessibility drag service connected and gesture capability is active")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() { stopDrag() }

    fun startDrag(startX: Float, startY: Float, destinationX: Float, destinationY: Float) {
        main.post {
            if (holding) return@post
            holding = true
            currentX = startX
            currentY = startY
            targetX = destinationX
            targetY = destinationY
            dispatching = false
            DebugLog.info("Drag gesture requested from " + startX.toInt() + "," + startY.toInt() + " toward live target")
            dispatchNext(first = true)
        }
    }

    fun updateTarget(x: Float, y: Float) {
        targetX = x
        targetY = y
    }

    fun stopDrag() {
        main.post { holding = false }
    }

    private fun dispatchNext(first: Boolean) {
        if (dispatching) return
        dispatching = true
        val endX = if (holding) targetX else currentX
        val endY = if (holding) targetY else currentY
        val path = Path().apply {
            moveTo(currentX, currentY)
            lineTo(endX, endY)
        }
        val nextStroke = if (first || stroke == null) {
            GestureDescription.StrokeDescription(path, 0L, 110L, true)
        } else {
            stroke!!.continueStroke(path, 0L, 110L, holding)
        }
        lastStrokeContinues = holding || first
        val gesture = GestureDescription.Builder().addStroke(nextStroke).build()
        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription) {
                currentX = endX
                currentY = endY
                stroke = nextStroke
                dispatching = false
                if (holding || lastStrokeContinues) {
                    dispatchNext(first = false)
                } else {
                    stroke = null
                }
            }

            override fun onCancelled(gestureDescription: GestureDescription) {
                dispatching = false
                stroke = null
                holding = false
            }
        }, main)
        if (!accepted) {
            DebugLog.error("Android rejected the accessibility gesture dispatch")
            dispatching = false
            stroke = null
            holding = false
        }
    }

    override fun onDestroy() {
        holding = false
        stroke = null
        if (instance === this) instance = null
        DebugLog.warn("Accessibility drag service disconnected")
        super.onDestroy()
    }
}
