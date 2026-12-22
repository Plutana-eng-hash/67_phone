package com.plutana.phone67

import android.app.*
import android.content.*
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.provider.Settings
import android.view.WindowManager
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class DetectionService : Service() {
    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val ACTION_TOGGLE = "com.plutana.phone67.TOGGLE"
        private const val CHANNEL = "67_phone_detection"
        private const val NOTIFICATION_ID = 67
        private const val MODEL_FILE = "movenet_multipose.tflite"
        private const val INPUT_SIZE = 256
    }
    private val inferenceBusy = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor()
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var overlay: PoseOverlayView? = null
    private var interpreter: Interpreter? = null
    private var overlayVisible = true
    private val toggleReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            overlayVisible = !overlayVisible
            overlay?.visibility = if (overlayVisible) android.view.View.VISIBLE else android.view.View.GONE
        }
    }
    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val filter = IntentFilter(ACTION_TOGGLE)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(toggleReceiver, filter, RECEIVER_NOT_EXPORTED) else registerReceiver(toggleReceiver, filter)
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) else startForeground(NOTIFICATION_ID, notification())
        try {
            val modelBytes = assets.open(MODEL_FILE).use { it.readBytes() }
            val model = ByteBuffer.allocateDirect(modelBytes.size).order(ByteOrder.nativeOrder()).put(modelBytes).apply { rewind() }
            interpreter = Interpreter(model, Interpreter.Options().setNumThreads(2))
        } catch (_: Exception) { stopSelf() }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") { stopSelf(); return START_NOT_STICKY }
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: return START_NOT_STICKY
        @Suppress("DEPRECATION")
        val data = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java) else intent.getParcelableExtra(EXTRA_RESULT_DATA)
        if (data == null) { stopSelf(); return START_NOT_STICKY }
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = manager.getMediaProjection(resultCode, data)
        startCapture()
        return START_NOT_STICKY
    }
    private fun startCapture() {
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels; val height = metrics.heightPixels
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader?.setOnImageAvailableListener({ source ->
            val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
            if (inferenceBusy.compareAndSet(false, true)) worker.execute { try { runPose(image) } finally { image.close(); inferenceBusy.set(false) } } else image.close()
        }, Handler(Looper.getMainLooper()))
        projection?.registerCallback(object : MediaProjection.Callback() { override fun onStop() { stopSelf() } }, Handler(Looper.getMainLooper()))
        virtualDisplay = projection?.createVirtualDisplay("67_phone_capture", width, height, metrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader?.surface, null, null)
        showOverlay()
    }
    private fun showOverlay() {
        if (!Settings.canDrawOverlays(this)) return
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        overlay = PoseOverlayView(this)
        val params = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply { alpha = 0.8f }
        wm.addView(overlay, params)
    }
    private fun runPose(image: Image) {
        val model = interpreter ?: return
        val plane = image.planes[0]; val buffer = plane.buffer
        val width = image.width; val height = image.height
        val pixels = IntArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            val i = y * plane.rowStride + x * plane.pixelStride
            val r = buffer.get(i).toInt() and 255; val g = buffer.get(i + 1).toInt() and 255; val b = buffer.get(i + 2).toInt() and 255
            pixels[y * width + x] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
        }
        val bitmap = android.graphics.Bitmap.createBitmap(pixels, width, height, android.graphics.Bitmap.Config.ARGB_8888)
        val scaled = android.graphics.Bitmap.createScaledBitmap(bitmap, INPUT_SIZE, INPUT_SIZE, true)
        val input = ByteBuffer.allocateDirect(INPUT_SIZE * INPUT_SIZE * 3).order(ByteOrder.nativeOrder())
        val pixel = IntArray(INPUT_SIZE * INPUT_SIZE); scaled.getPixels(pixel, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        for (c in pixel) { input.put(((c shr 16) and 255).toByte()); input.put(((c shr 8) and 255).toByte()); input.put((c and 255).toByte()) }
        input.rewind()
        val output = Array(1) { Array(6) { FloatArray(56) } }
        model.run(input, output)
        val poses = mutableListOf<DetectedPose>()
        for (row in output[0]) {
            val score = row[55]
            if (score < .20f) continue
            val points = (0 until 17).map { k -> PosePoint(row[k * 3 + 1].coerceIn(0f, 1f), row[k * 3].coerceIn(0f, 1f), row[k * 3 + 2]) }
            poses.add(DetectedPose(points, score))
        }
        bitmap.recycle(); scaled.recycle()
        overlay?.poses = poses
    }
    private fun notification(): Notification {
        val stop = PendingIntent.getService(this, 1, Intent(this, DetectionService::class.java).setAction("STOP"), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setContentTitle("67_phone is detecting").setContentText("Screen analysis is running on this device").setSmallIcon(android.R.drawable.ic_menu_view).addAction(Notification.Action.Builder(null, "Stop", stop).build()).setOngoing(true).build()
    }
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "67_phone detection", NotificationManager.IMPORTANCE_LOW))
    }
    override fun onDestroy() {
        try { unregisterReceiver(toggleReceiver) } catch (_: Exception) {}
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        try { overlay?.let { wm.removeView(it) } } catch (_: Exception) {}
        virtualDisplay?.release(); reader?.close(); projection?.stop(); interpreter?.close(); worker.shutdownNow()
        super.onDestroy()
    }
    override fun onBind(intent: Intent?) = null
}
