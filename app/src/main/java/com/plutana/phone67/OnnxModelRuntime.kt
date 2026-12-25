package com.plutana.phone67

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.Closeable
import java.io.File

/** General ONNX Runtime session API. Task adapters own preprocessing and output decoding. */
class OnnxModelRuntime private constructor(
    val modelFile: File,
    private val options: OrtSession.SessionOptions,
    private val session: OrtSession,
    val backend: String
) : Closeable {
    data class TensorContract(val name: String, val shape: LongArray, val elementType: String, val isTensor: Boolean) {
        fun display() = "$name " + shape.contentToString() + " $elementType"
    }
    data class ModelContract(
        val fileName: String, val fileBytes: Long, val format: String,
        val inputs: List<TensorContract>, val outputs: List<TensorContract>,
        val metadata: Map<String, String>, val backend: String
    ) {
        fun display(): String = buildString {
            appendLine("MODEL: $fileName")
            appendLine("SIZE: $fileBytes bytes")
            appendLine("FORMAT: $format")
            appendLine("BACKEND: $backend")
            appendLine("INPUTS (${inputs.size})")
            inputs.forEach { appendLine("  IN  " + it.display()) }
            appendLine("OUTPUTS (${outputs.size})")
            outputs.forEach { appendLine("  OUT " + it.display()) }
            if (metadata.isNotEmpty()) {
                appendLine("METADATA")
                metadata.toSortedMap().forEach { (key, value) -> appendLine("  $key = $value") }
            }
        }
    }

    @Volatile private var closed = false

    fun contract(): ModelContract {
        fun read(map: Map<String, ai.onnxruntime.NodeInfo>) = map.map { (name, node) ->
            val info = node.info
            if (info is TensorInfo) TensorContract(name, info.shape, info.type.toString(), true)
            else TensorContract(name, longArrayOf(), info.javaClass.simpleName, false)
        }
        val metadata = try { session.metadata.customMetadata } catch (_: Exception) { emptyMap<String, String>() }
        return ModelContract(
            modelFile.name, modelFile.length(),
            if (modelFile.extension.equals("ort", true)) "ORT" else "ONNX",
            read(session.inputInfo), read(session.outputInfo), metadata, backend
        )
    }

    /** Inputs must be caller-prepared tensors for every model input. Caller closes inputs and result. */
    @Synchronized
    fun run(inputs: Map<String, OnnxTensor>): OrtSession.Result {
        check(!closed) { "ONNX runtime is closed" }
        val expected = session.inputNames
        require(inputs.keys == expected) {
            "Input names mismatch. Expected=${expected.sorted()} supplied=${inputs.keys.sorted()}"
        }
        return session.run(inputs)
    }

    @Synchronized
    fun run(inputs: Map<String, OnnxTensor>, outputNames: Set<String>): OrtSession.Result {
        check(!closed) { "ONNX runtime is closed" }
        require(inputs.keys == session.inputNames) {
            "Input names mismatch. Expected=${session.inputNames.sorted()} supplied=${inputs.keys.sorted()}"
        }
        val unknown = outputNames - session.outputNames
        require(unknown.isEmpty()) { "Unknown ONNX outputs: ${unknown.sorted()}" }
        return session.run(inputs, outputNames)
    }

    override fun close() {
        if (closed) return
        closed = true
        try { session.close() } finally { options.close() }
    }

    companion object {
        private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }

        /** Loads ONNX or ORT format directly; XNNPACK is optional and CPU is always the fallback. */
        @JvmStatic
        @JvmOverloads
        fun open(file: File, preferXnnpack: Boolean = true): OnnxModelRuntime {
            require(file.isFile && file.length() > 0L) { "Model file is missing or empty: ${file.absolutePath}" }
            val isOrt = file.extension.equals("ort", true)
            require(isOrt || file.extension.equals("onnx", true)) {
                "Unsupported model extension .${file.extension}; expected .onnx or .ort"
            }

            fun create(useXnnpack: Boolean): OnnxModelRuntime {
                val options = OrtSession.SessionOptions()
                try {
                    options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    options.setIntraOpNumThreads((Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 4))
                    if (isOrt) options.addConfigEntry("session.load_model_format", "ORT")
                    var backend = "CPU"
                    if (useXnnpack) {
                        try {
                            val method = options.javaClass.getMethod("addXnnpack", Map::class.java)
                            method.invoke(options, mapOf(
                                "intra_op_num_threads" to Runtime.getRuntime().availableProcessors().coerceAtLeast(1).toString()
                            ))
                            backend = "XNNPACK + CPU fallback"
                        } catch (e: Exception) {
                            DebugLog.warn("ONNX XNNPACK unavailable; using CPU: ${e.cause?.message ?: e.message}")
                        }
                    }
                    val session = env.createSession(file.absolutePath, options)
                    return OnnxModelRuntime(file, options, session, backend)
                } catch (e: Exception) {
                    options.close()
                    throw e
                }
            }

            if (preferXnnpack) {
                try {
                    val runtime = create(true)
                    DebugLog.info("ONNX_RUNTIME_SESSION_READY: ${file.name} backend=${runtime.backend}")
                    return runtime
                } catch (e: Exception) {
                    DebugLog.warn("ONNX XNNPACK session creation failed; retrying CPU: ${e.message}")
                }
            }
            val runtime = create(false)
            DebugLog.info("ONNX_RUNTIME_SESSION_READY: ${file.name} backend=CPU")
            return runtime
        }

        @JvmStatic
        fun inspect(file: File): ModelContract = open(file).use { it.contract() }
    }
}
