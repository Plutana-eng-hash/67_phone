package com.plutana.phone67

import android.accessibilityservice.AccessibilityService
import android.view.InputDevice
import android.view.MotionEvent
import android.os.Build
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

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (Build.VERSION.SDK_INT < 34) {
            DebugLog.warn("Global mouse detection unavailable: Android 14 (API 34) or newer is required")
            return
        }

        runCatching {
            val info = serviceInfo
            info.setMotionEventSources(InputDevice.SOURCE_MOUSE)
            serviceInfo = info
            DebugLog.warn("Global RMB detection enabled. Android routes SOURCE_MOUSE events to 67_phone; foreground apps may not receive mouse events.")
        }.onFailure {
            DebugLog.error("Could not request global mouse events", it)
        }
    }

    override fun onMotionEvent(event: MotionEvent) {
        if (Build.VERSION.SDK_INT < 34 || !event.isFromSource(InputDevice.SOURCE_MOUSE)) return

        val prefs = getSharedPreferences("screen_points", MODE_PRIVATE)
        if (!prefs.getBoolean("mouse_hold_enabled", true)) {
            setAimHeld(false, "disabled in app settings")
            return
        }

        val held = when (event.actionMasked) {
            MotionEvent.ACTION_BUTTON_PRESS ->
                if (event.actionButton == MotionEvent.BUTTON_SECONDARY) true
                else event.buttonState and MotionEvent.BUTTON_SECONDARY != 0

            MotionEvent.ACTION_BUTTON_RELEASE ->
                if (event.actionButton == MotionEvent.BUTTON_SECONDARY) false
                else event.buttonState and MotionEvent.BUTTON_SECONDARY != 0

            else -> event.buttonState and MotionEvent.BUTTON_SECONDARY != 0
        }
        setAimHeld(held, if (held) "global RMB down" else "global RMB up")
    }

    private fun setAimHeld(held: Boolean, reason: String) {
        val prefs = getSharedPreferences("screen_points", MODE_PRIVATE)
        val previous = prefs.getBoolean("mouse_assist_active", false)
        if (previous == held) return
        prefs.edit().putBoolean("mouse_assist_active", held).apply()
        sendBroadcast(android.content.Intent(DetectionService.ACTION_MOUSE_HOLD_STATE)
            .setPackage(packageName)
            .putExtra(DetectionService.EXTRA_MOUSE_HELD, held))
        DebugLog.info("Global mouse aim ${if (held) "ACTIVE" else "RELEASED"} ($reason)")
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
}
