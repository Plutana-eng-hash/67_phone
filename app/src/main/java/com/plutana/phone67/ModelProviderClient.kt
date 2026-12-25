package com.plutana.phone67

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Free public Hugging Face Hub catalog.
 * Only returns concrete .onnx artifacts discovered in repository file listings.
 */
object ModelProviderClient {
    data class ModelResult(
        val provider: String,
        val title: String,
        val author: String,
        val description: String,
        val pageUrl: String,
        val downloadUrl: String?,
        val format: String,
        val downloads: String,
        val rawId: String,
        val artifactName: String,
        val fileBytes: Long
    )

    data class SearchResult(val models: List<ModelResult>, val status: Int, val message: String)

    fun search(provider: String, query: String, apiKey: String? = null): SearchResult {
        require(provider == "Hugging Face") { "Only the working public Hugging Face ONNX catalog is enabled." }
        val q = query.trim()
        require(q.isNotBlank()) { "Enter a search term first." }
        val encoded = URLEncoder.encode(q, "UTF-8")
        val endpoint = "https://huggingface.co/api/models?search=$encoded&limit=40&sort=downloads&direction=-1&full=true"
        DebugLog.info("HF_ONNX_SEARCH_BEGIN query=$q endpoint=$endpoint")
        val response = request(endpoint)
        if (response.first !in 200..299) {
            val detail = "Hugging Face returned HTTP ${response.first}: ${response.second.take(900)}"
            DebugLog.error("HF_ONNX_SEARCH_FAILED $detail")
            return SearchResult(emptyList(), response.first, detail)
        }
        return try {
            val candidates = JSONArray(response.second)
            val out = mutableListOf<ModelResult>()
            var treeFallbacks = 0
            for (i in 0 until candidates.length()) {
                if (out.size >= 60) break
                val item = candidates.optJSONObject(i) ?: continue
                val id = item.optString("id", item.optString("modelId"))
                if (id.isBlank()) continue
                val files = mutableListOf<Pair<String, Long>>()
                val siblings = item.optJSONArray("siblings") ?: JSONArray()
                for (j in 0 until siblings.length()) {
                    val sibling = siblings.optJSONObject(j) ?: continue
                    val name = sibling.optString("rfilename")
                    if (name.endsWith(".onnx", true)) {
                        val lfs = sibling.optJSONObject("lfs")
                        val size = lfs?.optLong("size", sibling.optLong("size", 0L))
                            ?: sibling.optLong("size", 0L)
                        files += name to size
                    }
                }
                // Some Hub responses omit siblings. Ask the public repository tree endpoint
                // for a bounded number of candidates rather than showing unverified entries.
                if (files.isEmpty() && treeFallbacks < 12) {
                    treeFallbacks++
                    val tree = request("https://huggingface.co/api/models/${pathEncode(id)}/tree/main?recursive=true&expand=true")
                    if (tree.first in 200..299) {
                        val entries = runCatching { JSONArray(tree.second) }.getOrNull() ?: JSONArray()
                        for (j in 0 until entries.length()) {
                            val entry = entries.optJSONObject(j) ?: continue
                            val name = entry.optString("path", entry.optString("rfilename"))
                            if (name.endsWith(".onnx", true)) files += name to entry.optLong("size", 0L)
                        }
                    } else {
                        DebugLog.warn("HF_ONNX_TREE_FAILED repo=$id status=${tree.first} body=${tree.second.take(300)}")
                    }
                }
                val uniqueFiles = files.distinctBy { it.first }
                for ((file, bytes) in uniqueFiles) {
                    if (out.size >= 60) break
                    val encodedFile = file.split('/').joinToString("/") { pathEncode(it) }
                    val download = "https://huggingface.co/$id/resolve/main/$encodedFile"
                    val pipeline = item.optString("pipeline_tag").takeIf { it.isNotBlank() } ?: "ONNX model"
                    val tags = item.optJSONArray("tags")
                    val description = buildString {
                        append(pipeline)
                        if (tags != null) {
                            val useful = (0 until tags.length()).mapNotNull { tags.optString(it) }
                                .filter { it !in setOf("onnx", "transformers", "safetensors") }
                                .take(3)
                            if (useful.isNotEmpty()) append(" · ").append(useful.joinToString(", "))
                        }
                    }
                    out += ModelResult(
                        "Hugging Face", file.substringAfterLast('/'), item.optString("author", id.substringBefore('/')),
                        description, "https://huggingface.co/$id", download, "ONNX",
                        item.opt("downloads")?.toString() ?: "—", id, file, bytes
                    )
                }
            }
            val sorted = out.sortedWith(compareByDescending<ModelResult> { it.downloads.toLongOrNull() ?: 0L }.thenBy { it.title.lowercase() })
            DebugLog.info("HF_ONNX_SEARCH_OK query=$q repositories=${candidates.length()} onnx_files=${sorted.size} tree_fallbacks=$treeFallbacks")
            SearchResult(sorted, response.first, "Found ${sorted.size} downloadable ONNX file(s) across ${candidates.length()} public repositories.")
        } catch (e: Exception) {
            DebugLog.error("HF_ONNX_PARSE_FAILED query=$q body=${response.second.take(1200)}", e)
            SearchResult(emptyList(), response.first, "Could not parse Hugging Face model results: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun request(address: String): Pair<Int, String> {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12000
            readTimeout = 25000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "67_phone-Android/1.0")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText().take(2_000_000) }.orEmpty()
            return code to body
        } finally {
            connection.disconnect()
        }
    }

    private fun pathEncode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
