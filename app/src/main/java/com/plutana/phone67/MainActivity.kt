package com.plutana.phone67

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.MotionEvent
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.util.DisplayMetrics
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.graphics.Color
import android.database.Cursor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream

class MainActivity : Activity() {
    private val captureRequest = 701
    private val modelRequest = 702
    private lateinit var status: TextView
    private lateinit var modelStatus: TextView
    private lateinit var pointPreview: ScreenPointPreviewView
    private val pointPrefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key == "move_x" || key == "move_y") {
            pointPreview.updateDetectedPoint(prefs.getFloat("move_x", .5f), prefs.getFloat("move_y", .5f))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(12, 13, 17)
        window.navigationBarColor = Color.rgb(12, 13, 17)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 42, 24, 24)
            setBackgroundColor(Color.rgb(12, 13, 17))
        }
        root.addView(TextView(this).apply { text = "67_phone"; textSize = 30f; setTextColor(Color.WHITE) })
        root.addView(TextView(this).apply {
            text = "Live human tracking and screen drag control"
            textSize = 14f; setTextColor(Color.LTGRAY); setPadding(0, 8, 0, 18)
        })
        modelStatus = TextView(this).apply {
            textSize = 13f; setTextColor(Color.rgb(190, 190, 200)); setPadding(0, 4, 0, 12)
        }
        root.addView(modelStatus)
        refreshModelStatus()

        root.addView(TextView(this).apply {
            text = "SCREEN POINTS  ·  Purple = Drag start  ·  Green = detected Move target"
            textSize = 13f; setTextColor(Color.WHITE); setPadding(0, 8, 0, 8)
        })
        pointPreview = ScreenPointPreviewView(this)
        getSharedPreferences("screen_points", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(pointPrefsListener)
        val display = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(display)
        val previewHeight = dp(300)
        val previewWidth = (previewHeight.toFloat() * display.widthPixels / display.heightPixels.coerceAtLeast(1)).toInt().coerceAtLeast(dp(120))
        val previewFrame = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(14)) }
        previewFrame.addView(pointPreview, LinearLayout.LayoutParams(previewWidth, previewHeight))
        root.addView(previewFrame)
        root.addView(TextView(this).apply {
            text = "Drag the purple marker in this preview to change the starting touch point. The green marker follows the most confident detected wrist while screen detection is running."
            textSize = 12f; setTextColor(Color.LTGRAY); setPadding(0, 0, 0, 12)
        })

        fun addButton(label: String, action: () -> Unit): Button {
            val button = Button(this).apply {
                text = label; isAllCaps = false
                setOnClickListener { action() }
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { bottomMargin = dp(9) }
            }
            root.addView(button)
            return button
        }

        addButton("Choose AI model file") { chooseModel() }
        addButton("Use built-in fast human model") {
            getSharedPreferences("models", MODE_PRIVATE).edit().remove("selected_tflite").remove("selected_name").apply()
            refreshModelStatus()
        }
        status = TextView(this).apply {
            text = "Status: stopped"; textSize = 15f
            setTextColor(Color.rgb(190, 190, 200)); setPadding(0, 8, 0, 12)
        }
        root.addView(status)
        addButton("Start screen detection") { startCapture() }
        addButton("Enable touch gesture service") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            status.text = "Enable 67_phone drag control in Android Accessibility settings, then return here."
        }
        addButton("Show / hide tracking markers") {
            sendBroadcast(Intent(DetectionService.ACTION_TOGGLE).setPackage(packageName))
        }
        addButton("Stop detection") {
            stopService(Intent(this, DetectionService::class.java))
            GestureAccessibilityService.instance?.stopDrag()
            status.text = "Status: stopped"
        }

        val holdButton = Button(this).apply {
            text = "HOLD  ·  press and keep holding to drag"
            isAllCaps = false
            textSize = 15f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(105, 55, 165))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(62)).apply { topMargin = dp(8); bottomMargin = dp(12) }
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        val accessibility = GestureAccessibilityService.instance
                        if (accessibility == null) {
                            status.text = "Touch control is not enabled. Tap Enable touch gesture service first."
                        } else {
                            val prefs = getSharedPreferences("screen_points", MODE_PRIVATE)
                            val metrics = DisplayMetrics()
                            @Suppress("DEPRECATION")
                            (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
                            val statusBarId = resources.getIdentifier("status_bar_height", "dimen", "android")
                            val statusBar = if (statusBarId > 0) resources.getDimensionPixelSize(statusBarId) else 0
                            val sx = prefs.getFloat("drag_x", .5f) * metrics.widthPixels
                            val sy = (prefs.getFloat("drag_y", .72f) * metrics.heightPixels - statusBar).coerceAtLeast(0f)
                            val tx = prefs.getFloat("move_x", .5f) * metrics.widthPixels
                            val ty = (prefs.getFloat("move_y", .5f) * metrics.heightPixels - statusBar).coerceAtLeast(0f)
                            if (!prefs.getBoolean("move_valid", false)) {
                                status.text = "No detected wrist yet. Start screen detection and wait for a person to be detected."
                            } else {
                                accessibility.startDrag(sx, sy, tx, ty)
                                status.text = "HOLD active · dragging toward the live detected wrist. Release to stop."
                                view.isPressed = true
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        GestureAccessibilityService.instance?.stopDrag()
                        status.text = "Hold released · drag stopped."
                        view.isPressed = false
                        view.performClick()
                        true
                    }
                    else -> true
                }
            }
        }
        root.addView(holdButton)
        root.addView(TextView(this).apply {
            text = "Touch injection uses Android AccessibilityService. It is inactive until you enable it and press HOLD. Detection uses MoveNet; the green marker follows the highest-confidence wrist keypoint, which is an estimate rather than a physical touchscreen-contact sensor."
            textSize = 12f; setTextColor(Color.GRAY); setPadding(0, 8, 0, 0)
        })
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(root) })
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun chooseModel() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/octet-stream", "application/x-pytorch", "application/onnx", "application/x-tflite"))
        }
        startActivityForResult(intent, modelRequest)
    }

    private fun refreshModelStatus() {
        val prefs = getSharedPreferences("models", MODE_PRIVATE)
        val name = prefs.getString("selected_name", null)
        val path = prefs.getString("selected_tflite", null)
        modelStatus.text = if (name == null) "Model: built-in MoveNet MultiPose Lightning (fast, multi-person)" else if (path != null) "Selected model: $name\nActive engine: TFLite" else "Imported: $name\nSaved locally; this format needs a compatible runtime adapter before it can run."
    }

    private fun displayName(uri: Uri): String {
        var result = "imported_model"
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) result = c.getString(0) ?: result
        }
        return result
    }

    private fun importModel(uri: Uri) {
        try {
            val name = displayName(uri)
            val ext = name.substringAfterLast('.', "").lowercase()
            val supported = setOf("tflite", "onnx", "pte", "pth", "pt", "ort", "torchscript")
            if (ext !in supported) {
                modelStatus.text = "Unsupported file type: .$ext"
                return
            }
            val dir = File(filesDir, "models").apply { mkdirs() }
            val safeName = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val target = File(dir, safeName)
            contentResolver.openInputStream(uri)?.use { input -> FileOutputStream(target).use { output -> input.copyTo(output) } }
                ?: throw IllegalStateException("Could not read selected file")
            val prefs = getSharedPreferences("models", MODE_PRIVATE).edit().putString("selected_name", safeName)
            if (ext == "tflite") prefs.putString("selected_tflite", target.absolutePath) else prefs.remove("selected_tflite")
            prefs.apply()
            refreshModelStatus()
            if (ext != "tflite") modelStatus.text = "Imported $safeName. File saved locally, but this model format needs its matching Android runtime and output adapter. Built-in MoveNet remains active."
        } catch (e: Exception) {
            modelStatus.text = "Model import failed: ${e.message ?: "unknown error"}"
        }
    }

    private fun startCapture() {
        getSharedPreferences("screen_points", MODE_PRIVATE).edit().putBoolean("move_valid", false).apply()
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            status.text = "Allow display over other apps, then tap Start screen detection again."
            return
        }
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), captureRequest)
    }

    @Deprecated("Deprecated by platform; retained for broad Android compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == modelRequest && resultCode == RESULT_OK && data?.data != null) {
            importModel(data.data!!)
        } else if (requestCode == captureRequest && resultCode == RESULT_OK && data != null) {
            val service = Intent(this, DetectionService::class.java)
                .putExtra(DetectionService.EXTRA_RESULT_CODE, resultCode)
                .putExtra(DetectionService.EXTRA_RESULT_DATA, data)
            startForegroundService(service)
            status.text = "Status: starting live detection"
        } else if (requestCode == captureRequest) status.text = "Status: screen capture permission not granted"
    }

    override fun onDestroy() {
        getSharedPreferences("screen_points", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(pointPrefsListener)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (::pointPreview.isInitialized) {
            val prefs = getSharedPreferences("screen_points", MODE_PRIVATE)
            pointPreview.updateDetectedPoint(prefs.getFloat("move_x", .5f), prefs.getFloat("move_y", .5f))
        }
    }
}
