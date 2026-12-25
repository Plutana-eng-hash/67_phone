package com.plutana.phone67

import android.media.Image
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

interface YoloDetectionEngine : Closeable {
    fun detect(image: Image, confidenceThreshold: Float = 0.25f): List<YoloBox>
}

data class YoloBox(val left: Float, val top: Float, val right: Float, val bottom: Float, val confidence: Float) {
    val targetX: Float get() = ((left + right) * 0.5f).coerceIn(0f, 1f)
    // Stable upper-body anchor: 22% down from the top edge, not a claimed head landmark.
    val targetY: Float get() = (top + (bottom - top).coerceAtLeast(0f) * 0.22f).coerceIn(0f, 1f)
}

/**
 * Runtime adapter for Ultralytics YOLO detection exports (float32 TFLite).
 * The original .pt checkpoint must first be exported with the companion workflow.
 */
class YoloTfliteEngine(modelFile: File) : YoloDetectionEngine {
    private var interpreter: Interpreter
    private var gpuDelegate: GpuDelegate? = null
    private val inputWidth: Int
    private val inputHeight: Int
    private val inputBuffer: ByteBuffer
    private val outputBuffer: ByteBuffer
    private val outputShape: IntArray
    private val channelsFirst: Boolean
    private val zeroInput: ByteArray
    private val sourceXMap: IntArray
    private val sourceYMap: IntArray
    private var mappedWidth = -1
    private var mappedHeight = -1
    private val featureCount: Int
    private val candidateCount: Int
    private val postNmsRows: Boolean

    init {
        require(modelFile.isFile && modelFile.length() > 0L) { "YOLO TFLite model is missing or empty" }
        // Snapdragon devices can accelerate this convolution-heavy detector with
        // the TFLite GPU delegate. Keep a tested XNNPACK fallback for unsupported drivers/ops.
        var selectedDelegate: GpuDelegate? = null
        val createdInterpreter = try {
            val compatibility = CompatibilityList()
            if (compatibility.isDelegateSupportedOnThisDevice) {
                val delegate = GpuDelegate(compatibility.bestOptionsForThisDevice)
                try {
                    Interpreter(modelFile, Interpreter.Options().setNumThreads(1).addDelegate(delegate)).also {
                        selectedDelegate = delegate
                        android.util.Log.i("67_phone", "YOLO inference backend: GPU delegate")
                    }
                } catch (e: Exception) {
                    try { delegate.close() } catch (_: Exception) {}
                    throw e
                }
            } else {
                throw IllegalStateException("GPU delegate unsupported on this device")
            }
        } catch (gpuError: Exception) {
            android.util.Log.w("67_phone", "YOLO GPU unavailable; using XNNPACK CPU", gpuError)
            Interpreter(modelFile, Interpreter.Options()
                .setNumThreads((Runtime.getRuntime().availableProcessors() - 1).coerceAtLeast(1).coerceAtMost(4))
                .setUseXNNPACK(true))
        }
        interpreter = createdInterpreter
        gpuDelegate = selectedDelegate
        try {
            val input = interpreter.getInputTensor(0)
            val shape = input.shape()
            require(shape.size == 4 && shape[0] == 1 && shape[3] == 3) { "YOLO input must be [1,height,width,3], got ${shape.contentToString()}" }
            require(input.dataType() == DataType.FLOAT32) { "This YOLO adapter currently requires a float32 TFLite input" }
            inputHeight = shape[1]
            inputWidth = shape[2]
            require(inputWidth in 160..640 && inputHeight in 160..640) { "Unsupported YOLO input size ${inputWidth}x${inputHeight}" }
            val output = interpreter.getOutputTensor(0)
            outputShape = output.shape()
            require(output.dataType() == DataType.FLOAT32 && outputShape.size == 3 && outputShape[0] == 1) {
                "YOLO output must be float32 rank-3 [1,features,candidates] or [1,candidates,features], got ${outputShape.contentToString()} ${output.dataType()}"
            }
            channelsFirst = outputShape[1] <= 256 && outputShape[2] > outputShape[1]
            featureCount = if (channelsFirst) outputShape[1] else outputShape[2]
            candidateCount = if (channelsFirst) outputShape[2] else outputShape[1]
            require(featureCount >= 5 && candidateCount >= 1) { "Unrecognized YOLO detection output: ${outputShape.contentToString()}" }
            postNmsRows = !channelsFirst && featureCount == 6 && candidateCount <= 1000
            require(candidateCount >= 100 || postNmsRows) { "Unrecognized YOLO detection output: ${outputShape.contentToString()}" }
            inputBuffer = ByteBuffer.allocateDirect(inputWidth * inputHeight * 3 * 4).order(ByteOrder.nativeOrder())
            zeroInput = ByteArray(inputWidth * inputHeight * 3 * 4)
            sourceXMap = IntArray(inputWidth)
            sourceYMap = IntArray(inputHeight)
            outputBuffer = ByteBuffer.allocateDirect(featureCount * candidateCount * 4).order(ByteOrder.nativeOrder())
            if (selectedDelegate != null) {
                var cpuCandidate: Interpreter? = null
                try {
                    val threads = (Runtime.getRuntime().availableProcessors() - 1).coerceAtLeast(1).coerceAtMost(4)
                    cpuCandidate = Interpreter(modelFile, Interpreter.Options().setNumThreads(threads).setUseXNNPACK(true))
                    require(cpuCandidate.getInputTensor(0).shape().contentEquals(input.shape())) {
                        "YOLO CPU/GPU input tensor shapes differ"
                    }
                    require(cpuCandidate.getOutputTensor(0).shape().contentEquals(outputShape)) {
                        "YOLO CPU/GPU output tensor shapes differ"
                    }
                    fun benchmark(candidate: Interpreter): Double {
                        inputBuffer.clear()
                        inputBuffer.put(zeroInput)
                        inputBuffer.rewind()
                        repeat(3) {
                            outputBuffer.clear()
                            candidate.run(inputBuffer, outputBuffer)
                            inputBuffer.rewind()
                        }
                        val samples = DoubleArray(7)
                        for (i in samples.indices) {
                            inputBuffer.rewind()
                            outputBuffer.clear()
                            val before = android.os.SystemClock.elapsedRealtimeNanos()
                            candidate.run(inputBuffer, outputBuffer)
                            samples[i] = (android.os.SystemClock.elapsedRealtimeNanos() - before) / 1_000_000.0
                        }
                        samples.sort()
                        return samples[samples.size / 2]
                    }
                    val gpuMs = benchmark(interpreter)
                    val cpuMs = benchmark(cpuCandidate)
                    android.util.Log.i("67_phone", "YOLO warmed median benchmark: GPU=${"%.2f".format(java.util.Locale.US, gpuMs)}ms, XNNPACK CPU(${threads} threads)=${"%.2f".format(java.util.Locale.US, cpuMs)}ms")
                    if (cpuMs < gpuMs * .95) {
                        interpreter.close()
                        try { gpuDelegate?.close() } catch (_: Exception) {}
                        gpuDelegate = null
                        interpreter = cpuCandidate
                        cpuCandidate = null
                        android.util.Log.i("67_phone", "YOLO backend selected: XNNPACK CPU (measured faster)")
                    } else {
                        android.util.Log.i("67_phone", "YOLO backend selected: GPU (measured fastest)")
                    }
                } catch (benchmarkError: Exception) {
                    android.util.Log.w("67_phone", "YOLO backend benchmark failed; retaining validated GPU", benchmarkError)
                } finally {
                    try { cpuCandidate?.close() } catch (_: Exception) {}
                }
            }
            android.util.Log.i("67_phone", "YOLO TFLite ready: input=${shape.contentToString()} output=${outputShape.contentToString()} layout=${if (channelsFirst) "features-first" else "candidates-first"} postNmsRows=$postNmsRows")
        } catch (e: Exception) {
            interpreter.close()
            throw e
        }
    }

    @Synchronized
    override fun detect(image: Image, confidenceThreshold: Float): List<YoloBox> {
        val plane = image.planes[0]
        val source = plane.buffer
        val sourceWidth = image.width
        val sourceHeight = image.height
        val scale = min(inputWidth.toFloat() / sourceWidth, inputHeight.toFloat() / sourceHeight)
        val scaledWidth = (sourceWidth * scale).toInt().coerceAtLeast(1)
        val scaledHeight = (sourceHeight * scale).toInt().coerceAtLeast(1)
        val offsetX = (inputWidth - scaledWidth) / 2
        val offsetY = (inputHeight - scaledHeight) / 2
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        require(pixelStride >= 4 && rowStride >= sourceWidth * pixelStride) { "Unsupported screen capture pixel layout" }

        inputBuffer.clear()
        // Clear the letterbox in one bulk write instead of 307k individual FloatBuffer puts.
        inputBuffer.put(zeroInput)
        // ByteBuffer.put advances to its limit. Rewind before creating the float view,
        // otherwise asFloatBuffer() starts at the end and has zero writable capacity.
        inputBuffer.rewind()
        val inputFloats = inputBuffer.asFloatBuffer()
        // Capture dimensions are stable; reuse the source sampling maps between frames.
        if (mappedWidth != scaledWidth || mappedHeight != scaledHeight) {
            for (x in 0 until scaledWidth) sourceXMap[x] = (x / scale).toInt().coerceIn(0, sourceWidth - 1)
            for (y in 0 until scaledHeight) sourceYMap[y] = (y / scale).toInt().coerceIn(0, sourceHeight - 1)
            mappedWidth = scaledWidth
            mappedHeight = scaledHeight
        }
        val base = source.position()
        for (y in 0 until scaledHeight) {
            val row = base + sourceYMap[y] * rowStride
            var dst = ((y + offsetY) * inputWidth + offsetX) * 3
            for (x in 0 until scaledWidth) {
                val src = row + sourceXMap[x] * pixelStride
                inputFloats.put(dst++, (source.get(src).toInt() and 255) / 255f)
                inputFloats.put(dst++, (source.get(src + 1).toInt() and 255) / 255f)
                inputFloats.put(dst++, (source.get(src + 2).toInt() and 255) / 255f)
            }
        }
        inputBuffer.rewind()
        outputBuffer.clear()
        interpreter.run(inputBuffer, outputBuffer)
        outputBuffer.rewind()

        fun value(feature: Int, candidate: Int): Float {
            val index = if (channelsFirst) feature * candidateCount + candidate else candidate * featureCount + feature
            return outputBuffer.getFloat(index * 4)
        }
        val candidates = ArrayList<YoloBox>()
        for (i in 0 until candidateCount) {
            val confidence: Float
            val left: Float
            val top: Float
            val right: Float
            val bottom: Float
            if (postNmsRows) {
                // Exported NMS tensor: [1, detections, 6] = x1,y1,x2,y2,score,class_id.
                confidence = value(4, i)
                if (!confidence.isFinite() || confidence < confidenceThreshold.coerceIn(0.10f, 0.95f)) continue
                var x1 = value(0, i); var y1 = value(1, i)
                var x2 = value(2, i); var y2 = value(3, i)
                if (max(max(kotlin.math.abs(x1), kotlin.math.abs(x2)), max(kotlin.math.abs(y1), kotlin.math.abs(y2))) > 2f) {
                    x1 /= inputWidth; x2 /= inputWidth
                    y1 /= inputHeight; y2 /= inputHeight
                }
                left = (x1 * inputWidth - offsetX) / scaledWidth
                right = (x2 * inputWidth - offsetX) / scaledWidth
                top = (y1 * inputHeight - offsetY) / scaledHeight
                bottom = (y2 * inputHeight - offsetY) / scaledHeight
            } else {
                var classScore = 0f
                val firstClass = if (featureCount == 85) 5 else 4
                for (c in firstClass until featureCount) classScore = max(classScore, value(c, i))
                confidence = if (featureCount == 85) value(4, i) * classScore else classScore
                if (!confidence.isFinite() || confidence < confidenceThreshold.coerceIn(0.10f, 0.95f)) continue
                var cx = value(0, i); var cy = value(1, i)
                var width = value(2, i); var height = value(3, i)
                if (max(max(kotlin.math.abs(cx), kotlin.math.abs(width)), max(kotlin.math.abs(cy), kotlin.math.abs(height))) > 2f) {
                    cx /= inputWidth; width /= inputWidth
                    cy /= inputHeight; height /= inputHeight
                }
                left = ((cx - width * .5f) * inputWidth - offsetX) / scaledWidth
                right = ((cx + width * .5f) * inputWidth - offsetX) / scaledWidth
                top = ((cy - height * .5f) * inputHeight - offsetY) / scaledHeight
                bottom = ((cy + height * .5f) * inputHeight - offsetY) / scaledHeight
            }
            val box = YoloBox(left.coerceIn(0f, 1f), top.coerceIn(0f, 1f), right.coerceIn(0f, 1f), bottom.coerceIn(0f, 1f), confidence)
            if (box.right - box.left >= .008f && box.bottom - box.top >= .008f) candidates.add(box)
        }
        candidates.sortByDescending { it.confidence }
        val kept = ArrayList<YoloBox>(6)
        for (candidate in candidates) {
            if (kept.none { iou(it, candidate) > .45f }) kept.add(candidate)
            if (kept.size == 6) break
        }
        return kept
    }

    private fun iou(a: YoloBox, b: YoloBox): Float {
        val w = (min(a.right, b.right) - max(a.left, b.left)).coerceAtLeast(0f)
        val h = (min(a.bottom, b.bottom) - max(a.top, b.top)).coerceAtLeast(0f)
        val intersection = w * h
        val union = (a.right - a.left).coerceAtLeast(0f) * (a.bottom - a.top).coerceAtLeast(0f) +
            (b.right - b.left).coerceAtLeast(0f) * (b.bottom - b.top).coerceAtLeast(0f) - intersection
        return if (union > 0f) intersection / union else 0f
    }

    override fun close() { interpreter.close(); try { gpuDelegate?.close() } catch (_: Exception) {} }
}
