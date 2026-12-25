package com.plutana.phone67

import org.pytorch.executorch.EValue
import org.pytorch.executorch.Module
import org.pytorch.executorch.Tensor
import java.io.Closeable
import java.io.File

/**
 * Direct ExecuTorch runtime for exported .pte programs.
 *
 * This is a graph runtime, not a task adapter: callers must know each model's
 * preprocessing, input tensor names/order, shapes, and output decoder. It never
 * attempts to deserialize .pt/.pth Python pickle checkpoints.
 */
class ExecuTorchModelRuntime private constructor(
    val modelFile: File,
    private val module: Module
) : Closeable {
    data class ModelInfo(
        val fileName: String,
        val bytes: Long,
        val format: String = "ExecuTorch PTE",
        val runtime: String = "ExecuTorch Android 1.5.1",
        val backendNote: String = "Backend is fixed when the .pte is exported; the default Android package includes XNNPACK CPU kernels."
    ) {
        fun display(): String = buildString {
            appendLine("MODEL: $fileName")
            appendLine("SIZE: $bytes bytes")
            appendLine("FORMAT: $format")
            appendLine("RUNTIME: $runtime")
            appendLine(backendNote)
            appendLine()
            append("The program loaded successfully. Input/output contracts are model-specific; use the matching task adapter.")
        }
    }

    @Volatile private var closed = false

    fun info() = ModelInfo(modelFile.name, modelFile.length())

    /** Executes caller-prepared ExecuTorch values, including multi-input graphs. */
    @Synchronized
    fun forward(vararg inputs: EValue): Array<EValue> {
        check(!closed) { "ExecuTorch runtime is closed" }
        require(inputs.isNotEmpty()) { "At least one input tensor/value is required" }
        return module.forward(*inputs)
    }

    /** Convenience path for a single-input float32 model. */
    @Synchronized
    fun runFloat(input: FloatArray, shape: LongArray): List<FloatArray> {
        check(!closed) { "ExecuTorch runtime is closed" }
        require(shape.isNotEmpty() && shape.all { it > 0L }) { "Input shape must contain positive dimensions" }
        val expected = shape.fold(1L) { total, dimension -> Math.multiplyExact(total, dimension) }
        require(expected == input.size.toLong()) {
            "Input data length ${input.size} does not match shape ${shape.contentToString()} ($expected values required)"
        }
        val outputs = module.forward(EValue.from(Tensor.fromBlob(input, shape)))
        return outputs.map { value ->
            try {
                value.toTensor().dataAsFloatArray
            } catch (e: Exception) {
                throw IllegalStateException("Output is not a readable float32 tensor. Use forward() for typed outputs.", e)
            }
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        module.close()
    }

    companion object {
        @JvmStatic
        fun open(file: File): ExecuTorchModelRuntime {
            require(file.isFile && file.length() > 0L) {
                "ExecuTorch model is missing or empty: ${file.absolutePath}"
            }
            val extension = file.extension.lowercase(java.util.Locale.ROOT)
            val isExecuTorchFile = extension == "pte" ||
                (extension in setOf("pt", "pth") && hasProgramMagic(file))
            require(isExecuTorchFile) {
                "This is not an ExecuTorch program. Raw .pt/.pth checkpoints need their original architecture and cannot be executed as PTE files."
            }
            DebugLog.info("EXECUTORCH_LOAD_BEGIN file=${file.name} bytes=${file.length()}")
            try {
                val module = Module.load(file.absolutePath)
                DebugLog.info("EXECUTORCH_LOAD_OK file=${file.name}")
                return ExecuTorchModelRuntime(file, module)
            } catch (e: Exception) {
                DebugLog.error("EXECUTORCH_LOAD_FAILED file=${file.name}", e)
                throw IllegalArgumentException(
                    "ExecuTorch could not load this .pte file. Check the exporter/runtime version, target backend, and required operators: ${e.message ?: e.javaClass.simpleName}",
                    e
                )
            }
        }

        /**
         * ExecuTorch PTE files carry the "ET" + two ASCII digits identifier at
         * byte offset 4. This lets us recognize PTE programs renamed to .pt/.pth
         * without attempting to deserialize arbitrary PyTorch pickle files.
         */
        @JvmStatic
        fun hasProgramMagic(file: File): Boolean {
            if (!file.isFile || file.length() < 8L) return false
            return try {
                val header = ByteArray(8)
                file.inputStream().use { input ->
                    var offset = 0
                    while (offset < header.size) {
                        val count = input.read(header, offset, header.size - offset)
                        if (count < 0) return false
                        offset += count
                    }
                }
                header[4] == 'E'.code.toByte() &&
                    header[5] == 'T'.code.toByte() &&
                    header[6].toInt().toChar().isDigit() &&
                    header[7].toInt().toChar().isDigit()
            } catch (_: Exception) { false }
        }

        @JvmStatic
        fun inspect(file: File): ModelInfo = open(file).use { it.info() }
    }
}
