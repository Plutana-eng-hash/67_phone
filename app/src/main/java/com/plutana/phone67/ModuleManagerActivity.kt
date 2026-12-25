package com.plutana.phone67

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ImageView
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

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
            "mediapipe-pose-landmarker-lite",
            "MediaPipe Pose Landmarker · Lite",
            "33-point pose · research module",
            "Official LiteRT community MediaPipe bundle with a detector and 33-landmark model. Download and store only: the current 67_phone pose runtime expects MoveNet's 17-point output, so this .task bundle is not activated until its dedicated MediaPipe adapter is added.",
            "BlazePose GHUM · FP16 · 33 landmarks",
            "task",
            "https://huggingface.co/litert-community/MediaPipe-PoseLandmarker-Lite/resolve/main/pose_landmarker_lite.task",
            "59929e1d1ee95287735ddd833b19cf4ac46d29bc7afddbbf6753c459690d574a",
            false,
            "5.8 MB"
        ),
        Module(
            "mediapipe-pose-landmarker-full",
            "MediaPipe Pose Landmarker · Full",
            "33-point pose · research module",
            "Higher-capacity 33-landmark MediaPipe bundle. Stored for research only; it requires the MediaPipe Tasks runtime and coordinate adapter before activation.",
            "BlazePose GHUM · FP16 · 33 landmarks",
            "task",
            "https://huggingface.co/litert-community/MediaPipe-PoseLandmarker-Full/resolve/main/pose_landmarker_full.task",
            "4eaa5eb7a98365221087693fcc286334cf0858e2eb6e15b506aa4a7ecdcec4ad",
            false,
            "9.4 MB"
        ),
        Module(
            "phi-ai-v3-enemy-yolo",
            "PHI AI V3 · Enemy Detector",
            "Object detection · YOLO11s",
            "Plutana's Enemy detection model. Downloads the Android-ready TFLite build from the official 67_phone M release. Uses the upper-center of each detected Enemy box for MOVE; MoveNet remains available for skeletons.",
            "YOLO11s · 320 × 320 · FP32",
            "tflite",
            "https://github.com/Plutana-eng-hash/67_phone/releases/download/M/PHI_AI_V3.tflite",
            "",
            true,
            "FP32 · release build"
        ),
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
            "Official OpenMMLab RTMPose-Tiny AIC-COCO checkpoint. The Python GitHub Actions converter can export it to ONNX with MMDeploy. The converted ONNX still needs the Android ONNX Runtime + SimCC adapter before it can be selected for live inference.",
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
    @Volatile private var providerApiKey: String? = null
    private var providerFetchBusy = false
    private var selectedTab = "main"
    private var busyIds = mutableSetOf<String>()
    private val downloadProgress = mutableMapOf<String, Int>()
    private val progressViews = mutableMapOf<String, Pair<ProgressBar, TextView>>()
    private val expandedOverlayIds = mutableSetOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DebugLog.info("MODULE_CENTER_START source=public_catalogs")
        window.statusBarColor = Color.rgb(8, 8, 8)
        window.navigationBarColor = Color.rgb(8, 8, 8)
        buildScreen()
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(13), dp(10), dp(13), dp(8))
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
            textSize = 20f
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
            tab.textSize = 9f
            tab.minWidth = 0
            tab.minimumWidth = 0
            tabButtons[key] = tab
            nav.addView(tab, LinearLayout.LayoutParams(dp(76), dp(38)).apply { rightMargin = dp(5) })
        }
        navScroll.addView(nav)
        root.addView(navScroll)

        summary = label("")
        summary.textSize = 12f
        root.addView(summary, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(5) })

        searchPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sourcePicker = Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@ModuleManagerActivity, android.R.layout.simple_spinner_dropdown_item, listOf(
                "Built-in catalog", "MossyModels", "Hugging Face", "Roboflow Universe", "GitHub"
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
        val keywordScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(0, dp(5), 0, dp(2))
        }
        val keywordRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Fortnite", "Pose", "YOLO", "Object Detection", "Tracking", "Person").forEach { keyword ->
            keywordRow.addView(action(keyword.uppercase(Locale.ROOT), false) {
                search.setText(keyword)
                if (keyword.equals("Fortnite", true)) {
                    val idx = (0 until sourcePicker.count).firstOrNull {
                        sourcePicker.getItemAtPosition(it).toString() == "Roboflow Universe"
                    } ?: 0
                    sourcePicker.setSelection(idx)
                    selectedSource = "Roboflow Universe"
                    updateSourceHint()
                }
            }, LinearLayout.LayoutParams(-2, dp(34)).apply { rightMargin = dp(5) })
        }
        keywordScroll.addView(keywordRow)
        searchPanel.addView(keywordScroll)
        searchPanel.addView(action("FETCH LIVE MODEL CATALOG", true) { fetchProviderCatalog() },
            LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(7) })
        searchPanel.addView(action("OPEN PROVIDER WEBSITE", false) { openSelectedSource() },
            LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(6) })
        searchPanel.addView(action("PROVIDER API KEY / ACCESS", false) { configureProviderAccess() },
            LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(6) })
        searchPanel.addView(action("OPEN FORTNITE ONNX MODELS", false) {
            selectedSource = "MossyModels"
            val index = (0 until sourcePicker.count).firstOrNull { sourcePicker.getItemAtPosition(it).toString() == "MossyModels" } ?: 0
            sourcePicker.setSelection(index)
            search.setText("Fortnite")
            openExternal("https://mossymodels.com/game/fortnite")
        }, LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(6) })
        searchPanel.addView(action("IMPORT DOWNLOADED ONNX / MODEL FILE", false) { chooseModelFile() },
            LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(6) })
        searchPanel.addView(label("Open a model site, sign in if required, and use its normal Download button. Then import the downloaded .onnx file here. Downloads protected by account or Cloudflare checks stay on the provider's official flow."),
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

    private var providerResults: List<ModelProviderClient.ModelResult> = emptyList()

    private fun configureProviderAccess() {
        val needsKey = selectedSource == "MossyModels" || selectedSource == "Roboflow Universe"
        if (!needsKey) {
            AlertDialog.Builder(this).setTitle("Provider access")
                .setMessage("$selectedSource supports public catalog access without an API key for basic searches.")
                .setPositiveButton("OK", null).show()
            return
        }
        val input = EditText(this).apply {
            hint = if (selectedSource == "MossyModels") "MossyModels API key" else "Roboflow API key"
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this).setTitle("$selectedSource access")
            .setMessage("Enter your own provider key. It is kept only in this activity's memory and is not uploaded to 67_phone. Downloads may require additional provider authorization or Turnstile verification.")
            .setView(input)
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("USE KEY") { _, _ ->
                providerApiKey = input.text.toString().trim().takeIf { it.isNotBlank() }
                DebugLog.info("PROVIDER_CREDENTIAL_SET provider=$selectedSource present=${providerApiKey != null} persistence=memory_only")
                android.widget.Toast.makeText(this, if (providerApiKey != null) "Provider key set for this session." else "Provider key cleared.", android.widget.Toast.LENGTH_SHORT).show()
            }.show()
    }

    private fun fetchProviderCatalog() {
        val query = search.text.toString().trim()
        if (query.isBlank()) {
            search.error = "Enter a model, game, or category"
            return
        }
        if (providerFetchBusy) return
        val provider = selectedSource
        if ((provider == "Roboflow Universe" || provider == "MossyModels") && providerApiKey.isNullOrBlank()) {
            DebugLog.warn("PROVIDER_CONFIGURATION_REQUIRED provider=$provider reason=api_key_missing")
            summary.text = "$provider needs an API key before it can search. Add your key in Provider API Key / Access."
            configureProviderAccess()
            return
        }
        providerFetchBusy = true
        providerResults = emptyList()
        DebugLog.info("PROVIDER_UI_FETCH_REQUEST provider=$provider query=$query")
        summary.text = "Fetching $provider catalog…"
        renderList()
        Thread {
            val result = try {
                ModelProviderClient.search(provider, query, providerApiKey)
            } catch (e: Exception) {
                DebugLog.error("PROVIDER_FETCH_EXCEPTION provider=$provider query=$query", e)
                ModelProviderClient.SearchResult(emptyList(), -1, e.message ?: e.javaClass.simpleName)
            }
            runOnUiThread {
                providerFetchBusy = false
                providerResults = result.models
                if (result.status !in 200..299) {
                    DebugLog.error("PROVIDER_UI_ERROR provider=$provider status=${result.status} message=${result.message}")
                    AlertDialog.Builder(this)
                        .setTitle("$provider fetch failed")
                        .setMessage("Status: ${result.status}\n${result.message}\n\nFull details were written to MORE → diagnostics.")
                        .setPositiveButton("OK", null).show()
                } else {
                    DebugLog.info("PROVIDER_UI_RESULTS provider=$provider count=${result.models.size}")
                    if (result.models.isEmpty()) DebugLog.warn("PROVIDER_EMPTY_RESULTS provider=$provider query=$query")
                }
                renderList()
            }
        }.start()
    }

    private fun addProviderResultCard(model: ModelProviderClient.ModelResult) {
        val c = card()
        c.addView(title(model.title))
        c.addView(label("${model.provider} · ${model.format} · by ${model.author}"))
        c.addView(label(model.description))
        c.addView(label("Downloads / stars: ${model.downloads}"))
        c.addView(action("OPEN ORIGINAL MODEL PAGE", true) { openExternal(model.pageUrl) },
            LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(7) })
        if (model.provider == "MossyModels") {
            c.addView(action("DOWNLOAD ON OFFICIAL WEBSITE", false) {
                DebugLog.info("PROVIDER_EXTERNAL_DOWNLOAD provider=MossyModels id=${model.rawId} page=${model.pageUrl} reason=Turnstile_required")
                openExternal(model.pageUrl)
            }, LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(5) })
            c.addView(label("MossyModels requires a valid Turnstile token for every API file download. Download on its official page, then import the file here."))
        } else {
            model.downloadUrl?.let { url ->
                c.addView(action("DOWNLOAD ONNX FILE", false) {
                    downloadProviderArtifact(model, url)
                }, LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(5) })
            }
        }
        addAnimatedCard(c)
    }

    private fun downloadProviderArtifact(model: ModelProviderClient.ModelResult, address: String) {
        val safeName = model.rawId.replace(Regex("[^A-Za-z0-9._-]"), "_").take(70)
        val target = File(filesDir, "models/${safeName}.onnx")
        val temp = File(target.parentFile, target.name + ".download")
        Thread {
            try {
                target.parentFile?.mkdirs()
                DebugLog.info("PROVIDER_DOWNLOAD_BEGIN provider=${model.provider} id=${model.rawId} url=$address")
                val conn = (URL(address).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000; readTimeout = 90000; instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "67_phone-Android/1.0")
                }
                try {
                    val code = conn.responseCode
                    if (code !in 200..299) error("HTTP $code: ${conn.errorStream?.bufferedReader()?.use { it.readText().take(800) }.orEmpty()}")
                    val length = conn.contentLengthLong
                    require(length <= 500L * 1024L * 1024L) { "File exceeds 500 MB safety limit." }
                    conn.inputStream.use { input -> temp.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024); var total = 0L
                        while (true) { val n = input.read(buffer); if (n < 0) break; total += n
                            require(total <= 500L * 1024L * 1024L) { "File exceeds 500 MB safety limit." }; output.write(buffer, 0, n) }
                        require(total > 0) { "Downloaded file is empty." }
                    } }
                } finally { conn.disconnect() }
                require(temp.renameTo(target)) { "Could not finalize downloaded file." }
                DebugLog.info("PROVIDER_DOWNLOAD_OK provider=${model.provider} file=${target.name} bytes=${target.length()} sha256=${sha256(target)}")
                runOnUiThread { renderList(); AlertDialog.Builder(this).setTitle("Model downloaded")
                    .setMessage("${target.name} downloaded. Inspect it in Installed before activation.")
                    .setPositiveButton("OPEN INSTALLED") { _, _ -> selectTab("installed") }.setNegativeButton("OK", null).show() }
            } catch (e: Exception) {
                temp.delete()
                DebugLog.error("PROVIDER_DOWNLOAD_FAILED provider=${model.provider} id=${model.rawId}", e)
                runOnUiThread { AlertDialog.Builder(this).setTitle("Model download failed")
                    .setMessage(e.message ?: e.javaClass.simpleName).setPositiveButton("OK", null).show() }
            }
        }.start()
    }

    private fun updateSourceHint() {
        if (!::search.isInitialized) return
        search.hint = when (selectedSource) {
            "Hugging Face" -> "Search Hugging Face models (e.g. keypoint, pose, YOLO)"
            "MossyModels" -> "Search MossyModels in your browser (e.g. YOLO, ONNX, Fortnite)"
            "TensorFlow Hub" -> "Search TensorFlow Hub models"
            "ONNX Model Zoo" -> "Search ONNX model catalog"
            "ExecuTorch" -> "Search ExecuTorch models"
            "OpenMMLab" -> "Search OpenMMLab pose models"
            "Roboflow Universe" -> "Search datasets and models (e.g. Fortnite, person, object)"
            "GitHub" -> "Search open-source projects (e.g. pose tracking, Fortnite CV)"
            "Kaggle" -> "Search datasets and models"
            "Ultralytics" -> "Search Ultralytics YOLO models"
            else -> "Search modules by name or category"
        }
    }

    private fun openSelectedSource() {
        val query = search.text.toString().trim()
        val encoded = java.net.URLEncoder.encode(query, "UTF-8")
        val target = when (selectedSource) {
            "Hugging Face" -> if (query.isBlank()) "https://huggingface.co/models"
                else "https://huggingface.co/models?search=$encoded&sort=downloads"
            "MossyModels" -> when {
                query.isBlank() -> "https://mossymodels.com/"
                query.equals("fortnite", true) || query.equals("fortnite onnx", true) || query.equals("fortnite yolo", true) ->
                    "https://mossymodels.com/game/fortnite"
                query.matches(Regex("model\\s*#?\\s*\\d+", RegexOption.IGNORE_CASE)) ->
                    "https://mossymodels.com/model/" + query.filter { it.isDigit() }
                else -> "https://www.google.com/search?q=" + java.net.URLEncoder.encode("site:mossymodels.com/model $query ONNX", "UTF-8")
            }
            "TensorFlow Hub" -> if (query.isBlank()) "https://tfhub.dev/"
                else "https://tfhub.dev/s?module-type=image-object-detection&search=$encoded"
            // The original ONNX Model Zoo is archived; current ONNX discovery is on the official Hub collection.
            "ONNX Model Zoo" -> if (query.isBlank()) "https://huggingface.co/onnxmodelzoo"
                else "https://huggingface.co/models?library=onnx&search=$encoded&sort=downloads"
            "ExecuTorch" -> if (query.isBlank()) "https://pytorch.org/executorch/"
                else "https://github.com/search?q=executorch+$encoded&type=repositories"
            "OpenMMLab" -> if (query.isBlank()) "https://github.com/open-mmlab"
                else "https://github.com/search?q=org%3Aopen-mmlab+$encoded&type=repositories"
            "Roboflow Universe" -> if (query.isBlank()) "https://universe.roboflow.com/"
                else "https://universe.roboflow.com/search?q=$encoded"
            "GitHub" -> if (query.isBlank()) "https://github.com/explore"
                else "https://github.com/search?q=$encoded&type=repositories"
            "Kaggle" -> if (query.isBlank()) "https://www.kaggle.com/models"
                else "https://www.kaggle.com/search?q=$encoded"
            "Ultralytics" -> if (query.isBlank()) "https://docs.ultralytics.com/"
                else "https://github.com/ultralytics/ultralytics/search?q=$encoded"
            else -> null
        }
        if (target == null) {
            selectTab("browse")
            return
        }
        openExternal(target)
    }

    private fun openExternal(target: String) {
        DebugLog.info("PROVIDER_OPEN_WEBSITE url=$target")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(target)))
        } catch (e: Exception) {
            DebugLog.error("PROVIDER_OPEN_WEBSITE_FAILED url=$target", e)
            AlertDialog.Builder(this).setMessage("Could not open this provider website. Details were written to MORE → diagnostics.").setPositiveButton("OK", null).show()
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
        progressViews.clear()
        val query = if (::search.isInitialized) search.text.toString().trim().lowercase(Locale.ROOT) else ""
        searchPanel.visibility = if (selectedTab == "browse" || selectedTab == "installed") View.VISIBLE else View.GONE
        sourcePicker.visibility = if (selectedTab == "browse") View.VISIBLE else View.GONE
        if (searchPanel.childCount > 2) searchPanel.getChildAt(2).visibility = if (selectedTab == "browse") View.VISIBLE else View.GONE
        if (searchPanel.childCount > 3) searchPanel.getChildAt(3).visibility = if (selectedTab == "browse") View.VISIBLE else View.GONE
        for (i in 2 until searchPanel.childCount) searchPanel.getChildAt(i).visibility = if (selectedTab == "browse") View.VISIBLE else View.GONE

        when (selectedTab) {
            "main" -> {
                val files = installedFiles()
                val activeName = getSharedPreferences("models", MODE_PRIVATE).getString("selected_name", null)
                val activeFile = files.firstOrNull { it.name == activeName }
                val storage = files.sumOf { if (it.isDirectory) folderSize(it) else it.length() }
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
                featured.addView(label("MoveNet MultiPose Lightning · TFLite · human pose tracking"))
                featured.addView(action("VIEW MOVENET IN LIBRARY", false) {
                    selectTab("browse")
                    search.setText("MoveNet")
                }, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(7) })
                val enemyModule = modules.first { it.id == "phi-ai-v3-enemy-yolo" }
                featured.addView(label("PHI AI V3 · Enemy Detector · YOLO11s · 320 × 320 · Android-ready TFLite. Downloading this module automatically selects it as the Enemy target."))
                featured.addView(action(if (files.any { it.name == fileName(enemyModule) }) "OPEN ENEMY DETECTOR IN INSTALLED" else "DOWNLOAD PHI AI V3 ENEMY DETECTOR", true) {
                    if (files.any { it.name == fileName(enemyModule) }) {
                        selectTab("installed")
                        search.setText("phi-ai-v3")
                    } else {
                        download(enemyModule)
                    }
                }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(7) })
                featured.addView(label("MOSSYMODELS · COMMUNITY YOLO ONNX"))
                featured.addView(label("These community pages offer ONNX and PyTorch downloads. For direct Android use, download the ONNX file from the page, then import it in INSTALLED. The app routes .onnx files to its ONNX Runtime YOLO detector; .pt/.pth checkpoints are not activated directly."))
                listOf(
                    "EXOAI FN · MODEL 866" to "https://mossymodels.com/model/866",
                    "FN ZEN 1.0 · MODEL 953" to "https://mossymodels.com/model/953",
                    "320 · MODEL 320" to "https://mossymodels.com/model/320"
                ).forEach { (caption, url) ->
                    featured.addView(action(caption, false) { openExternal(url) },
                        LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(6) })
                }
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
                summary.text = if (selectedSource == "Built-in catalog") "${shown.size} of ${modules.size} catalog modules · ${installed.size} installed" else "Search ${selectedSource} and inspect available models"
                if (selectedSource == "Built-in catalog") {
                    if (shown.isEmpty()) {
                        emptyState("No modules match your search.")
                    } else {
                        val ready = shown.filter { it.compatible }.sortedBy { it.name }
                        val research = shown.filterNot { it.compatible }.sortedBy { it.name }
                        if (ready.isNotEmpty()) {
                            mainContent.addView(sectionHeading("READY FOR ANDROID", "Validated model contracts supported by the current app runtime."))
                            ready.forEach { module -> addModuleCard(module, installed.contains(fileName(module))) }
                        }
                        if (research.isNotEmpty()) {
                            mainContent.addView(sectionHeading("REQUIRES A RUNTIME ADAPTER", "These files can be stored, but are not selectable until their model-specific inference pipeline is implemented."))
                            research.forEach { module -> addModuleCard(module, installed.contains(fileName(module))) }
                        }
                    }
                } else if (providerResults.isEmpty()) {
                    emptyState("Tap FETCH LIVE MODEL CATALOG to query the real ${selectedSource} API. Provider errors and HTTP responses are recorded in MORE → diagnostics.")
                } else {
                    providerResults.forEach { result -> addProviderResultCard(result) }
                }
            }
            "installed" -> {
                mainContent.addView(action("IMPORT DOWNLOADED ONNX / MODEL FILE", true) { chooseModelFile() },
                    LinearLayout.LayoutParams(-1, dp(44)).apply { bottomMargin = dp(7) })
                mainContent.addView(action("IMPORT MODULE ZIP / PACKAGE", false) { chooseModuleBundle() },
                    LinearLayout.LayoutParams(-1, dp(42)).apply { bottomMargin = dp(9) })
                val files = installedFiles().filter { query.isBlank() || it.name.lowercase(Locale.ROOT).contains(query) }
                summary.text = "${files.size} installed file(s) · stored privately on this phone"
                if (files.isEmpty()) emptyState(if (query.isBlank()) "No downloaded modules yet. Open Library to discover models." else "No installed modules match your search.")
                files.forEach { file -> addInstalledCard(file) }
            }
            "sources" -> {
                summary.text = "MODEL PROVIDERS"
                val sources = listOf(
                    Triple("MossyModels", "Game-focused ONNX and YOLO model library. Browse Fortnite and other games, then download through the site's normal account and verification flow.", "Browse MossyModels"),
                    Triple("Hugging Face", "Community model repositories. Search ONNX object-detection exports and download the original .onnx artifact.", "Search Hugging Face"),
                    Triple("Roboflow Universe", "Community computer-vision projects and datasets. Check model labels, input size, and license before importing.", "Search Roboflow Universe"),
                    Triple("GitHub", "Find model releases and ONNX artifacts from their original project repositories.", "Search GitHub")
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
                            openSelectedSource()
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
                providers.addView(title("External libraries"))
                providers.addView(label("Hugging Face, MossyModels, TensorFlow Hub, ONNX, ExecuTorch, and OpenMMLab open in your browser. Search and downloads happen on each official website; no provider API keys or proxy connection are needed."))
                mainContent.addView(providers)
                val compatibility = card()
                compatibility.addView(title("Supported formats"))
                compatibility.addView(label("Download/storage: TFLite, ONNX, ORT, PTE, PT, PTH, GGUF, SafeTensors, and BIN. Activation is restricted to a validated compatible TFLite model."))
                mainContent.addView(compatibility)
                val safety = card()
                safety.addView(title("Safety and verification"))
                safety.addView(label("Built-in catalog downloads use HTTPS, temporary files, a 500 MB size limit, and SHA-256 verification. External website downloads follow each provider’s normal sign-in and verification requirements."))
                mainContent.addView(safety)
            }
            else -> selectTab("main")
        }
    }

    private fun sectionHeading(heading: String, detail: String): LinearLayout {
        val section = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(3), dp(12), dp(3), dp(5))
        }
        section.addView(TextView(this).apply {
            text = heading
            textSize = 11f
            letterSpacing = .10f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(Color.rgb(190, 165, 255))
        })
        section.addView(label(detail).apply {
            textSize = 11f
            setPadding(0, dp(3), 0, dp(2))
        })
        return section
    }

    private fun addModuleCard(module: Module, installed: Boolean) {
        val card = card().apply {
            background = rounded(Color.rgb(20, 20, 23))
            setPadding(dp(13), dp(13), dp(13), dp(13))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(moduleArtwork(module), LinearLayout.LayoutParams(dp(84), dp(84)).apply { rightMargin = dp(12) })
        val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        details.addView(title(module.name))
        details.addView(label(module.category))
        details.addView(label("${module.version}  ·  ${module.sizeLabel}"))
        val format = label(module.format.uppercase(Locale.ROOT) + if (module.compatible) "  ·  ANDROID READY" else "  ·  STORAGE ONLY").apply {
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (module.compatible) Color.rgb(190, 165, 255) else Color.rgb(205, 170, 130))
        }
        details.addView(format)
        header.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(header)
        card.addView(label(module.description).apply { setPadding(0, dp(10), 0, dp(5)) })
        val technical = when (module.id) {
            "phi-ai-v3-enemy-yolo" -> "TASK  ·  Enemy / object detection     INPUT  ·  320 × 320 RGB\nOUTPUT  ·  YOLO boxes + confidence     ENGINE  ·  TFLite"
            "movenet-multipose-lightning" -> "TASK  ·  Multi-person pose     INPUT  ·  256 × 256 RGB\nOUTPUT  ·  Up to 6 people × 17 keypoints     ENGINE  ·  TFLite"
            "mediapipe-pose-landmarker-lite" -> "TASK  ·  Human pose landmarks     OUTPUT  ·  33 landmarks\nENGINE  ·  MediaPipe Tasks required"
            "mediapipe-pose-landmarker-full" -> "TASK  ·  Full human pose landmarks     OUTPUT  ·  33 landmarks\nENGINE  ·  MediaPipe Tasks required"
            "rtmpose-tiny-aic-coco" -> "TASK  ·  Human pose estimation     INPUT  ·  256 × 192\nOUTPUT  ·  SimCC coordinates     ENGINE  ·  MMDeploy adapter required"
            else -> "${module.category}  ·  ${module.version}"
        }
        card.addView(label(technical).apply {
            textSize = 10f
            setTextColor(Color.rgb(185, 185, 195))
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = rounded(Color.rgb(29, 28, 33), dp(10))
        })
        card.addView(label(if (module.id == "phi-ai-v3-enemy-yolo") "ENEMY TARGET · YOLO detector; pose skeletons remain available." else if (module.compatible) "COMPATIBLE RUNTIME · Model is checked again when loaded." else "NOT ACTIVATABLE YET · Requires its matching Android runtime/adapter.").apply {
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (module.compatible) Color.rgb(150, 205, 170) else Color.rgb(215, 175, 125))
        })
        if (module.compatible) addModuleOverlayControls(card, module)
        if (module.id in busyIds) {
            val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = downloadProgress[module.id] ?: 0
                isIndeterminate = (downloadProgress[module.id] ?: -1) < 0
            }
            val progressText = label(if ((downloadProgress[module.id] ?: -1) < 0) "Preparing secure download…" else "Downloading · ${downloadProgress[module.id]}%")
            progressViews[module.id] = progress to progressText
            card.addView(progress, LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(9) })
            card.addView(progressText)
        }
        val prefs = getSharedPreferences("models", MODE_PRIVATE)
        val selectedPath = if (module.id == "phi-ai-v3-enemy-yolo") {
            prefs.getString("selected_yolo_tflite", null)
        } else {
            prefs.getString("selected_tflite", null)
        }
        val selectedDetector = prefs.getString("selected_detector", "pose")
        val expectedPath = File(filesDir, "models/${fileName(module)}").absolutePath
        val isSelected = installed && module.compatible && selectedPath == expectedPath &&
            selectedDetector == if (module.id == "phi-ai-v3-enemy-yolo") "yolo" else "pose"

        val button = when {
            module.id in busyIds -> action("DOWNLOADING…", false) { }
            installed && module.compatible -> action(if (isSelected) "✓  ACTIVE MODEL" else "SELECT MODEL", !isSelected) {
                val file = File(filesDir, "models/${fileName(module)}")
                if (file.isFile) {
                    if (module.id == "phi-ai-v3-enemy-yolo") activateYolo(file) else activate(file)
                    renderList()
                } else {
                    AlertDialog.Builder(this)
                        .setMessage("The installed model file could not be found. Refresh Installed and download it again.")
                        .setPositiveButton("OK", null).show()
                }
            }
            installed -> action("SELECT · UNSUPPORTED", false) {
                android.widget.Toast.makeText(this, "This module is installed, but its runtime is not supported yet.", android.widget.Toast.LENGTH_LONG).show()
            }
            else -> action("↓  DOWNLOAD MODULE", true) { download(module) }
        }
        button.isEnabled = module.id !in busyIds && !(installed && (!module.compatible || isSelected))
        card.addView(button, LinearLayout.LayoutParams(-1, dp(48)).apply {
            topMargin = dp(10)
            leftMargin = dp(1)
            rightMargin = dp(1)
        })
        addAnimatedCard(card)
    }

    private fun overlayPrefsPrefix(name: String): String {
        val stem = name.substringBeforeLast('.').lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "_").trim('_')
        return when {
            stem.contains("phi_ai_v3") || stem.contains("phi_ai_v3_enemy_yolo") -> "module_phi_ai_v3_enemy_yolo"
            stem.contains("movenet") -> "module_movenet_multipose_lightning"
            else -> "module_${stem.ifBlank { "custom_model" }}"
        }
    }

    private fun addModuleOverlayControls(parent: LinearLayout, module: Module) {
        addOverlaySettings(parent, overlayPrefsPrefix(fileName(module)), module.id,
            module.id == "phi-ai-v3-enemy-yolo",
            if (module.id == "phi-ai-v3-enemy-yolo") "ENEMY ANNOTATIONS" else "POSE ANNOTATIONS")
    }

    private fun addInstalledOverlayControls(parent: LinearLayout, modelFile: File, isEnemy: Boolean) {
        addOverlaySettings(parent, overlayPrefsPrefix(modelFile.name), modelFile.name, isEnemy,
            if (isEnemy) "ENEMY ANNOTATIONS" else "POSE ANNOTATIONS")
    }

    private fun addOverlaySettings(parent: LinearLayout, prefix: String, identity: String, isEnemy: Boolean, heading: String) {
        val prefs = getSharedPreferences("screen_points", MODE_PRIVATE)
        val expanded = expandedOverlayIds.contains(identity)
        parent.addView(action(if (expanded) "HIDE MODULE OVERLAY SETTINGS  −" else "CUSTOMIZE THIS MODULE  +", false) {
            if (expandedOverlayIds.contains(identity)) expandedOverlayIds.remove(identity) else expandedOverlayIds.add(identity)
            renderList()
        }, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(8) })
        if (!expanded) return
        parent.addView(label("$heading · Settings are saved for this model.").apply {
            textSize = 10f
            setTextColor(Color.rgb(190, 165, 255))
            setPadding(0, dp(7), 0, dp(5))
        })
        val options = if (isEnemy) listOf(
            Triple("BOXES", "${prefix}_show_boxes", true),
            Triple("NAMES", "${prefix}_show_names", true),
            Triple("CONFIDENCE", "${prefix}_show_confidence", true),
            Triple("CORNER HIGHLIGHTS", "${prefix}_show_box_corners", true),
            Triple("TARGET RETICLE", "${prefix}_show_target_marker", true),
            Triple("BOX FILL", "${prefix}_show_box_fill", false)
        ) else listOf(
            Triple("SKELETON", "${prefix}_show_skeleton", true),
            Triple("PERSON NAMES", "${prefix}_show_names", true),
            Triple("CONFIDENCE", "${prefix}_show_confidence", false),
            Triple("JOINT DOTS", "${prefix}_show_joints", true),
            Triple("POSE MESH", "${prefix}_show_mesh", false),
            Triple("JOINT ANNOTATIONS", "${prefix}_show_joint_labels", false),
            Triple("PERSON BOXES", "${prefix}_show_boxes", false)
        )
        options.chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { index, option ->
                val enabled = prefs.getBoolean(option.second, option.third)
                val control = TextView(this).apply {
                    gravity = Gravity.CENTER
                    textSize = 9f
                    typeface = Typeface.DEFAULT_BOLD
                    minHeight = dp(48)
                    text = "${option.first} · ${if (enabled) "ON" else "OFF"}"
                    setTextColor(if (enabled) Color.WHITE else Color.rgb(145, 145, 145))
                    background = rounded(if (enabled) Color.rgb(49, 37, 64) else Color.rgb(27, 27, 30))
                    setOnClickListener {
                        val next = !prefs.getBoolean(option.second, option.third)
                        prefs.edit().putBoolean(option.second, next).apply()
                        DebugLog.info("MODULE_OVERLAY_SETTING module=$identity key=${option.second} enabled=$next")
                        sendBroadcast(Intent(DetectionService.ACTION_REFRESH_OVERLAY).setPackage(packageName))
                        renderList()
                    }
                }
                row.addView(control, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                    if (index == 0) rightMargin = dp(5) else leftMargin = dp(5)
                })
            }
            if (pair.size == 1) row.addView(View(this), LinearLayout.LayoutParams(0, dp(48), 1f))
            parent.addView(row, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(5) })
        }
    }

    private fun addAnimatedCard(view: View) {
        val delay = (content.childCount.coerceAtMost(6) * 32L)
        view.alpha = 0f
        view.translationY = dp(9).toFloat()
        content.addView(view)
        val animationsEnabled = try {
            android.provider.Settings.Global.getFloat(
                contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) > 0f
        } catch (_: Exception) { true }
        if (animationsEnabled) {
            view.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(delay)
                .setDuration(220L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        } else {
            view.alpha = 1f
            view.translationY = 0f
        }
    }

    private fun moduleArtwork(module: Module): ImageView {
        val size = dp(96)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val base = when (module.id) {
            "phi-ai-v3-enemy-yolo" -> Color.rgb(55, 30, 82)
            "movenet-multipose-lightning" -> Color.rgb(28, 48, 70)
            "mediapipe-pose-landmarker-lite" -> Color.rgb(38, 66, 60)
            "mediapipe-pose-landmarker-full" -> Color.rgb(48, 58, 82)
            else -> Color.rgb(53, 38, 65)
        }
        paint.color = base
        canvas.drawRoundRect(0f, 0f, size.toFloat(), size.toFloat(), dp(18).toFloat(), dp(18).toFloat(), paint)
        paint.color = Color.rgb(190, 150, 255)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(3).toFloat()
        val cx = size / 2f
        val cy = size / 2f
        if (module.id == "phi-ai-v3-enemy-yolo") {
            canvas.drawCircle(cx, cy, size * .27f, paint)
            canvas.drawCircle(cx, cy, size * .12f, paint)
            canvas.drawLine(cx, size * .12f, cx, size * .31f, paint)
            canvas.drawLine(cx, size * .69f, cx, size * .88f, paint)
            canvas.drawLine(size * .12f, cy, size * .31f, cy, paint)
            canvas.drawLine(size * .69f, cy, size * .88f, cy, paint)
        } else {
            canvas.drawCircle(cx, size * .23f, size * .085f, paint)
            canvas.drawLine(cx, size * .32f, cx, size * .62f, paint)
            canvas.drawLine(cx, size * .42f, size * .27f, size * .55f, paint)
            canvas.drawLine(cx, size * .42f, size * .73f, size * .55f, paint)
            canvas.drawLine(cx, size * .62f, size * .34f, size * .82f, paint)
            canvas.drawLine(cx, size * .62f, size * .66f, size * .82f, paint)
            if (module.id != "movenet-multipose-lightning") {
                canvas.drawCircle(size * .22f, size * .22f, size * .06f, paint)
                canvas.drawCircle(size * .78f, size * .78f, size * .06f, paint)
            }
        }
        return ImageView(this).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "${module.name} model illustration"
        }
    }

    private fun addInstalledCard(file: File) {
        val isBundle = file.isDirectory && File(file, "module.json").isFile
        val manifest = if (isBundle) try { org.json.JSONObject(File(file, "module.json").readText()) } catch (_: Exception) { null } else null
        val modelFile = if (manifest != null) File(file, manifest.optString("model_file")) else file
        val adapter = manifest?.optString("android_adapter", "none")?.lowercase(Locale.ROOT)
        val module = modules.firstOrNull { file.name == fileName(it) }
        val prefs = getSharedPreferences("models", MODE_PRIVATE)
        // The official release artifact is named PHI_AI_V3.tflite. Older installs
        // may also contain the descriptive filename. Both are the same YOLO module.
        val isKnownEnemyModel = file.name.equals("PHI_AI_V3.tflite", true) ||
            file.name.equals("phi-ai-v3-enemy-yolo.tflite", true) ||
            modelFile.name.equals("PHI_AI_V3.tflite", true) ||
            modelFile.name.equals("phi-ai-v3-enemy-yolo.tflite", true)
        val isGenericOnnx = (isBundle && adapter in setOf("onnx_generic", "ort_generic")) || (!isBundle && file.extension.equals("ort", true))
        val isYolo = if (isBundle) adapter in setOf("yolo_tflite", "yolo_onnx") else isKnownEnemyModel || module?.id == "phi-ai-v3-enemy-yolo" || file.extension.equals("onnx", true)
        val isSelected = if (isGenericOnnx) {
            prefs.getString("selected_generic_model_path", null) == modelFile.absolutePath
        } else if (isYolo) {
            prefs.getString("selected_yolo_tflite", null) == modelFile.absolutePath &&
                prefs.getString("selected_detector", "pose") == "yolo"
        } else {
            prefs.getString("selected_tflite", null) == modelFile.absolutePath &&
                prefs.getString("selected_detector", "pose") == "pose"
        }
        // A pending conversion target is a saved choice, never a claim of active inference.
        val isPendingConversion = !isSelected &&
            prefs.getString("pending_conversion_path", null) == modelFile.absolutePath
        val card = card().apply {
            background = rounded(Color.rgb(20, 20, 23))
            setPadding(dp(13), dp(13), dp(13), dp(13))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        if (module != null) {
            header.addView(moduleArtwork(module), LinearLayout.LayoutParams(dp(68), dp(68)).apply { rightMargin = dp(11) })
        } else {
            val icon = TextView(this).apply {
                text = if (isBundle) "ZIP" else file.extension.uppercase(Locale.ROOT).take(4)
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(210, 190, 255))
                background = rounded(Color.rgb(48, 35, 65))
            }
            header.addView(icon, LinearLayout.LayoutParams(dp(68), dp(68)).apply { rightMargin = dp(11) })
        }
        val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        details.addView(title(manifest?.optString("name")?.takeIf { it.isNotBlank() } ?: module?.name ?: file.name))
        val displayFormat = manifest?.optString("format")?.takeIf { it.isNotBlank() } ?: file.extension.ifBlank { "bundle" }
        val displaySize = if (file.isDirectory) folderSize(file) else file.length()
        details.addView(label("${displayFormat.uppercase(Locale.ROOT)}  ·  ${formatSize(displaySize)}"))
        details.addView(label(when {
            isSelected && isGenericOnnx -> "SELECTED GRAPH · GENERIC ONNX RUNTIME API"
            isSelected -> "ACTIVE MODEL"
            isPendingConversion -> "SELECTED · CONVERSION / ADAPTER REQUIRED"
            else -> "SAVED ON THIS DEVICE"
        }).apply {
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (isSelected) Color.rgb(165, 220, 180) else if (isPendingConversion) Color.rgb(220, 185, 130) else Color.rgb(160, 160, 170))
        })
        header.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(header)

        val runtimeNote = if (isBundle) {
            val description = manifest?.optString("description")?.takeIf { it.isNotBlank() } ?: "Multi-file module with model and supporting assets."
            val status = when (adapter) {
                "movenet_tflite" -> "MoveNet TFLite adapter available; exact tensor contract is checked on load."
                "yolo_tflite" -> "YOLO TFLite adapter available; exact tensor contract is checked on load."
                "yolo_onnx" -> "Direct ONNX Runtime YOLO adapter; image input and detection output contracts are validated on load."
                "onnx_generic" -> "Direct ONNX Runtime graph API; inspect all inputs/outputs and execute with caller-prepared tensors. A task adapter is needed for overlay output."
                "ort_generic" -> "Direct ONNX Runtime ORT graph API; inspect all inputs/outputs and execute with caller-prepared tensors. A task adapter is needed for overlay output."
                else -> "Package stored with all files; Android runtime adapter is not available yet."
            }
            "$description $status"
        } else when {
            isYolo -> if (modelFile.extension.equals("onnx", true)) "ONNX Runtime detector. Common YOLO ONNX image-detection exports are supported; other ONNX graph types need a task-specific adapter." else "YOLO Enemy detector. Drives the MOVE target while MoveNet remains available for skeletons."
            module?.compatible == true -> "Compatible with the built-in TFLite pose engine. Select to apply it to active detection."
            file.extension.equals("pt", true) -> "PyTorch .pt file stored locally. It needs a compatible Android runtime and model adapter before it can run."
            file.extension.equals("pth", true) -> "PyTorch checkpoint. Use the Python conversion workflow with the matching architecture/config; a raw .pth is not an Android inference model."
            file.extension.equals("task", true) -> "MediaPipe task bundle stored locally. Requires the MediaPipe Tasks runtime and coordinate adapter."
            file.extension.equals("onnx", true) -> "ONNX Runtime can load this graph directly. Inspect exposes its tensor contract; common YOLO exports connect to live detection, while other tasks need a matching adapter."
            file.extension.equals("ort", true) -> "ONNX Runtime can load this optimized graph directly. Inspect exposes its tensor contract; use the generic graph API until a task adapter is available."
            file.extension.equals("pte", true) -> "ExecuTorch program saved locally. Requires the ExecuTorch Android runtime and compatible backend."
            file.extension.equals("safetensors", true) -> "SafeTensors weights saved locally. Requires matching architecture/configuration to build an executable model."
            file.extension.equals("param", true) || file.extension.equals("bin", true) -> "NCNN model files must be installed as a matching .param + .bin ZIP bundle."
            else -> "Stored locally. No compatible runtime is registered for this file yet."
        }
        card.addView(label(runtimeNote).apply { setPadding(0, dp(9), 0, dp(8)) })
        if (isYolo || (module?.compatible == true && !isGenericOnnx)) addInstalledOverlayControls(card, modelFile, isYolo)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, dp(2), 0, dp(2))
        }
        val canActivate = if (isGenericOnnx) false else if (isBundle) adapter in setOf("movenet_tflite", "yolo_tflite", "yolo_onnx") && modelFile.isFile && modelFile.length() > 0L else module?.compatible == true || isYolo
        row.addView(action(
            when {
                isSelected && isGenericOnnx -> "✓ GRAPH SELECTED"
                isSelected -> "✓ ACTIVE"
                isPendingConversion -> "✓ SELECTED"
                canActivate -> "SELECT"
                else -> "SELECT FOR CONVERSION"
            },
            !isSelected
        ) {
            if (isGenericOnnx) {
                prefs.edit()
                    .putString("selected_generic_model_path", modelFile.absolutePath)
                    .putString("selected_generic_model_name", manifest?.optString("name")?.takeIf { it.isNotBlank() } ?: modelFile.name)
                    .apply()
                DebugLog.info("MODULE GENERIC_GRAPH_SELECTED: name=" + modelFile.name + " path=" + modelFile.absolutePath + "; available through OnnxModelRuntime tensor API, not wired to the overlay task")
                android.widget.Toast.makeText(this, "Selected graph for the ONNX Runtime API. Inspect its tensors; a task adapter is still required for live overlay detection.", android.widget.Toast.LENGTH_LONG).show()
                renderList()
            } else if (canActivate) {
                if (isYolo) activateYolo(modelFile) else activate(modelFile)
                prefs.edit().remove("pending_conversion_path").remove("pending_conversion_name").apply()
                renderList()
            } else {
                prefs.edit()
                    .putString("pending_conversion_path", modelFile.absolutePath)
                    .putString("pending_conversion_name", manifest?.optString("name")?.takeIf { it.isNotBlank() } ?: file.name)
                    .apply()
                DebugLog.warn("MODULE SELECTED_FOR_CONVERSION: name=${file.name} format=${file.extension} path=${modelFile.absolutePath}; not active until a compatible Android adapter is installed")
                android.widget.Toast.makeText(
                    this,
                    "Selected ${file.name} as the conversion target. It is saved as your choice, but cannot run until its matching Android runtime/adapter is available.",
                    android.widget.Toast.LENGTH_LONG
                ).show()
                renderList()
            }
        }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { rightMargin = dp(4) })
        row.getChildAt(0).isEnabled = !isSelected
        if (modelFile.extension.equals("onnx", true) || modelFile.extension.equals("ort", true)) {
            row.addView(action("INSPECT", false) { inspectOnnxModel(modelFile) },
                LinearLayout.LayoutParams(0, dp(46), 0.8f).apply { leftMargin = dp(4) })
        }
        row.addView(action("DELETE", false) { confirmDelete(file) },
            LinearLayout.LayoutParams(0, dp(46), if (modelFile.extension.equals("onnx", true) || modelFile.extension.equals("ort", true)) 0.8f else 1f).apply { leftMargin = dp(4) })
        card.addView(row, LinearLayout.LayoutParams(-1, -2))
        addAnimatedCard(card)
    }

    private fun inspectOnnxModel(file: File) {
        if (!file.isFile || file.length() <= 0L) {
            AlertDialog.Builder(this).setTitle("Model unavailable")
                .setMessage("The selected model file is missing or empty.")
                .setPositiveButton("OK", null).show()
            return
        }
        DebugLog.info("ONNX_INSPECT_BEGIN: " + file.name + " bytes=" + file.length())
        android.widget.Toast.makeText(this, "Inspecting graph tensors…", android.widget.Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val contract = OnnxModelRuntime.inspect(file)
                DebugLog.info("ONNX_INSPECT_OK: " + file.name + " inputs=" + contract.inputs.size + " outputs=" + contract.outputs.size + " backend=" + contract.backend)
                runOnUiThread {
                    AlertDialog.Builder(this)
                        .setTitle("Model graph · " + file.name)
                        .setMessage(contract.display())
                        .setPositiveButton("OK", null)
                        .show()
                }
            } catch (e: Exception) {
                DebugLog.error("ONNX_INSPECT_FAILED: " + file.name, e)
                runOnUiThread {
                    AlertDialog.Builder(this)
                        .setTitle("ONNX graph could not be opened")
                        .setMessage(e.javaClass.simpleName + ": " + (e.message ?: "No error detail"))
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }.start()
    }

    private fun download(module: Module) {
        if (!busyIds.add(module.id)) return
        DebugLog.info("MODULE DOWNLOAD_BEGIN: ${module.name} format=${module.format} source=${module.url}")
        downloadProgress[module.id] = -1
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
                    runOnUiThread {
                        progressViews[module.id]?.let { (bar, text) ->
                            bar.isIndeterminate = expected <= 0L
                            text.text = if (expected > 0L) "Downloading · 0%" else "Downloading · size not reported"
                        }
                    }
                    var lastProgressUi = 0L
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
                                val now = android.os.SystemClock.elapsedRealtime()
                                if (expected > 0L && (now - lastProgressUi >= 250L || total >= expected)) {
                                    lastProgressUi = now
                                    val percent = ((total * 100L) / expected).toInt().coerceIn(0, 99)
                                    runOnUiThread {
                                        downloadProgress[module.id] = percent
                                        progressViews[module.id]?.let { (bar, text) ->
                                            bar.isIndeterminate = false
                                            bar.setProgress(percent, true)
                                            text.text = "Downloading · $percent% · ${formatSize(total)} / ${formatSize(expected)}"
                                        }
                                    }
                                } else if (expected <= 0L && now - lastProgressUi >= 1000L) {
                                    lastProgressUi = now
                                    runOnUiThread {
                                        progressViews[module.id]?.second?.text = "Downloading · ${formatSize(total)}"
                                    }
                                }
                            }
                        }
                    }
                    DebugLog.info("MODULE DOWNLOAD_RECEIVED: ${module.name} bytes=${temp.length()} expected=$expected")
                    if (!temp.isFile || temp.length() == 0L) error("The downloaded file was empty")
                    if (module.sha256.isNotBlank()) {
                        val actualHash = sha256(temp)
                        if (!actualHash.equals(module.sha256, true)) error("SHA-256 verification failed. The file was not installed.")
                        DebugLog.info("MODULE CHECKSUM_OK: ${module.name}")
                    }
                    if (module.sha256.isBlank()) DebugLog.warn("MODULE CHECKSUM_SKIPPED: ${module.name}; catalog has no pinned SHA-256")
                    if (target.exists() && !target.delete()) error("Could not replace the previous file")
                    if (!temp.renameTo(target)) error("Could not finalize downloaded file")
                    if (module.id == "phi-ai-v3-enemy-yolo") {
                        getSharedPreferences("models", MODE_PRIVATE).edit()
                            .putString("selected_yolo_tflite", target.absolutePath)
                            .putString("selected_name", target.name)
                            .putString("selected_detector", "yolo")
                            .apply()
                    } else if (module.format == "tflite") {
                        getSharedPreferences("models", MODE_PRIVATE).edit()
                            .putString("selected_name", target.name)
                            .putString("selected_tflite", target.absolutePath)
                            .putString("selected_detector", "pose")
                            .apply()
                    }
                    DebugLog.info("MODULE INSTALLED: ${module.name} path=${target.absolutePath} bytes=${target.length()}")
                    runOnUiThread {
                        busyIds.remove(module.id)
                        downloadProgress.remove(module.id)
                        progressViews.remove(module.id)
                        renderList()
                        sendBroadcast(Intent(DetectionService.ACTION_REFRESH_OVERLAY).setPackage(packageName))
                        android.widget.Toast.makeText(this, "${module.name} installed and verified; applying to active detection", android.widget.Toast.LENGTH_LONG).show()
                    }
                } finally { connection.disconnect() }
            } catch (e: Exception) {
                DebugLog.error("MODULE DOWNLOAD_OR_INSTALL_FAILED: ${module.name}; temporary file removed", e)
                temp?.delete()
                runOnUiThread {
                    busyIds.remove(module.id)
                    downloadProgress.remove(module.id)
                    progressViews.remove(module.id)
                    renderList()
                    AlertDialog.Builder(this).setTitle("Download failed")
                        .setMessage(e.message ?: e.javaClass.simpleName)
                        .setPositiveButton("OK", null).show()
                }
            }
        }.start()
    }

    private fun activate(file: File) {
        DebugLog.info("MODULE ACTIVATE_REQUEST: ${file.name} bytes=${file.length()} path=${file.absolutePath}")
        getSharedPreferences("models", MODE_PRIVATE).edit()
            .putString("selected_name", file.name)
            .putString("selected_tflite", file.absolutePath)
            .putString("selected_detector", "pose")
            .apply()
        DebugLog.info("MODULE SELECTED_LOCAL_POSE: name=${file.name} path=${file.absolutePath} exists=${file.isFile} bytes=${file.length()}")
        sendBroadcast(Intent(DetectionService.ACTION_REFRESH_OVERLAY).setPackage(packageName))
        android.widget.Toast.makeText(this, "Selected local pose model: ${file.name}. Applying it now.", android.widget.Toast.LENGTH_LONG).show()
    }

    private fun activateYolo(file: File) {
        getSharedPreferences("models", MODE_PRIVATE).edit()
            .putString("selected_yolo_tflite", file.absolutePath)
            .putString("selected_name", file.name)
            .putString("selected_detector", "yolo")
            .apply()
        DebugLog.info("MODULE SELECTED_LOCAL_YOLO: name=${file.name} path=${file.absolutePath} exists=${file.isFile} bytes=${file.length()}")
        sendBroadcast(Intent(DetectionService.ACTION_REFRESH_OVERLAY).setPackage(packageName))
        android.widget.Toast.makeText(this, "Selected local ${if (file.extension.equals("onnx", true)) "ONNX YOLO" else "YOLO TFLite"} model: ${file.name}. Applying it now.", android.widget.Toast.LENGTH_LONG).show()
    }

    private fun confirmDelete(file: File) {
        AlertDialog.Builder(this)
            .setTitle("Delete module?")
            .setMessage("Delete ${file.name} from this phone? This cannot be undone.")
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("DELETE") { _, _ ->
                val prefs = getSharedPreferences("models", MODE_PRIVATE)
                val bundleModelPath = if (file.isDirectory && File(file, "module.json").isFile) {
                    try {
                        File(file, org.json.JSONObject(File(file, "module.json").readText()).optString("model_file")).absolutePath
                    } catch (_: Exception) { file.absolutePath }
                } else file.absolutePath
                if (prefs.getString("selected_tflite", null) == bundleModelPath) {
                    prefs.edit().remove("selected_tflite").remove("selected_name").apply()
                }
                if (prefs.getString("selected_yolo_tflite", null) == bundleModelPath) {
                    prefs.edit().remove("selected_yolo_tflite").remove("selected_name").apply()
                }
                if (prefs.getString("selected_generic_model_path", null) == bundleModelPath) {
                    prefs.edit().remove("selected_generic_model_path").remove("selected_generic_model_name").apply()
                }
                if (prefs.getString("pending_conversion_path", null) == bundleModelPath ||
                    prefs.getString("pending_conversion_path", null) == file.absolutePath) {
                    prefs.edit().remove("pending_conversion_path").remove("pending_conversion_name").apply()
                }
                val deleted = if (file.isDirectory) file.deleteRecursively() else file.delete()
                if (deleted) {
                    android.widget.Toast.makeText(this, "Module deleted", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    android.widget.Toast.makeText(this, "Could not delete module", android.widget.Toast.LENGTH_LONG).show()
                }
                renderList()
            }.show()
    }

    private fun installedFiles(): List<File> =
        File(filesDir, "models").listFiles()?.filter {
            (it.isFile && !it.name.endsWith(".download") && !it.name.endsWith(".importing")) ||
                (it.isDirectory && File(it, "module.json").isFile)
        }?.sortedBy { it.name.lowercase(Locale.ROOT) } ?: emptyList()

    private fun folderSize(directory: File): Long =
        directory.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun displayName(uri: Uri): String {
        var result = "module.zip"
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) result = cursor.getString(0) ?: result
        }
        return result
    }

    private fun chooseModuleBundle() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/zip"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
        }
        startActivityForResult(intent, 904)
    }

    private fun chooseModelFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "application/onnx", "application/octet-stream", "application/x-pytorch",
                "application/vnd.tensorflow.lite", "application/zip"
            ))
        }
        startActivityForResult(intent, 905)
    }

    private fun importDownloadedModel(uri: Uri) {
        val originalName = displayName(uri)
        val extension = originalName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        require(extension in setOf("onnx", "ort", "pt", "pth", "tflite", "task", "zip")) {
            "Unsupported file .$extension. Choose an ONNX (.onnx), ORT, TFLite, PyTorch, MediaPipe, or ZIP model."
        }
        val dir = File(filesDir, "models").apply { if (!exists() && !mkdirs()) error("Cannot create model storage") }
        val safeBase = originalName.substringBeforeLast('.', originalName)
            .replace(Regex("[^A-Za-z0-9._-]"), "_").take(90).ifBlank { "downloaded_model" }
        val target = File(dir, "$safeBase.$extension")
        val temp = File(dir, "$safeBase.$extension.importing")
        try {
            contentResolver.openInputStream(uri)?.use { input ->
                temp.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= 500L * 1024L * 1024L) { "Model exceeds the 500 MB import limit." }
                        output.write(buffer, 0, n)
                    }
                    require(total > 0L) { "The selected model file is empty." }
                }
            } ?: error("Could not open the selected download.")
            if (target.exists() && !target.delete()) error("Could not replace existing model file.")
            if (!temp.renameTo(target)) error("Could not finish installing the model file.")
        } catch (e: Exception) {
            temp.delete()
            throw e
        }
        val prefs = getSharedPreferences("models", MODE_PRIVATE)
        prefs.edit()
            .putString("last_imported_module", target.name)
            .putString("pending_conversion_path", target.absolutePath)
            .putString("pending_conversion_name", target.name)
            .apply()
        DebugLog.info("MODULE_FILE_IMPORTED: name=${target.name} extension=$extension bytes=${target.length()} sha256=${sha256(target)}")
        renderList()
        android.widget.Toast.makeText(this, "${target.name} imported. Open Installed, inspect its tensors, then select it if its ONNX output is compatible.", android.widget.Toast.LENGTH_LONG).show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        if (requestCode == 905) {
            try {
                importDownloadedModel(data.data!!)
            } catch (e: Exception) {
                DebugLog.error("MODULE_FILE_IMPORT_FAILED", e)
                AlertDialog.Builder(this).setTitle("Model import failed")
                    .setMessage(e.message ?: e.javaClass.simpleName).setPositiveButton("OK", null).show()
            }
            return
        }
        if (requestCode != 904) return
        try {
            val imported = ModelBundleImporter.import(this, data.data!!, displayName(data.data!!))
            val name = imported.manifest.optString("name", imported.directory.name)
            DebugLog.info("MODULE BUNDLE_IMPORTED: name=$name adapter=${imported.adapter} model=${imported.modelFile.absolutePath} exists=${imported.modelFile.isFile} bytes=${imported.modelFile.length()}")
            val prefs = getSharedPreferences("models", MODE_PRIVATE).edit()
            when (imported.adapter) {
                "movenet_tflite" -> prefs.putString("selected_name", name).putString("selected_tflite", imported.modelFile.absolutePath).putString("selected_detector", "pose")
                "yolo_tflite" -> prefs.putString("selected_name", name).putString("selected_yolo_tflite", imported.modelFile.absolutePath).putString("selected_detector", "yolo")
                else -> prefs.putString("last_imported_module", name)
                    .putString("pending_conversion_path", imported.modelFile.absolutePath)
                    .putString("pending_conversion_name", name)
            }
            prefs.apply()
            sendBroadcast(Intent(DetectionService.ACTION_REFRESH_OVERLAY).setPackage(packageName))
            renderList()
            android.widget.Toast.makeText(this, if (imported.adapter == "none") "$name installed; runtime adapter required." else "$name imported; checking its Android adapter.", android.widget.Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            DebugLog.error("MODULE BUNDLE_IMPORT_FAILED", e)
            AlertDialog.Builder(this).setTitle("Module import failed").setMessage(e.message ?: e.javaClass.simpleName).setPositiveButton("OK", null).show()
        }
    }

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
        setOnTouchListener { view, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> view.animate()
                    .scaleX(.985f).scaleY(.985f).setDuration(85L).start()
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> view.animate()
                    .scaleX(1f).scaleY(1f).setDuration(135L)
                    .setInterpolator(DecelerateInterpolator()).start()
            }
            false
        }
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        gravity = Gravity.CENTER
        includeFontPadding = false
        setPadding(dp(7), dp(4), dp(7), dp(4))
        setOnClickListener { click() }
    }

    private fun rounded(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(13).toFloat()
        setStroke(dp(1), Color.rgb(55, 55, 55))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
