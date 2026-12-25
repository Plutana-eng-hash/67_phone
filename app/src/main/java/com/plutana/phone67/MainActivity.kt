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
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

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
    private var globalMouseStatus: TextView? = null
    private var mouseTestIndicator: TextView? = null
    private var mouseTestReceiverRegistered = false
    private val mouseTestReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val held = intent?.getBooleanExtra(DetectionService.EXTRA_MOUSE_HELD, false) ?: false
            mouseTestIndicator?.apply {
                text = "●  mouse test"
                setTextColor(if (held) Color.rgb(83, 238, 177) else Color.rgb(255, 85, 85))
            }
        }
    }
    private var showingFullDebugLog = false
    private val tabPages = linkedMapOf<String, LinearLayout>()
    private val tabButtons = linkedMapOf<String, TextView>()
    private var pageTitle: TextView? = null
    private var pageSubtitle: TextView? = null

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
        // Clear the legacy biometric gate preference; mouse guidance is explicitly user-controlled.
        getSharedPreferences("movement_security", MODE_PRIVATE).edit().clear().apply()
        DebugLog.info("MainActivity created")
        window.statusBarColor = Color.rgb(0, 0, 0)
        window.navigationBarColor = Color.rgb(0, 0, 0)
        applyImmersiveNavigationBar()

        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(6)); background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.rgb(7, 7, 9), Color.rgb(15, 13, 19))) }
        // Rebuilt shell: brand header, page title, scrollable page content, fixed bottom navigation.
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(3), dp(5), dp(3), dp(12)) }
        val brandColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brandColumn.addView(TextView(this).apply { text = "67_phone"; textSize = 25f; setTextColor(Color.WHITE); typeface = Typeface.create("sans-serif", Typeface.BOLD) })
        brandColumn.addView(TextView(this).apply { text = "VISION  /  TRACKING  /  CONTROL"; textSize = 9f; letterSpacing = .16f; setTextColor(Color.rgb(143, 132, 158)) })
        header.addView(brandColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(this).apply { text = "67"; gravity = Gravity.CENTER; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); background = GradientDrawable().apply { cornerRadius = dp(15).toFloat(); setColor(Color.rgb(77, 43, 112)); setStroke(dp(1), Color.rgb(130, 91, 170)) } }, LinearLayout.LayoutParams(dp(42), dp(42)))
        root.addView(header)
        pageTitle = TextView(this).apply { text = "Dashboard"; textSize = 24f; typeface = Typeface.create("sans-serif", Typeface.BOLD); setTextColor(Color.rgb(247, 244, 250)); setPadding(dp(2), dp(2), dp(2), 0) }
        pageSubtitle = TextView(this).apply { text = "Your live detection workspace"; textSize = 12f; setTextColor(Color.rgb(151, 143, 160)); setPadding(dp(2), dp(2), dp(2), dp(12)) }
        root.addView(pageTitle); root.addView(pageSubtitle)
        val pages = linkedMapOf<String, LinearLayout>()
        listOf("HOME", "DETECT", "CONTROL", "STYLE", "MORE").forEach { tab -> val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(1), dp(4), dp(1), dp(18)) }; pages[tab] = page; tabPages[tab] = page }
        val contentFrame = FrameLayout(this)
        pages.forEach { (tab, page) -> page.visibility = if (tab == "HOME") View.VISIBLE else View.GONE; contentFrame.addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        val contentScroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false; setPadding(0, 0, 0, dp(8)); overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS; addView(contentFrame) }
        root.addView(contentScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val tabBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(dp(3), dp(7), dp(3), dp(4)); background = GradientDrawable().apply { cornerRadius = dp(21).toFloat(); setColor(Color.rgb(19, 18, 23)); setStroke(dp(1), Color.rgb(43, 39, 49)) } }
        val navItems = listOf("HOME" to "⌂", "DETECT" to "◎", "CONTROL" to "⌖", "STYLE" to "✧", "MORE" to "•••")
        navItems.forEach { (tab, glyph) -> val button = TextView(this).apply { text = glyph + "\n" + tab; gravity = Gravity.CENTER; textSize = 9f; letterSpacing = .025f; typeface = Typeface.DEFAULT_BOLD; setPadding(dp(2), dp(5), dp(2), dp(5)); minHeight = dp(54); setOnClickListener { selectTab(tab) } }; tabButtons[tab] = button; tabBar.addView(button, LinearLayout.LayoutParams(0, dp(58), 1f).apply { leftMargin = dp(2); rightMargin = dp(2) }) }
        root.addView(tabBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(7) })
        selectTab("HOME")

        addCard(tabPages.getValue("HOME")) {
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
                stopService(Intent(this@MainActivity, DetectionService::class.java))
                showStatus("Detection stopped", "Screen capture has been stopped.")
            }
        }

        addCard(tabPages.getValue("HOME")) {
            addHeading(this, "Quick launch", "Jump straight to the tools you use most.")
            val shortcuts = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            listOf(Triple("MODELS", "DETECT", Color.rgb(65, 48, 89)), Triple("AIM", "CONTROL", Color.rgb(48, 68, 62)), Triple("OVERLAY", "STYLE", Color.rgb(65, 55, 43))).forEach { item ->
                val shortcut = TextView(this@MainActivity).apply { text = item.first; gravity = Gravity.CENTER; textSize = 10f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); background = rounded(item.third, dp(13)); setOnClickListener { selectTab(item.second) } }
                shortcuts.addView(shortcut, LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(3); rightMargin = dp(3) })
            }
            addView(shortcuts)
        }
        addCard(tabPages.getValue("MORE")) {
            addHeading(this, "Main errors & module diagnostics", "Shows all recorded events, not just errors: active module names, model changes, downloads, validation, runtime status, warnings, and full failures.")
            val terminal = TextView(this@MainActivity).apply {
                tag = "debug_terminal"
                text = DebugLog.readErrors()
                textSize = 10f
                typeface = Typeface.MONOSPACE
                setTextColor(Color.rgb(235, 205, 205))
                setPadding(dp(12), dp(12), dp(12), dp(12))
                background = rounded(Color.rgb(7, 7, 7), dp(14))
                maxHeight = dp(190)
                setTextIsSelectable(true)
            }
            addView(terminal)
            addActionButton(this, "COPY MAIN LOG", true) {
                val report = DebugLog.readErrors()
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("67_phone error report", report))
                showStatus("Errors copied", "Paste the copied report into chat.")
            }
            addActionButton(this, "REFRESH LOG", false) { refreshDebugOutput() }
            addActionButton(this, "TOGGLE RAW LOG VIEW", false) {
                showingFullDebugLog = !showingFullDebugLog
                terminal.text = if (showingFullDebugLog) DebugLog.readErrors() else DebugLog.read().takeLast(24000)
            }
            addActionButton(this, "CLEAR LOG", false) {
                DebugLog.clear()
                DebugLog.info("Log cleared by user")
                showingFullDebugLog = false
                refreshDebugOutput()
            }
        }

        addCard(tabPages.getValue("CONTROL")) {
            addHeading(this, "Global mouse RMB detection", "Optional Android Accessibility service for detecting a right-button hold anywhere, including over another app.")
            addView(TextView(this@MainActivity).apply {
                text = "When enabled on Android 14 or newer, Android routes physical mouse events to 67_phone globally. This lets the app detect RMB press and release even when a game is in front. IMPORTANT: Android does not forward those captured mouse events to the game while this service is listening, so the game's mouse controls may stop responding. This service requests only SOURCE_MOUSE events. It does not read window text/content, watch touchscreen input, inject clicks, move the cursor, or control phone settings. Turn the service off in Android Accessibility settings to restore normal mouse delivery."
                textSize = 13f
                setTextColor(Color.rgb(180, 180, 180))
                setPadding(dp(12), dp(12), dp(12), dp(12))
                background = rounded(Color.rgb(29, 29, 29), dp(14))
            })
            globalMouseStatus = TextView(this@MainActivity).apply {
                textSize = 12f
                setTextColor(Color.rgb(185, 185, 185))
                setPadding(0, dp(10), 0, dp(8))
                text = globalMouseServiceStatus()
            }
            addView(globalMouseStatus)
            addActionButton(this, "Open Accessibility settings", true) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            addActionButton(this, "Open Android overlay permission", false) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        }

        addCard(tabPages.getValue("HOME")) {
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

        addCard(tabPages.getValue("DETECT")) {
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

        addCard(tabPages.getValue("STYLE")) {
            addHeading(this, "Detection display", "Choose which live detection layers appear over the captured screen.")
            val visOptions = listOf(
                "DETECTION BOXES" to ("show_boxes" to false),
                "SKELETON LINES" to ("show_skeleton" to true),
                "POSE MESH" to ("show_mesh" to false),
                "JOINT DOTS" to ("draw_show_joints" to true),
                "PERSON LABELS" to ("draw_show_names" to true),
                "CONFIDENCE" to ("show_confidence" to false),
                "DETECTED COUNT" to ("show_detection_count" to true),
                "MODULE NAME" to ("show_module_status" to true),
                "JOINT ANNOTATIONS" to ("show_joint_labels" to false)
            )
            visOptions.chunked(2).forEach { pair ->
                val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                pair.forEachIndexed { index, option ->
                    row.addView(createMiniToggle(option.first, option.second.first, option.second.second),
                        LinearLayout.LayoutParams(0, dp(48), 1f).apply { if (index == 0) rightMargin = dp(5) else leftMargin = dp(5) })
                }
                if (pair.size == 1) row.addView(View(this@MainActivity), LinearLayout.LayoutParams(0, dp(48), 1f))
                addView(row)
            }
            addView(TextView(this@MainActivity).apply {
                text = "The mesh is a lightweight 2D surface guide derived from the detected pose landmarks. It adds no model inference and does not replace the AI model."
                textSize = 11f; setTextColor(Color.rgb(145,145,145)); setPadding(0,dp(9),0,0)
            })
        }

        addCard(tabPages.getValue("CONTROL")) {
            addHeading(this, "Mouse aim control", "The floating MOUSE button enables target guidance while held. It does not swipe, tap, or drag the phone screen.")
            val hold = Button(this@MainActivity).apply {
                text = "MOUSE AIM  ·  hold to enable"
                isAllCaps = false
                textSize = 15f
                setTextColor(Color.WHITE)
                background = rounded(Color.rgb(76, 42, 112), dp(18))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(58)).apply { topMargin = dp(8) }
                setOnTouchListener { view, event ->
                    val prefs = getSharedPreferences("screen_points", MODE_PRIVATE)
                    val mouseSource = event.isFromSource(android.view.InputDevice.SOURCE_MOUSE)
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            val fingerPress = event.isFromSource(android.view.InputDevice.SOURCE_TOUCHSCREEN)
                            val mousePress = mouseSource && (
                                event.buttonState and MotionEvent.BUTTON_PRIMARY != 0 ||
                                event.buttonState and MotionEvent.BUTTON_SECONDARY != 0
                            )
                            if (!fingerPress && !mousePress) return@setOnTouchListener false
                            if (!prefs.getBoolean("mouse_hold_enabled", true)) {
                                DebugLog.warn("AIM button press ignored: MOUSE HOLD is disabled")
                                return@setOnTouchListener false
                            }
                            prefs.edit().putBoolean("mouse_assist_active", true).apply()
                            view.isPressed = true
                            view.alpha = 0.82f
                            view.background = rounded(Color.rgb(28, 116, 78), dp(18))
                            DebugLog.info("AIM page button DOWN; source=${event.source}, pointer=${event.getPointerId(0)}")
                            showStatus("Mouse aim guidance active", "Button held. The detected target is shown as a visual guide.")
                            true
                        }
                        MotionEvent.ACTION_BUTTON_PRESS -> {
                            if (mouseSource && event.actionButton == MotionEvent.BUTTON_SECONDARY &&
                                prefs.getBoolean("mouse_hold_enabled", true)) {
                                prefs.edit().putBoolean("mouse_assist_active", true).apply()
                                view.isPressed = true
                                view.alpha = 0.82f
                                view.background = rounded(Color.rgb(28, 116, 78), dp(18))
                                DebugLog.info("AIM page RMB pressed")
                            }
                            true
                        }
                        MotionEvent.ACTION_BUTTON_RELEASE -> {
                            if (mouseSource && event.actionButton == MotionEvent.BUTTON_SECONDARY) {
                                prefs.edit().putBoolean("mouse_assist_active", false).apply()
                                view.isPressed = false
                                view.alpha = 1f
                                view.background = rounded(Color.rgb(76, 42, 112), dp(18))
                                DebugLog.info("AIM page RMB released")
                            }
                            true
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            prefs.edit().putBoolean("mouse_assist_active", false).apply()
                            view.isPressed = false
                            view.alpha = 1f
                            view.background = rounded(Color.rgb(76, 42, 112), dp(18))
                            DebugLog.info("AIM page button UP/CANCEL")
                            true
                        }
                        else -> true
                    }
                }
            }
            addView(hold)
        }

        addCard(tabPages.getValue("CONTROL")) {
            addHeading(this, "Aim point", "Choose the screen point followed by MOVE. Settings are saved automatically.")
            addView(createCycleSetting("TARGET", "aim_point", intArrayOf(0,1,2,3), arrayOf("Head + upper chest","Head center","Upper chest","Torso center")), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)))
            addView(createCycleSetting("RESPONSE", "aim_response", intArrayOf(0,1,2,3), arrayOf("Smooth / slow","Balanced","Fast","Maximum / direct")), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)).apply { topMargin = dp(7) })
            addView(TextView(this@MainActivity).apply {
                text = "Faster response reduces delay but may show more detection jitter. These anchor choices apply to MoveNet person tracking. YOLO Enemy mode follows its detected upper-box target."
                textSize = 11f; setTextColor(Color.rgb(145,145,145)); setPadding(0,dp(9),0,0)
            })
        }

        addCard(tabPages.getValue("CONTROL")) {
            addHeading(this, "Touch + controller", "Use both at the same time — touchscreen and physical gamepad stay independent.")
            addView(TextView(this@MainActivity).apply {
                text = "You can tap, swipe, and use the phone touchscreen while using your Xbox, PS5 DualSense, or PS4 DualShock controller. Controller sticks, triggers, bumpers, D-pad, and face buttons pass directly through Android to games that support gamepads; 67_phone does not capture or remap them. Screen detection also runs independently. The floating MOUSE control only enables target guidance; 67_phone does not inject touchscreen gestures or move the hardware cursor globally. Connect the controller through Android Bluetooth or USB settings, then enable gamepad support in your game if needed."
                textSize = 12f
                setTextColor(Color.rgb(160, 160, 160))
                setPadding(0, dp(4), 0, 0)
            })
        }

        addCard(tabPages.getValue("CONTROL")) {
            addHeading(this, "Physical mouse", "Use a USB or Bluetooth mouse with the phone.")
            addView(TextView(this@MainActivity).apply {
                text = "With GLOBAL MOUSE AIM enabled, 67_phone tracks your real USB/Bluetooth cursor anywhere and draws a live crosshair. Hold physical RMB to turn it green and activate aim; release RMB to stop. Android routes captured mouse events to Accessibility instead of the foreground game, so the game will not receive mouse movement or clicks while this mode is on. Turn it OFF to restore normal game mouse input; then mouse input is only available to controls inside 67_phone."
                textSize = 12f; setTextColor(Color.rgb(165,165,165))
            })
            val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0,dp(10),0,0) }
            row.addView(createMiniToggle("MOUSE HOLD","mouse_hold_enabled",true),LinearLayout.LayoutParams(0,dp(48),1f).apply { rightMargin=dp(5) })
            row.addView(createMiniToggle("MOUSE PREVIEW","mouse_preview_enabled",true),LinearLayout.LayoutParams(0,dp(48),1f).apply { leftMargin=dp(5) })
            addView(row)
            mouseTestIndicator = TextView(this@MainActivity).apply {
                text = "●  MOUSE TEST · RELEASED"
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(255, 85, 85))
                setPadding(dp(12), dp(12), dp(12), dp(12))
                background = rounded(Color.rgb(28, 28, 28), dp(12))
            }
            addView(mouseTestIndicator, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply { topMargin = dp(8) })
            addView(createMiniToggle("SHOW MOUSE → TARGET LINE", "mouse_line_enabled", true),LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,dp(48)).apply { topMargin=dp(7) })
            addView(createMiniToggle("MOVE HOLD BUBBLE","move_hold_button",false),LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,dp(48)).apply { topMargin=dp(7) })
            addView(createMiniToggle("GLOBAL MOUSE AIM · CAPTURES GAME INPUT","global_rmb_capture",false),LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,dp(48)).apply { topMargin=dp(7) })
            addView(TextView(this@MainActivity).apply {
                text = "Enable this only when you want 67_phone to own the physical mouse and show the live crosshair/RMB aim state over other apps. Turn it OFF whenever you need the game to receive the mouse normally. The app never injects touchscreen gestures or moves the system cursor."
                textSize=11f;setTextColor(Color.rgb(165,145,185));setPadding(0,dp(10),0,0)
            })
        }

        addCard(tabPages.getValue("STYLE")) {
            addHeading(this, "Overlay controls & style", "Choose exactly what is drawn over other apps. FPS is shown in the small overlay HUD.")
            val rowOne = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            rowOne.addView(createMiniToggle("PERSON BOXES", "show_boxes", false), LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(6) })
            rowOne.addView(createMiniToggle("SKELETON", "show_skeleton", true), LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(6) })
            addView(rowOne)
            val rowTwo = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, 0) }
            rowTwo.addView(createMiniToggle("POINT MARKERS", "show_markers", true), LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(6) })
            rowTwo.addView(createMiniToggle("FLOATING HOLD", "show_hold", true), LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(6) })
            addView(rowTwo)
            val detectionTuneRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, 0) }
            detectionTuneRow.addView(createMiniToggle("POSE MESH", "show_mesh", false), LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(5) })
            detectionTuneRow.addView(createMiniToggle("CONFIDENCE %", "show_confidence", false), LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(5) })
            addView(detectionTuneRow)
            val annotationRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(7), 0, 0) }
            annotationRow.addView(createMiniToggle("BOX CORNERS", "show_box_corners", true), LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(5) })
            annotationRow.addView(createMiniToggle("BOX FILL", "show_box_fill", false), LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(5) })
            addView(annotationRow)
            val targetRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(7), 0, 0) }
            targetRow.addView(createMiniToggle("TARGET RETICLE", "show_target_marker", true), LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(5) })
            targetRow.addView(createMiniToggle("LABEL BACKGROUND", "show_label_background", true), LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(5) })
            addView(targetRow)
            val nameRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(7), 0, 0) }
            nameRow.addView(createMiniToggle("ENEMY / PERSON NAMES", "draw_show_names", true), LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(5) })
            nameRow.addView(createMiniToggle("TRACK IDS", "show_track_id", true), LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(5) })
            addView(nameRow)
            addView(createMiniToggle("SHOW DETECTED CLASS NAME", "show_enemy_class", true), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(7) })
            addView(createMiniToggle("JOINT NAME ANNOTATIONS", "show_joint_labels", false), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(7) })
            val predictionRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(7), 0, 0) }
            predictionRow.addView(createNumberSetting("PREDICTION MIN", "prediction_confidence_percent", 10, 95, 25, "%"), LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(5) })
            predictionRow.addView(createNumberSetting("MESH JOINT MIN", "mesh_confidence_percent", 10, 95, 28, "%"), LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(5) })
            addView(predictionRow)
            addView(createNumberSetting("DETECTION BOX SIZE", "detection_box_scale_percent", 50, 180, 100, "%"), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(7) })
            val labelRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, 0) }
            labelRow.addView(createMiniToggle("DRAG LABEL", "show_drag_label", true), LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(6) })
            labelRow.addView(createMiniToggle("MOVE LABEL", "show_move_label", true), LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(6) })
            addView(labelRow)
            val trackingRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, 0) }
            trackingRow.addView(createMiniToggle("TRACK PERSON", "track_person", true), LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(6) })
            trackingRow.addView(createMiniToggle("FPS HUD", "show_fps", true), LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(6) })
            addView(trackingRow)
            addView(TextView(this@MainActivity).apply {
                text = "HOLD button appearance"
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(225, 225, 225))
                setPadding(0, dp(14), 0, dp(5))
            })
            val styleRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            styleRow.addView(createNumberSetting("SIZE", "hold_size_dp", 48, 160, 64, " dp"), LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(5) })
            styleRow.addView(createNumberSetting("OPACITY", "hold_opacity", 0, 100, 78, "%"), LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(5); rightMargin = dp(5) })
            styleRow.addView(createCycleSetting("COLOR", "hold_color", intArrayOf(0, 1, 2, 3), arrayOf("Violet", "Blue", "Mint", "Dark")), LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(5) })
            addView(styleRow)
            addView(TextView(this@MainActivity).apply { text="DRAW CUSTOMIZATION"; textSize=12f; typeface=Typeface.DEFAULT_BOLD; setTextColor(Color.rgb(225,225,225)); setPadding(0,dp(14),0,dp(5)) })
            val drawRow = LinearLayout(this@MainActivity).apply { orientation=LinearLayout.HORIZONTAL }
            drawRow.addView(createCycleSetting("BONE COLOR","draw_color",intArrayOf(0,1,2,3),arrayOf("White","Purple","Mint","Red")),LinearLayout.LayoutParams(0,dp(48),1f).apply { rightMargin=dp(5) })
            drawRow.addView(createCycleSetting("THICKNESS","draw_thickness",intArrayOf(1,2,3,4),arrayOf("Thin","Normal","Bold","Heavy")),LinearLayout.LayoutParams(0,dp(48),1f).apply { leftMargin=dp(5) })
            addView(drawRow)
            val markerSizeRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(7), 0, 0) }
            markerSizeRow.addView(createNumberSetting("MOVE DOT SIZE", "move_dot_size_dp", 3, 60, 13, " dp"), LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(5) })
            markerSizeRow.addView(createNumberSetting("DRAG DOT SIZE", "drag_dot_size_dp", 3, 60, 13, " dp"), LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(5) })
            addView(markerSizeRow)
            val centerRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(7), 0, 0) }
            centerRow.addView(createMiniToggle("CENTER MARKER", "show_center_marker", true), LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(5) })
            centerRow.addView(createNumberSetting("CENTER SIZE", "center_marker_size_dp", 4, 80, 18, " dp"), LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(5) })
            addView(centerRow)
            addActionButton(this, "Open custom color picker", false) { showDrawColorPicker() }
            addActionButton(this, "Reset to preset color", false) {
                getSharedPreferences("screen_points", MODE_PRIVATE).edit().remove("draw_color_custom").apply()
                sendBroadcast(Intent(DetectionService.ACTION_REFRESH_OVERLAY).setPackage(packageName))
            }
            val drawRow2=LinearLayout(this@MainActivity).apply { orientation=LinearLayout.HORIZONTAL;setPadding(0,dp(7),0,0) }
            drawRow2.addView(createMiniToggle("JOINT DOTS","draw_show_joints",true),LinearLayout.LayoutParams(0,dp(48),1f).apply { rightMargin=dp(5) })
            drawRow2.addView(createMiniToggle("PERSON LABELS","draw_show_names",true),LinearLayout.LayoutParams(0,dp(48),1f).apply { leftMargin=dp(5) })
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

        addCard(tabPages.getValue("MORE")) {
            addHeading(this, "Privacy & permissions", "Screen analysis stays on this device.")
            addView(TextView(this@MainActivity).apply { text = "Screen frames are processed locally while detection is running. The app does not upload captured frames, inject touchscreen gestures, or use phone-management permissions."; textSize = 12f; setTextColor(Color.rgb(164, 157, 172)) })
        }
        setContentView(root)
        showStatus("Ready to start", "Tap Start screen detection and approve the Android screen-capture prompt.")
    }

    private fun globalMouseServiceStatus(): String {
        if (Build.VERSION.SDK_INT < 34) return "Unavailable on this Android version. Global mouse capture requires Android 14 or newer."
        val enabledServices = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        val component = ComponentName(this, GlobalMouseAccessibilityService::class.java).flattenToString()
        val enabled = enabledServices.split(':').any { it.equals(component, ignoreCase = true) }
        val captureEnabled = getSharedPreferences("screen_points", MODE_PRIVATE)
            .getBoolean("global_rmb_capture", false)
        return when {
            enabled && captureEnabled -> "STATUS: GLOBAL RMB CAPTURE ON · Android diverts physical mouse events to 67_phone; the foreground game will not receive them."
            enabled -> "STATUS: ACCESSIBILITY CONNECTED · GLOBAL RMB CAPTURE OFF · Normal mouse input remains available to the foreground app."
            captureEnabled -> "STATUS: GLOBAL RMB CAPTURE REQUESTED · Enable 67_phone in Accessibility settings to activate it."
            else -> "STATUS: OFF · Normal mouse input is preserved. Enable GLOBAL RMB CAPTURE only if you accept that the game will lose mouse input while capture is active."
        }
    }

    private fun selectTab(tab: String) {
        val titles = mapOf(
            "HOME" to ("Dashboard" to "Your live detection workspace"),
            "DETECT" to ("Detection & models" to "Choose the active AI runtime and manage model files"),
            "CONTROL" to ("Input & aiming" to "Mouse, aim guidance, and controller behavior"),
            "STYLE" to ("Overlay studio" to "Customize what appears on screen and how it looks"),
            "MORE" to ("System & diagnostics" to "Logs, permissions, backups, and app information")
        )
        val info = titles[tab] ?: titles.getValue("HOME")
        pageTitle?.text = info.first
        pageSubtitle?.text = info.second
        tabPages.forEach { (name, page) -> page.visibility = if (name == tab) View.VISIBLE else View.GONE }
        tabButtons.forEach { (name, button) ->
            val selected = name == tab
            button.setTextColor(if (selected) Color.WHITE else Color.rgb(139, 133, 148))
            button.background = rounded(if (selected) Color.rgb(78, 46, 111) else Color.TRANSPARENT, dp(15))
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

    private fun createNumberSetting(label: String, key: String, min: Int, max: Int, defaultValue: Int, suffix: String): TextView {
        val prefs = getSharedPreferences("screen_points", MODE_PRIVATE)
        fun render(view: TextView) {
            val value = prefs.getInt(key, defaultValue).coerceIn(min, max)
            view.text = "$label\n$value$suffix"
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
                val picker = android.widget.NumberPicker(this@MainActivity).apply {
                    minValue = min
                    maxValue = max
                    value = prefs.getInt(key, defaultValue).coerceIn(min, max)
                    wrapSelectorWheel = false
                    descendantFocusability = android.widget.NumberPicker.FOCUS_AFTER_DESCENDANTS
                }
                val panel = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(22), dp(8), dp(22), dp(4))
                    addView(TextView(this@MainActivity).apply {
                        text = "Choose $label ($min$suffix – $max$suffix)"
                        textSize = 12f
                        setTextColor(Color.rgb(165, 165, 165))
                        gravity = Gravity.CENTER
                    })
                    addView(picker, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(150)))
                }
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle(label)
                    .setView(panel)
                    .setPositiveButton("Apply") { _, _ ->
                        prefs.edit().putInt(key, picker.value).apply()
                        render(this)
                        sendBroadcast(Intent(DetectionService.ACTION_REFRESH_OVERLAY).setPackage(packageName))
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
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

    private fun refreshDebugOutput() {
        if (!::root.isInitialized) return
        val terminal = root.findViewWithTag<TextView>("debug_terminal") ?: return
        terminal.text = if (showingFullDebugLog) DebugLog.read().takeLast(16000) else DebugLog.readErrors()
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
            // Leave the picker open to all files: ONNX, MediaPipe, ExecuTorch,
            // SafeTensors and NCNN providers report different MIME types.
            type = "*/*"
        }
        startActivityForResult(intent, modelRequest)
    }

    private fun refreshModelStatus() {
        val prefs = getSharedPreferences("models", MODE_PRIVATE)
        val detector = prefs.getString("selected_detector", "pose") ?: "pose"
        val posePath = prefs.getString("selected_tflite", null)
        val yoloPath = prefs.getString("selected_yolo_tflite", null)
        val poseFile = posePath?.let { File(it) }
        val yoloFile = yoloPath?.let { File(it) }
        val poseStatus = when {
            detector == "pose" && posePath.isNullOrBlank() -> "Selected pose: built-in MoveNet MultiPose Lightning"
            detector == "pose" && poseFile?.isFile == true && poseFile.length() > 0L -> "Selected pose: ${poseFile.name} · LOCAL FILE · ${poseFile.length() / 1024} KB"
            detector == "pose" -> "SELECTED POSE FILE MISSING: ${posePath ?: "no path saved"}"
            poseFile?.isFile == true && poseFile.length() > 0L -> "Pose companion: ${poseFile.name} · local file"
            else -> "Pose companion: built-in MoveNet"
        }
        val targetStatus = if (detector == "yolo") {
            if (yoloFile?.isFile == true && yoloFile.length() > 0L) {
                "Selected target: ${yoloFile.name} · ${if (yoloFile.extension.equals("onnx", true)) "LOCAL ONNX YOLO" else "LOCAL YOLO FILE"} · ${yoloFile.length() / 1024} KB"
            } else {
                "SELECTED YOLO FILE MISSING: ${yoloPath ?: "no path saved"}"
            }
        } else {
            "Target detector: Pose"
        }
        val genericPath = prefs.getString("selected_generic_model_path", null)
        val genericFile = genericPath?.let { File(it) }
        val genericStatus = when {
            genericPath.isNullOrBlank() -> null
            genericFile?.isFile == true && genericFile.length() > 0L ->
                "Selected graph API: ${genericFile.name} · ${genericFile.extension.uppercase(Locale.ROOT)} · inspect/run through ONNX tensor API"
            else -> "SELECTED GRAPH FILE MISSING: $genericPath"
        }
        modelStatus.text = listOfNotNull(poseStatus, targetStatus, genericStatus).joinToString("\n")
    }

    private fun displayName(uri: Uri): String {
        var result = "imported_model"
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) result = cursor.getString(0) ?: result
        }
        return result
    }

    private fun importModel(uri: Uri) {
        DebugLog.info("MODULE IMPORT_BEGIN: uri=$uri")
        try {
            val name = displayName(uri)
            val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            if (extension == "zip") {
                val imported = ModelBundleImporter.import(this, uri, name)
                val manifest = imported.manifest
                val moduleName = manifest.optString("name", imported.directory.name)
                val prefs = getSharedPreferences("models", MODE_PRIVATE).edit()
                when (imported.adapter) {
                    "movenet_tflite" -> prefs.putString("selected_name", moduleName)
                        .putString("selected_tflite", imported.modelFile.absolutePath)
                        .putString("selected_detector", "pose")
                    "yolo_tflite", "yolo_onnx" -> prefs.putString("selected_name", moduleName)
                        .putString("selected_yolo_tflite", imported.modelFile.absolutePath)
                        .putString("selected_detector", "yolo")
                    "onnx_generic", "ort_generic" -> prefs.putString("selected_generic_model_path", imported.modelFile.absolutePath)
                        .putString("selected_generic_model_name", moduleName)
                    else -> prefs.putString("last_imported_module", moduleName)
                }
                prefs.apply()
                refreshModelStatus()
                sendBroadcast(Intent(DetectionService.ACTION_REFRESH_OVERLAY).setPackage(packageName))
                val readyForOverlay = imported.adapter in setOf("movenet_tflite", "yolo_tflite", "yolo_onnx")
                val genericGraph = imported.adapter in setOf("onnx_generic", "ort_generic")
                showStatus(
                    if (readyForOverlay) "Module bundle imported" else if (genericGraph) "Graph module imported" else "Module bundle saved",
                    "$moduleName · ${manifest.optString("task", "model module")} · ${manifest.optString("format", imported.modelFile.extension)}. " +
                        when {
                            readyForOverlay -> "Its declared ${imported.adapter} adapter is available; detection will validate the model before using it."
                            genericGraph -> "Direct ONNX Runtime graph access is available. Inspect its tensor contracts and use the generic tensor API; an overlay task adapter is still required."
                            else -> "All module files and metadata were installed together. This module needs its matching Android runtime adapter before activation."
                        }
                )
                return
            }
            val accepted = setOf("tflite", "onnx", "ort", "pt", "pth", "safetensors", "pte", "task", "pb", "param", "bin", "mlmodel", "mlpackage", "torchscript")
            if (extension !in accepted) {
                modelStatus.text = "Unsupported file type: .$extension. Import a model file or a 67_phone module .zip bundle."
                return
            }
            val dir = File(filesDir, "models").apply { if (!exists() && !mkdirs()) error("Cannot create model storage") }
            val safeName = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val target = File(dir, safeName)
            val temp = File(dir, "$safeName.importing")
            var copied = 0L
            try {
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(temp).use { output ->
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
                if (copied == 0L) error("The selected model file is empty")
                if (target.exists() && !target.delete()) error("Could not replace the previous model file")
                if (!temp.renameTo(target)) error("Could not finish importing the model")
            } catch (e: Exception) {
                temp.delete()
                throw e
            }
            val prefs = getSharedPreferences("models", MODE_PRIVATE).edit()
                .putString("last_imported_name", safeName)
                .putString("last_imported_path", target.absolutePath)
            if (extension == "tflite") {
                val isKnownYolo = safeName.equals("PHI_AI_V3.tflite", true) ||
                    safeName.equals("phi-ai-v3-enemy-yolo.tflite", true)
                if (isKnownYolo) {
                    prefs.putString("selected_name", safeName)
                        .putString("selected_yolo_tflite", target.absolutePath)
                        .putString("selected_detector", "yolo")
                    DebugLog.info("MODULE IMPORT_ADAPTER_RESOLVED: name=$safeName adapter=yolo_tflite path=${target.absolutePath}")
                } else {
                    prefs.putString("selected_name", safeName)
                        .putString("selected_tflite", target.absolutePath)
                        .putString("selected_detector", "pose")
                    DebugLog.info("MODULE IMPORT_ADAPTER_RESOLVED: name=$safeName adapter=pose_tflite path=${target.absolutePath}; generic TFLite requires a MoveNet-compatible tensor contract")
                }
            }
            if (extension == "onnx") {
                prefs.putString("selected_name", safeName)
                    .putString("selected_yolo_tflite", target.absolutePath)
                    .putString("selected_detector", "yolo")
                DebugLog.info("MODULE IMPORT_ADAPTER_RESOLVED: name=$safeName adapter=onnx_yolo path=${target.absolutePath}; validating image and detection tensor contracts")
            } else if (extension == "ort") {
                prefs.putString("selected_generic_model_path", target.absolutePath)
                    .putString("selected_generic_model_name", safeName)
                DebugLog.info("MODULE IMPORT_ADAPTER_RESOLVED: name=$safeName adapter=ort_generic path=${target.absolutePath}; graph selected for generic ONNX Runtime API")
            }
            prefs.apply()
            refreshModelStatus()
            sendBroadcast(Intent(DetectionService.ACTION_REFRESH_OVERLAY).setPackage(packageName))
            val detail = when (extension) {
                "tflite" -> if (safeName.equals("PHI_AI_V3.tflite", true) || safeName.equals("phi-ai-v3-enemy-yolo.tflite", true)) "Recognized PHI AI V3 as the YOLO Enemy detector and selected the YOLO adapter. MoveNet remains the separate pose/skeleton model." else "TFLite file saved and selected for the pose adapter. Only MoveNet-compatible pose tensor contracts can run here; other architectures must be imported in a module ZIP declaring the correct Android adapter."
                "pt" -> "PyTorch checkpoint saved. Convert it with the Python workflow; the original checkpoint does not run directly on Android."
                "pth" -> "PyTorch checkpoint saved. Conversion needs the exact model architecture and configuration; RTMPose has a dedicated workflow."
                "onnx" -> "Selected for direct ONNX Runtime detection. The app validates the image input and YOLO detection output; use Installed → INSPECT to examine all graph tensors."
                "ort" -> "Selected for the generic ONNX Runtime graph API. Use Installed → INSPECT to view inputs/outputs; a task adapter is required to connect it to the live overlay."
                "task" -> "MediaPipe task bundle saved. It needs the MediaPipe Tasks runtime and pose-landmark adapter."
                "pte" -> "ExecuTorch program saved. It needs the matching ExecuTorch Android runtime and input/output adapter."
                "safetensors" -> "SafeTensors weights saved. They are weights, not a complete model; architecture/config is required for conversion."
                "param", "bin" -> "NCNN files are paired. Import both files together in a module ZIP bundle; importing only one is not enough."
                "pb" -> "TensorFlow GraphDef saved. Convert it to LiteRT/TFLite with a compatible graph and op set before activation."
                else -> "File saved locally. A compatible Android runtime and task-specific preprocessing/postprocessing adapter are required."
            }
            DebugLog.info("MODULE IMPORT_COMPLETE: $safeName bytes=$copied extension=$extension selected=${extension == "tflite" || extension == "onnx" || extension == "ort"}")
            showStatus("Model file imported", "$safeName · ${copied / 1024} KB. $detail")
        } catch (e: Exception) {
            DebugLog.error("MODULE IMPORT_FAILED", e)
            modelStatus.text = "Import failed: ${e.message ?: e.javaClass.simpleName}"
            showStatus("Model import failed", e.message ?: e.javaClass.simpleName)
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

    /**
     * Hide only Android's bottom system navigation bar while this activity is open.
     * Android 11+ reveals it as a transient overlay when the user swipes from an edge.
     * Older Android versions use immersive-sticky, which has the same swipe-to-reveal
     * behavior. The status bar remains visible.
     */
    private fun applyImmersiveNavigationBar() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            window.insetsController?.let { controller ->
                controller.systemBarsBehavior =
                    android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(android.view.WindowInsets.Type.navigationBars())
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveNavigationBar()
    }

    override fun onResume() {
        super.onResume()
        applyImmersiveNavigationBar()
        DebugLog.info("MainActivity resumed")
        refreshDebugOutput()
        if (::modelStatus.isInitialized) refreshModelStatus()
        globalMouseStatus?.text = globalMouseServiceStatus()
        if (!mouseTestReceiverRegistered) {
            val mouseFilter = IntentFilter(DetectionService.ACTION_MOUSE_HOLD_STATE)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(mouseTestReceiver, mouseFilter, RECEIVER_NOT_EXPORTED) else registerReceiver(mouseTestReceiver, mouseFilter)
            mouseTestReceiverRegistered = true
        }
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
        if (mouseTestReceiverRegistered) {
            unregisterReceiver(mouseTestReceiver)
            mouseTestReceiverRegistered = false
        }
        super.onPause()
    }

    override fun onDestroy() {
        if (::pointPreview.isInitialized) getSharedPreferences("screen_points", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(pointPrefsListener)
        super.onDestroy()
    }
}
