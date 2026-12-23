package com.plutana.phone67

import android.app.Activity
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
import java.io.File
import java.io.FileOutputStream

class MainActivity : Activity() {
    private val captureRequest = 701
    private val modelRequest = 702
    private val settingsBackupCreateRequest = 703
    private val settingsBackupRestoreRequest = 704
    private lateinit var status: TextView
    private lateinit var statusDetail: TextView
    private lateinit var modelStatus: TextView
    private lateinit var pointPreview: ScreenPointPreviewView
    private lateinit var root: LinearLayout
    private var statusReceiverRegistered = false
    private val tabPages = linkedMapOf<String, LinearLayout>()
    private val tabButtons = linkedMapOf<String, TextView>()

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
        // Clear the legacy biometric gate preference. Android's service toggle and the user's HOLD action authorize movement.
        getSharedPreferences("movement_security", MODE_PRIVATE).edit().clear().apply()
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
        root.addView(header)

        val tabBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(14)) }
        val pages = linkedMapOf<String, LinearLayout>()
        listOf("VIS", "AIM", "MOUSE", "DRAW", "MORE").forEach { tab ->
            val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            pages[tab] = page
            tabPages[tab] = page
        }
        val tabScroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tabBar) }
        pages.keys.forEach { tab ->
            val button = TextView(this).apply {
                text = tab; gravity = Gravity.CENTER; textSize = 11f; typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(17), dp(12), dp(17), dp(12))
                setOnClickListener { selectTab(tab) }
            }
            tabButtons[tab] = button
            tabBar.addView(button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)).apply { rightMargin = dp(6) })
        }
        root.addView(tabScroll)
        pages.forEach { (tab, page) -> page.visibility = if (tab == "VIS") View.VISIBLE else View.GONE; root.addView(page) }
        selectTab("VIS")

        addCard(tabPages.getValue("VIS")) {
            addHeading(this, "Screen detection", "Capture is analyzed on this device. Nothing is uploaded.")
            status = TextView(this@MainActivity).apply {
                text = "Ready to start"
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(238, 238, 238))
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

        addCard(tabPages.getValue("MORE")) {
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

        addCard(tabPages.getValue("MORE")) {
            addHeading(this, "Android permissions", "Only the permissions needed for local screen detection and your manually held drag are requested.")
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
            addActionButton(this, "Open Accessibility settings", false) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        addCard(tabPages.getValue("VIS")) {
            addHeading(this, "Live screen points", "Square 320 × 320 preview with a circular guide. Purple is the saved drag start; green follows the live target.")
            pointPreview = ScreenPointPreviewView(this@MainActivity)
            getSharedPreferences("screen_points", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(pointPrefsListener)
            val previewSize = minOf(dp(320), resources.displayMetrics.widthPixels - dp(72)).coerceAtLeast(dp(220))
            pointPreview.contentDescription = "320 by 320 square screen-point preview with circular guide; drag the purple start marker"
            val frame = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(10)) }
            frame.addView(pointPreview, LinearLayout.LayoutParams(previewSize, previewSize))
            addView(frame)
            addView(TextView(this@MainActivity).apply {
                text = "Drag the purple point to set the starting touch location. The green point follows the selected AIM target point. The markers are guides, not a camera view."
                textSize = 12f
                setTextColor(Color.rgb(160, 160, 160))
            })
        }

        addCard(tabPages.getValue("VIS")) {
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
                getSharedPreferences("models", MODE_PRIVATE).edit().remove("selected_tflite").remove("selected_name").putString("selected_detector", "pose").apply()
                refreshModelStatus()
            }
        }

        addCard(tabPages.getValue("VIS")) {
            addHeading(this, "Detection display", "Choose which live detection layers appear over the captured screen.")
            val visOptions = listOf(
                "DETECTION BOXES" to ("show_boxes" to false),
                "SKELETON LINES" to ("show_skeleton" to true),
                "POSE MESH" to ("show_mesh" to false),
                "JOINT DOTS" to ("draw_show_joints" to true),
                "PERSON IDS" to ("draw_show_names" to true),
                "CONFIDENCE" to ("show_confidence" to false),
                "DETECTED COUNT" to ("show_detection_count" to true),
                "MODULE LOADED" to ("show_module_status" to true)
            )
            visOptions.chunked(2).forEach { pair ->
                val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                pair.forEachIndexed { index, option ->
                    row.addView(createMiniToggle(option.first, option.second.first, option.second.second),
                        LinearLayout.LayoutParams(0, dp(43), 1f).apply { if (index == 0) rightMargin = dp(5) else leftMargin = dp(5) })
                }
                if (pair.size == 1) row.addView(View(this@MainActivity), LinearLayout.LayoutParams(0, dp(43), 1f))
                addView(row)
            }
            addView(TextView(this@MainActivity).apply {
                text = "The mesh is a lightweight 2D surface guide derived from the detected pose landmarks. It adds no model inference and does not replace the AI model."
                textSize = 11f; setTextColor(Color.rgb(145,145,145)); setPadding(0,dp(9),0,0)
            })
        }

        addCard(tabPages.getValue("AIM")) {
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
                            val mouseInput = event.isFromSource(android.view.InputDevice.SOURCE_MOUSE)
                            val mousePrefs = getSharedPreferences("screen_points", MODE_PRIVATE)
                            if (mouseInput && !mousePrefs.getBoolean("mouse_hold_enabled", true)) return@setOnTouchListener false
                            // Physical mouse aiming is RMB-only; let left-clicks reach the UI normally.
                            if (mouseInput && (event.buttonState and MotionEvent.BUTTON_SECONDARY) == 0) return@setOnTouchListener false
                            val accessibility = GestureAccessibilityService.instance
                            if (!isGestureServiceEnabled() || accessibility == null) {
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
                        MotionEvent.ACTION_BUTTON_PRESS -> {
                            if (event.actionButton == MotionEvent.BUTTON_SECONDARY &&
                                getSharedPreferences("screen_points", MODE_PRIVATE).getBoolean("mouse_hold_enabled", true)) {
                                val accessibility = GestureAccessibilityService.instance
                                if (!isGestureServiceEnabled() || accessibility == null) {
                                    showStatus("Touch permission needed", "Enable 67_phone drag control in Android Accessibility settings.")
                                } else {
                                    val prefs = getSharedPreferences("screen_points", MODE_PRIVATE)
                                    if (prefs.getBoolean("move_valid", false)) {
                                        val metrics = DisplayMetrics()
                                        @Suppress("DEPRECATION")
                                        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
                                        accessibility.startDrag(
                                            prefs.getFloat("drag_x", .5f) * metrics.widthPixels,
                                            prefs.getFloat("drag_y", .5f) * metrics.heightPixels,
                                            prefs.getFloat("move_x", .5f) * metrics.widthPixels,
                                            prefs.getFloat("move_y", .5f) * metrics.heightPixels
                                        )
                                        showStatus("RMB aim active", "Release the right mouse button to stop.")
                                    }
                                }
                            }
                            true
                        }
                        MotionEvent.ACTION_BUTTON_RELEASE -> {
                            if (event.actionButton == MotionEvent.BUTTON_SECONDARY) {
                                GestureAccessibilityService.instance?.stopDrag()
                                view.isPressed = false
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

        addCard(tabPages.getValue("AIM")) {
            addHeading(this, "Aim point", "Choose the screen point followed by MOVE. Settings are saved automatically.")
            addView(createCycleSetting("TARGET", "aim_point", intArrayOf(0,1,2,3), arrayOf("Head + upper chest","Head center","Upper chest","Torso center")), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)))
            addView(createCycleSetting("RESPONSE", "aim_response", intArrayOf(0,1,2,3), arrayOf("Smooth / slow","Balanced","Fast","Maximum / direct")), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)).apply { topMargin = dp(7) })
            addView(TextView(this@MainActivity).apply {
                text = "Faster response reduces delay but may show more detection jitter. These anchor choices apply to MoveNet person tracking. YOLO Enemy mode follows its detected upper-box target."
                textSize = 11f; setTextColor(Color.rgb(145,145,145)); setPadding(0,dp(9),0,0)
            })
        }

        addCard(tabPages.getValue("MORE")) {
            addHeading(this, "Touch + controller", "Use both at the same time — touchscreen and physical gamepad stay independent.")
            addView(TextView(this@MainActivity).apply {
                text = "You can tap, swipe, and use the phone touchscreen while using your Xbox, PS5 DualSense, or PS4 DualShock controller. Controller sticks, triggers, bumpers, D-pad, and face buttons pass directly through Android to games that support gamepads; 67_phone does not capture or remap them. Screen detection also runs independently. The separate HOLD feature injects a touchscreen drag only while you physically hold that app button; Android may cancel an existing touch gesture when an accessibility-injected drag starts. Connect the controller through Android Bluetooth or USB settings, then enable gamepad support in your game if needed."
                textSize = 12f
                setTextColor(Color.rgb(160, 160, 160))
                setPadding(0, dp(4), 0, 0)
            })
        }

        addCard(tabPages.getValue("MOUSE")) {
            addHeading(this, "Physical mouse", "Use a USB or Bluetooth mouse with the phone.")
            addView(TextView(this@MainActivity).apply {
                text = "Move the cursor over the VIS preview and click-drag to position the purple DRAG point. Android continues to send normal mouse movement and clicks to games. To make 67_phone perform its drag, point at the floating HOLD control and keep the selected mouse button pressed; release to stop. Android may cancel another touch stream while an injected drag is active."
                textSize = 12f; setTextColor(Color.rgb(165,165,165))
            })
            val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0,dp(10),0,0) }
            row.addView(createMiniToggle("MOUSE HOLD","mouse_hold_enabled",true),LinearLayout.LayoutParams(0,dp(44),1f).apply { rightMargin=dp(5) })
            row.addView(createMiniToggle("MOUSE PREVIEW","mouse_preview_enabled",true),LinearLayout.LayoutParams(0,dp(44),1f).apply { leftMargin=dp(5) })
            addView(row)
            addView(createMiniToggle("MOVE HOLD BUBBLE","move_hold_button",false),LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,dp(42)).apply { topMargin=dp(7) })
            addView(TextView(this@MainActivity).apply {
                text = "The app does not take over the hardware cursor globally or intercept clicks inside other apps. Mouse HOLD works on the 67_phone floating HOLD control."
                textSize=11f;setTextColor(Color.rgb(135,135,135));setPadding(0,dp(10),0,0)
            })
        }

        addCard(tabPages.getValue("DRAW")) {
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
            addView(TextView(this@MainActivity).apply { text="DRAW CUSTOMIZATION"; textSize=12f; typeface=Typeface.DEFAULT_BOLD; setTextColor(Color.rgb(225,225,225)); setPadding(0,dp(14),0,dp(5)) })
            val drawRow = LinearLayout(this@MainActivity).apply { orientation=LinearLayout.HORIZONTAL }
            drawRow.addView(createCycleSetting("BONE COLOR","draw_color",intArrayOf(0,1,2,3),arrayOf("White","Purple","Mint","Red")),LinearLayout.LayoutParams(0,dp(48),1f).apply { rightMargin=dp(5) })
            drawRow.addView(createCycleSetting("THICKNESS","draw_thickness",intArrayOf(1,2,3,4),arrayOf("Thin","Normal","Bold","Heavy")),LinearLayout.LayoutParams(0,dp(48),1f).apply { leftMargin=dp(5) })
            addView(drawRow)
            addActionButton(this, "Open custom color picker", false) { showDrawColorPicker() }
            addActionButton(this, "Reset to preset color", false) {
                getSharedPreferences("screen_points", MODE_PRIVATE).edit().remove("draw_color_custom").apply()
                sendBroadcast(Intent(DetectionService.ACTION_REFRESH_OVERLAY).setPackage(packageName))
            }
            val drawRow2=LinearLayout(this@MainActivity).apply { orientation=LinearLayout.HORIZONTAL;setPadding(0,dp(7),0,0) }
            drawRow2.addView(createMiniToggle("JOINT DOTS","draw_show_joints",true),LinearLayout.LayoutParams(0,dp(42),1f).apply { rightMargin=dp(5) })
            drawRow2.addView(createMiniToggle("PERSON LABELS","draw_show_names",true),LinearLayout.LayoutParams(0,dp(42),1f).apply { leftMargin=dp(5) })
            addView(drawRow2)
        }

        addCard(tabPages.getValue("MORE")) {
            addHeading(this, "Saved layout & settings", "Choose a JSON backup file in Downloads or another folder. Changes update it automatically. After reinstall, select the file again if Android backup did not restore your settings.")
            addActionButton(this, "Choose / create backup file", true) {
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, "67_phone_settings.json")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }
                startActivityForResult(intent, settingsBackupCreateRequest)
            }
            addActionButton(this, "Restore from existing backup file", false) {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }
                startActivityForResult(intent, settingsBackupRestoreRequest)
            }
            addActionButton(this, "Save backup now", false) {
                val saved = SettingsBackup.save(this@MainActivity)
                showStatus(if (saved) "Settings backup saved" else "Choose a backup file first", if (saved) "Your current layout and preferences were written to the selected file." else "Tap Choose / create backup file and select Downloads to set up automatic saving.")
            }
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

    private fun selectTab(tab: String) {
        tabPages.forEach { (name,page) -> page.visibility = if (name==tab) View.VISIBLE else View.GONE }
        tabButtons.forEach { (name,button) ->
            val selected=name==tab
            button.setTextColor(if(selected) Color.WHITE else Color.rgb(145,145,145))
            button.background=rounded(if(selected) Color.rgb(73,42,105) else Color.rgb(24,24,24),dp(14))
        }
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
            setTextColor(Color.rgb(238, 238, 238))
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
        val defaults = mapOf("hold_size_dp" to 64, "hold_opacity" to 78, "hold_color" to 0, "aim_point" to 0, "aim_response" to 2, "draw_color" to 0, "draw_thickness" to 1)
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
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle(label)
                    .setItems(labels) { _, which ->
                        prefs.edit().putInt(key, values[which]).apply()
                        render(this)
                        sendBroadcast(Intent(DetectionService.ACTION_REFRESH_OVERLAY).setPackage(packageName))
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
    }

    private fun showDrawColorPicker() {
        val prefs = getSharedPreferences("screen_points", MODE_PRIVATE)
        val initial = prefs.getInt("draw_color_custom", Color.rgb(183, 112, 255))
        val rgb = intArrayOf(Color.red(initial), Color.green(initial), Color.blue(initial))
        val labels = arrayOf("RED", "GREEN", "BLUE")
        val preview = View(this).apply { background = rounded(Color.rgb(rgb[0], rgb[1], rgb[2]), dp(14)) }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(8))
            addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { bottomMargin = dp(12) })
        }
        labels.forEachIndexed { channel, name ->
            panel.addView(TextView(this).apply {
                text = "$name  ·  ${rgb[channel]}"
                textSize = 11f
                setTextColor(Color.rgb(210, 210, 210))
                setPadding(0, dp(5), 0, dp(2))
                tag = "color_label_$channel"
            })
            panel.addView(android.widget.SeekBar(this).apply {
                max = 255
                progress = rgb[channel]
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: android.widget.SeekBar?, value: Int, fromUser: Boolean) {
                        rgb[channel] = value
                        preview.background = rounded(Color.rgb(rgb[0], rgb[1], rgb[2]), dp(14))
                        panel.findViewWithTag<TextView>("color_label_$channel")?.text = "$name  ·  $value"
                    }
                    override fun onStartTrackingTouch(bar: android.widget.SeekBar?) {}
                    override fun onStopTrackingTouch(bar: android.widget.SeekBar?) {}
                })
            })
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Custom skeleton color")
            .setView(panel)
            .setPositiveButton("Apply") { _, _ ->
                prefs.edit().putInt("draw_color_custom", Color.rgb(rgb[0], rgb[1], rgb[2])).apply()
                sendBroadcast(Intent(DetectionService.ACTION_REFRESH_OVERLAY).setPackage(packageName))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun isGestureServiceEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val expected = ComponentName(this, GestureAccessibilityService::class.java).flattenToString()
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private fun refreshGestureStatus() {
        if (!::root.isInitialized) return
        val view = root.findViewWithTag<TextView>("gesture_service_status") ?: return
        val connected = GestureAccessibilityService.instance != null && isGestureServiceEnabled()
        view.text = if (connected) {
            "● Drag service connected — Android has enabled the user-approved gesture-only service."
        } else {
            "○ Android Accessibility permission is off. Enable 67_phone drag control in Settings; this app cannot grant it automatically."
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
        val yoloPath = prefs.getString("selected_yolo_tflite", null)
        val yoloFile = yoloPath?.let { File(it) }?.takeIf { it.isFile && it.length() > 0L }
        val poseStatus = if (name == null) {
            "Pose: built-in MoveNet MultiPose Lightning"
        } else if (path != null) {
            "Pose candidate: $name (validated when detection starts)"
        } else {
            when (name.substringAfterLast('.', "").lowercase()) {
                "pt" -> "Pose: built-in MoveNet. Imported $name is stored only; a PyTorch checkpoint cannot run directly in the TFLite engine."
                "pth" -> "Pose: built-in MoveNet. Imported $name is stored only; it needs its exact architecture and an Android export."
                else -> "Pose: built-in MoveNet. $name is stored only; a matching runtime adapter is required."
            }
        }
        modelStatus.text = if (yoloFile != null) {
            "$poseStatus\nEnemy target: ${yoloFile.name} (YOLO TFLite selected)"
        } else {
            "$poseStatus\nEnemy target: not selected — install PHI AI V3 from Module Center if you want Enemy detection."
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
                "pt" -> showStatus("PyTorch file imported", "Saved locally only; this file is not running in the TFLite engine. For your Enemy class, open Module Center and install PHI AI V3 · Enemy Detector (TFLite), then restart detection.")
                "pth" -> showStatus("PyTorch weights imported", "Saved locally only; this file is not running. For your Enemy class, open Module Center and install PHI AI V3 · Enemy Detector (TFLite), then restart detection.")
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
        if (requestCode == settingsBackupCreateRequest && resultCode == RESULT_OK && data?.data != null) {
            val saved = SettingsBackup.attachBackupUri(this, data.data!!, data.flags)
            showStatus(if (saved) "Settings backup connected" else "Could not save settings backup", if (saved) "This file will update automatically when your layout or settings change." else "The selected location did not allow a persistent read/write grant.")
            return
        }
        if (requestCode == settingsBackupRestoreRequest && resultCode == RESULT_OK && data?.data != null) {
            val restored = SettingsBackup.restoreFromUri(this, data.data!!, data.flags)
            if (restored) {
                showStatus("Settings restored", "The selected layout and preferences were applied. Refreshing the screen.")
                recreate()
            } else {
                showStatus("Could not restore settings", "Choose a valid 67_phone_settings.json backup file.")
            }
            return
        }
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
