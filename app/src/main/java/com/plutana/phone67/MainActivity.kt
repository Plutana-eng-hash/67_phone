package com.plutana.phone67

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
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
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(12, 13, 17)
        window.navigationBarColor = Color.rgb(12, 13, 17)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 42, 24, 24); setBackgroundColor(Color.rgb(12, 13, 17)) }
        root.addView(TextView(this).apply { text = "67_phone"; textSize = 30f; setTextColor(Color.WHITE) })
        root.addView(TextView(this).apply { text = "On-device human pose detection"; textSize = 14f; setTextColor(Color.LTGRAY); setPadding(0, 8, 0, 22) })
        modelStatus = TextView(this).apply { textSize = 13f; setTextColor(Color.rgb(190, 190, 200)); setPadding(0, 4, 0, 16) }
        root.addView(modelStatus)
        refreshModelStatus()
        fun addButton(label: String, action: () -> Unit) {
            root.addView(Button(this).apply { text = label; isAllCaps = false; setOnClickListener { action() }; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 54).apply { bottomMargin = 10 } })
        }
        addButton("Choose AI model file") { chooseModel() }
        addButton("Use built-in fast human model") {
            getSharedPreferences("models", MODE_PRIVATE).edit().remove("selected_tflite").remove("selected_name").apply()
            refreshModelStatus()
        }
        status = TextView(this).apply { text = "Status: stopped"; textSize = 15f; setTextColor(Color.rgb(190, 190, 200)); setPadding(0, 10, 0, 18) }
        root.addView(status)
        addButton("Start screen detection") { startCapture() }
        addButton("Toggle skeleton overlay") { sendBroadcast(Intent(DetectionService.ACTION_TOGGLE).setPackage(packageName)); status.text = "Status: overlay toggle requested" }
        addButton("Stop detection") { stopService(Intent(this, DetectionService::class.java)); status.text = "Status: stopped" }
        root.addView(TextView(this).apply {
            text = "Import formats: .tflite, .onnx, .pte, .pth, .pt and .ort. The app checks the file type and keeps it locally. The active live engine currently runs compatible MoveNet-style TFLite pose models; ONNX, ExecuTorch and raw PyTorch checkpoints are identified and saved, but need their matching runtime/model adapter before inference. A .pth state-dict cannot be run directly."
            textSize = 12f; setTextColor(Color.GRAY); setPadding(0, 14, 0, 0)
        })
        setContentView(root)
    }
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
            val prefs = getSharedPreferences("models", MODE_PRIVATE).edit()
                .putString("selected_name", safeName)
            if (ext == "tflite") prefs.putString("selected_tflite", target.absolutePath) else prefs.remove("selected_tflite")
            prefs.apply()
            refreshModelStatus()
            if (ext != "tflite") modelStatus.text = "Imported $safeName. File saved locally, but this model format needs its matching Android runtime and output adapter. Built-in MoveNet remains active."
        } catch (e: Exception) {
            modelStatus.text = "Model import failed: ${e.message ?: "unknown error"}"
        }
    }
    private fun startCapture() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            status.text = "Allow display over other apps, then tap Start again."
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
            val service = Intent(this, DetectionService::class.java).putExtra(DetectionService.EXTRA_RESULT_CODE, resultCode).putExtra(DetectionService.EXTRA_RESULT_DATA, data)
            startForegroundService(service)
            status.text = "Status: starting live detection"
        } else if (requestCode == captureRequest) status.text = "Status: screen capture permission not granted"
    }
}
