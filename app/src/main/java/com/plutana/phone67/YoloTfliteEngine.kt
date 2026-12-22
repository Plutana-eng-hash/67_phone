package com.plutana.phone67

import android.media.Image
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

data class YoloBox(val left: Float, val top: Float, val right: Float, val bottom: Float, val confidence: Float) {
    val targetX: Float get() = ((left + right) * 0.5f).coerceIn(0f, 1f)
    // Stable upper-body anchor: 22% down from the top edge, not a claimed head landmark.
    val targetY: Float get() = (top + (bottom - top).coerceAtLeast(0f) * 0.22f).coerceIn(0f, 1f)
}

/**
 * Runtime adapter for Ultralytics YOLO detection exports (float32 TFLite).
 * The original .pt checkpoint must first be exported with the companion workflow.
 */
class YoloTfliteEngine(modelFile: File) : Closeable {
    private val interpreter: Interpreter
    private val inputWidth: Int
    private val inputHeight: Int
    private val inputBuffer: ByteBuffer
    private val outputBuffer: ByteBuffer
    private val outputShape: IntArray
    private val channelsFirst: Boolean
    private val featureCount: Int
    private val candidateCount: Int

    init {
        require(modelFile.isFile && modelFile.length() > 0L) { "YOLO TFLite model is missing or empty" }
        val options = Interpreter.Options().setNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4)).setUseXNNPACK(true)
        interpreter = Interpreter(modelFile, options)
        try {
            val input = interpreter.getInputTensor(0)
            val shape = input.shape()
            require(shape.size == 4 && shape[0] == 1 && shape[3] == 3) { "YOLO input must be [1,height,width,3], got ${shape.contentToString()}" }
            require(input.dataType() == DataType.FLOAT32) { "This YOLO adapter currently requires a float32 TFLite input" }
            inputHeight = shape[1]
            inputWidth = shape[2]
            require(inputWidth in 160..640 && inputHeight in 160..640) { "Unsupported YOLO input size ${inputWidth}x$inputHeight" }
            val output = interpreter.getOutputTensor(0)
            outputShape = output.shape()
            require(output.dataType() == DataType.FLOAT32 && outputShape.size == 3 && outputShape[0] == 1) {
                "YOLO output must be float32 rank-3 [1,features,candidates] or [1,candidates,features], got ${outputShape.contentToString()} ${output.dataType()}"
            }
            channelsFirst = outputShape[1] <= 256 && outputShape[2] > outputShape[1]
            featureCount = if (channelsFirst) outputShape[1] else outputShape[2]
            candidateCount = if (channelsFirst) outputShape[2] else outputShape[1]
            require(featureCount >= 5 && candidateCount >= 100) { "Unrecognized YOLO detection output: ${outputShape.contentToString()}" }
            inputBuffer = ByteBuffer.allocateDirect(inputWidth * inputHeight * 3 * 4).order(ByteOrder.nativeOrder())
            outputBuffer = ByteBuffer.allocateDirect(featureCount * candidateCount * 4).order(ByteOrder.nativeOrder())
            android.util.Log.i("67_phone", "YOLO TFLite ready: input=${shape.contentToString()} output=${outputShape.contentToString()} layout=${if (channelsFirst) "channels-first" else "channels-last"}")
        } catch (e: Exception) {
            interpreter.close()
            throw e
        }
    }

    @Synchronized
    fun detect(image: Image): List<YoloBox> {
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
        val inputFloats = inputBuffer.asFloatBuffer()
        // TFLite float exports expect RGB in [0,1]. Fill letterbox with black.
        for (i in 0 until inputWidth * inputHeight * 3) inputFloats.put(0f)
        val xMap = IntArray(scaledWidth) { (it / scale).toInt().coerceIn(0, sourceWidth - 1) }
        val yMap = IntArray(scaledHeight) { (it / scale).toInt().coerceIn(0, sourceHeight - 1) }
        val base = source.position()
        for (y in 0 until scaledHeight) {
            val row = base + yMap[y] * rowStride
            var dst = ((y + offsetY) * inputWidth + offsetX) * 3
            for (x in 0 until scaledWidth) {
                val src = row + xMap[x] * pixelStride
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
            var confidence = 0f
            for (c in 4 until featureCount) confidence = max(confidence, value(c, i))
            if (!confidence.isFinite() || confidence < 0.25f) continue
            var cx = value(0, i)
            var cy = value(1, i)
            var width = value(2, i)
            var height = value(3, i)
            // Some exporters expose pixel coordinates, while normalized exports stay in 0..1.
            if (max(max(kotlin.math.abs(cx), kotlin.math.abs(width)), max(kotlin.math.abs(cy), kotlin.math.abs(height))) > 2f) {
                cx /= inputWidth; width /= inputWidth
                cy /= inputHeight; height /= inputHeight
            }
            val left = ((cx - width * .5f) * inputWidth - offsetX) / scaledWidth
            val right = ((cx + width * .5f) * inputWidth - offsetX) / scaledWidth
            val top = ((cy - height * .5f) * inputHeight - offsetY) / scaledHeight
            val bottom = ((cy + height * .5f) * inputHeight - offsetY) / scaledHeight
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

    override fun close() = interpreter.close()
}
