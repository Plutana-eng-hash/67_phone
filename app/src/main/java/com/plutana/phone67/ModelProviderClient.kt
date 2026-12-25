package com.plutana.phone67

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/** Public model catalog clients. Provider errors are returned with HTTP details for diagnostics. */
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
        val rawId: String
    )

    data class SearchResult(val models: List<ModelResult>, val status: Int, val message: String)

    fun search(provider: String, query: String, apiKey: String? = null): SearchResult {
        val q = query.trim()
        require(q.isNotBlank()) { "Enter a search term first." }
        val encoded = URLEncoder.encode(q, "UTF-8")
        val (url, headers) = when (provider) {
            "Hugging Face" -> "https://huggingface.co/api/models?search=$encoded&limit=25&sort=downloads&direction=-1&full=true" to emptyMap()
            "GitHub" -> "https://api.github.com/search/repositories?q=$encoded+onnx&sort=stars&order=desc&per_page=25" to mapOf("Accept" to "application/vnd.github+json")
            "Roboflow Universe" -> {
                require(!apiKey.isNullOrBlank()) { "Roboflow search requires your Roboflow API key. Add it in Provider settings." }
                "https://api.roboflow.com/universe/search?q=$encoded+model&limit=12" to mapOf("Authorization" to "Bearer $apiKey")
            }
            "MossyModels" -> {
                require(!apiKey.isNullOrBlank()) { "MossyModels API search requires an API key. Sign in on MossyModels and provide an authorized key. Protected downloads may additionally require Turnstile verification." }
                val game = if (q.contains("fortnite", true)) "&game_slug=fortnite" else ""
                "https://dev.mossymodels.com/v1/models?search=$encoded&file_type=onnx$game&page=1&page_size=25&sort=downloads" to mapOf("X-API-Key" to apiKey)
            }
            else -> error("Provider '$provider' has no implemented public catalog API.")
        }
        DebugLog.info("PROVIDER_FETCH_BEGIN provider=$provider url=$url")
        val response = request(url, headers)
        if (response.first !in 200..299) {
            val detail = "HTTP ${response.first}: ${response.second.take(900)}"
            DebugLog.error("PROVIDER_FETCH_FAILED provider=$provider $detail")
            return SearchResult(emptyList(), response.first, detail)
        }
        return try {
            val parsed = parse(provider, response.second)
            DebugLog.info("PROVIDER_FETCH_OK provider=$provider results=${parsed.size}")
            SearchResult(parsed, response.first, "Loaded ${parsed.size} result(s)")
        } catch (e: Exception) {
            DebugLog.error("PROVIDER_PARSE_FAILED provider=$provider body=${response.second.take(1200)}", e)
            SearchResult(emptyList(), response.first, "Could not understand provider response: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun request(address: String, headers: Map<String, String>): Pair<Int, String> {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12000
            readTimeout = 20000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "67_phone-Android/1.0")
            headers.forEach { (key, value) -> setRequestProperty(key, value) }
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

    private fun parse(provider: String, body: String): List<ModelResult> {
        val root = JSONObjectOrArray(body)
        val array = when {
            root.array != null -> root.array
            else -> {
                val obj = root.obj ?: JSONObject()
                sequenceOf("models", "results", "items", "data", "repositories").mapNotNull { key ->
                    obj.optJSONArray(key)
                }.firstOrNull() ?: obj.optJSONObject("data")?.optJSONArray("models") ?: JSONArray()
            }
        }
        val out = mutableListOf<ModelResult>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            when (provider) {
                "Hugging Face" -> {
                    val id = item.optString("id", item.optString("modelId"))
                    if (id.isBlank()) continue
                    val siblings = item.optJSONArray("siblings") ?: JSONArray()
                    val onnx = (0 until siblings.length()).mapNotNull { siblings.optJSONObject(it)?.optString("rfilename") }
                        .firstOrNull { it.endsWith(".onnx", true) }
                    out += ModelResult(provider, id, item.optString("author", id.substringBefore('/')),
                        item.optString("pipeline_tag", "Hugging Face model") + if (onnx == null) " · ONNX file not listed in search response" else " · ONNX available",
                        "https://huggingface.co/$id", onnx?.let { "https://huggingface.co/$id/resolve/main/${pathEncode(it)}" },
                        if (onnx != null) "ONNX" else "Repository", item.opt("downloads")?.toString() ?: "—", id)
                }
                "GitHub" -> {
                    val full = item.optString("full_name")
                    if (full.isBlank()) continue
                    val page = item.optString("html_url", "https://github.com/$full")
                    out += ModelResult(provider, item.optString("name", full), item.optString("owner").let {
                        item.optJSONObject("owner")?.optString("login") ?: it
                    }, item.optString("description", "Public GitHub repository"),
                        page, null, "Repository", item.opt("stargazers_count")?.toString() ?: "—", full)
                }
                "Roboflow Universe" -> {
                    val workspace = item.optString("workspace")
                    val project = item.optString("project")
                    if (workspace.isBlank() || project.isBlank()) continue
                    val page = "https://universe.roboflow.com/$workspace/$project"
                    out += ModelResult(provider, item.optString("name", project), workspace,
                        item.optString("description", "Public computer-vision project"), page, null,
                        "Project · export availability varies", item.opt("stars")?.toString() ?: "—", "$workspace/$project")
                }
                "MossyModels" -> {
                    val id = item.opt("id")?.toString() ?: item.optString("model_id")
                    val name = item.optString("title", item.optString("name", "Model $id"))
                    if (id.isBlank()) continue
                    val page = item.optString("site_url", item.optString("url", "https://mossymodels.com/model/$id"))
                    val extension = item.optString("file_extension", item.optString("file_type", "onnx"))
                    out += ModelResult(provider, name, item.optString("uploader", item.optString("author", "Community")),
                        item.optString("description", "Community ONNX model"),
                        page, null, extension.uppercase(Locale.ROOT), item.opt("downloads")?.toString() ?: "—", id)
                }
            }
        }
        return out
    }

    private fun pathEncode(value: String): String = value.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8") }

    private data class JSONObjectOrArray(val obj: JSONObject?, val array: JSONArray?)
    private fun JSONObjectOrArray(text: String): JSONObjectOrArray {
        val trimmed = text.trim()
        return if (trimmed.startsWith("[")) JSONObjectOrArray(null, JSONArray(trimmed))
        else JSONObjectOrArray(JSONObject(trimmed), null)
    }
}
