package com.plutana.phone67

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Imports a portable 67_phone model bundle.
 *
 * A bundle is a ZIP containing module.json, the model file, and any required
 * labels/config/preprocessing assets. Extraction is bounded and path traversal
 * is rejected. Only explicitly declared Android adapters can be activated.
 */
object ModelBundleImporter {
    data class Imported(
        val directory: File,
        val manifest: JSONObject,
        val modelFile: File,
        val adapter: String
    )

    private const val MAX_TOTAL_BYTES = 500L * 1024L * 1024L
    private const val MAX_ENTRIES = 256
    private const val MANIFEST_NAME = "module.json"

    fun import(context: Context, uri: Uri, displayName: String): Imported {
        val root = File(context.filesDir, "models")
        if (!root.exists() && !root.mkdirs()) error("Cannot create model storage")
        val id = displayName.substringBeforeLast('.', displayName)
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9._-]+"), "-")
            .trim('-', '.', '_')
            .take(64)
            .ifBlank { "imported-module" }
        val target = File(root, "bundle-$id")
        val staging = File(root, ".bundle-$id.tmp")
        staging.deleteRecursively()
        if (!staging.mkdirs()) error("Cannot create temporary bundle folder")
        try {
            var total = 0L
            var entries = 0
            var manifest: JSONObject? = null
            context.contentResolver.openInputStream(uri)?.use { raw ->
                ZipInputStream(raw.buffered()).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        entries++
                        if (entries > MAX_ENTRIES) error("Bundle contains too many files (limit $MAX_ENTRIES)")
                        val name = entry.name.replace(92.toChar(), '/')
                        if (name.startsWith("/") || name.split('/').any { it == ".." } ||
                            name.contains(':') || name.isBlank()) error("Unsafe file path in bundle: $name")
                        if (entry.isDirectory) {
                            File(staging, name).mkdirs()
                            zip.closeEntry()
                            continue
                        }
                        val out = File(staging, name)
                        if (!out.canonicalPath.startsWith(staging.canonicalPath + File.separator)) {
                            error("Bundle path escapes its install folder")
                        }
                        out.parentFile?.mkdirs()
                        var fileBytes = 0L
                        out.outputStream().buffered().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val count = zip.read(buffer)
                                if (count < 0) break
                                fileBytes += count
                                total += count
                                if (total > MAX_TOTAL_BYTES) error("Bundle exceeds the 500 MB expanded-size limit")
                                output.write(buffer, 0, count)
                            }
                        }
                        if (name == MANIFEST_NAME) {
                            if (fileBytes > 128 * 1024) error("module.json is too large")
                            manifest = JSONObject(out.readText(Charsets.UTF_8))
                        }
                        zip.closeEntry()
                    }
                }
            } ?: error("Could not read the selected ZIP file")
            val json = manifest ?: error("This ZIP is not a 67_phone module bundle: module.json is missing")
            val modelRelative = json.optString("model_file").trim()
            if (modelRelative.isBlank()) error("module.json does not declare model_file")
            if (modelRelative.startsWith("/") || modelRelative.split('/').any { it == ".." } || modelRelative.contains(':')) {
                error("module.json contains an unsafe model_file path")
            }
            val model = File(staging, modelRelative)
            if (!model.canonicalPath.startsWith(staging.canonicalPath + File.separator) ||
                !model.isFile || model.length() == 0L) error("The model file declared by module.json is missing or empty")
            val adapter = json.optString("android_adapter", "none").lowercase(Locale.ROOT)
            if (adapter !in setOf("none", "movenet_tflite", "yolo_tflite", "yolo_onnx", "onnx_generic", "ort_generic", "executorch_generic", "executorch_pte")) {
                error("Unknown Android adapter '$adapter'. This app version cannot activate it.")
            }
            if (adapter.endsWith("_tflite") && !model.name.endsWith(".tflite", true)) {
                error("The $adapter adapter requires a .tflite model file")
            }
            if ((adapter == "yolo_onnx" || adapter == "onnx_generic") && !model.name.endsWith(".onnx", true)) {
                error("The $adapter adapter requires an .onnx model file")
            }
            if (adapter == "ort_generic" && !model.name.endsWith(".ort", true)) {
                error("The ort_generic adapter requires an .ort model file")
            }
            if (adapter in setOf("executorch_generic", "executorch_pte") &&
                !model.name.endsWith(".pte", true) &&
                !(model.extension.lowercase(Locale.ROOT) in setOf("pt", "pth") && ExecuTorchModelRuntime.hasProgramMagic(model))) {
                error("The $adapter adapter requires a .pte program (or a .pt/.pth file with the ExecuTorch ET signature)")
            }
            if (adapter == "mediapipe_task" && !model.name.endsWith(".task", true)) {
                error("The mediapipe_task adapter requires a .task model file")
            }
            val expectedHash = json.optString("model_sha256").trim()
            if (expectedHash.isNotBlank() && !sha256(model).equals(expectedHash, true)) {
                error("Model SHA-256 does not match module.json")
            }
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (index in 0 until assets.length()) {
                    val asset = assets.optJSONObject(index) ?: error("Invalid asset entry in module.json")
                    val relative = asset.optString("path").trim()
                    if (relative.isBlank() || relative.startsWith("/") || relative.split('/').any { it == ".." } || relative.contains(':')) {
                        error("Unsafe supporting asset path in module.json")
                    }
                    val assetFile = File(staging, relative)
                    if (!assetFile.canonicalPath.startsWith(staging.canonicalPath + File.separator) ||
                        !assetFile.isFile || assetFile.length() == 0L) error("Missing supporting module asset: $relative")
                    val assetHash = asset.optString("sha256").trim()
                    if (assetHash.isNotBlank() && !sha256(assetFile).equals(assetHash, true)) {
                        error("Supporting asset checksum mismatch: $relative")
                    }
                }
            }
            val old = File(root, target.name)
            if (old.exists() && !old.deleteRecursively()) error("Cannot replace the previous bundle")
            if (!staging.renameTo(target)) error("Could not finalize the imported module")
            val installedModel = File(target, modelRelative)
            val installedManifest = JSONObject(File(target, MANIFEST_NAME).readText(Charsets.UTF_8))
            return Imported(target, installedManifest, installedModel, adapter)
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
