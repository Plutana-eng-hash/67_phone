package com.plutana.phone67

import androidx.fragment.app.FragmentActivity
import android.content.ComponentName
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ClipboardManager
import android.content.ClipData
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.util.DisplayMetrics
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream

class MainActivity : FragmentActivity() {
    private val captureRequest = 701
    private val modelRequest = 702
    private lateinit var status: TextView
    private lateinit var statusDetail: TextView
    private lateinit var modelStatus: TextView
    private lateinit var pointPreview: ScreenPointPreviewView
    private lateinit var root: LinearLayout
    private var statusReceiverRegistered = false

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val label = intent?.getStringExtra(DetectionService.EXTRA_STATUS) ?: return
            val detail = intent.getStringExtra(DetectionService.EXTRA_DETAIL).orEmpty()
            DebugLog.info("Service status: $label — $detail")
            showStatus(label, detail)
            refreshDebugOutput()
            if (label == "Person detected") {
                val prefs = getSharedPreferences("screen_points", MODE_PRIVATE)
                pointPreview.updateDetectedPoint(prefs.getFloat("move_x", .5f), prefs.getFloat("move_y", .5f))
            }
        }
    }

    private val pointPrefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key == "move_x" || key == "move_y") {
            pointPreview.updateDetectedPoint(prefs.getFloat("move_x", .5f), prefs.getFloat("move_y", .5f))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DebugLog.install(this)
        val pointPrefs = getSharedPreferences("screen_points", MODE_PRIVATE)
        if (!pointPrefs.getBoolean("center_start_point_v1", false)) {
            pointPrefs.edit().putFloat("drag_x", .5f).putFloat("drag_y", .5f)
                .putBoolean("center_start_point_v1", true).apply()
            DebugLog.info("Default drag start calibrated to exact screen center")
        }
        DebugLog.info("MainActivity created")
        window.statusBarColor = Color.rgb(0, 0, 0)
        window.navigationBarColor = Color.rgb(0, 0, 0)
        if (Build.VERSION.SDK_INT >= 23) {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(22), dp(18), dp(28))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(8, 8, 8), Color.rgb(13, 13, 13)))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(18))
        }
        val brand = TextView(this).apply {
            text = "67_phone"
            textSize = 29f
            setTextColor(Color.rgb(248, 248, 248))
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }
        header.addView(brand, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(this).apply {
            text = "LIVE TRACKING"
            textSize = 10f
            letterSpacing = .12f
            setTextColor(Color.rgb(185, 185, 185))
            background = pill(Color.rgb(35, 35, 35), Color.rgb(185, 185, 185))
            setPadding(dp(11), dp(7), dp(11), dp(7))
        })
        root.addView(header)

        addCard(root) {
            addHeading(this, "Screen detection", "Capture is analyzed on this device. Nothing is uploaded.")
            status = TextView(this@MainActivity).apply {
                text = "Ready to start"
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(29, 29, 29))
                setPadding(0, dp(13), 0, dp(4))
            }
            addView(status)
            statusDetail = TextView(this@MainActivity).apply {
                text = "Tap Start detection, approve Android's screen-capture prompt, then return here."
                textSize = 13f
                setTextColor(Color.rgb(165, 165, 165))
            }
            addView(statusDetail)
            addActionButton(this, "Start screen detection", true) { startCapture() }
            addActionButton(this, "Stop detection", false) {
                GestureAccessibilityService.instance?.stopDrag()
                stopService(Intent(this@MainActivity, DetectionService::class.java))
                showStatus("Detection stopped", "Screen capture has been stopped.")
            }
        }

        addCard(root) {
            addHeading(this, "Debug terminal", "Local diagnostic output. Copy this log and send it here if detection stops or crashes.")
            val terminal = TextView(this@MainActivity).apply {
                tag = "debug_terminal"
                text = DebugLog.read()
                textSize = 10f
                typeface = Typeface.MONOSPACE
                setTextColor(Color.rgb(216, 216, 216))
                setPadding(dp(12), dp(12), dp(12), dp(12))
                background = rounded(Color.rgb(7, 7, 7), dp(14))
                maxHeight = dp(230)
                setTextIsSelectable(true)
            }
            addView(terminal)
            addActionButton(this, "Copy debug log", true) {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("67_phone debug log", DebugLog.read()))
                showStatus("Debug log copied", "Paste the copied diagnostic output into your chat.")
            }
            addActionButton(this, "Refresh debug output", false) { refreshDebugOutput() }
            addActionButton(this, "Clear debug log", false) {
                DebugLog.clear()
                DebugLog.info("Log cleared by user")
                refreshDebugOutput()
            }
        }

        addCard(root) {
            addHeading(this, "Touch permission", "Android requires you to explicitly enable this service. It does not read screen text or window contents.")
            val restrictedGuide = TextView(this@MainActivity).apply {
                text = "Why Android blocks this: Google classifies APKs installed from a browser or local file as sideloaded. Accessibility is a sensitive setting, so Android may gray out its switch until you explicitly approve this app.\n\nTo approve it (Android 13+):\n1. Tap Open 67_phone app settings below.\n2. On App info, open the More menu (⋮) if your phone shows it.\n3. Tap Allow restricted settings and confirm your screen lock.\n4. Return to Settings → Accessibility → Installed apps → 67_phone drag control and turn it on.\n\nIf the More menu or Allow restricted settings is missing, this app cannot unlock it itself. Do not use ADB tricks or disable phone security. The supported long-term distribution route is installation from a recognized app store, such as Google Play, after the app is approved there."
                textSize = 13f
                setTextColor(Color.rgb(180, 180, 180))
                setPadding(dp(12), dp(12), dp(12), dp(12))
                background = rounded(Color.rgb(29, 29, 29), dp(14))
            }
            addView(restrictedGuide)
            addView(TextView(this@MainActivity).apply {
                tag = "gesture_service_status"
                textSize = 12f
                setPadding(dp(10), dp(9), dp(10), dp(9))
                background = rounded(Color.rgb(29, 29, 29), dp(12))
                setTextColor(Color.rgb(180, 180, 180))
            })
            addActionButton(this, "Open 67_phone app settings", false) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
            addActionButton(this, "Unlock movement · fingerprint / password", true) {
                authenticateMovement()
            }
            addActionButton(this, "Open Accessibility settings", false) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        addCard(root) {
            addHeading(this, "Live screen points", "Square 320 × 320 preview with a circular guide. Purple is the saved drag start; green follows the live target.")
            pointPreview = ScreenPointPreviewView(this@MainActivity)
            getSharedPreferences("screen_points", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(pointPrefsListener)
            val previewSize = minOf(dp(320), resources.displayMetrics.widthPixels - dp(72)).coerceAtLeast(dp(220))
            pointPreview.contentDescription = "320 by 320 square screen-point preview with circular guide; drag the purple start marker"
            val frame = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(10)) }
            frame.addView(pointPreview, LinearLayout.LayoutParams(previewSize, previewSize))
            addView(frame)
            addView(TextView(this@MainActivity).apply {
                text = "Drag the purple point to set the starting touch location. The green point follows just below the head, or the upper chest if the head is hidden. The markers are guides, not a camera view."
                textSize = 12f
                setTextColor(Color.rgb(160, 160, 160))
            })
        }

        addCard(root) {
            addHeading(this, "Detection model", "Built-in MoveNet MultiPose Lightning")
            modelStatus = TextView(this@MainActivity).apply {
                textSize = 13f
                setTextColor(Color.rgb(160, 160, 160))
            }
            addView(modelStatus)
            refreshModelStatus()
            addActionButton(this, "Open module library", true) {
                startActivity(Intent(this@MainActivity, ModuleManagerActivity::class.java))
            }
            addActionButton(this, "Import model file", false) { chooseModel() }
            addActionButton(this, "Use built-in model", false) {
                getSharedPreferences("models", MODE_PRIVATE).edit().remove("selected_tflite").remove("selected_name").apply()
                refreshModelStatus()
            }
        }

        addCard(root) {
            addHeading(this, "Hold to drag", "When a person is detected, hold to drag toward the live head / upper-chest target. Release to stop.")
            val hold = Button(this@MainActivity).apply {
                text = "HOLD  ·  press and keep holding"
                isAllCaps = false
                textSize = 15f
                setTextColor(Color.WHITE)
                background = rounded(Color.rgb(225, 225, 225), dp(18))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(58)).apply { topMargin = dp(8) }
                setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            val accessibility = GestureAccessibilityService.instance
                            if (!getSharedPreferences("movement_security", MODE_PRIVATE).getBoolean("movement_unlocked", false)) {
                                showStatus("Movement locked", "Authenticate with your fingerprint or phone screen lock first, then tap HOLD again.")
                                authenticateMovement()
                            } else if (!isGestureServiceEnabled() || accessibility == null) {
                                showStatus("Touch permission needed", "Enable 67_phone drag control in Android Accessibility settings. Fingerprint/password approval cannot grant this separate Android permission.")
                                try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (e: Exception) { DebugLog.error("Could not open Accessibility settings", e) }
                            } else {
                                val prefs = getSharedPreferences("screen_points", MODE_PRIVATE)
                                if (!prefs.getBoolean("move_valid", false)) {
                                    showStatus("No target detected yet", "Start screen detection and wait until the green marker appears.")
                                } else {
                                    val m = DisplayMetrics()
                                    @Suppress("DEPRECATION")
                                    (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(m)
                                    val sx = prefs.getFloat("drag_x", .5f) * m.widthPixels
                                    val sy = prefs.getFloat("drag_y", .5f) * m.heightPixels
                                    val tx = prefs.getFloat("move_x", .5f) * m.widthPixels
                                    val ty = prefs.getFloat("move_y", .5f) * m.heightPixels
                                    accessibility.startDrag(sx, sy, tx, ty)
                                    showStatus("Hold is active", "Release the button to end the drag.")
                                }
                            }
                            true
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            GestureAccessibilityService.instance?.stopDrag()
                            view.isPressed = false
                            true
                        }
                        else -> true
                    }
                }
            }
            addView(hold)
        }

        addCard(root) {
            addHeading(this, "Touch + controller", "Use both at the same time — touchscreen and physical gamepad stay independent.")
            addView(TextView(this@MainActivity).apply {
                text = "You can tap, swipe, and use the phone touchscreen while using your Xbox, PS5 DualSense, or PS4 DualShock controller. Controller sticks, triggers, bumpers, D-pad, and face buttons pass directly through Android to games that support gamepads; 67_phone does not capture or remap them. Screen detection also runs independently. The separate HOLD feature injects a touchscreen drag only while you physically hold that app button; Android may cancel an existing touch gesture when an accessibility-injected drag starts. Connect the controller through Android Bluetooth or USB settings, then enable gamepad support in your game if needed."
                textSize = 12f
                setTextColor(Color.rgb(160, 160, 160))
                setPadding(0, dp(4), 0, 0)
            })
        }

        addCard(root) {
            addHeading(this, "Overlay controls & style", "Choose exactly what is drawn over other apps. FPS is shown in the small overlay HUD.")
            val rowOne = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            rowOne.addView(createMiniToggle("PERSON BOXES", "show_boxes", false), LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(6) })
            rowOne.addView(createMiniToggle("SKELETON", "show_skeleton", true), LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(6) })
            addView(rowOne)
            val rowTwo = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, 0) }
            rowTwo.addView(createMiniToggle("POINT MARKERS", "show_markers", true), LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(6) })
            rowTwo.addView(createMiniToggle("FLOATING HOLD", "show_hold", true), LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(6) })
            addView(rowTwo)
            val labelRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, 0) }
            labelRow.addView(createMiniToggle("DRAG LABEL", "show_drag_label", true), LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(6) })
            labelRow.addView(createMiniToggle("MOVE LABEL", "show_move_label", true), LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(6) })
            addView(labelRow)
            val trackingRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, 0) }
            trackingRow.addView(createMiniToggle("TRACK PERSON", "track_person", true), LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(6) })
            trackingRow.addView(createMiniToggle("FPS HUD", "show_fps", true), LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(6) })
            addView(trackingRow)
            val moveRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, 0) }
            moveRow.addView(createMiniToggle("MOVE BUTTON", "move_hold_button", false), LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(6) })
            moveRow.addView(TextView(this@MainActivity).apply {
                text = "Enable edit mode to reposition HOLD"
                textSize = 9f
                letterSpacing = .025f
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(150, 150, 150))
            }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(6) })
            addView(moveRow)
            addView(TextView(this@MainActivity).apply {
                text = "HOLD button appearance"
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(225, 225, 225))
                setPadding(0, dp(14), 0, dp(5))
            })
            val styleRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            styleRow.addView(createCycleSetting("SIZE", "hold_size_dp", intArrayOf(52, 60, 68, 76, 84, 92), arrayOf("52 dp", "60 dp", "68 dp", "76 dp", "84 dp", "92 dp")), LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(5) })
            styleRow.addView(createCycleSetting("OPACITY", "hold_opacity", intArrayOf(45, 60, 72, 84, 96), arrayOf("45%", "60%", "72%", "84%", "96%")), LinearLayout.LayoutParams(0, dp(44), 1f).apply { leftMargin = dp(5); rightMargin = dp(5) })
            styleRow.addView(createCycleSetting("COLOR", "hold_color", intArrayOf(0, 1, 2, 3), arrayOf("Violet", "Blue", "Mint", "Dark")), LinearLayout.LayoutParams(0, dp(44), 1f).apply { leftMargin = dp(5) })
            addView(styleRow)
        }

        root.addView(TextView(this).apply {
            text = "Privacy: screen frames are processed locally while detection is running. The Accessibility Service is used only to perform the drag you initiate by holding the button."
            textSize = 11f
            setTextColor(Color.rgb(145, 145, 145))
            setPadding(dp(8), dp(6), dp(8), dp(8))
        })
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setPadding(0, 0, 0, dp(18))
            addView(root)
        })
        showStatus("Ready to start", "Tap Start screen detection and approve the Android screen-capture prompt.")
    }

    private fun addCard(parent: LinearLayout, build: LinearLayout.() -> Unit) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(17), dp(17), dp(17), dp(17))
            background = rounded(Color.rgb(21, 21, 21), dp(22))
            elevation = dp(3).toFloat()
        }
        card.build()
        parent.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(14)
        })
    }

    private fun addHeading(parent: LinearLayout, title: String, subtitle: String) {
        parent.addView(TextView(this).apply {
            text = title
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(54, 54, 54))
        })
        parent.addView(TextView(this).apply {
            text = subtitle
            textSize = 12f
            setTextColor(Color.rgb(155, 155, 155))
            setPadding(0, dp(4), 0, dp(10))
        })
    }

    private fun addActionButton(parent: LinearLayout, label: String, primary: Boolean, action: () -> Unit) {
        val button = Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 14f
            setTextColor(if (primary) Color.WHITE else Color.rgb(225, 225, 225))
            background = rounded(if (primary) Color.rgb(42, 42, 42) else Color.rgb(39, 39, 39), dp(15))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(49)).apply { topMargin = dp(7) }
            setOnClickListener { action() }
        }
        parent.addView(button)
    }

    private fun createMiniToggle(label: String, key: String, defaultValue: Boolean): TextView {
        val prefs = getSharedPreferences("screen_points", MODE_PRIVATE)
        fun render(view: TextView) {
            val enabled = prefs.getBoolean(key, defaultValue)
            view.text = "$label  ·  ${if (enabled) "ON" else "OFF"}"
            view.setTextColor(if (enabled) Color.rgb(225, 225, 225) else Color.rgb(150, 150, 150))
            view.background = rounded(if (enabled) Color.rgb(35, 35, 35) else Color.rgb(29, 29, 29), dp(13))
        }
        return TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 10f
            letterSpacing = .035f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(5), 0, dp(5), 0)
            render(this)
            setOnClickListener {
                prefs.edit().putBoolean(key, !prefs.getBoolean(key, defaultValue)).apply()
                render(this)
                sendBroadcast(Intent(DetectionService.ACTION_REFRESH_OVERLAY).setPackage(packageName))
                DebugLog.info("Overlay setting $key changed to ${prefs.getBoolean(key, defaultValue)}")
            }
        }
    }

    private fun createCycleSetting(label: String, key: String, values: IntArray, labels: Array<String>): TextView {
        val prefs = getSharedPreferences("screen_points", MODE_PRIVATE)
        val defaults = mapOf("hold_size_dp" to 64, "hold_opacity" to 78, "hold_color" to 0)
        fun render(view: TextView) {
            val value = prefs.getInt(key, defaults[key] ?: values.first())
            val index = values.indexOf(value).let { if (it < 0) 0 else it }
            view.text = "$label\n${labels[index]}"
        }
        return TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 10f
            letterSpacing = .02f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(225, 225, 225))
            background = rounded(Color.rgb(35, 35, 35), dp(12))
            render(this)
            setOnClickListener {
                val current = prefs.getInt(key, defaults[key] ?: values.first())
                val currentIndex = values.indexOf(current).let { if (it < 0) 0 else it }
                prefs.edit().putInt(key, values[(currentIndex + 1) % values.size]).apply()
                render(this)
                sendBroadcast(Intent(DetectionService.ACTION_REFRESH_OVERLAY).setPackage(packageName))
            }
        }
    }

    private fun isGestureServiceEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val expected = ComponentName(this, GestureAccessibilityService::class.java).flattenToString()
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private fun authenticateMovement() {
        val manager = BiometricManager.from(this)
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        when (manager.canAuthenticate(authenticators)) {
            BiometricManager.BIOMETRIC_SUCCESS -> Unit
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> {
                showStatus("Set up phone security first", "Add a fingerprint or secure screen lock in Android Settings, then try again.")
                startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                return
            }
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> {
                showStatus("Biometric unlock unavailable", "Use your phone's secure screen lock. If Android reports no available authenticator, set a PIN, pattern, or password in Security settings.")
                startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                return
            }
            else -> {
                showStatus("Authentication unavailable", "Set a fingerprint or secure screen lock in Android Settings.")
                return
            }
        }

        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    getSharedPreferences("movement_security", MODE_PRIVATE).edit()
                        .putBoolean("movement_unlocked", true).apply()
                    DebugLog.info("Movement feature unlocked by Android biometric/device credential")
                    if (isGestureServiceEnabled() && GestureAccessibilityService.instance != null) {
                        showStatus("Movement unlocked", "Authentication succeeded and Android drag permission is enabled. Hold the HOLD button to move.")
                    } else {
                        showStatus("One Android permission remains", "Authentication succeeded. Now enable 67_phone drag control in Accessibility settings; Android requires this separate manual approval.")
                        try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                        catch (e: Exception) { DebugLog.error("Could not open Accessibility settings", e) }
                    }
                    refreshGestureStatus()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    DebugLog.warn("Movement authentication not completed: $errorCode $errString")
                    showStatus("Movement remains locked", errString.toString())
                }

                override fun onAuthenticationFailed() {
                    super.onAuthenticationFailed()
                    DebugLog.warn("Movement biometric not recognized")
                    showStatus("Fingerprint not recognized", "Try again or choose your phone screen-lock credential if Android offers it.")
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock 67_phone movement")
            .setSubtitle("Verify with fingerprint or your phone screen lock")
            .setAllowedAuthenticators(authenticators)
            .build()
        prompt.authenticate(info)
    }

    private fun refreshGestureStatus() {
        if (!::root.isInitialized) return
        val view = root.findViewWithTag<TextView>("gesture_service_status") ?: return
        val connected = GestureAccessibilityService.instance != null && isGestureServiceEnabled()
        val unlocked = getSharedPreferences("movement_security", MODE_PRIVATE).getBoolean("movement_unlocked", false)
        view.text = when {
            connected && unlocked -> "● Movement unlocked — fingerprint / screen-lock verified; drag service connected."
            connected -> "● Drag service connected — authenticate to unlock movement."
            else -> "○ Android Accessibility permission is still off. Enable 67_phone drag control in Settings; this app cannot grant it automatically."
        }
        view.setTextColor(if (connected) Color.rgb(225, 225, 225) else Color.rgb(96, 96, 96))
    }

    private fun refreshDebugOutput() {
        if (!::root.isInitialized) return
        val terminal = root.findViewWithTag<TextView>("debug_terminal") ?: return
        terminal.text = DebugLog.read().takeLast(16000)
    }

    private fun showStatus(title: String, detail: String) {
        DebugLog.info("UI status: $title — $detail")
        if (!::status.isInitialized) return
        status.text = title
        statusDetail.text = detail
    }

    private fun rounded(color: Int, radius: Int): GradientDrawable =
        GradientDrawable().apply { setColor(color); cornerRadius = radius.toFloat() }

    private fun pill(bg: Int, fg: Int): GradientDrawable =
        GradientDrawable().apply { setColor(bg); cornerRadius = dp(30).toFloat(); setStroke(dp(1), fg) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun chooseModel() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "application/octet-stream", "application/x-tflite",
                "application/zip", "application/x-pytorch"
            ))
        }
        startActivityForResult(intent, modelRequest)
    }

    private fun refreshModelStatus() {
        val prefs = getSharedPreferences("models", MODE_PRIVATE)
        val name = prefs.getString("selected_name", null)
        val path = prefs.getString("selected_tflite", null)
        modelStatus.text = if (name == null) "Active: built-in MoveNet MultiPose Lightning" else if (path != null) "Selected: $name (TFLite engine)" else {
            when (name.substringAfterLast('.', "").lowercase()) {
                "pt" -> "Imported: $name — PyTorch file stored locally; requires a compatible TorchScript/runtime adapter. Built-in MoveNet remains active."
                "pth" -> "Imported: $name — PyTorch weights stored locally; requires the original architecture and export. Built-in MoveNet remains active."
                else -> "Imported: $name — stored locally; a matching runtime adapter is required. Built-in MoveNet remains active."
            }
        }
    }

    private fun displayName(uri: Uri): String {
        var result = "imported_model"
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) result = cursor.getString(0) ?: result
        }
        return result
    }

    private fun importModel(uri: Uri) {
        try {
            val name = displayName(uri)
            val extension = name.substringAfterLast('.', "").lowercase()
            if (extension !in setOf("tflite", "pt", "pth")) {
                modelStatus.text = "Supported imports: .tflite, .pt, and .pth."
                return
            }
            val dir = File(filesDir, "models").apply { if (!exists() && !mkdirs()) error("Cannot create model storage") }
            val safeName = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val target = File(dir, safeName)
            var copied = 0L
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        copied += count
                        if (copied > 500L * 1024L * 1024L) error("Model exceeds the 500 MB import limit")
                        output.write(buffer, 0, count)
                    }
                }
            } ?: throw IllegalStateException("Could not read selected file")
            if (copied == 0L) {
                target.delete()
                error("The selected model file is empty")
            }
            val prefs = getSharedPreferences("models", MODE_PRIVATE).edit()
                .putString("selected_name", safeName)
            if (extension == "tflite") prefs.putString("selected_tflite", target.absolutePath)
            else prefs.remove("selected_tflite")
            prefs.apply()
            refreshModelStatus()
            when (extension) {
                "pt" -> showStatus("PyTorch file imported", "Saved locally. TorchScript files still need a compatible Android runtime and model adapter; training checkpoints need their original architecture and export.")
                "pth" -> showStatus("PyTorch weights imported", "Saved locally. A .pth state dictionary needs its exact model architecture and an Android-compatible export.")
                else -> showStatus("Model selected", "The model will be validated when detection starts.")
            }
        } catch (e: Exception) {
            modelStatus.text = "Import failed: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun startCapture() {
        DebugLog.info("Start screen detection tapped")
        getSharedPreferences("screen_points", MODE_PRIVATE).edit().putBoolean("move_valid", false).apply()
        if (!Settings.canDrawOverlays(this)) {
            DebugLog.warn("Overlay permission missing; opening Android overlay settings")
            showStatus("Display permission needed", "Allow display over other apps so the live tracking markers can be shown, then tap Start screen detection again.")
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        showStatus("Waiting for screen permission", "Choose the full screen and tap Start now. Android will return you to 67_phone; detection should continue in the notification.")
        try {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(manager.createScreenCaptureIntent(), captureRequest)
            DebugLog.info("MediaProjection consent activity launched")
        } catch (e: Exception) {
            DebugLog.error("Failed to launch screen-capture consent", e)
            showStatus("Could not open screen capture", e.message ?: e.javaClass.simpleName)
        }
    }

    @Deprecated("Deprecated by platform; retained for broad Android compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == modelRequest && resultCode == RESULT_OK && data?.data != null) {
            importModel(data.data!!)
            return
        }
        if (requestCode == captureRequest) {
            DebugLog.info("Screen-capture result received: resultCode=$resultCode, dataPresent=${data != null}")
            if (resultCode == RESULT_OK && data != null) {
                try {
                    val service = Intent(this, DetectionService::class.java)
                        .putExtra(DetectionService.EXTRA_RESULT_CODE, resultCode)
                        .putExtra(DetectionService.EXTRA_RESULT_DATA, data)
                    if (Build.VERSION.SDK_INT >= 26) startForegroundService(service) else startService(service)
                    DebugLog.info("DetectionService start request submitted")
                    showStatus("Starting detection…", "Screen permission was granted. Waiting for the model and first detected frame.")
                } catch (e: Exception) {
                    DebugLog.error("Failed to start DetectionService", e)
                    showStatus("Could not start detection", e.message ?: e.javaClass.simpleName)
                }
            } else {
                DebugLog.warn("Screen-capture permission denied or cancelled")
                showStatus("Screen capture cancelled", "Tap Start screen detection and approve the screen-capture prompt to try again.")
            }
        }
    }

    override fun onResume() {
        super.onResume()
        DebugLog.info("MainActivity resumed")
        refreshDebugOutput()
        refreshGestureStatus()
        if (::pointPreview.isInitialized) {
            val prefs = getSharedPreferences("screen_points", MODE_PRIVATE)
            pointPreview.updateDetectedPoint(prefs.getFloat("move_x", .5f), prefs.getFloat("move_y", .5f))
        }
        if (!statusReceiverRegistered) {
            val filter = IntentFilter(DetectionService.ACTION_STATUS)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(statusReceiver, filter, RECEIVER_NOT_EXPORTED) else registerReceiver(statusReceiver, filter)
            statusReceiverRegistered = true
        }
    }

    override fun onPause() {
        if (statusReceiverRegistered) {
            unregisterReceiver(statusReceiver)
            statusReceiverRegistered = false
        }
        super.onPause()
    }

    override fun onDestroy() {
        if (::pointPreview.isInitialized) getSharedPreferences("screen_points", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(pointPrefsListener)
        super.onDestroy()
    }
}
