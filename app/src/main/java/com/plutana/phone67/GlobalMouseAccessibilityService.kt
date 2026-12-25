package com.plutana.phone67

import android.accessibilityservice.AccessibilityService
import android.view.InputDevice
import android.view.MotionEvent
import android.os.Build
import android.content.SharedPreferences
import android.view.accessibility.AccessibilityEvent

/**
 * Optional, user-enabled global RMB detector.
 *
 * Android 14+ routes the requested SOURCE_MOUSE motion stream to this service
 * instead of forwarding those events to foreground apps. This service only
 * tracks the secondary mouse button state; it never reads window content,
 * observes touchscreen sources, injects input, or performs global actions.
 */
class GlobalMouseAccessibilityService : AccessibilityService() {

    private var lastPointerBroadcastMs = 0L

    private val capturePrefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "global_rmb_capture") applyMouseCaptureMode()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (Build.VERSION.SDK_INT < 34) {
            DebugLog.warn("Global mouse detection unavailable: Android 14 (API 34) or newer is required")
            return
        }
        getSharedPreferences("screen_points", MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(capturePrefsListener)
        applyMouseCaptureMode()
    }

    private fun applyMouseCaptureMode() {
        if (Build.VERSION.SDK_INT < 34) return
        val enabled = getSharedPreferences("screen_points", MODE_PRIVATE)
            .getBoolean("global_rmb_capture", false)
        runCatching {
            val info = serviceInfo
            // Android routes requested SOURCE_MOUSE events to this service instead of the
            // foreground app. Keep this off by default so games retain normal mouse input.
            val mouseSources = InputDevice.SOURCE_MOUSE or InputDevice.SOURCE_MOUSE_RELATIVE
            info.setMotionEventSources(if (enabled) mouseSources else 0)
            serviceInfo = info
            if (enabled) {
                DebugLog.warn("GLOBAL RMB CAPTURE ON: Android routes physical mouse events to 67_phone; foreground apps will not receive them.")
            } else {
                setAimHeld(false, "global capture disabled; normal mouse input restored")
                DebugLog.info("Global RMB capture OFF; physical mouse input remains with foreground apps.")
            }
        }.onFailure {
            DebugLog.error("Could not update global mouse capture mode", it)
        }
    }

    override fun onMotionEvent(event: MotionEvent) {
        if (Build.VERSION.SDK_INT < 34) return
        val isAbsoluteMouse = event.isFromSource(InputDevice.SOURCE_MOUSE)
        val isRelativeMouse = event.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE)
        if (!isAbsoluteMouse && !isRelativeMouse) return

        val prefs = getSharedPreferences("screen_points", MODE_PRIVATE)
        val mouseHoldEnabled = prefs.getBoolean("mouse_hold_enabled", true)
        val secondaryHeld = when (event.actionMasked) {
            MotionEvent.ACTION_BUTTON_PRESS ->
                if (event.actionButton == MotionEvent.BUTTON_SECONDARY) true
                else event.buttonState and MotionEvent.BUTTON_SECONDARY != 0
            MotionEvent.ACTION_BUTTON_RELEASE ->
                if (event.actionButton == MotionEvent.BUTTON_SECONDARY) false
                else event.buttonState and MotionEvent.BUTTON_SECONDARY != 0
            else -> event.buttonState and MotionEvent.BUTTON_SECONDARY != 0
        }
        val aimHeld = mouseHoldEnabled && secondaryHeld
        setAimHeld(aimHeld, if (aimHeld) "global RMB down" else "global RMB up")

        // Track the real USB/Bluetooth pointer in display coordinates. The overlay
        // uses this for a live crosshair; no cursor warping or touch injection occurs.
        val pointerAction = event.actionMasked
        if (isAbsoluteMouse && (pointerAction == MotionEvent.ACTION_HOVER_MOVE ||
            pointerAction == MotionEvent.ACTION_HOVER_ENTER ||
            pointerAction == MotionEvent.ACTION_MOVE ||
            pointerAction == MotionEvent.ACTION_BUTTON_PRESS ||
            pointerAction == MotionEvent.ACTION_BUTTON_RELEASE ||
            pointerAction == MotionEvent.ACTION_HOVER_EXIT)) {
            val now = android.os.SystemClock.uptimeMillis()
            val isExit = pointerAction == MotionEvent.ACTION_HOVER_EXIT
            val isButtonEdge = pointerAction == MotionEvent.ACTION_BUTTON_PRESS ||
                pointerAction == MotionEvent.ACTION_BUTTON_RELEASE
            if (isExit || isButtonEdge || now - lastPointerBroadcastMs >= 16L) {
                lastPointerBroadcastMs = now
                val display = android.graphics.Point()
                @Suppress("DEPRECATION")
                (getSystemService(WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay.getRealSize(display)
                val x = (event.rawX / display.x.coerceAtLeast(1)).coerceIn(0f, 1f)
                val y = (event.rawY / display.y.coerceAtLeast(1)).coerceIn(0f, 1f)
                sendBroadcast(android.content.Intent(DetectionService.ACTION_MOUSE_POINTER)
                    .setPackage(packageName)
                    .putExtra(DetectionService.EXTRA_MOUSE_X, x)
                    .putExtra(DetectionService.EXTRA_MOUSE_Y, y)
                    .putExtra(DetectionService.EXTRA_MOUSE_VISIBLE, !isExit)
                    .putExtra(DetectionService.EXTRA_MOUSE_HELD, aimHeld))
            }
        }
    }

    private fun setAimHeld(held: Boolean, reason: String) {
        val prefs = getSharedPreferences("screen_points", MODE_PRIVATE)
        val previous = prefs.getBoolean("mouse_assist_active", false)
        if (previous != held) prefs.edit().putBoolean("mouse_assist_active", held).apply()
        sendBroadcast(android.content.Intent(DetectionService.ACTION_MOUSE_HOLD_STATE)
            .setPackage(packageName)
            .putExtra(DetectionService.EXTRA_MOUSE_HELD, held))
        if (previous != held) DebugLog.info("Global mouse aim ${if (held) "ACTIVE" else "RELEASED"} ($reason)")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally empty: this service does not inspect app/window content.
    }

    override fun onInterrupt() {
        setAimHeld(false, "accessibility service interrupted")
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        setAimHeld(false, "accessibility service disconnected")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        getSharedPreferences("screen_points", MODE_PRIVATE)
            .unregisterOnSharedPreferenceChangeListener(capturePrefsListener)
        setAimHeld(false, "accessibility service destroyed")
        super.onDestroy()
    }
}
