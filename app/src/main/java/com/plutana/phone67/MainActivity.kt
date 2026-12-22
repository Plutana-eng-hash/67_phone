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

class MainActivity : Activity() {
    private val captureRequest = 701
    private lateinit var status: TextView
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(12, 13, 17)
        window.navigationBarColor = Color.rgb(12, 13, 17)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 42, 24, 24); setBackgroundColor(Color.rgb(12, 13, 17)) }
        root.addView(TextView(this).apply { text = "67_phone"; textSize = 30f; setTextColor(Color.WHITE) })
        root.addView(TextView(this).apply { text = "On-device human pose detection"; textSize = 14f; setTextColor(Color.LTGRAY); setPadding(0, 8, 0, 28) })
        status = TextView(this).apply { text = "Status: stopped"; textSize = 15f; setTextColor(Color.rgb(190, 190, 200)); setPadding(0, 12, 0, 24) }
        root.addView(status)
        fun addButton(label: String, action: () -> Unit) {
            root.addView(Button(this).apply { text = label; isAllCaps = false; setOnClickListener { action() }; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 56).apply { bottomMargin = 12 } })
        }
        addButton("Start screen detection") { startCapture() }
        addButton("Toggle skeleton overlay") { sendBroadcast(Intent(DetectionService.ACTION_TOGGLE).setPackage(packageName)); status.text = "Status: overlay toggle requested" }
        addButton("Stop detection") { stopService(Intent(this, DetectionService::class.java)); status.text = "Status: stopped" }
        root.addView(TextView(this).apply { text = "Screen analysis stays on this device. Android displays its screen-sharing indicator. The drawing layer is non-touchable so taps continue to the app underneath."; textSize = 13f; setTextColor(Color.GRAY); setPadding(0, 18, 0, 0) })
        setContentView(root)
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
        if (requestCode == captureRequest && resultCode == RESULT_OK && data != null) {
            val service = Intent(this, DetectionService::class.java).putExtra(DetectionService.EXTRA_RESULT_CODE, resultCode).putExtra(DetectionService.EXTRA_RESULT_DATA, data)
            startForegroundService(service)
            status.text = "Status: starting live detection"
        } else status.text = "Status: screen capture permission not granted"
    }
}
