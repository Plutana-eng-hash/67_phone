package com.plutana.phone67

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.media.Image
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * Direct ONNX Runtime adapter for common YOLO detection exports.
 * Supports one float32 RGB image input [1,3,H,W] or [1,H,W,3] and one
 * float32 detection output [1,features,candidates] / [1,candidates,features].
 * This is intentionally strict: arbitrary ONNX graphs are not assumed to be YOLO.
 */
class YoloOnnxEngine(file: File) : YoloDetectionEngine {
    private val modelName = file.name
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val sessionOptions: OrtSession.SessionOptions
    private val backendName: String
    private val inputName: String
    private val inputWidth: Int
    private val inputHeight: Int
    private val channelsFirst: Boolean
    private val inputType: ai.onnxruntime.OnnxJavaType
    private val outputName: String
    private val outputType: ai.onnxruntime.OnnxJavaType
    private val outputShape: LongArray
    private val outputChannelsFirst: Boolean
    private val featureCount: Int
    private val candidateCount: Int
    private val inputValues: FloatArray
    private val inputBytes: ByteBuffer
    private val inputFloats: FloatBuffer?
    private val inputHalves: ShortBuffer?
    private val inputTensor: OnnxTensor
    private val zeroInputBytes: ByteArray
    private val sourceX: IntArray
    private val sourceY: IntArray
    private var mappedW = -1
    private var mappedH = -1
    private var mappedSourceW = -1
    private var mappedSourceH = -1
    private var lastPerformanceLogMs = 0L

    init {
        require(file.isFile && file.length() > 0L) { "ONNX file is missing or empty" }
        // Keep a little CPU headroom for the game, screen capture and overlay.
        // XNNPACK is attempted first for this floating-point image model; CPU remains
        // the reliable fallback if the provider cannot initialize this graph.
        val cpuThreads = (Runtime.getRuntime().availableProcessors() / 3).coerceIn(1, 3)
        var selectedOptions: OrtSession.SessionOptions? = null
        var selectedSession: OrtSession? = null
        var selectedBackend = "CPU"
        val acceleratedOptions = OrtSession.SessionOptions()
        try {
            acceleratedOptions.setIntraOpNumThreads(cpuThreads)
            acceleratedOptions.setInterOpNumThreads(1)
            acceleratedOptions.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            acceleratedOptions.setMemoryPatternOptimization(true)
            val addXnnpack = acceleratedOptions.javaClass.getMethod("addXnnpack", Map::class.java)
            addXnnpack.invoke(acceleratedOptions, mapOf("intra_op_num_threads" to cpuThreads.toString()))
            selectedSession = env.createSession(file.absolutePath, acceleratedOptions)
            selectedOptions = acceleratedOptions
            selectedBackend = "XNNPACK + CPU fallback"
        } catch (acceleratedError: Exception) {
            try { selectedSession?.close() } catch (_: Exception) {}
            try { acceleratedOptions.close() } catch (_: Exception) {}
            DebugLog.warn("ONNX XNNPACK unavailable for ${file.name}; retrying optimized CPU: ${acceleratedError.cause?.message ?: acceleratedError.message}")
            val cpuOptions = OrtSession.SessionOptions()
            try {
                cpuOptions.setIntraOpNumThreads(cpuThreads)
                cpuOptions.setInterOpNumThreads(1)
                cpuOptions.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                cpuOptions.setMemoryPatternOptimization(true)
                selectedSession = env.createSession(file.absolutePath, cpuOptions)
                selectedOptions = cpuOptions
                selectedBackend = "CPU"
            } catch (cpuError: Exception) {
                cpuOptions.close()
                throw cpuError
            }
        }
        sessionOptions = selectedOptions!!
        session = selectedSession!!
        backendName = selectedBackend
        DebugLog.info("ONNX YOLO backend: model=${file.name} backend=$backendName intraThreads=$cpuThreads")
        try {
            require(session.inputNames.size == 1) {
                "YOLO ONNX adapter requires exactly one input; found ${session.inputNames.size}"
            }
            inputName = session.inputNames.first()
            val inputInfo = session.inputInfo[inputName]?.info as? ai.onnxruntime.TensorInfo
                ?: error("ONNX input '$inputName' is not a tensor")
            val shape = inputInfo.shape
            require(shape.size == 4 && (shape[0] == 1L || shape[0] == -1L)) {
                "Expected one image input [1,3,H,W] or [1,H,W,3] (dynamic batch is allowed), got ${shape.contentToString()}"
            }
            channelsFirst = shape[1] == 3L
            require(channelsFirst || shape[3] == 3L) {
                "Expected RGB image input; ONNX input shape is ${shape.contentToString()}"
            }
            // Many community YOLO exports use dynamic height/width. Choose a
            // conservative square inference size when the graph leaves them dynamic.
            // A filename hint of 320 is honored for the common lightweight exports.
            val fallbackSize = if (file.name.contains("320", ignoreCase = true)) 320 else 640
            val declaredHeight = (if (channelsFirst) shape[2] else shape[1]).toInt()
            val declaredWidth = (if (channelsFirst) shape[3] else shape[2]).toInt()
            inputHeight = if (declaredHeight in 160..1280) declaredHeight else fallbackSize
            inputWidth = if (declaredWidth in 160..1280) declaredWidth else fallbackSize
            require(inputWidth in 160..1280 && inputHeight in 160..1280) {
                "Unsupported ONNX image size ${inputWidth}x${inputHeight}"
            }
            inputType = inputInfo.type
            require(inputType == ai.onnxruntime.OnnxJavaType.FLOAT ||
                inputType == ai.onnxruntime.OnnxJavaType.FLOAT16) {
                "YOLO ONNX image input must be FLOAT32 or FLOAT16; found $inputType"
            }
            require(session.outputNames.size == 1) {
                "YOLO object detection adapter requires exactly one detection output; found ${session.outputNames.size}. This model needs a task-specific adapter and will not be treated as YOLO."
            }
            outputName = session.outputNames.first()
            val outInfo = session.outputInfo[outputName]?.info as? ai.onnxruntime.TensorInfo
                ?: error("ONNX output '$outputName' is not a tensor")
            val declaredOutputShape = outInfo.shape
            outputType = outInfo.type
            require(outputType == ai.onnxruntime.OnnxJavaType.FLOAT ||
                outputType == ai.onnxruntime.OnnxJavaType.FLOAT16) {
                "Unsupported YOLO output type=$outputType; expected FLOAT32 or FLOAT16"
            }
            require(declaredOutputShape.size == 3 &&
                (declaredOutputShape[0] == 1L || declaredOutputShape[0] == -1L)) {
                "Unsupported YOLO output metadata shape=${declaredOutputShape.contentToString()}; expected rank-3 batch-1 detection tensor"
            }
            inputValues = FloatArray(inputWidth * inputHeight * 3)
            inputBytes = ByteBuffer.allocateDirect(inputValues.size * if (inputType == ai.onnxruntime.OnnxJavaType.FLOAT16) 2 else 4)
                .order(ByteOrder.nativeOrder())
            zeroInputBytes = ByteArray(inputBytes.capacity())
            if (inputType == ai.onnxruntime.OnnxJavaType.FLOAT16) {
                inputFloats = null
                inputHalves = inputBytes.asShortBuffer()
                inputTensor = OnnxTensor.createTensor(env, inputHalves, inputShapeFor(inputWidth, inputHeight, channelsFirst), ai.onnxruntime.OnnxJavaType.FLOAT16)
            } else {
                inputFloats = inputBytes.asFloatBuffer()
                inputHalves = null
                inputTensor = OnnxTensor.createTensor(env, inputFloats, inputShapeFor(inputWidth, inputHeight, channelsFirst))
            }
            // Some exporters leave detection dimensions symbolic (-1). Resolve those
            // dimensions by executing one zero-input warm-up after the concrete image
            // tensor has been created. Static graph metadata is not enough to reject
            // these models: ONNX Runtime can often infer the real output at execution.
            val resolvedOutputShape = if (declaredOutputShape.any { it <= 0L }) {
                inputFloats?.rewind()
                inputHalves?.rewind()
                val warmup = session.run(mapOf(inputName to inputTensor))
                try {
                    (warmup[outputName].orElseThrow() as OnnxTensor).info.shape
                } finally {
                    warmup.close()
                }
            } else declaredOutputShape
            outputShape = resolvedOutputShape
            require(outputShape.size == 3 && outputShape[0] == 1L &&
                outputShape[1] > 0L && outputShape[2] > 0L) {
                "ONNX output dimensions remain unresolved after warm-up: declared=${declaredOutputShape.contentToString()} actual=${outputShape.contentToString()}"
            }
            outputChannelsFirst = outputShape[1] in 5L..256L && outputShape[2] > outputShape[1]
            featureCount = (if (outputChannelsFirst) outputShape[1] else outputShape[2]).toInt()
            candidateCount = (if (outputChannelsFirst) outputShape[2] else outputShape[1]).toInt()
            require(featureCount in 5..256 && candidateCount >= 100) {
                "Unsupported YOLO detection tensor: declared=${declaredOutputShape.contentToString()} resolved=${outputShape.contentToString()} (features=$featureCount candidates=$candidateCount)"
            }
            sourceX = IntArray(inputWidth)
            sourceY = IntArray(inputHeight)
            val postNmsRows = !outputChannelsFirst && featureCount == 6 && candidateCount <= 1000
            DebugLog.info("ONNX YOLO ready: input=${shape.contentToString()} resolved=${inputWidth}x${inputHeight} outputDeclared=${declaredOutputShape.contentToString()} outputResolved=${outputShape.contentToString()} type=$outputType layout=${if (outputChannelsFirst) "features-first" else "candidates-first"} backend=$backendName postNmsRows=$postNmsRows")
        } catch (e: Exception) {
            try { session.close() } finally { sessionOptions.close() }
            throw e
        }
    }

    @Synchronized
    override fun detect(image: Image, threshold: Float): List<YoloBox> {
        val plane = image.planes[0]
        val src = plane.buffer
        val scale = min(inputWidth.toFloat() / image.width, inputHeight.toFloat() / image.height)
        val scaledW = (image.width * scale).toInt().coerceAtLeast(1)
        val scaledH = (image.height * scale).toInt().coerceAtLeast(1)
        val offX = (inputWidth - scaledW) / 2
        val offY = (inputHeight - scaledH) / 2
        val preprocessStarted = android.os.SystemClock.elapsedRealtimeNanos()
        if (mappedW != scaledW || mappedH != scaledH || mappedSourceW != image.width || mappedSourceH != image.height) {
            for (x in 0 until scaledW) sourceX[x] = (x / scale).toInt().coerceIn(0, image.width - 1)
            for (y in 0 until scaledH) sourceY[y] = (y / scale).toInt().coerceIn(0, image.height - 1)
            mappedW = scaledW; mappedH = scaledH
            mappedSourceW = image.width; mappedSourceH = image.height
        }
        java.util.Arrays.fill(inputValues, 0f)
        val base = src.position()
        for (y in 0 until scaledH) {
            val row = base + sourceY[y] * plane.rowStride
            for (x in 0 until scaledW) {
                val p = row + sourceX[x] * plane.pixelStride
                val r = (src.get(p).toInt() and 255) / 255f
                val g = (src.get(p + 1).toInt() and 255) / 255f
                val b = (src.get(p + 2).toInt() and 255) / 255f
                val dx = x + offX; val dy = y + offY
                if (channelsFirst) {
                    val at = dy * inputWidth + dx
                    inputValues[at] = r
                    inputValues[inputWidth * inputHeight + at] = g
                    inputValues[2 * inputWidth * inputHeight + at] = b
                } else {
                    val at = (dy * inputWidth + dx) * 3
                    inputValues[at] = r; inputValues[at + 1] = g; inputValues[at + 2] = b
                }
            }
        }
        if (inputType == ai.onnxruntime.OnnxJavaType.FLOAT16) {
            val half = inputHalves!!
            half.clear()
            for (value in inputValues) half.put(floatToHalf(value))
            half.rewind()
        } else {
            val floats = inputFloats!!
            floats.clear()
            floats.put(inputValues)
            floats.rewind()
        }
        val preprocessMs = (android.os.SystemClock.elapsedRealtimeNanos() - preprocessStarted) / 1_000_000.0
        val inferenceStarted = android.os.SystemClock.elapsedRealtimeNanos()
        val result = session.run(mapOf(inputName to inputTensor))
        val inferenceMs = (android.os.SystemClock.elapsedRealtimeNanos() - inferenceStarted) / 1_000_000.0
        try {
                val out = result[outputName].orElseThrow() as OnnxTensor
                val floatValues = if (outputType == ai.onnxruntime.OnnxJavaType.FLOAT) out.floatBuffer else null
                val halfValues = if (outputType == ai.onnxruntime.OnnxJavaType.FLOAT16) out.shortBuffer else null
                fun v(feature: Int, candidate: Int): Float {
                    val index = if (outputChannelsFirst) feature * candidateCount + candidate else candidate * featureCount + feature
                    return if (floatValues != null) floatValues.get(index) else halfToFloat(halfValues!!.get(index))
                }
                val boxes = ArrayList<YoloBox>()
                for (i in 0 until candidateCount) {
                    val score: Float
                    val l: Float
                    val t: Float
                    val r: Float
                    val b: Float
                    if (!outputChannelsFirst && featureCount == 6 && outputShape[1] in 1L..1000L) {
                        // End-to-end/exported-NMS YOLO: [1, detections, 6] =
                        // x1,y1,x2,y2,confidence,class_id. Coordinates may be
                        // normalized or expressed in input pixels.
                        score = v(4, i)
                        if (!score.isFinite() || score < threshold.coerceIn(.10f, .95f)) continue
                        var x1 = v(0, i); var y1 = v(1, i)
                        var x2 = v(2, i); var y2 = v(3, i)
                        if (max(max(kotlin.math.abs(x1), kotlin.math.abs(x2)), max(kotlin.math.abs(y1), kotlin.math.abs(y2))) > 2f) {
                            x1 /= inputWidth; x2 /= inputWidth
                            y1 /= inputHeight; y2 /= inputHeight
                        }
                        l = (x1 * inputWidth - offX) / scaledW
                        r = (x2 * inputWidth - offX) / scaledW
                        t = (y1 * inputHeight - offY) / scaledH
                        b = (y2 * inputHeight - offY) / scaledH
                    } else {
                        var classScore = 0f
                        val firstClass = if (featureCount == 85) 5 else 4
                        for (f in firstClass until featureCount) classScore = max(classScore, v(f, i))
                        // YOLOv5 COCO exports include objectness at channel 4;
                        // YOLOv8/11 exports expose class scores from channel 4.
                        score = if (featureCount == 85) v(4, i) * classScore else classScore
                        if (!score.isFinite() || score < threshold.coerceIn(.10f, .95f)) continue
                        var cx = v(0, i); var cy = v(1, i); var w = v(2, i); var h = v(3, i)
                        if (max(max(kotlin.math.abs(cx), kotlin.math.abs(w)), max(kotlin.math.abs(cy), kotlin.math.abs(h))) > 2f) {
                            cx /= inputWidth; w /= inputWidth; cy /= inputHeight; h /= inputHeight
                        }
                        l = ((cx - w * .5f) * inputWidth - offX) / scaledW
                        r = ((cx + w * .5f) * inputWidth - offX) / scaledW
                        t = ((cy - h * .5f) * inputHeight - offY) / scaledH
                        b = ((cy + h * .5f) * inputHeight - offY) / scaledH
                    }
                    val box = YoloBox(l.coerceIn(0f,1f), t.coerceIn(0f,1f), r.coerceIn(0f,1f), b.coerceIn(0f,1f), score)
                    if (box.right - box.left >= .008f && box.bottom - box.top >= .008f) boxes.add(box)
                }
                boxes.sortByDescending { it.confidence }
                val kept = ArrayList<YoloBox>(6)
                for (box in boxes) {
                    if (kept.none { iou(it, box) > .45f }) kept.add(box)
                    if (kept.size == 6) break
                }
                val finished = android.os.SystemClock.elapsedRealtimeNanos()
                val postprocessMs = (finished - inferenceStarted) / 1_000_000.0 - inferenceMs
                val nowMs = android.os.SystemClock.elapsedRealtime()
                if (nowMs - lastPerformanceLogMs >= 5000L) {
                    val totalMs = preprocessMs + inferenceMs + postprocessMs
                    val estimatedFps = if (totalMs > 0.0) 1000.0 / totalMs else 0.0
                    DebugLog.info("ONNX YOLO PERFORMANCE model=$modelName backend=$backendName preprocess=${"%.2f".format(java.util.Locale.US, preprocessMs)}ms inference=${"%.2f".format(java.util.Locale.US, inferenceMs)}ms postprocess=${"%.2f".format(java.util.Locale.US, postprocessMs)}ms estimatedPipelineFPS=${"%.1f".format(java.util.Locale.US, estimatedFps)} detections=${kept.size}")
                    lastPerformanceLogMs = nowMs
                }
                return kept
            } finally { result.close() }
    }

    private fun inputShapeFor(width: Int, height: Int, nchw: Boolean): LongArray =
        longArrayOf(1L, if (nchw) 3L else height.toLong(), if (nchw) height.toLong() else width.toLong(), if (nchw) width.toLong() else 3L)

    private fun halfToFloat(value: Short): Float {
        val h = value.toInt() and 0xffff
        val sign = (h and 0x8000) shl 16
        var exponent = (h ushr 10) and 0x1f
        var mantissa = h and 0x03ff
        val bits = when (exponent) {
            0 -> {
                if (mantissa == 0) sign else {
                    exponent = 1
                    while ((mantissa and 0x0400) == 0) { mantissa = mantissa shl 1; exponent-- }
                    mantissa = mantissa and 0x03ff
                    sign or ((exponent + 127 - 15) shl 23) or (mantissa shl 13)
                }
            }
            31 -> sign or 0x7f800000 or (mantissa shl 13)
            else -> sign or ((exponent + 127 - 15) shl 23) or (mantissa shl 13)
        }
        return java.lang.Float.intBitsToFloat(bits)
    }

    /** IEEE-754 binary16 conversion; keeps FP16 graph inputs native without rewriting the model. */
    private fun floatToHalf(value: Float): Short {
        val bits = java.lang.Float.floatToIntBits(value)
        val sign = (bits ushr 16) and 0x8000
        var exponent = ((bits ushr 23) and 0xff) - 127 + 15
        var mantissa = bits and 0x7fffff
        val half = when {
            ((bits ushr 23) and 0xff) == 0xff -> sign or 0x7c00 or if (mantissa != 0) 0x0200 else 0
            exponent <= 0 -> {
                if (exponent < -10) sign
                else {
                    mantissa = mantissa or 0x800000
                    val shift = 14 - exponent
                    var rounded = mantissa ushr shift
                    if (((mantissa ushr (shift - 1)) and 1) != 0) rounded++
                    sign or rounded
                }
            }
            exponent >= 31 -> sign or 0x7c00
            else -> {
                var rounded = mantissa ushr 13
                if ((mantissa and 0x1000) != 0) rounded++
                if (rounded == 0x400) {
                    rounded = 0
                    exponent++
                }
                if (exponent >= 31) sign or 0x7c00 else sign or (exponent shl 10) or rounded
            }
        }
        return half.toShort()
    }

    private fun iou(a: YoloBox, b: YoloBox): Float {
        val w = (min(a.right,b.right)-max(a.left,b.left)).coerceAtLeast(0f)
        val h = (min(a.bottom,b.bottom)-max(a.top,b.top)).coerceAtLeast(0f)
        val intersection = w*h
        val union = (a.right-a.left)*(a.bottom-a.top)+(b.right-b.left)*(b.bottom-b.top)-intersection
        return if (union > 0f) intersection/union else 0f
    }
    override fun close() { try { inputTensor.close() } finally { try { session.close() } finally { sessionOptions.close() } } }
}
