package com.plutana.phone67

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONObject
import org.json.JSONArray

/**
 * On-device model/module library. Downloads are verified before being made visible
 * in Installed. Only models with a supported runtime contract can be activated.
 */
class ModuleManagerActivity : Activity() {
    private data class Module(
        val id: String,
        val name: String,
        val category: String,
        val description: String,
        val version: String,
        val format: String,
        val url: String,
        val sha256: String,
        val compatible: Boolean,
        val sizeLabel: String
    )

    private val modules = listOf(
        Module(
            "movenet-multipose-lightning",
            "MoveNet MultiPose Lightning",
            "Pose detection",
            "Official TensorFlow Hub multi-person pose model. This is the model family used by 67_phone's built-in engine; compatible downloads can be selected by the app.",
            "1 · Float16 TFLite",
            "tflite",
            "https://tfhub.dev/google/lite-model/movenet/multipose/lightning/tflite/float16/1?lite-format=tflite",
            "d4489f89e6bd6777a8b9a1a16189832131f84ff90d82fae729e670b84d7948dd",
            true,
            "Approx. 5 MB"
        ),
        Module(
            "rtmpose-tiny-aic-coco",
            "RTMPose-Tiny AIC-COCO",
            "Pose checkpoint",
            "Official OpenMMLab PyTorch checkpoint. Stored locally for later conversion/research; it cannot run directly in the current Android TFLite engine.",
            "PyTorch checkpoint",
            "pth",
            "https://download.openmmlab.com/mmpose/v1/projects/rtmposev1/rtmpose-tiny_simcc-aic-coco_pt-aic-coco_420e-256x192-cfc8f33d_20230126.pth",
            "e84eb5b9ee9432259bdd19d6a01156604ba27139ca6373ddb4ee7aa290d528e9",
            false,
            "Approx. 17 MB"
        )
    )

    private lateinit var content: LinearLayout
    private lateinit var search: EditText
    private lateinit var summary: TextView
    private lateinit var sourcePicker: Spinner
    private lateinit var searchPanel: LinearLayout
    private lateinit var mainContent: LinearLayout
    private val tabButtons = linkedMapOf<String, Button>()
    private var selectedSource = "Built-in catalog"
    private var selectedTab = "main"
    private var busyIds = mutableSetOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(8, 8, 8)
        window.navigationBarColor = Color.rgb(8, 8, 8)
        buildScreen()
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(10))
            setBackgroundColor(Color.rgb(9, 9, 9))
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val heading = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        heading.addView(TextView(this).apply {
            text = "67_phone"
            textSize = 12f
            letterSpacing = .12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(175, 175, 175))
        })
        heading.addView(TextView(this).apply {
            text = "MODULE CENTER"
            textSize = 22f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        header.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(action("CLOSE", false) { finish() }, LinearLayout.LayoutParams(-2, dp(40)))
        root.addView(header)
        root.addView(label("Discover, download, select, and manage on-device models."), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })

        val navScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(0, dp(12), 0, dp(8))
        }
        val nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val tabs = listOf("main" to "HOME", "browse" to "LIBRARY", "installed" to "INSTALLED", "sources" to "SOURCES", "settings" to "INFO")
        tabs.forEach { (key, caption) ->
            val tab = action(caption, key == selectedTab) { selectTab(key) }
            tab.textSize = 10f
            tabButtons[key] = tab
            nav.addView(tab, LinearLayout.LayoutParams(dp(88), dp(42)).apply { rightMargin = dp(6) })
        }
        navScroll.addView(nav)
        root.addView(navScroll)

        summary = label("")
        summary.textSize = 12f
        root.addView(summary, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(5) })

        searchPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sourcePicker = Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@ModuleManagerActivity, android.R.layout.simple_spinner_dropdown_item, listOf(
                "Built-in catalog", "Hugging Face", "MossyModels", "TensorFlow Hub",
                "ONNX Model Zoo", "ExecuTorch", "OpenMMLab"
            ))
            setSelection(0)
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    selectedSource = parent?.getItemAtPosition(position)?.toString() ?: "Built-in catalog"
                    updateSourceHint()
                }
            }
        }
        searchPanel.addView(sourcePicker, LinearLayout.LayoutParams(-1, dp(46)))
        search = EditText(this).apply {
            hint = "Search modules by name or category"
            setHintTextColor(Color.rgb(135, 135, 135))
            setTextColor(Color.WHITE)
            textSize = 14f
            setSingleLine(true)
            setPadding(dp(14), 0, dp(14), 0)
            background = rounded(Color.rgb(28, 28, 28))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { renderList() }
                override fun afterTextChanged(s: android.text.Editable?) = Unit
            })
        }
        searchPanel.addView(search, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(7) })
        searchPanel.addView(action("SEARCH / LOAD RESULTS", true) { openSelectedSource() },
            LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(7) })
        searchPanel.addView(label("Choose a source, search, inspect a model, then download it to this phone. External formats are stored safely and only compatible models can be activated."),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
        root.addView(searchPanel)

        val scroll = ScrollView(this).apply { isFillViewport = false; clipToPadding = false }
        mainContent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content = mainContent
        scroll.addView(mainContent)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(7) })
        setContentView(root)
        renderList()
    }

    private fun updateSourceHint() {
        if (!::search.isInitialized) return
        search.hint = when (selectedSource) {
            "Hugging Face" -> "Search Hugging Face models (e.g. keypoint, pose, YOLO)"
            "MossyModels" -> "Search MossyModels live catalog (e.g. YOLO, ONNX, Fortnite)"
            "TensorFlow Hub" -> "Search TensorFlow Hub models"
            "ONNX Model Zoo" -> "Search ONNX model catalog"
            "ExecuTorch" -> "Search ExecuTorch models"
            "OpenMMLab" -> "Search OpenMMLab pose models"
            else -> "Search modules by name or category"
        }
    }

    private fun openSelectedSource() {
        val q = search.text.toString().trim()
        val encoded = java.net.URLEncoder.encode(q, "UTF-8")
        val target = when (selectedSource) {
            "Hugging Face" -> "https://huggingface.co/models?search=$encoded&sort=downloads"
            "MossyModels" -> "https://mossymodels.com/"
            "TensorFlow Hub" -> "https://tfhub.dev/s?module-type=image-object-detection&search=$encoded"
            "ONNX Model Zoo" -> "https://github.com/onnx/models"
            "ExecuTorch" -> "https://pytorch.org/executorch/"
            "OpenMMLab" -> "https://github.com/open-mmlab/mmpose"
            else -> null
        }
        if (selectedSource == "Hugging Face") {
            searchHuggingFace(q)
            return
        }
        if (selectedSource == "MossyModels") {
            searchMossyModels(q)
            return
        }
        if (target == null) {
            selectTab("browse")
            return
        }
        if (selectedSource == "MossyModels") {
            AlertDialog.Builder(this)
                .setTitle("MossyModels download requirements")
                .setMessage("MossyModels provides community YOLO/ONNX models. Its developer API requires an API key for catalog access and a real Cloudflare Turnstile challenge token for each download. This app will not bypass that challenge or pretend a .pt/.onnx file is runnable by the current TFLite pose engine. The website will open so you can browse and sign in normally.")
                .setPositiveButton("OPEN WEBSITE") { _, _ -> openExternal(target) }
                .setNegativeButton("CANCEL", null).show()
        } else {
            openExternal(target)
        }
    }

    private fun searchHuggingFace(query: String) {
        if (query.isBlank()) {
            AlertDialog.Builder(this).setMessage("Enter a model search term first. Try pose, keypoint, human-pose-estimation, or object-detection.")
                .setPositiveButton("OK", null).show()
            return
        }
        summary.text = "Searching public Hugging Face model repositories…"
        content.removeAllViews()
        Thread {
            try {
                val encoded = java.net.URLEncoder.encode(query, "UTF-8")
                val json = JSONArray(httpGet(proxyUrl("hf/api/models?search=$encoded&limit=30&sort=downloads&direction=-1")))
                val found = ArrayList<JSONObject>()
                for (i in 0 until json.length()) found.add(json.optJSONObject(i) ?: continue)
                runOnUiThread {
                    summary.text = "${found.size} public Hub results · choose a repository to inspect its model files"
                    if (found.isEmpty()) emptyState("No public models found. Try a broader search.")
                    found.forEach { addHuggingFaceCard(it) }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    summary.text = "Hugging Face search failed"
                    emptyState(e.message ?: "Could not reach Hugging Face. Check your connection.")
                }
            }
        }.start()
    }

    private fun proxyUrl(path: String): String {
        val base = BuildConfig.MODEL_PROXY_BASE_URL.trim().trimEnd('/')
        if (base.isBlank()) error("The model API proxy is not configured in this APK. Add Cloudflare deployment secrets and rebuild.")
        return "$base/$path"
    }

    private fun searchMossyModels(query: String) {
        if (query.isBlank()) {
            AlertDialog.Builder(this).setMessage("Enter a search term first, such as YOLO, ONNX, Fortnite, or pose.")
                .setPositiveButton("OK", null).show()
            return
        }
        summary.text = "Searching MossyModels…"
        content.removeAllViews()
        Thread {
            try {
                val encoded = java.net.URLEncoder.encode(query, "UTF-8")
                val root = JSONObject(httpGet(proxyUrl("mossy/models/search?q=$encoded")))
                val results = root.optJSONArray("results") ?: root.optJSONArray("models") ?: JSONArray()
                val found = ArrayList<JSONObject>()
                for (i in 0 until results.length()) found.add(results.optJSONObject(i) ?: continue)
                runOnUiThread {
                    summary.text = "${found.size} MossyModels results · downloads require the official Turnstile challenge"
                    if (found.isEmpty()) emptyState("No models found. Try a broader search.")
                    found.forEach { addMossyModelCard(it) }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    summary.text = "MossyModels search failed"
                    emptyState(e.message ?: "Could not reach MossyModels. Check the Worker/API configuration.")
                }
            }
        }.start()
    }

    private fun addMossyModelCard(model: JSONObject) {
        val id = model.optString("id")
        val name = model.optString("title", model.optString("name", "MossyModels model"))
        val extension = model.optString("file_extension", model.optString("file_type", "model"))
        val downloads = model.optLong("downloads", 0)
        val game = model.optJSONObject("game")?.optString("name").orEmpty()
        val siteUrl = model.optString("site_url", "https://mossymodels.com/")
        val card = card()
        card.addView(title(name))
        card.addView(label("${extension.uppercase(Locale.ROOT)} · ${formatCount(downloads)} downloads" + if (game.isNotBlank()) " · $game" else ""))
        card.addView(label("MossyModels community file. This is stored-only unless a compatible runtime is available."))
        card.addView(action("OPEN MODEL & COMPLETE OFFICIAL DOWNLOAD", true) {
            val safe = try { android.net.Uri.parse(siteUrl).host == "mossymodels.com" || android.net.Uri.parse(siteUrl).host == "www.mossymodels.com" } catch (_: Exception) { false }
            openExternal(if (safe) siteUrl else "https://mossymodels.com/model/$id")
        }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(8) })
        content.addView(card)
    }

    private fun addHuggingFaceCard(model: JSONObject) {
        val repoId = model.optString("id")
        if (repoId.isBlank()) return
        val gated = model.opt("gated")?.toString()?.let { it != "false" && it != "null" } ?: false
        val card = card()
        card.addView(title(repoId))
        card.addView(label("${model.optString("pipeline_tag", "Model repository")}  ·  ${formatCount(model.optLong("downloads", 0))} downloads  ·  ${formatCount(model.optLong("likes", 0))} likes"))
        card.addView(label(if (gated) "Gated repository: access approval/authentication may be required." else "Public repository metadata. Inspect individual files before downloading."))
        card.addView(action("INSPECT MODEL FILES", true) { inspectHuggingFaceRepo(repoId, gated) },
            LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(8) })
        card.addView(action("OPEN REPOSITORY", false) { openExternal("https://huggingface.co/$repoId") },
            LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(6) })
        content.addView(card)
    }

    private fun inspectHuggingFaceRepo(repoId: String, gated: Boolean) {
        summary.text = "Loading files for $repoId…"
        Thread {
            try {
                val encodedRepo = repoId.split("/").joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8") }
                val detail = JSONObject(httpGet(proxyUrl("hf/api/models/$encodedRepo?blobs=true")))
                val revision = detail.optString("sha", "main")
                val siblings = detail.optJSONArray("siblings") ?: JSONArray()
                val choices = ArrayList<Pair<String, String?>>()
                for (i in 0 until siblings.length()) {
                    val item = siblings.optJSONObject(i) ?: continue
                    val name = item.optString("rfilename")
                    val ext = name.substringAfterLast(".", "").lowercase(Locale.ROOT)
                    if (ext in setOf("tflite", "onnx", "ort", "pte", "pt", "pth", "gguf", "safetensors", "bin")) {
                        val lfs = item.optJSONObject("lfs")
                        var hash = lfs?.optString("oid")
                        if (hash?.startsWith("sha256:") == true) hash = hash.substringAfter("sha256:")
                        if (hash?.matches(Regex("[0-9a-fA-F]{64}")) != true) hash = null
                        choices.add(name to hash)
                    }
                }
                runOnUiThread {
                    if (choices.isEmpty()) {
                        AlertDialog.Builder(this).setTitle("No recognized model files")
                            .setMessage("This repository has no .tflite, .onnx, .ort, .pte, .pt, .pth, .gguf, .safetensors, or .bin files in its visible file list.")
                            .setPositiveButton("OK", null).show()
                        return@runOnUiThread
                    }
                    val labels = choices.map { (name, hash) ->
                        val verification = if (hash != null) "SHA-256 available" else "No SHA-256 metadata"
                        "$name  ·  $verification"
                    }.toTypedArray()
                    AlertDialog.Builder(this).setTitle("Choose a model file")
                        .setItems(labels) { _, which ->
                            // The server-side read token is used by the proxy. Gated access still
                            // depends on the user's Hugging Face approval/accepted terms.
                            downloadHuggingFaceFile(repoId, choices[which].first, revision, choices[which].second)
                        }.setNegativeButton("CANCEL", null).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    AlertDialog.Builder(this).setTitle("Could not inspect repository")
                        .setMessage(e.message ?: "Hugging Face did not return repository files.")
                        .setPositiveButton("OK", null).show()
                }
            }
        }.start()
    }

    private fun downloadHuggingFaceFile(repoId: String, filename: String, revision: String, expectedHash: String?) {
        val id = "hf:$repoId/$filename"
        if (!busyIds.add(id)) return
        summary.text = "Downloading $filename…"
        Thread {
            var temp: File? = null
            try {
                val dir = File(filesDir, "models").apply { if (!exists() && !mkdirs()) error("Cannot create model storage") }
                val safe = (repoId.replace("/", "__") + "__" + filename.replace("/", "__"))
                    .replace(Regex("[^A-Za-z0-9._-]"), "_")
                val target = File(dir, safe)
                val tempFile = File(dir, "$safe.download")
                temp = tempFile
                val encodedRepo = repoId.split("/").joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8") }
                val encodedFile = filename.split("/").joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
                val encodedRevision = java.net.URLEncoder.encode(revision, "UTF-8")
                val connection = (URL(proxyUrl("hf/$encodedRepo/resolve/$encodedRevision/$encodedFile")).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20000
                    readTimeout = 90000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "67_phone-ModuleLibrary/1.0")
                }
                try {
                    connection.connect()
                    if (connection.responseCode !in 200..299) error("Hugging Face returned HTTP ${connection.responseCode}. The file may be gated or require approval.")
                    if (connection.contentLengthLong > 500L * 1024L * 1024L) error("File exceeds the 500 MB download limit.")
                    connection.inputStream.use { input ->
                        tempFile.outputStream().buffered().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var total = 0L
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                total += n
                                if (total > 500L * 1024L * 1024L) error("File exceeds the 500 MB download limit.")
                                output.write(buffer, 0, n)
                            }
                        }
                    }
                } finally { connection.disconnect() }
                if (!tempFile.isFile || tempFile.length() == 0L) error("Downloaded file is empty.")
                val actual = sha256(tempFile)
                if (expectedHash != null && !actual.equals(expectedHash, true)) error("SHA-256 verification failed. File discarded.")
                if (target.exists() && !target.delete()) error("Could not replace existing file.")
                if (!tempFile.renameTo(target)) error("Could not save downloaded file.")
                runOnUiThread {
                    busyIds.remove(id)
                    summary.text = "Saved to Installed"
                    renderList()
                    android.widget.Toast.makeText(this, "${target.name} downloaded", android.widget.Toast.LENGTH_LONG).show()
                    val verification = if (expectedHash != null) "SHA-256 verified." else "Downloaded over HTTPS; the Hub did not expose an LFS SHA-256."
                    AlertDialog.Builder(this).setTitle("Hugging Face download complete")
                        .setMessage("${target.name}\n${formatSize(target.length())}\n$verification\nStored privately in Module Library → Installed. Only TFLite files matching the app's exact MoveNet tensor contract can run.")
                        .setPositiveButton("OK", null).show()
                }
            } catch (e: Exception) {
                temp?.delete()
                runOnUiThread {
                    busyIds.remove(id)
                    summary.text = "Download failed"
                    AlertDialog.Builder(this).setTitle("Hugging Face download failed")
                        .setMessage(e.message ?: e.javaClass.simpleName).setPositiveButton("OK", null).show()
                }
            }
        }.start()
    }

    private fun httpGet(address: String): String {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 25000
            requestMethod = "GET"
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "67_phone-ModuleLibrary/1.0")
        }
        try {
            if (connection.responseCode !in 200..299) error("Hub API returned HTTP ${connection.responseCode}")
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally { connection.disconnect() }
    }

    private fun formatCount(value: Long): String = when {
        value >= 1_000_000 -> String.format(Locale.US, "%.1fM", value / 1_000_000.0)
        value >= 1_000 -> String.format(Locale.US, "%.1fK", value / 1_000.0)
        else -> value.toString()
    }

    private fun openExternal(target: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(target)))
        } catch (e: Exception) {
            AlertDialog.Builder(this).setMessage("No browser is available to open this model source.").setPositiveButton("OK", null).show()
        }
    }

    private fun selectTab(tab: String) {
        selectedTab = tab
        tabButtons.forEach { (key, button) ->
            val active = key == tab
            button.alpha = if (active) 1f else .62f
            button.background = rounded(if (active) Color.rgb(235, 235, 235) else Color.rgb(38, 38, 38))
            button.setTextColor(if (active) Color.BLACK else Color.WHITE)
        }
        renderList()
    }

    private fun renderList() {
        if (!::mainContent.isInitialized) return
        mainContent.removeAllViews()
        val query = if (::search.isInitialized) search.text.toString().trim().lowercase(Locale.ROOT) else ""
        searchPanel.visibility = if (selectedTab == "browse" || selectedTab == "installed") View.VISIBLE else View.GONE

        when (selectedTab) {
            "main" -> {
                val files = installedFiles()
                val activeName = getSharedPreferences("models", MODE_PRIVATE).getString("selected_name", null)
                val activeFile = files.firstOrNull { it.name == activeName }
                val storage = files.sumOf { it.length() }
                summary.text = "YOUR MODEL WORKSPACE"
                val hero = card()
                hero.addView(title("Model workspace"))
                hero.addView(label("A single place to find models, manage downloads, and choose what the detector uses."))
                hero.addView(label("Installed files: ${files.size}   ·   Storage used: ${formatSize(storage)}"))
                hero.addView(label("Active model: ${activeFile?.name ?: "Built-in/default model"}").apply {
                    setTextColor(Color.WHITE)
                })
                mainContent.addView(hero)
                val quick = card()
                quick.addView(title("Quick actions"))
                quick.addView(action("BROWSE MODEL LIBRARY", true) { selectTab("browse") },
                    LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(9) })
                quick.addView(action("MANAGE INSTALLED MODELS", false) { selectTab("installed") },
                    LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(7) })
                quick.addView(action("EXPLORE MODEL SOURCES", false) { selectTab("sources") },
                    LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(7) })
                mainContent.addView(quick)
                val featured = card()
                featured.addView(title("Featured models"))
                featured.addView(label("MoveNet MultiPose Lightning · TFLite · compatible model family"))
                featured.addView(action(if (files.any { it.name == fileName(modules.first()) }) "OPEN INSTALLED" else "VIEW IN LIBRARY", true) {
                    if (files.any { it.name == fileName(modules.first()) }) selectTab("installed") else {
                        selectTab("browse")
                        search.setText("MoveNet")
                    }
                }, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(7) })
                mainContent.addView(featured)
                val note = card()
                note.addView(title("Compatibility"))
                note.addView(label("TFLite models are not automatically compatible just because they download. The app checks the expected model contract before loading. ONNX, PyTorch, GGUF, and other files remain stored-only until a matching runtime is available."))
                mainContent.addView(note)
            }
            "browse" -> {
                val installed = installedFiles().map { it.name }.toSet()
                val shown = modules.filter {
                    query.isBlank() || listOf(it.name, it.category, it.description, it.format).any { value -> value.lowercase(Locale.ROOT).contains(query) }
                }
                summary.text = if (selectedSource == "Built-in catalog") "${shown.size} built-in models · ${installed.size} installed" else "Search ${selectedSource} and inspect available models"
                if (selectedSource == "Built-in catalog") {
                    if (shown.isEmpty()) emptyState("No modules match your search.")
                    shown.forEach { module -> addModuleCard(module, installed.contains(fileName(module))) }
                } else {
                    emptyState("Tap SEARCH / LOAD RESULTS to search ${selectedSource}. Results will appear here.")
                }
            }
            "installed" -> {
                val files = installedFiles().filter { query.isBlank() || it.name.lowercase(Locale.ROOT).contains(query) }
                summary.text = "${files.size} installed file(s) · stored privately on this phone"
                if (files.isEmpty()) emptyState(if (query.isBlank()) "No downloaded modules yet. Open Library to discover models." else "No installed modules match your search.")
                files.forEach { file -> addInstalledCard(file) }
            }
            "sources" -> {
                summary.text = "MODEL PROVIDERS"
                val sources = listOf(
                    Triple("Built-in catalog", "Verified starter models with SHA-256 checks.", "Browse bundled catalog"),
                    Triple("Hugging Face", "Search model repositories, inspect supported files, and download through the private server proxy.", "Search Hugging Face"),
                    Triple("MossyModels", "Search the live community catalog. Official website verification is required for downloads.", "Search MossyModels"),
                    Triple("TensorFlow Hub", "TensorFlow and Lite model catalog.", "Open TensorFlow Hub"),
                    Triple("ONNX Model Zoo", "Open-source ONNX model collection.", "Open ONNX Model Zoo"),
                    Triple("ExecuTorch", "PyTorch edge-runtime model resources.", "Open ExecuTorch"),
                    Triple("OpenMMLab", "Computer-vision model projects and checkpoints.", "Open OpenMMLab")
                )
                sources.forEach { (name, description, buttonText) ->
                    val c = card()
                    c.addView(title(name))
                    c.addView(label(description))
                    c.addView(action(buttonText.uppercase(Locale.ROOT), name == "Hugging Face" || name == "MossyModels") {
                        val index = (0 until sourcePicker.count).firstOrNull { sourcePicker.getItemAtPosition(it).toString() == name } ?: 0
                        sourcePicker.setSelection(index)
                        selectedSource = name
                        updateSourceHint()
                        if (name == "Built-in catalog") selectTab("browse") else {
                            selectTab("browse")
                            if (search.text.isNotBlank()) openSelectedSource()
                        }
                    }, LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(6) })
                    mainContent.addView(c)
                }
            }
            "settings" -> {
                val files = installedFiles()
                val storage = files.sumOf { it.length() }
                summary.text = "LIBRARY INFORMATION"
                val c = card()
                c.addView(title("On-device storage"))
                c.addView(label("${files.size} model file(s) · ${formatSize(storage)} total"))
                c.addView(label("Files are stored privately in the app's models folder. Deleting a model removes its local copy."))
                mainContent.addView(c)
                val providers = card()
                providers.addView(title("Provider connection"))
                providers.addView(label("Hugging Face and MossyModels requests use the configured Cloudflare model proxy. Provider tokens are kept server-side and are not packaged in the APK."))
                providers.addView(label("Proxy URL configured: ${BuildConfig.MODEL_PROXY_BASE_URL.isNotBlank()}"))
                mainContent.addView(providers)
                val compatibility = card()
                compatibility.addView(title("Supported formats"))
                compatibility.addView(label("Download/storage: TFLite, ONNX, ORT, PTE, PT, PTH, GGUF, SafeTensors, and BIN. Activation is restricted to a validated compatible TFLite model."))
                mainContent.addView(compatibility)
                val safety = card()
                safety.addView(title("Safety and verification"))
                safety.addView(label("Downloads use HTTPS, temporary files, size limits, and SHA-256 verification whenever trusted metadata is available. Gated Hugging Face repositories still require account approval. MossyModels Turnstile checks are not bypassed."))
                mainContent.addView(safety)
            }
            else -> selectTab("main")
        }
    }

    private fun addModuleCard(module: Module, installed: Boolean) {
        val card = card()
        card.addView(title(module.name))
        card.addView(label("${module.category}  ·  ${module.version}  ·  ${module.sizeLabel}"))
        card.addView(label(module.description))
        card.addView(label(if (module.compatible) "Runtime: compatible TFLite model family; validated again when loaded." else "Runtime: stored only. Requires a separate Android runtime/adapter before it can run.").apply {
            setTextColor(if (module.compatible) Color.rgb(170, 205, 180) else Color.rgb(220, 180, 135))
        })
        val button = action(
            when {
                module.id in busyIds -> "DOWNLOADING…"
                installed -> "INSTALLED"
                else -> "DOWNLOAD"
            },
            !installed && module.id !in busyIds
        ) { download(module) }
        button.isEnabled = !installed && module.id !in busyIds
        card.addView(button, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(10) })
        content.addView(card)
    }

    private fun addInstalledCard(file: File) {
        val card = card()
        val module = modules.firstOrNull { file.name == fileName(it) }
        card.addView(title(module?.name ?: file.name))
        card.addView(label("${file.extension.uppercase(Locale.ROOT)}  ·  ${formatSize(file.length())}  ·  stored on device"))
        card.addView(label(if (module?.compatible == true) "Can be selected by the built-in TFLite engine." else "Imported/downloaded file only; no compatible runtime is currently registered."))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (file.extension.equals("tflite", true)) {
            row.addView(action("USE MODEL", true) { activate(file) }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(5) })
        }
        row.addView(action("DELETE", false) { confirmDelete(file) }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { leftMargin = dp(5) })
        card.addView(row)
        content.addView(card)
    }

    private fun download(module: Module) {
        if (!busyIds.add(module.id)) return
        renderList()
        Thread {
            var temp: File? = null
            try {
                val dir = File(filesDir, "models").apply { if (!exists() && !mkdirs()) error("Cannot create model storage") }
                val target = File(dir, fileName(module))
                temp = File(dir, "${target.name}.download")
                val connection = (URL(module.url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20000
                    readTimeout = 60000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "67_phone-ModuleManager/1.0")
                }
                try {
                    connection.connect()
                    if (connection.responseCode !in 200..299) error("Download server returned HTTP ${connection.responseCode}")
                    val expected = connection.contentLengthLong
                    if (expected > 500L * 1024L * 1024L) error("File exceeds the 500 MB safety limit")
                    connection.inputStream.use { input ->
                        temp.outputStream().buffered().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var total = 0L
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                if (total > 500L * 1024L * 1024L) error("File exceeds the 500 MB safety limit")
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    if (!temp.isFile || temp.length() == 0L) error("The downloaded file was empty")
                    val actualHash = sha256(temp)
                    if (!actualHash.equals(module.sha256, true)) error("SHA-256 verification failed. The file was not installed.")
                    if (target.exists() && !target.delete()) error("Could not replace the previous file")
                    if (!temp.renameTo(target)) error("Could not finalize downloaded file")
                    if (module.format == "tflite") {
                        getSharedPreferences("models", MODE_PRIVATE).edit()
                            .putString("selected_name", target.name)
                            .putString("selected_tflite", target.absolutePath)
                            .apply()
                    }
                    runOnUiThread {
                        busyIds.remove(module.id)
                        renderList()
                        android.widget.Toast.makeText(this, "${module.name} installed and verified", android.widget.Toast.LENGTH_LONG).show()
                    }
                } finally { connection.disconnect() }
            } catch (e: Exception) {
                temp?.delete()
                runOnUiThread {
                    busyIds.remove(module.id)
                    renderList()
                    AlertDialog.Builder(this).setTitle("Download failed")
                        .setMessage(e.message ?: e.javaClass.simpleName)
                        .setPositiveButton("OK", null).show()
                }
            }
        }.start()
    }

    private fun activate(file: File) {
        getSharedPreferences("models", MODE_PRIVATE).edit()
            .putString("selected_name", file.name)
            .putString("selected_tflite", file.absolutePath)
            .apply()
        android.widget.Toast.makeText(this, "Selected. Restart detection to load the model.", android.widget.Toast.LENGTH_LONG).show()
    }

    private fun confirmDelete(file: File) {
        AlertDialog.Builder(this)
            .setTitle("Delete module?")
            .setMessage("Delete ${file.name} from this phone? This cannot be undone.")
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("DELETE") { _, _ ->
                val prefs = getSharedPreferences("models", MODE_PRIVATE)
                if (prefs.getString("selected_tflite", null) == file.absolutePath) {
                    prefs.edit().remove("selected_tflite").remove("selected_name").apply()
                }
                if (file.delete()) {
                    android.widget.Toast.makeText(this, "Module deleted", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    android.widget.Toast.makeText(this, "Could not delete module", android.widget.Toast.LENGTH_LONG).show()
                }
                renderList()
            }.show()
    }

    private fun installedFiles(): List<File> =
        File(filesDir, "models").listFiles()?.filter { it.isFile && !it.name.endsWith(".download") }?.sortedBy { it.name.lowercase(Locale.ROOT) } ?: emptyList()

    private fun fileName(module: Module): String = "${module.id}.${module.format}"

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

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
        bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun emptyState(message: String) {
        content.addView(card().apply { addView(label(message)) })
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(15), dp(14), dp(15), dp(14))
        background = rounded(Color.rgb(25, 25, 25))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
    }

    private fun title(value: String) = TextView(this).apply {
        text = value
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
    }

    private fun label(value: String) = TextView(this).apply {
        text = value
        textSize = 12f
        setTextColor(Color.rgb(165, 165, 165))
        setPadding(0, dp(5), 0, dp(3))
    }

    private fun action(textValue: String, primary: Boolean, click: () -> Unit) = Button(this).apply {
        text = textValue
        textSize = 11f
        isAllCaps = false
        setTextColor(if (primary) Color.BLACK else Color.WHITE)
        background = rounded(if (primary) Color.rgb(235, 235, 235) else Color.rgb(48, 48, 48))
        setOnClickListener { click() }
    }

    private fun rounded(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(13).toFloat()
        setStroke(dp(1), Color.rgb(55, 55, 55))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
