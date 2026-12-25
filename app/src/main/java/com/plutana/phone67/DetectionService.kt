package com.plutana.phone67

import android.app.*
import android.content.*
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.provider.Settings
import android.view.WindowManager
import android.view.Display
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.widget.TextView
import android.graphics.drawable.GradientDrawable
import kotlin.math.hypot
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class DetectionService : Service() {
    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val ACTION_TOGGLE = "com.plutana.phone67.TOGGLE"
        const val ACTION_REFRESH_OVERLAY = "com.plutana.phone67.REFRESH_OVERLAY"
        const val ACTION_STATUS = "com.plutana.phone67.STATUS"
        const val ACTION_MOUSE_HOLD_STATE = "com.plutana.phone67.MOUSE_HOLD_STATE"
        const val ACTION_MOUSE_POINTER = "com.plutana.phone67.MOUSE_POINTER"
        const val EXTRA_MOUSE_HELD = "mouse_held"
        const val EXTRA_MOUSE_X = "mouse_x"
        const val EXTRA_MOUSE_Y = "mouse_y"
        const val EXTRA_MOUSE_VISIBLE = "mouse_visible"
        const val EXTRA_STATUS = "status"
        const val EXTRA_DETAIL = "detail"
        private const val CHANNEL = "67_phone_detection"
        private const val NOTIFICATION_ID = 67
        private const val MODEL_FILE = "movenet_multipose.tflite"
        private const val INPUT_SIZE = 256
    }
    private val inferenceBusy = AtomicBoolean(false)
    private val reconfiguringCapture = AtomicBoolean(false)
    private var captureWidth = 0
    private var captureHeight = 0
    private var displayManager: DisplayManager? = null
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) holdHandler.post { updateCaptureForRotation() }
        }
    }
    private val worker = Executors.newSingleThreadExecutor()
    private var imageCallbackThread: HandlerThread? = null
    private var inputBuffer: ByteBuffer? = null
    private val sourceXMap = IntArray(INPUT_SIZE)
    private val sourceYMap = IntArray(INPUT_SIZE)
    private var mapSourceWidth = -1
    private var mapSourceHeight = -1
    private var mapScaledWidth = -1
    private var mapScaledHeight = -1
    private var mapScale = Float.NaN
    private val zeroInput = ByteArray(INPUT_SIZE * INPUT_SIZE * 3)
    private var modelInputWidth = INPUT_SIZE
    private var modelInputHeight = INPUT_SIZE
    private var letterboxInput = true
    private val outputBuffer = Array(1) { Array(6) { FloatArray(56) } }
    @Volatile private var lastPoseMs = 0L
    @Volatile private var smoothedFps = 0f
    @Volatile private var previousInferenceMs = 0L
    @Volatile private var smoothedTargetX = Float.NaN
    @Volatile private var smoothedTargetY = Float.NaN
    @Volatile private var trackedBoxLeft = Float.NaN
    @Volatile private var trackedBoxTop = Float.NaN
    @Volatile private var trackedBoxRight = Float.NaN
    @Volatile private var trackedBoxBottom = Float.NaN
    private var lastPipelineLogMs = 0L
    private var lastTargetPrefsWriteMs = 0L
    private var persistedMoveValid = false
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var overlay: PoseOverlayView? = null
    private var holdControl: TextView? = null
    private var holdControlParams: WindowManager.LayoutParams? = null
    private val holdHandler = Handler(Looper.getMainLooper())
    private var holdMoving = false
    private var holdEditGesture = false
    private var holdDownRawX = 0f
    private var holdDownRawY = 0f
    private var holdStartWindowX = 0
    private var holdStartWindowY = 0
    private var interpreter: Interpreter? = null
    private var gpuDelegate: GpuDelegate? = null
    private var yoloEngine: YoloDetectionEngine? = null
    @Volatile private var yoloTargetMode = false
    @Volatile private var modelInitializationError: String? = null
    @Volatile private var loadedPoseModuleName = MODEL_FILE
    @Volatile private var loadedModelSelectionKey = ""
    @Volatile private var lastMoveNetPoses: List<DetectedPose> = emptyList()
    @Volatile private var lastMoveNetRunMs = 0L
    @Volatile private var lastYoloRunMs = 0L
    @Volatile private var previousYoloInferenceMs = 0L
    private var overlayVisible = true
    @Volatile private var lastInferenceMs = 0L
    @Volatile private var lastNoPoseStatusMs = 0L
    private val toggleReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            overlayVisible = !overlayVisible
            overlay?.visibility = if (overlayVisible) android.view.View.VISIBLE else android.view.View.GONE
            holdControl?.visibility = if (overlayVisible && getSharedPreferences("screen_points", MODE_PRIVATE).getBoolean("show_hold", true)) android.view.View.VISIBLE else android.view.View.GONE
        }
    }
    private val mouseHoldReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val held = intent?.getBooleanExtra(EXTRA_MOUSE_HELD, false) ?: false
            setHoldButtonVisual(held)
        }
    }
    private val mousePointerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val data = intent ?: return
            overlay?.setMousePointer(
                data.getFloatExtra(EXTRA_MOUSE_X, .5f),
                data.getFloatExtra(EXTRA_MOUSE_Y, .5f),
                data.getBooleanExtra(EXTRA_MOUSE_VISIBLE, true),
                data.getBooleanExtra(EXTRA_MOUSE_HELD, false)
            )
        }
    }
    private val refreshReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { refreshOverlaySettings(); reloadSelectedModelsIfChanged() }
    }
    override fun onCreate() {
        super.onCreate()
        DebugLog.info("DetectionService onCreate")
        createNotificationChannel()
        val filter = IntentFilter(ACTION_TOGGLE)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(toggleReceiver, filter, RECEIVER_NOT_EXPORTED) else registerReceiver(toggleReceiver, filter)
        val mouseHoldFilter = IntentFilter(ACTION_MOUSE_HOLD_STATE)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(mouseHoldReceiver, mouseHoldFilter, RECEIVER_NOT_EXPORTED) else registerReceiver(mouseHoldReceiver, mouseHoldFilter)
        val mousePointerFilter = IntentFilter(ACTION_MOUSE_POINTER)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(mousePointerReceiver, mousePointerFilter, RECEIVER_NOT_EXPORTED) else registerReceiver(mousePointerReceiver, mousePointerFilter)
        val refreshFilter = IntentFilter(ACTION_REFRESH_OVERLAY)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(refreshReceiver, refreshFilter, RECEIVER_NOT_EXPORTED) else registerReceiver(refreshReceiver, refreshFilter)
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) else startForeground(NOTIFICATION_ID, notification())
            DebugLog.info("Foreground service started with mediaProjection type")
        } catch (e: Exception) { DebugLog.error("startForeground failed", e); throw e }
        publishStatus("Preparing the human-detection model…")
        try {
            val prefs = getSharedPreferences("models", MODE_PRIVATE)
            var selectedDetector = prefs.getString("selected_detector", "pose") ?: "pose"
            var selectedPosePath = prefs.getString("selected_tflite", null)
            var selectedYoloPath = prefs.getString("selected_yolo_tflite", null)

            // Migrate older installs: the official Enemy model release is named
            // PHI_AI_V3.tflite, not phi-ai-v3-enemy-yolo.tflite. Older UI builds
            // accidentally saved it as a pose selection, sending YOLO through MoveNet.
            val selectedPoseName = selectedPosePath?.let { File(it).name }
            val posePathIsActuallyYolo = selectedDetector == "pose" &&
                (selectedPoseName.equals("PHI_AI_V3.tflite", true) ||
                 selectedPoseName.equals("phi-ai-v3-enemy-yolo.tflite", true))
            if (posePathIsActuallyYolo && !selectedPosePath.isNullOrBlank()) {
                val migratedFile = File(selectedPosePath!!)
                if (migratedFile.isFile && migratedFile.length() > 0L) {
                    prefs.edit()
                        .putString("selected_yolo_tflite", migratedFile.absolutePath)
                        .putString("selected_detector", "yolo")
                        .putString("selected_name", migratedFile.name)
                        .remove("selected_tflite")
                        .apply()
                    DebugLog.warn("MODULE AUTO_MIGRATED_SELECTION: ${migratedFile.name} was incorrectly stored as Pose; moved exact local file to YOLO selection")
                    selectedDetector = "yolo"
                    selectedYoloPath = migratedFile.absolutePath
                    selectedPosePath = null
                } else {
                    DebugLog.error("MODULE MIGRATION_FAILED: selected PHI AI V3 file is missing or empty: $selectedPosePath")
                }
            }
            val selectedPoseFile = selectedPosePath?.let { File(it) }
            val selectedYoloFile = selectedYoloPath?.let { File(it) }
            DebugLog.info("MODULE STARTUP_SELECTION: detector=$selectedDetector posePath=${selectedPosePath ?: "<built-in>"} yoloPath=${selectedYoloPath ?: "<none>"}")
            val builtInBytes = assets.open(MODEL_FILE).use { it.readBytes() }

            // Load the selected local pose model when Pose is selected. Never silently
            // substitute MoveNet if the user's selected file is missing or incompatible.
            if (selectedDetector == "pose") {
                if (!selectedPosePath.isNullOrBlank()) {
                    val file = selectedPoseFile
                    if (file == null || !file.isFile || file.length() <= 0L) {
                        throw java.io.FileNotFoundException("Selected local pose module is missing or empty: $selectedPosePath")
                    }
                    DebugLog.info("MODULE SELECTED_POSE_LOAD_BEGIN: ${file.name} bytes=${file.length()}")
                    interpreter = worker.submit<Interpreter> { createCompatibleInterpreter(file.readBytes()) }.get()
                    loadedPoseModuleName = file.name
                    DebugLog.info("MODULE SELECTED_POSE_ACTIVE: ${file.name} path=${file.absolutePath}")
                } else {
                    interpreter = worker.submit<Interpreter> { createCompatibleInterpreter(builtInBytes) }.get()
                    loadedPoseModuleName = MODEL_FILE
                    DebugLog.info("MODULE BUILTIN_POSE_ACTIVE: no local pose module selected")
                }
                yoloTargetMode = false
            } else if (selectedDetector == "yolo") {
                // YOLO has its own adapter; the pose interpreter is only a companion
                // for skeleton display and must never masquerade as the selected target model.
                var poseLoaded = false
                if (!selectedPosePath.isNullOrBlank()) {
                    val poseFile = selectedPoseFile
                    if (poseFile != null && poseFile.isFile && poseFile.length() > 0L) {
                        try {
                            interpreter = worker.submit<Interpreter> { createCompatibleInterpreter(poseFile.readBytes()) }.get()
                            loadedPoseModuleName = poseFile.name
                            poseLoaded = true
                            DebugLog.info("MODULE POSE_COMPANION_ACTIVE: ${poseFile.name}")
                        } catch (e: Exception) {
                            DebugLog.error("MODULE POSE_COMPANION_REJECTED: ${poseFile.name}; using built-in pose only as YOLO companion", e)
                        }
                    } else {
                        DebugLog.error("MODULE POSE_COMPANION_MISSING: $selectedPosePath")
                    }
                }
                if (!poseLoaded) {
                    interpreter = worker.submit<Interpreter> { createCompatibleInterpreter(builtInBytes) }.get()
                    loadedPoseModuleName = MODEL_FILE
                }
                val yoloFile = selectedYoloFile
                    ?: throw IllegalStateException("YOLO is selected but selected_yolo_tflite is empty. Select an installed YOLO TFLite module.")
                if (!yoloFile.isFile || yoloFile.length() <= 0L) {
                    throw java.io.FileNotFoundException("Selected local YOLO module is missing or empty: ${yoloFile.absolutePath}")
                }
                DebugLog.info("MODULE SELECTED_YOLO_LOAD_BEGIN: ${yoloFile.name} bytes=${yoloFile.length()}")
                yoloEngine = worker.submit<YoloDetectionEngine> { createYoloEngine(yoloFile) }.get()
                yoloTargetMode = true
                DebugLog.info("MODULE SELECTED_YOLO_ACTIVE: ${yoloFile.name} path=${yoloFile.absolutePath}")
                publishStatus("Selected YOLO module active", yoloFile.name)
            } else {
                throw IllegalStateException("Unknown selected detector '$selectedDetector'. Choose Pose or YOLO in Module Center.")
            }
            loadedModelSelectionKey = currentModelSelectionKey()
            DebugLog.info("MODULE ACTIVE_SELECTION: pose=$loadedPoseModuleName yoloActive=$yoloTargetMode selectionKey=$loadedModelSelectionKey")
        } catch (e: Exception) {
            modelInitializationError = e.message ?: e.javaClass.simpleName
            DebugLog.error("Detection model initialization failed; service will reject capture before requesting MediaProjection", e)
            publishStatus("Model failed to load", modelInitializationError!!)
            publishStatus("Detection model unavailable", "Selected module failed to initialize: $modelInitializationError. Fix or select a compatible model, then retry. No screen-capture token will be requested.")
        }
    }

    private fun createCompatibleInterpreter(bytes: ByteArray): Interpreter {
        DebugLog.info("Creating TensorFlow Lite interpreter; model bytes=${bytes.size}")
        val threadCount = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(2, 4)
        fun newModelBuffer() = ByteBuffer.allocateDirect(bytes.size)
            .order(ByteOrder.nativeOrder()).put(bytes).apply { rewind() }
        fun validate(candidate: Interpreter) {
            val initialShape = candidate.getInputTensor(0).shape()
            DebugLog.info("MoveNet input shape=${initialShape.contentToString()}, type=${candidate.getInputTensor(0).dataType()}")
            if (initialShape.size != 4 || initialShape[0] != 1 || initialShape[3] != 3) {
                throw IllegalArgumentException("Unexpected MoveNet input tensor: ${initialShape.contentToString()}")
            }
            if (initialShape[1] != INPUT_SIZE || initialShape[2] != INPUT_SIZE) {
                candidate.resizeInput(0, intArrayOf(1, INPUT_SIZE, INPUT_SIZE, 3))
            }
            candidate.allocateTensors()
            val inputShape = candidate.getInputTensor(0).shape()
            val outputShape = candidate.getOutputTensor(0).shape()
            val inputType = candidate.getInputTensor(0).dataType()
            val outputType = candidate.getOutputTensor(0).dataType()
            DebugLog.info("MoveNet allocated tensors: input=${inputShape.contentToString()} $inputType, output=${outputShape.contentToString()} $outputType")
            val compatible = inputType == DataType.UINT8 && outputType == DataType.FLOAT32 &&
                inputShape.contentEquals(intArrayOf(1, INPUT_SIZE, INPUT_SIZE, 3)) &&
                outputShape.size == 3 && outputShape[0] == 1 && outputShape[1] == 6 && outputShape[2] == 56
            if (!compatible) throw IllegalArgumentException(
                "Unsupported MoveNet tensor contract. Input=${inputShape.contentToString()} $inputType; output=${outputShape.contentToString()} $outputType")
        }
        fun benchmark(candidate: Interpreter): Double {
            val input = ByteBuffer.allocateDirect(INPUT_SIZE * INPUT_SIZE * 3).order(ByteOrder.nativeOrder())
            val output = Array(1) { Array(6) { FloatArray(56) } }
            repeat(3) { input.rewind(); candidate.run(input, output) }
            val samples = DoubleArray(7)
            for (i in samples.indices) {
                input.rewind()
                val before = SystemClock.elapsedRealtimeNanos()
                candidate.run(input, output)
                samples[i] = (SystemClock.elapsedRealtimeNanos() - before) / 1_000_000.0
            }
            samples.sort()
            return samples[samples.size / 2]
        }
        var gpuCandidate: Interpreter? = null
        var candidateDelegate: GpuDelegate? = null
        try {
            val compatibility = CompatibilityList()
            if (compatibility.isDelegateSupportedOnThisDevice) {
                val delegate = GpuDelegate(compatibility.bestOptionsForThisDevice)
                try {
                    gpuCandidate = Interpreter(newModelBuffer(), Interpreter.Options().setNumThreads(1).addDelegate(delegate))
                    validate(gpuCandidate!!)
                    candidateDelegate = delegate
                    DebugLog.info("MoveNet GPU candidate validated; measuring warmed median latency")
                } catch (e: Exception) {
                    try { gpuCandidate?.close() } catch (_: Exception) {}
                    gpuCandidate = null
                    try { delegate.close() } catch (_: Exception) {}
                    throw e
                }
            }
        } catch (e: Exception) {
            DebugLog.warn("MoveNet GPU candidate unavailable: ${e.javaClass.simpleName}: ${e.message}")
        }
        var cpuCandidate: Interpreter? = null
        try {
            cpuCandidate = Interpreter(newModelBuffer(), Interpreter.Options().setNumThreads(threadCount).setUseXNNPACK(true))
            validate(cpuCandidate!!)
        } catch (e: Exception) {
            try { cpuCandidate?.close() } catch (_: Exception) {}
            try { gpuCandidate?.close() } catch (_: Exception) {}
            try { candidateDelegate?.close() } catch (_: Exception) {}
            throw e
        }
        if (gpuCandidate != null && candidateDelegate != null) {
            try {
                val gpuMs = benchmark(gpuCandidate!!)
                val cpuMs = benchmark(cpuCandidate!!)
                DebugLog.info("MoveNet warmed median benchmark: GPU=${"%.2f".format(java.util.Locale.US, gpuMs)}ms, XNNPACK CPU(${threadCount} threads)=${"%.2f".format(java.util.Locale.US, cpuMs)}ms")
                if (gpuMs <= cpuMs * 1.05) {
                    cpuCandidate!!.close()
                    gpuDelegate = candidateDelegate
                    DebugLog.info("Inference backend selected: GPU (measured fastest)")
                    return gpuCandidate!!
                }
                gpuCandidate!!.close()
                candidateDelegate.close()
                DebugLog.info("Inference backend selected: XNNPACK CPU (measured faster)")
                return cpuCandidate!!
            } catch (e: Exception) {
                DebugLog.warn("Backend benchmark failed; retaining validated XNNPACK CPU: ${e.message}")
                try { gpuCandidate!!.close() } catch (_: Exception) {}
                try { candidateDelegate.close() } catch (_: Exception) {}
                return cpuCandidate!!
            }
        }
        if (gpuCandidate != null && candidateDelegate != null) {
            try { cpuCandidate!!.close() } catch (_: Exception) {}
            gpuDelegate = candidateDelegate
            DebugLog.info("Inference backend selected: validated GPU delegate")
            return gpuCandidate!!
        }
        DebugLog.info("Inference backend selected: XNNPACK CPU, threads=$threadCount")
        return cpuCandidate!!
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        DebugLog.info("DetectionService onStartCommand; action=${intent?.action ?: "none"}")
        if (intent?.action == "STOP") { DebugLog.info("Stop action received"); stopSelf(); return START_NOT_STICKY }
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: return START_NOT_STICKY
        @Suppress("DEPRECATION")
        val data = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java) else intent.getParcelableExtra(EXTRA_RESULT_DATA)
        if (data == null) {
            DebugLog.error("Service intent missing MediaProjection result data")
            publishStatus("Screen capture data missing", "Tap Start screen detection and approve the Android capture prompt again.")
            stopSelf()
            return START_NOT_STICKY
        }
        val initializationFailure = modelInitializationError
        if (initializationFailure != null || interpreter == null || (yoloTargetMode && yoloEngine == null)) {
            val reason = initializationFailure ?: if (yoloTargetMode) "Selected YOLO engine is not initialized" else "Pose interpreter is not initialized"
            DebugLog.error("Service cannot start because model runtime is unavailable: $reason")
            publishStatus("Detection model unavailable", "$reason. Check MORE → diagnostics, choose a compatible model, and retry. Screen capture was not started.")
            stopSelf()
            return START_NOT_STICKY
        }
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        try {
            DebugLog.info("Requesting MediaProjection token")
            projection = manager.getMediaProjection(resultCode, data)
                ?: throw IllegalStateException("Android returned no MediaProjection token")
            DebugLog.info("MediaProjection token acquired")
            startCapture()
            publishStatus("Detection running", "Screen capture started. Looking for a person and wrist keypoints.")
        } catch (e: Exception) {
            DebugLog.error("Screen capture startup failed", e)
            publishStatus("Could not start screen detection", "${e.javaClass.simpleName}: ${e.message ?: "No details"}")
            stopSelf()
        }
        return START_NOT_STICKY
    }
    private fun getRealDisplaySize(): Point {
        val point = Point()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealSize(point)
        return point
    }

    private fun attachImageReader(width: Int, height: Int) {
        val nextReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        nextReader.setOnImageAvailableListener({ source ->
            val image = try { source.acquireLatestImage() } catch (e: Exception) {
                DebugLog.error("ImageReader acquireLatestImage failed", e); return@setOnImageAvailableListener
            } ?: return@setOnImageAvailableListener
            val now = SystemClock.elapsedRealtime()
            if (reconfiguringCapture.get() || !inferenceBusy.compareAndSet(false, true)) {
                image.close()
                return@setOnImageAvailableListener
            }
            lastInferenceMs = now
            worker.execute {
                try {
                    val frameTime = SystemClock.elapsedRealtime()
                    // In Enemy mode, prioritize the target detector on each eligible
                    // capture frame. A shorter 85 ms cadence raises the screen scan ceiling
                    // to about 11-12 updates/sec when the device can keep up.
                    if (yoloTargetMode && frameTime - lastYoloRunMs >= 50L) {
                        lastYoloRunMs = frameTime
                        try {
                            runYolo(image)
                        } catch (e: Exception) {
                            DebugLog.error("MODULE YOLO_INFERENCE_FAILED: selected=${getSharedPreferences("models", MODE_PRIVATE).getString("selected_yolo_tflite", "<unknown>")}", e)
                            publishStatus("Enemy detection error", "${e.javaClass.simpleName}: ${e.message ?: "No details"}")
                        }
                    }
                    // The selected module owns its own pipeline. Do not run the
                    // unrelated MoveNet pose model while YOLO is selected: it does not
                    // contribute detections in Enemy mode and only steals CPU time.
                    if (!yoloTargetMode) {
                        lastMoveNetRunMs = frameTime
                        try {
                            runPose(image)
                        } catch (e: Exception) {
                            DebugLog.error("MODULE POSE_INFERENCE_FAILED: model=$loadedPoseModuleName", e)
                            publishStatus("Pose detection error", "${e.javaClass.simpleName}: ${e.message ?: "No details"}")
                        }
                    }
                } finally {
                    image.close()
                    inferenceBusy.set(false)
                }
            }
        }, Handler(imageCallbackThread!!.looper))
        reader = nextReader
    }

    private fun startCapture() {
        val metrics = resources.displayMetrics
        val size = getRealDisplaySize()
        val width = size.x
        val height = size.y
        DebugLog.info("Creating orientation-aware ImageReader and virtual display at ${width}x${height}, densityDpi=${metrics.densityDpi}")
        if (width <= 0 || height <= 0) throw IllegalStateException("Invalid screen size ${width}x${height}")
        captureWidth = width
        captureHeight = height
        // Input stays fixed at 384x384 so GPU delegates do not need shape changes on rotation.
        configureModelForDisplay(width, height)
        imageCallbackThread = HandlerThread("67-phone-image-callback", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        attachImageReader(width, height)
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                DebugLog.warn("Android MediaProjection onStop callback received")
                publishStatus("Screen capture ended", "Android stopped the capture session. Tap Start screen detection to request a new one.")
                stopSelf()
            }
        }, Handler(Looper.getMainLooper()))
        virtualDisplay = projection?.createVirtualDisplay("67_phone_capture", width, height, metrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader?.surface, null, null)
            ?: throw IllegalStateException("Android did not create a virtual display")
        displayManager = getSystemService(DISPLAY_SERVICE) as DisplayManager
        displayManager?.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
        DebugLog.info("Virtual display created; rotation listener registered. Overlay drawing uses Android postInvalidateOnAnimation (VSYNC-paced).")
        showOverlay()
        publishStatus("Detection running", "Screen frames are analyzed locally as fast as inference completes; stale frames are dropped to keep latency low.")
    }

    private fun updateCaptureForRotation() {
        if (projection == null || virtualDisplay == null || reconfiguringCapture.get()) return
        val size = getRealDisplaySize()
        val width = size.x
        val height = size.y
        if (width <= 0 || height <= 0 || (width == captureWidth && height == captureHeight)) return
        if (!reconfiguringCapture.compareAndSet(false, true)) return
        DebugLog.info("Display orientation/size changed: ${captureWidth}x${captureHeight} -> ${width}x${height}; rebuilding capture surface")
        val oldReader = reader
        try {
            attachImageReader(width, height)
            val density = resources.displayMetrics.densityDpi
            virtualDisplay?.resize(width, height, density)
            virtualDisplay?.setSurface(reader?.surface)
            captureWidth = width
            captureHeight = height
            worker.execute {
                try {
                    configureModelForDisplay(width, height)
                    smoothedTargetX = Float.NaN
                    smoothedTargetY = Float.NaN
                    trackedBoxLeft = Float.NaN
                    trackedBoxTop = Float.NaN
                    trackedBoxRight = Float.NaN
                    trackedBoxBottom = Float.NaN
                    persistedMoveValid = false
                    getSharedPreferences("screen_points", MODE_PRIVATE).edit().putBoolean("move_valid", false).apply()
                    DebugLog.info("Landscape/portrait capture recalibrated to ${width}x${height}; pose coordinates now map to the full display")
                } catch (e: Exception) {
                    DebugLog.error("Could not reconfigure pose model after display rotation", e)
                } finally {
                    reconfiguringCapture.set(false)
                }
            }
            // Queue old-reader disposal behind any in-flight inference using its Image.
            worker.execute { try { oldReader?.close() } catch (e: Exception) { DebugLog.warn("Old ImageReader close failed: ${e.message}") } }
        } catch (e: Exception) {
            reconfiguringCapture.set(false)
            DebugLog.error("Could not rebuild capture surface after display rotation", e)
        }
    }
    private fun configureModelForDisplay(screenWidth: Int, screenHeight: Int) {
        // MultiPose supports dynamic dimensions. Keep a 256px maximum side (multiple of 32),
        // matching the model card's recommended default while preserving the screen aspect ratio.
        // A smaller tensor reduces CPU work versus the previous 384px square input.
        modelInputWidth = INPUT_SIZE
        modelInputHeight = INPUT_SIZE
        letterboxInput = true
        DebugLog.info("MoveNet input fixed at [1, ${INPUT_SIZE}, ${INPUT_SIZE}, 3]; display=${screenWidth}x${screenHeight}, aspect-preserving letterbox enabled")
    }
    private fun showOverlay() {
        if (!Settings.canDrawOverlays(this)) return
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        overlay = PoseOverlayView(this)
        val pointPrefs = getSharedPreferences("screen_points", MODE_PRIVATE)
        overlay?.setPoints(
            pointPrefs.getFloat("drag_x", .5f),
            pointPrefs.getFloat("drag_y", .5f),
            pointPrefs.getFloat("move_x", .5f),
            pointPrefs.getFloat("move_y", .5f)
        )
        overlay?.setOptions(pointPrefs.getBoolean("show_markers", true), pointPrefs.getBoolean("show_boxes", false), pointPrefs.getBoolean("show_skeleton", true), fpsVisible = pointPrefs.getBoolean("show_fps", true), dragLabelVisible = pointPrefs.getBoolean("show_drag_label", true), moveLabelVisible = pointPrefs.getBoolean("show_move_label", true))
        val maxRefreshRate = if (Build.VERSION.SDK_INT >= 23) {
            @Suppress("DEPRECATION")
            wm.defaultDisplay.supportedModes.maxOfOrNull { it.refreshRate } ?: wm.defaultDisplay.refreshRate
        } else {
            @Suppress("DEPRECATION")
            wm.defaultDisplay.refreshRate
        }
        // FLAG_SECURE makes Android exclude this app-owned drawing layer from
        // screenshots and MediaProjection frames. Detection therefore never feeds
        // its own boxes, skeletons, labels, or target markers back into the model.
        val params = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_SECURE, PixelFormat.TRANSLUCENT).apply {
            alpha = 0.8f
            preferredRefreshRate = maxRefreshRate
        }
        DebugLog.info("Overlay requested display refresh preference: ${maxRefreshRate}Hz; Android/Samsung may select a different active mode")
        wm.addView(overlay, params)

        // Floating MOUSE control. Holding it enables aim guidance only; it never injects touchscreen gestures.
        val savedSize = pointPrefs.getInt("hold_size_dp", 64).coerceIn(48, 160)
        holdControl = TextView(this).apply {
            text = "MOUSE"
            gravity = Gravity.CENTER
            textSize = 11f
            letterSpacing = .08f
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(205, 80, 80, 80))
                setStroke(dp(1), Color.argb(210, 222, 222, 222))
            }
            elevation = dp(8).toFloat()
            setOnGenericMotionListener { _, event ->
                val mouseSource = event.isFromSource(InputDevice.SOURCE_MOUSE) ||
                    event.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE)
                if (!mouseSource) return@setOnGenericMotionListener false
                when (event.actionMasked) {
                    MotionEvent.ACTION_BUTTON_PRESS -> {
                        if (event.actionButton == MotionEvent.BUTTON_SECONDARY &&
                            pointPrefs.getBoolean("mouse_hold_enabled", true)) {
                            pointPrefs.edit().putBoolean("mouse_assist_active", true).apply()
                            setHoldButtonVisual(true)
                            DebugLog.info("Floating MOUSE generic-motion RMB DOWN; source=" + event.source + ", deviceId=" + event.deviceId)
                        }
                        true
                    }
                    MotionEvent.ACTION_BUTTON_RELEASE -> {
                        if (event.actionButton == MotionEvent.BUTTON_SECONDARY) {
                            pointPrefs.edit().putBoolean("mouse_assist_active", false).apply()
                            setHoldButtonVisual(false)
                            DebugLog.info("Floating MOUSE generic-motion RMB UP; source=" + event.source + ", deviceId=" + event.deviceId)
                        }
                        true
                    }
                    else -> false
                }
            }
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        // The floating control itself is an intentional touch target. Accept a
                        // finger press or mouse press here; touches elsewhere still pass through
                        // because the full-screen drawing overlay remains NOT_TOUCHABLE.
                        if (!pointPrefs.getBoolean("mouse_hold_enabled", true)) return@setOnTouchListener false
                        val editing = pointPrefs.getBoolean("move_hold_button", false)
                        holdDownRawX = event.rawX
                        holdDownRawY = event.rawY
                        holdStartWindowX = holdControlParams?.x ?: dp(14)
                        holdStartWindowY = holdControlParams?.y ?: dp(128)
                        holdEditGesture = pointPrefs.getBoolean("move_hold_button", false)
                        holdMoving = false
                        // A normal press always activates guidance. If bubble-edit mode is
                        // enabled, a deliberate drag converts this same gesture into repositioning.
                        pointPrefs.edit().putBoolean("mouse_assist_active", true).apply()
                        setHoldButtonVisual(true)
                        DebugLog.info("Floating MOUSE DOWN; aim guidance active")
                        true
                    }
                    MotionEvent.ACTION_BUTTON_PRESS -> {
                        if (event.actionButton == MotionEvent.BUTTON_SECONDARY &&
                            pointPrefs.getBoolean("mouse_hold_enabled", true)) {
                            holdDownRawX = event.rawX
                            holdDownRawY = event.rawY
                            holdStartWindowX = holdControlParams?.x ?: dp(14)
                            holdStartWindowY = holdControlParams?.y ?: dp(128)
                            // A physical RMB click on the bubble activates aim; it is not a drag gesture.
                            holdEditGesture = false
                            holdMoving = false
                            pointPrefs.edit().putBoolean("mouse_assist_active", true).apply()
                            setHoldButtonVisual(true)
                            DebugLog.info("Floating MOUSE RMB pressed; aim guidance active")
                        }
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - holdDownRawX
                        val dy = event.rawY - holdDownRawY
                        if (holdEditGesture && !holdMoving && hypot(dx, dy) > dp(9)) {
                            holdMoving = true
                            pointPrefs.edit().putBoolean("mouse_assist_active", false).apply()
                            setHoldButtonVisual(false, editing = true)
                            holdControl?.text = "MOVE"
                            DebugLog.info("Floating MOUSE drag detected; switching from aim hold to bubble reposition")
                        }
                        if (holdEditGesture && holdMoving) {
                            holdControlParams?.let { lp ->
                                lp.x = (holdStartWindowX - dx.toInt()).coerceAtLeast(0)
                                lp.y = (holdStartWindowY + dy.toInt()).coerceAtLeast(0)
                                try {
                                    (getSystemService(WINDOW_SERVICE) as WindowManager).updateViewLayout(view, lp)
                                    pointPrefs.edit().putInt("hold_x", lp.x).putInt("hold_y", lp.y).apply()
                                } catch (e: Exception) { DebugLog.error("Could not move floating HOLD button", e) }
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_BUTTON_RELEASE -> {
                        if (event.actionButton == MotionEvent.BUTTON_SECONDARY) {
                            pointPrefs.edit().putBoolean("mouse_assist_active", false).apply()
                            holdMoving = false
                            setHoldButtonVisual(false)
                            holdEditGesture = false
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        pointPrefs.edit().putBoolean("mouse_assist_active", false).apply()
                        holdMoving = false
                        setHoldButtonVisual(false)
                        holdEditGesture = false
                        DebugLog.info("Floating MOUSE control released; aim guidance stopped")
                        true
                    }
                    else -> true
                }
            }
        }
        val buttonParams = WindowManager.LayoutParams(
            dp(savedSize), dp(savedSize),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_SPLIT_TOUCH or
                // The floating MOUSE bubble is also a secure, capture-excluded window.
                WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = pointPrefs.getInt("hold_x", dp(14)).coerceAtLeast(0)
            y = pointPrefs.getInt("hold_y", dp(128)).coerceAtLeast(0)
            alpha = pointPrefs.getInt("hold_opacity", 78).coerceIn(0, 100) / 100f
        }
        holdControlParams = buttonParams
        holdControl?.let { wm.addView(it, buttonParams) }
        refreshOverlaySettings()
    }


    private fun setHoldButtonVisual(held: Boolean, editing: Boolean = false) {
        val button = holdControl ?: return
        val active = held && !editing
        button.text = when {
            editing -> "MOVE"
            active -> "AIM"
            else -> "MOUSE"
        }
        button.isPressed = active || editing
        button.contentDescription = when {
            editing -> "Move floating MOUSE button"
            active -> "Aim guidance active while pressed"
            else -> "Hold to activate aim guidance"
        }
        (button.background as? GradientDrawable)?.apply {
            setColor(if (active) Color.argb(235, 28, 116, 78) else if (editing) Color.argb(225, 82, 82, 82) else Color.argb(205, 80, 80, 80))
            setStroke(dp(if (active) 2 else 1), if (active) Color.rgb(142, 255, 194) else Color.argb(210, 222, 222, 222))
        }
        button.invalidate()
    }

    private fun createYoloEngine(file: File): YoloDetectionEngine {
        return if (file.extension.equals("onnx", true)) {
            DebugLog.info("MODULE ONNX_RUNTIME_LOAD_BEGIN: ${file.name} bytes=${file.length()}")
            YoloOnnxEngine(file).also { DebugLog.info("MODULE ONNX_RUNTIME_ACTIVE: ${file.name}") }
        } else {
            YoloTfliteEngine(file)
        }
    }

    private fun currentModelSelectionKey(): String {
        val prefs = getSharedPreferences("models", MODE_PRIVATE)
        return listOf(prefs.getString("selected_detector", "pose") ?: "pose", prefs.getString("selected_tflite", "") ?: "", prefs.getString("selected_yolo_tflite", "") ?: "").joinToString("|")
    }

    // Serialized with inference so no frame can use an interpreter while it is replaced.
    private fun reloadSelectedModelsIfChanged() {
        if (currentModelSelectionKey() == loadedModelSelectionKey) return
        DebugLog.info("MODULE CHANGE_DETECTED: selected local module changed; preparing exact selected file")
        worker.execute {
            val key = currentModelSelectionKey()
            if (key == loadedModelSelectionKey) return@execute
            try {
                val prefs = getSharedPreferences("models", MODE_PRIVATE)
                val detector = prefs.getString("selected_detector", "pose") ?: "pose"
                val posePath = prefs.getString("selected_tflite", null)
                val yoloPath = prefs.getString("selected_yolo_tflite", null)
                val selectedPose = posePath?.let { File(it) }
                val selectedYolo = yoloPath?.let { File(it) }
                DebugLog.info("MODULE RELOAD_BEGIN: detector=$detector posePath=${posePath ?: "<built-in>"} yoloPath=${yoloPath ?: "<none>"}")

                val oldGpuDelegate = gpuDelegate
                val builtinBytes = assets.open(MODEL_FILE).use { it.readBytes() }
                var candidatePoseName = MODEL_FILE
                val candidatePose: Interpreter
                val candidateYolo: YoloDetectionEngine?
                if (detector == "pose") {
                    candidateYolo = null
                    candidatePose = if (!posePath.isNullOrBlank()) {
                        val file = selectedPose
                        if (file == null || !file.isFile || file.length() <= 0L) {
                            throw java.io.FileNotFoundException("Selected local pose module is missing or empty: $posePath")
                        }
                        DebugLog.info("MODULE RELOAD_POSE_VALIDATING: ${file.name}")
                        createCompatibleInterpreter(file.readBytes()).also { candidatePoseName = file.name }
                    } else {
                        createCompatibleInterpreter(builtinBytes)
                    }
                } else if (detector == "yolo") {
                    // Keep a valid selected pose model as the companion for skeletons;
                    // if it is incompatible, use built-in pose only as a companion.
                    candidatePose = if (selectedPose != null && selectedPose.isFile && selectedPose.length() > 0L) {
                        try {
                            createCompatibleInterpreter(selectedPose.readBytes()).also { candidatePoseName = selectedPose.name }
                        } catch (e: Exception) {
                            DebugLog.error("MODULE POSE_COMPANION_REJECTED: ${selectedPose.name}; using built-in pose companion", e)
                            candidatePoseName = MODEL_FILE
                            createCompatibleInterpreter(builtinBytes)
                        }
                    } else {
                        if (!posePath.isNullOrBlank()) DebugLog.error("MODULE POSE_COMPANION_MISSING: $posePath")
                        createCompatibleInterpreter(builtinBytes)
                    }
                    val yoloFile = selectedYolo
                        ?: throw IllegalStateException("YOLO is selected but no local YOLO module path is saved.")
                    if (!yoloFile.isFile || yoloFile.length() <= 0L) {
                        throw java.io.FileNotFoundException("Selected local YOLO module is missing or empty: ${yoloFile.absolutePath}")
                    }
                    DebugLog.info("MODULE RELOAD_YOLO_VALIDATING: ${yoloFile.name}")
                    candidateYolo = createYoloEngine(yoloFile)
                } else {
                    throw IllegalStateException("Unknown selected detector '$detector'.")
                }

                // Swap only after every required selected module passed validation.
                val oldPose = interpreter
                val oldYolo = yoloEngine
                interpreter = candidatePose
                yoloEngine = candidateYolo
                yoloTargetMode = detector == "yolo"
                loadedPoseModuleName = candidatePoseName
                try { oldPose?.close() } catch (e: Exception) { DebugLog.warn("Old pose interpreter cleanup failed: ${e.message}") }
                try { oldYolo?.close() } catch (e: Exception) { DebugLog.warn("Old YOLO engine cleanup failed: ${e.message}") }
                try { oldGpuDelegate?.close() } catch (e: Exception) { DebugLog.warn("Old GPU delegate cleanup failed: ${e.message}") }
                if (gpuDelegate === oldGpuDelegate) gpuDelegate = null

                smoothedTargetX = Float.NaN; smoothedTargetY = Float.NaN
                trackedBoxLeft = Float.NaN; trackedBoxTop = Float.NaN; trackedBoxRight = Float.NaN; trackedBoxBottom = Float.NaN
                lastMoveNetPoses = emptyList(); persistedMoveValid = false
                getSharedPreferences("screen_points", MODE_PRIVATE).edit().putBoolean("move_valid", false).apply()
                loadedModelSelectionKey = key
                val activeName = if (yoloTargetMode) selectedYolo?.name ?: "missing YOLO module" else loadedPoseModuleName
                DebugLog.info("MODULE RELOAD_COMPLETE: detector=$detector active=$activeName poseCompanion=$loadedPoseModuleName yoloActive=$yoloTargetMode")
                publishStatus("Selected module active", activeName)
            } catch (e: Exception) {
                DebugLog.error("MODULE SELECTED_MODEL_ACTIVATION_FAILED: selected model was NOT silently replaced; previous runtime remains loaded", e)
                publishStatus("Selected module failed", e.message ?: e.javaClass.simpleName)
            }
            holdHandler.post { refreshOverlaySettings() }
        }
    }
    private fun refreshOverlaySettings() {
        val prefs = getSharedPreferences("screen_points", MODE_PRIVATE)
        // Resolve the active model's unique settings namespace before reading overlay switches.
        // The selected target detector may differ from the pose companion used for skeletons.
        val modelPrefs = getSharedPreferences("models", MODE_PRIVATE)
        val activePath = if (yoloTargetMode && yoloEngine != null) {
            modelPrefs.getString("selected_yolo_tflite", null)
        } else {
            modelPrefs.getString("selected_tflite", null)
        }
        val activeModule = activePath?.let { File(it).name } ?: if (yoloTargetMode) "Selected YOLO module" else loadedPoseModuleName
        val settingsStem = activePath?.let { File(it).name.substringBeforeLast('.').lowercase(java.util.Locale.ROOT) }
            ?.replace(Regex("[^a-z0-9]+"), "_")?.trim('_')
        val settingsPrefix = when {
            settingsStem.isNullOrBlank() && yoloTargetMode -> "module_phi_ai_v3_enemy_yolo"
            settingsStem.isNullOrBlank() -> "module_movenet_multipose_lightning"
            settingsStem.contains("phi_ai_v3") || settingsStem.contains("phi_ai_v3_enemy_yolo") -> "module_phi_ai_v3_enemy_yolo"
            settingsStem.contains("movenet") -> "module_movenet_multipose_lightning"
            else -> "module_$settingsStem"
        }
        overlay?.setModuleStatus(activeModule, interpreter != null || yoloEngine != null, settingsPrefix)
        overlay?.setPoints(prefs.getFloat("drag_x", .5f), prefs.getFloat("drag_y", .72f), prefs.getFloat("move_x", .5f), prefs.getFloat("move_y", .5f))
        overlay?.setOptions(prefs.getBoolean("show_markers", true), prefs.getBoolean("show_boxes", false), prefs.getBoolean("show_skeleton", true), fpsVisible = prefs.getBoolean("show_fps", true), dragLabelVisible = prefs.getBoolean("show_drag_label", true), moveLabelVisible = prefs.getBoolean("show_move_label", true))
        holdControl?.visibility = if (overlayVisible && prefs.getBoolean("show_hold", true)) android.view.View.VISIBLE else android.view.View.GONE
        val size = dp(prefs.getInt("hold_size_dp", 64).coerceIn(48, 160))
        holdControlParams?.let { lp ->
            if (lp.width != size || lp.height != size) {
                lp.width = size
                lp.height = size
            }
            lp.alpha = prefs.getInt("hold_opacity", 78).coerceIn(0, 100) / 100f
            val colors = intArrayOf(Color.rgb(103, 66, 145), Color.rgb(20, 17, 25))
            val tint = colors[prefs.getInt("hold_color", 0).coerceIn(0, colors.lastIndex)]
            (holdControl?.background as? GradientDrawable)?.setColor(Color.argb(205, Color.red(tint), Color.green(tint), Color.blue(tint)))
            try { holdControl?.let { (getSystemService(WINDOW_SERVICE) as WindowManager).updateViewLayout(it, lp) } } catch (e: Exception) { DebugLog.error("Could not apply floating HOLD appearance", e) }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun runPose(image: Image) {
        val model = interpreter ?: return
        val plane = image.planes[0]
        val buffer = plane.buffer
        val srcWidth = image.width
        val srcHeight = image.height
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride < 4 || rowStride < srcWidth * pixelStride) {
            throw IllegalStateException("Unexpected RGBA capture layout: pixelStride=$pixelStride rowStride=$rowStride")
        }
        val inputWidth = modelInputWidth
        val inputHeight = modelInputHeight
        val scale = minOf(inputWidth.toFloat() / srcWidth, inputHeight.toFloat() / srcHeight)
        val scaledWidth = (srcWidth * scale).toInt().coerceAtLeast(1)
        val scaledHeight = (srcHeight * scale).toInt().coerceAtLeast(1)
        val offsetX = if (letterboxInput) (inputWidth - scaledWidth) / 2 else 0
        val offsetY = if (letterboxInput) (inputHeight - scaledHeight) / 2 else 0
        val input = inputBuffer ?: ByteBuffer.allocateDirect(inputWidth * inputHeight * 3)
            .order(ByteOrder.nativeOrder()).also { inputBuffer = it }
        val preprocessStarted = SystemClock.elapsedRealtime()
        // Rebuild source-coordinate maps only when capture resolution or resize geometry changes.
        // This removes 512 divisions and map writes from every steady-state frame.
        if (mapSourceWidth != srcWidth || mapSourceHeight != srcHeight ||
            mapScaledWidth != scaledWidth || mapScaledHeight != scaledHeight || mapScale != scale) {
            for (x in 0 until scaledWidth) sourceXMap[x] = (x / scale).toInt().coerceIn(0, srcWidth - 1)
            for (y in 0 until scaledHeight) sourceYMap[y] = (y / scale).toInt().coerceIn(0, srcHeight - 1)
            mapSourceWidth = srcWidth
            mapSourceHeight = srcHeight
            mapScaledWidth = scaledWidth
            mapScaledHeight = scaledHeight
            mapScale = scale
        }
        input.clear()
        input.put(zeroInput)
        val base = buffer.position()
        for (y in 0 until scaledHeight) {
            val rowBase = base + sourceYMap[y] * rowStride
            input.position(((y + offsetY) * inputWidth + offsetX) * 3)
            for (x in 0 until scaledWidth) {
                val index = rowBase + sourceXMap[x] * pixelStride
                input.put(buffer.get(index))
                input.put(buffer.get(index + 1))
                input.put(buffer.get(index + 2))
            }
        }
        input.rewind()
        val preprocessMs = SystemClock.elapsedRealtime() - preprocessStarted
        val inferenceStarted = SystemClock.elapsedRealtime()
        model.run(input, outputBuffer)
        val inferenceMs = SystemClock.elapsedRealtime() - inferenceStarted
        val postprocessStarted = SystemClock.elapsedRealtime()
        val poses = ArrayList<DetectedPose>(6)
        // Map model coordinates through the exact letterbox transform; do not apply a device-specific offset.
        fun screenX(value: Float): Float = value.coerceIn(0f, 1f)
        val minPredictionConfidence = prefsConfidenceThreshold()
        for (row in outputBuffer[0]) {
            val score = row[55]
            if (score < minPredictionConfidence) continue
            val points = ArrayList<PosePoint>(17)
            for (k in 0 until 17) {
                val modelY = row[k * 3] * inputHeight
                val modelX = row[k * 3 + 1] * inputWidth
                val confidence = row[k * 3 + 2]
                val x = screenX((modelX - offsetX) / scaledWidth)
                val y = ((modelY - offsetY) / scaledHeight).coerceIn(0f, 1f)
                points.add(PosePoint(x, y, confidence))
            }
            // MoveNet box coordinates are normalized to the square model tensor.
            // Undo the centered letterbox before drawing them over the original display.
            val boxTop = ((row[51] * inputHeight - offsetY) / scaledHeight).coerceIn(0f, 1f)
            val boxLeft = ((row[52] * inputWidth - offsetX) / scaledWidth).coerceIn(0f, 1f)
            val boxBottom = ((row[53] * inputHeight - offsetY) / scaledHeight).coerceIn(0f, 1f)
            val boxRight = ((row[54] * inputWidth - offsetX) / scaledWidth).coerceIn(0f, 1f)
            poses.add(DetectedPose(points, score, boxTop, boxLeft, boxBottom, boxRight))
        }
        val now = SystemClock.elapsedRealtime()
        if (!yoloTargetMode) {
            val previous = previousInferenceMs
            if (previous > 0L) {
                val instant = 1000f / (now - previous).coerceAtLeast(1L)
                smoothedFps = if (smoothedFps <= 0f) instant else smoothedFps * .78f + instant * .22f
            }
            previousInferenceMs = now
        }
        val prefs = getSharedPreferences("screen_points", MODE_PRIVATE)
        lastMoveNetPoses = poses
        // When an Enemy detector is selected, do not draw unrelated MoveNet poses.
        // The selected detector alone owns the visible detections in that mode.
        if (!yoloTargetMode) {
            overlay?.setOptions(
                prefs.getBoolean("show_markers", true),
                prefs.getBoolean("show_boxes", false),
                prefs.getBoolean("show_skeleton", true),
                poses,
                prefs.getBoolean("show_fps", true),
                prefs.getBoolean("show_drag_label", true),
                prefs.getBoolean("show_move_label", true),
                fpsValue = smoothedFps
            )
        }
        if (yoloTargetMode) {
            logPipelinePerformance(now, preprocessMs, inferenceMs, postprocessStarted, poses.size)
            return
        }
        if (poses.isEmpty()) {
            logPipelinePerformance(now, preprocessMs, inferenceMs, postprocessStarted, poses.size)
            if (now - lastNoPoseStatusMs > 3000L) {
                val highestScore = outputBuffer[0].maxOfOrNull { it[55] } ?: 0f
                DebugLog.info("Pose diagnostics: no accepted person; max instance score=" + String.format(java.util.Locale.US, "%.3f", highestScore) +
                    ", input=" + modelInputWidth + "x" + modelInputHeight + ", fps=" + smoothedFps.toInt())
            }
            if (now - lastPoseMs > 900L) {
                if (persistedMoveValid) {
                    prefs.edit().putBoolean("move_valid", false).apply()
                    persistedMoveValid = false
                }
                smoothedTargetX = Float.NaN
                smoothedTargetY = Float.NaN
                trackedBoxLeft = Float.NaN
                trackedBoxTop = Float.NaN
                trackedBoxRight = Float.NaN
                trackedBoxBottom = Float.NaN
            }
            if (now - lastNoPoseStatusMs > 3000L) {
                lastNoPoseStatusMs = now
                publishStatus("Scanning screen", "MoveNet detects human bodies, not custom game Enemy classes. For Enemy tracking, install PHI AI V3 · Enemy Detector from Module Center; its TFLite build is selected separately from the .pt/.pth checkpoint.")
            }
            return
        }
        if (!prefs.getBoolean("track_person", true)) {
            logPipelinePerformance(now, preprocessMs, inferenceMs, postprocessStarted, poses.size)
            return
        }

        // Associate by last target position and bounding-box overlap so changing model row
        // order is less likely to make the MOVE point jump to a different person.
        val previousX = smoothedTargetX
        val previousY = smoothedTargetY
        val bestPose = poses.maxByOrNull { pose ->
            val candidate = trackingAnchor(pose)
            val distancePenalty = if (previousX.isNaN() || previousY.isNaN()) 0f
                else hypot(candidate.x - previousX, candidate.y - previousY) * 1.10f
            val overlap = boxIoU(trackedBoxLeft, trackedBoxTop, trackedBoxRight, trackedBoxBottom,
                pose.boxLeft, pose.boxTop, pose.boxRight, pose.boxBottom)
            pose.confidence + overlap * 0.70f - distancePenalty
        } ?: return
        trackedBoxLeft = bestPose.boxLeft
        trackedBoxTop = bestPose.boxTop
        trackedBoxRight = bestPose.boxRight
        trackedBoxBottom = bestPose.boxBottom

        // Target the head slightly below its centre; fall back to the upper chest if obscured.
        val headPoints = bestPose.points.take(5).filter { it.confidence >= .14f }
        val shoulders = listOfNotNull(bestPose.points.getOrNull(5), bestPose.points.getOrNull(6))
            .filter { it.confidence >= .14f }
        val head = if (headPoints.isNotEmpty()) {
            PosePoint(headPoints.map { it.x }.average().toFloat(), headPoints.map { it.y }.average().toFloat(),
                headPoints.map { it.confidence }.average().toFloat())
        } else null
        val shoulderCenter = if (shoulders.isNotEmpty()) {
            PosePoint(shoulders.map { it.x }.average().toFloat(), shoulders.map { it.y }.average().toFloat(),
                shoulders.map { it.confidence }.average().toFloat())
        } else null
        val hips = listOfNotNull(bestPose.points.getOrNull(11), bestPose.points.getOrNull(12))
            .filter { it.confidence >= .14f }
        val hipCenter = if (hips.isNotEmpty()) PosePoint(
            hips.map { it.x }.average().toFloat(), hips.map { it.y }.average().toFloat(),
            hips.map { it.confidence }.average().toFloat()
        ) else null
        val torsoCenter = if (shoulderCenter != null && hipCenter != null) PosePoint(
            (shoulderCenter.x + hipCenter.x) * .5f, (shoulderCenter.y + hipCenter.y) * .5f,
            minOf(shoulderCenter.confidence, hipCenter.confidence)
        ) else shoulderCenter ?: hipCenter
        val target = when (prefs.getInt("aim_point", 0).coerceIn(0, 3)) {
            1 -> head ?: shoulderCenter ?: torsoCenter
            2 -> shoulderCenter ?: head ?: torsoCenter
            3 -> torsoCenter ?: shoulderCenter ?: head
            else -> if (head != null && shoulderCenter != null) {
                PosePoint(head.x * .78f + shoulderCenter.x * .22f, head.y * .78f + shoulderCenter.y * .22f, head.confidence)
            } else head ?: shoulderCenter ?: torsoCenter
        } ?: run {
            val boxHeight = (bestPose.boxBottom - bestPose.boxTop).coerceAtLeast(.04f)
            PosePoint((bestPose.boxLeft + bestPose.boxRight) / 2f,
                (bestPose.boxTop + boxHeight * .24f).coerceIn(0f, 1f), bestPose.confidence)
        }
        val oldX = smoothedTargetX
        val oldY = smoothedTargetY
        val movement = if (oldX.isNaN() || oldY.isNaN()) 1f else hypot(target.x - oldX, target.y - oldY)
        // Damp small detector jitter while still responding quickly to real movement.
        val baseResponse = when {
            movement > .060f -> .92f
            movement > .015f -> .82f
            movement > .004f -> .68f
            else -> .54f
        }
        val responseScale = floatArrayOf(.62f, .82f, 1.0f, 1.35f)[prefs.getInt("aim_response", 2).coerceIn(0, 3)]
        val responsiveness = (baseResponse * responseScale).coerceIn(.20f, .98f)
        smoothedTargetX = if (oldX.isNaN()) target.x else oldX * (1f - responsiveness) + target.x * responsiveness
        smoothedTargetY = if (oldY.isNaN()) target.y else oldY * (1f - responsiveness) + target.y * responsiveness
        lastPoseMs = now
        // Keep the MOVE point on the exact detected screen-space coordinate.
        val targetX = smoothedTargetX.coerceIn(0f, 1f)
        val targetY = smoothedTargetY.coerceIn(0f, 1f)
        // Keep the live gesture target at full inference rate, but persist UI preferences
        // only on first acquisition and then at 4 Hz instead of scheduling disk writes per frame.
        if (!persistedMoveValid || now - lastTargetPrefsWriteMs >= 250L) {
            prefs.edit().putFloat("move_x", targetX).putFloat("move_y", targetY).putBoolean("move_valid", true).apply()
            lastTargetPrefsWriteMs = now
            persistedMoveValid = true
        }
        val dragX = prefs.getFloat("drag_x", .5f)
        val dragY = prefs.getFloat("drag_y", .5f)
        overlay?.setPoints(dragX, dragY, targetX, targetY)
        if (now - lastNoPoseStatusMs > 900L) {
            lastNoPoseStatusMs = now
            publishStatus("Person detected", "Tracking head / upper-chest point at " + (targetX * 100).toInt() + "%, " + (targetY * 100).toInt() + "% · " + smoothedFps.toInt() + " FPS")
        }
        logPipelinePerformance(now, preprocessMs, inferenceMs, postprocessStarted, poses.size)
    }

    private fun prefsConfidenceThreshold(): Float =
        getSharedPreferences("screen_points", MODE_PRIVATE)
            .getInt("prediction_confidence_percent", 25).coerceIn(10, 95) / 100f

    private fun runYolo(image: Image) {
        val engine = yoloEngine ?: return
        val started = SystemClock.elapsedRealtime()
        val prefs = getSharedPreferences("screen_points", MODE_PRIVATE)
        val minPredictionConfidence = prefs.getInt("prediction_confidence_percent", 25).coerceIn(10, 95) / 100f
        val boxes = engine.detect(image, minPredictionConfidence)
        val now = SystemClock.elapsedRealtime()
        val previousYolo = previousYoloInferenceMs
        if (previousYolo > 0L) {
            val instant = 1000f / (now - previousYolo).coerceAtLeast(1L)
            smoothedFps = if (smoothedFps <= 0f) instant else smoothedFps * .78f + instant * .22f
        }
        previousYoloInferenceMs = now
        val boxPoses = boxes.map { box ->
            DetectedPose(emptyList(), box.confidence, box.top, box.left, box.bottom, box.right)
        }
        overlay?.setOptions(
            prefs.getBoolean("show_markers", true),
            prefs.getBoolean("show_boxes", false),
            prefs.getBoolean("show_skeleton", true),
            boxPoses.take(3),
            prefs.getBoolean("show_fps", true),
            prefs.getBoolean("show_drag_label", true),
            prefs.getBoolean("show_move_label", true),
            fpsValue = smoothedFps
        )
        if (boxes.isEmpty()) {
            if (now - lastPoseMs > 900L) {
                if (persistedMoveValid) prefs.edit().putBoolean("move_valid", false).apply()
                persistedMoveValid = false
                smoothedTargetX = Float.NaN
                smoothedTargetY = Float.NaN
                trackedBoxLeft = Float.NaN
                trackedBoxTop = Float.NaN
                trackedBoxRight = Float.NaN
                trackedBoxBottom = Float.NaN
            }
            if (now - lastNoPoseStatusMs > 3000L) {
                lastNoPoseStatusMs = now
                publishStatus("Scanning for Enemy", "YOLO did not return a confident Enemy box in the latest screen frame.")
            }
            return
        }
        val previousX = smoothedTargetX
        val previousY = smoothedTargetY
        val best = boxes.maxByOrNull { box ->
            val overlap = boxIoU(trackedBoxLeft, trackedBoxTop, trackedBoxRight, trackedBoxBottom,
                box.left, box.top, box.right, box.bottom)
            val distance = if (previousX.isNaN() || previousY.isNaN()) 0f
                else hypot(box.targetX - previousX, box.targetY - previousY)
            box.confidence + overlap * .70f - distance * 1.10f
        } ?: return
        trackedBoxLeft = best.left
        trackedBoxTop = best.top
        trackedBoxRight = best.right
        trackedBoxBottom = best.bottom
        val oldX = smoothedTargetX
        val oldY = smoothedTargetY
        val movement = if (oldX.isNaN() || oldY.isNaN()) 1f else hypot(best.targetX - oldX, best.targetY - oldY)
        // Smooth bounding-box vibration without making the target feel detached.
        val baseResponse = when {
            movement > .060f -> .92f
            movement > .015f -> .82f
            movement > .004f -> .68f
            else -> .54f
        }
        val responseScale = floatArrayOf(.62f, .82f, 1.0f, 1.35f)[prefs.getInt("aim_response", 2).coerceIn(0, 3)]
        val responsiveness = (baseResponse * responseScale).coerceIn(.20f, .98f)
        smoothedTargetX = if (oldX.isNaN()) best.targetX else oldX * (1f - responsiveness) + best.targetX * responsiveness
        smoothedTargetY = if (oldY.isNaN()) best.targetY else oldY * (1f - responsiveness) + best.targetY * responsiveness
        lastPoseMs = now
        // Use the exact detected screen-space coordinate without an artificial offset.
        val targetX = smoothedTargetX.coerceIn(0f, 1f)
        val targetY = smoothedTargetY.coerceIn(0f, 1f)
        if (!persistedMoveValid || now - lastTargetPrefsWriteMs >= 250L) {
            prefs.edit().putFloat("move_x", targetX).putFloat("move_y", targetY).putBoolean("move_valid", true).apply()
            lastTargetPrefsWriteMs = now
            persistedMoveValid = true
        }
        val dragX = prefs.getFloat("drag_x", .5f)
        val dragY = prefs.getFloat("drag_y", .5f)
        overlay?.setPoints(dragX, dragY, targetX, targetY)
        if (now - lastNoPoseStatusMs > 900L) {
            lastNoPoseStatusMs = now
            publishStatus("Enemy detected", "YOLO upper-box target at " + (targetX * 100).toInt() + "%, " + (targetY * 100).toInt() + "% · " + smoothedFps.toInt() + " FPS")
        }
        if (now - lastPipelineLogMs >= 5000L) {
            DebugLog.info("YOLO pipeline: inference=" + (now - started) + "ms detections=" + boxes.size +
                " confidence=" + String.format(java.util.Locale.US, "%.2f", best.confidence) + " fps=" + smoothedFps.toInt())
            lastPipelineLogMs = now
        }
    }

    private fun trackingAnchor(pose: DetectedPose): PosePoint {
        var sumX = 0f
        var sumY = 0f
        var count = 0
        for (index in 0..4) {
            val point = pose.points[index]
            if (point.confidence >= .14f) { sumX += point.x; sumY += point.y; count++ }
        }
        if (count == 0) {
            for (index in 5..6) {
                val point = pose.points[index]
                if (point.confidence >= .14f) { sumX += point.x; sumY += point.y; count++ }
            }
        }
        return if (count > 0) PosePoint(sumX / count, sumY / count, pose.confidence)
        else PosePoint((pose.boxLeft + pose.boxRight) * .5f,
            pose.boxTop + (pose.boxBottom - pose.boxTop) * .22f, pose.confidence)
    }

    private fun boxIoU(
        oldLeft: Float, oldTop: Float, oldRight: Float, oldBottom: Float,
        newLeft: Float, newTop: Float, newRight: Float, newBottom: Float
    ): Float {
        if (oldLeft.isNaN() || oldTop.isNaN() || oldRight.isNaN() || oldBottom.isNaN()) return 0f
        val iw = (minOf(oldRight, newRight) - maxOf(oldLeft, newLeft)).coerceAtLeast(0f)
        val ih = (minOf(oldBottom, newBottom) - maxOf(oldTop, newTop)).coerceAtLeast(0f)
        val intersection = iw * ih
        val oldArea = (oldRight - oldLeft).coerceAtLeast(0f) * (oldBottom - oldTop).coerceAtLeast(0f)
        val newArea = (newRight - newLeft).coerceAtLeast(0f) * (newBottom - newTop).coerceAtLeast(0f)
        val union = oldArea + newArea - intersection
        return if (union > 0f) intersection / union else 0f
    }

    private fun logPipelinePerformance(
        now: Long, preprocessMs: Long, inferenceMs: Long, postprocessStarted: Long, poseCount: Int
    ) {
        if (now - lastPipelineLogMs < 5000L) return
        val postprocessMs = SystemClock.elapsedRealtime() - postprocessStarted
        DebugLog.info("Pipeline timing: preprocess=${preprocessMs}ms inference=${inferenceMs}ms postprocess=${postprocessMs}ms fps=${smoothedFps.toInt()} poses=${poseCount}")
        lastPipelineLogMs = now
    }

    private fun publishStatus(status: String, detail: String = "") {
        val update = Intent(ACTION_STATUS).setPackage(packageName)
            .putExtra(EXTRA_STATUS, status)
            .putExtra(EXTRA_DETAIL, detail)
        sendBroadcast(update)
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, notification(status, detail))
    }

    private fun notification(status: String = "67_phone is detecting", detail: String = "Screen analysis is running on this device"): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val stop = PendingIntent.getService(this, 1, Intent(this, DetectionService::class.java).setAction("STOP"), flags)
        val toggle = PendingIntent.getBroadcast(this, 2, Intent(ACTION_TOGGLE).setPackage(packageName), flags)
        return Notification.Builder(this, CHANNEL)
            .setContentTitle(status)
            .setContentText(detail.take(120))
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .addAction(Notification.Action.Builder(null, "Toggle overlay", toggle).build())
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOngoing(true).build()
    }
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "67_phone detection", NotificationManager.IMPORTANCE_LOW))
    }
    override fun onDestroy() {
        try { unregisterReceiver(toggleReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(refreshReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(mouseHoldReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(mousePointerReceiver) } catch (_: Exception) {}
        try { displayManager?.unregisterDisplayListener(displayListener) } catch (_: Exception) {}
        displayManager = null
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        try { overlay?.let { wm.removeView(it) } } catch (_: Exception) {}
        try { holdControl?.let { wm.removeView(it) } } catch (_: Exception) {}
        // Detach the callback before shutting down the executor so no new frame can
        // be submitted after the cleanup barrier has been queued.
        try { reader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
        // Stop frame production first; the worker owns Images until its finally block.
        virtualDisplay?.release()
        projection?.stop()
        inputBuffer = null
        try {
            worker.submit {
                try { reader?.close() } catch (e: Exception) { DebugLog.warn("ImageReader close failed during shutdown: ${e.message}") }
                reader = null
                try { interpreter?.close() } catch (_: Exception) {}
                try { gpuDelegate?.close() } catch (_: Exception) {}
                try { yoloEngine?.close() } catch (_: Exception) {}
                interpreter = null
                gpuDelegate = null
                yoloEngine = null
            }.get(5, java.util.concurrent.TimeUnit.SECONDS)
        } catch (e: Exception) { DebugLog.warn("Inference/resource cleanup is still draining: ${e.message}") }
        worker.shutdown()
        imageCallbackThread?.quitSafely(); imageCallbackThread = null
        DebugLog.info("DetectionService destroyed; releasing capture resources")
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
    override fun onBind(intent: Intent?) = null
}
