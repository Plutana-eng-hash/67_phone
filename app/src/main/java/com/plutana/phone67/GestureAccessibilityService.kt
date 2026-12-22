package com.plutana.phone67

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.hardware.input.InputManager
import android.content.Context
import android.os.Build
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt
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
    @Volatile private var holding = false
    @Volatile private var dispatching = false
    @Volatile private var stroke: GestureDescription.StrokeDescription? = null
    @Volatile private var currentX = 0f
    @Volatile private var currentY = 0f
    @Volatile private var targetX = 0f
    @Volatile private var targetY = 0f
    @Volatile private var sessionId = 0
    @Volatile private var controllerTriggerDown = false
    @Volatile private var controllerDeviceId = -1
    @Volatile private var controllerStickX = 0f
    @Volatile private var controllerStickY = 0f
    private val inputManager by lazy { getSystemService(Context.INPUT_SERVICE) as InputManager }
    private val inputDeviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = Unit
        override fun onInputDeviceChanged(deviceId: Int) = Unit
        override fun onInputDeviceRemoved(deviceId: Int) {
            if (deviceId == controllerDeviceId) {
                DebugLog.warn("Active controller disconnected; releasing virtual joystick touch")
                controllerTriggerDown = false
                controllerDeviceId = -1
                stopDrag()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        val canGesture = (serviceInfo?.capabilities ?: 0) and
            AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES != 0
        DebugLog.info("Accessibility drag service connected; canPerformGestures=$canGesture")
        if (!canGesture) DebugLog.error("Accessibility service is enabled but Android did not grant gesture capability; check gesture_accessibility_config.xml and re-enable the service")
        inputManager.registerInputDeviceListener(inputDeviceListener, main)
        refreshControllerSettings()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() {
        controllerTriggerDown = false
        stopDrag()
    }

    /** Requests controller joystick motion events globally on Android 14+. */
    fun refreshControllerSettings() {
        val enabled = getSharedPreferences("screen_points", MODE_PRIVATE)
            .getBoolean("controller_enabled", true)
        if (!enabled) {
            controllerTriggerDown = false
            controllerDeviceId = -1
            stopDrag()
        }
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                val info = serviceInfo ?: throw IllegalStateException("Accessibility service info is unavailable")
                info.setMotionEventSources(if (enabled) InputDevice.SOURCE_JOYSTICK else 0)
                setServiceInfo(info)
                DebugLog.info("Controller mode ${if (enabled) "enabled" else "disabled"}; joystick events requested=$enabled")
            } catch (e: Exception) {
                DebugLog.error("Could not register controller joystick events", e)
            }
        } else {
            DebugLog.warn("Background analog controller support requires Android 14/API 34 or newer")
        }
    }

    override fun onMotionEvent(event: MotionEvent) {
        if (Build.VERSION.SDK_INT < 34 ||
            !event.isFromSource(InputDevice.SOURCE_JOYSTICK) ||
            !getSharedPreferences("screen_points", MODE_PRIVATE).getBoolean("controller_enabled", true)
        ) return

        val device = event.device
        val triggerRange = device?.getMotionRange(MotionEvent.AXIS_LTRIGGER, event.source)
            ?: device?.getMotionRange(MotionEvent.AXIS_BRAKE, event.source)
        if (triggerRange != null) {
            val trigger = maxOf(
                event.getAxisValue(MotionEvent.AXIS_LTRIGGER),
                event.getAxisValue(MotionEvent.AXIS_BRAKE)
            ).coerceIn(0f, 1f)
            val deviceId = event.deviceId
            if (trigger >= 0.58f && !controllerTriggerDown) {
                controllerTriggerDown = true
                controllerDeviceId = deviceId
                beginControllerDrag()
            } else if (trigger <= 0.36f && controllerTriggerDown &&
                (controllerDeviceId == -1 || controllerDeviceId == deviceId)) {
                controllerTriggerDown = false
                controllerDeviceId = -1
                stopDrag()
                DebugLog.info("Controller LT/L2 released")
            }
        }

        if (controllerTriggerDown && (controllerDeviceId == -1 || controllerDeviceId == event.deviceId)) {
            controllerStickX = event.getAxisValue(MotionEvent.AXIS_X).coerceIn(-1f, 1f)
            controllerStickY = event.getAxisValue(MotionEvent.AXIS_Y).coerceIn(-1f, 1f)
            updateControllerStick(controllerStickX, controllerStickY)
        }
    }

    /** Some Bluetooth mappings report L2 as a digital key instead of an analog axis. */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_BUTTON_L2 ||
            !getSharedPreferences("screen_points", MODE_PRIVATE).getBoolean("controller_enabled", true)
        ) return false

        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (!controllerTriggerDown) {
                controllerTriggerDown = true
                controllerDeviceId = event.deviceId
                beginControllerDrag()
            }
            KeyEvent.ACTION_UP -> if (controllerTriggerDown &&
                (controllerDeviceId == -1 || controllerDeviceId == event.deviceId)) {
                controllerTriggerDown = false
                controllerDeviceId = -1
                stopDrag()
                DebugLog.info("Controller L2/LT key released")
            }
        }
        return true
    }

    private fun beginControllerDrag() {
        val (w, h) = displaySize()
        val centerX = w / 2f
        val centerY = h / 2f
        DebugLog.info("Controller LT/L2 held; virtual joystick touch starts at screen center (${centerX.toInt()},${centerY.toInt()})")
        startDrag(centerX, centerY, centerX, centerY)
        // Queue after startDrag's main-thread setup so the first stick position is not overwritten.
        main.post { updateControllerStick(controllerStickX, controllerStickY) }
    }

    /** Moves the simulated finger within a bounded radius around the fixed center anchor. */
    private fun updateControllerStick(rawX: Float, rawY: Float) {
        if (!controllerTriggerDown) return
        // Radial dead zone keeps small stick drift still and preserves a true circular limit.
        val magnitude = sqrt(rawX * rawX + rawY * rawY).coerceAtMost(1f)
        val deadZone = 0.16f
        val scale = if (magnitude <= deadZone) 0f
            else ((magnitude - deadZone) / (1f - deadZone)) / magnitude
        val x = rawX * scale
        val y = rawY * scale
        val (w, h) = displaySize()
        val centerX = w / 2f
        val centerY = h / 2f
        val radius = min(w, h) * 0.18f
        updateTargetPixels(centerX + x * radius, centerY + y * radius, w, h)
    }

    private fun displaySize(): Pair<Int, Int> {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        return Pair(metrics.widthPixels.coerceAtLeast(1), metrics.heightPixels.coerceAtLeast(1))
    }

    fun startDrag(startX: Float, startY: Float, destinationX: Float, destinationY: Float) {
        main.post {
            if (holding || dispatching) return@post
            val (w, h) = displaySize()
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
        val (w, h) = displaySize()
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
        val endX = if (holding) targetX else currentX
        val endY = if (holding) targetY else currentY
        val path = Path().apply {
            moveTo(currentX, currentY)
            lineTo(endX, endY)
        }
        val keepDown = holding
        val segmentDuration = if (controllerTriggerDown) 24L else 55L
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
        try { inputManager.unregisterInputDeviceListener(inputDeviceListener) } catch (_: Exception) {}
        controllerTriggerDown = false
        if (instance === this) instance = null
        DebugLog.warn("Accessibility drag service disconnected")
        super.onDestroy()
    }
}
