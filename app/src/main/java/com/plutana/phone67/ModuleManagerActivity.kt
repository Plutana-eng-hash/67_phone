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
    private lateinit var browseTab: Button
    private lateinit var installedTab: Button
    private lateinit var summary: TextView
    private lateinit var sourcePicker: Spinner
    private var selectedSource = "Built-in catalog"
    private var selectedTab = "browse"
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
            setPadding(dp(18), dp(18), dp(18), dp(18))
            setBackgroundColor(Color.rgb(9, 9, 9))
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val title = TextView(this).apply {
            text = "Module library"
            textSize = 25f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(action("DONE", false) { finish() }, LinearLayout.LayoutParams(-2, dp(42)))
        root.addView(header)
        root.addView(label("Browse verified model downloads or manage files already stored on this phone. Choose an external model source to search its live catalog."), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })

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
        root.addView(sourcePicker, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(12) })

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
        root.addView(search, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(10) })
        root.addView(action("SEARCH SELECTED WEBSITE", true) { openSelectedSource() },
            LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(8) })
        root.addView(label("External sites open in your browser. Their model files are not automatically treated as compatible; import a file and use it only when its runtime contract is supported."),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })

        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12), 0, dp(10)) }
        browseTab = action("DISCOVER", true) { selectTab("browse") }
        installedTab = action("INSTALLED", false) { selectTab("installed") }
        tabs.addView(browseTab, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(5) })
        tabs.addView(installedTab, LinearLayout.LayoutParams(0, dp(44), 1f).apply { leftMargin = dp(5) })
        root.addView(tabs)
        summary = label("")
        root.addView(summary, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })

        val scroll = ScrollView(this).apply { isFillViewport = false; clipToPadding = false }
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        renderList()
    }

    private fun updateSourceHint() {
        if (!::search.isInitialized) return
        search.hint = when (selectedSource) {
            "Hugging Face" -> "Search Hugging Face models (e.g. keypoint, pose, YOLO)"
            "MossyModels" -> "Search MossyModels in its website"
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

    private fun openExternal(target: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(target)))
        } catch (e: Exception) {
            AlertDialog.Builder(this).setMessage("No browser is available to open this model source.").setPositiveButton("OK", null).show()
        }
    }

    private fun selectTab(tab: String) {
        selectedTab = tab
        browseTab.alpha = if (tab == "browse") 1f else .58f
        installedTab.alpha = if (tab == "installed") 1f else .58f
        renderList()
    }

    private fun renderList() {
        if (!::content.isInitialized) return
        content.removeAllViews()
        val query = if (::search.isInitialized) search.text.toString().trim().lowercase(Locale.ROOT) else ""
        if (selectedTab == "browse") {
            val installed = installedFiles().map { it.name }.toSet()
            val shown = modules.filter {
                query.isBlank() || listOf(it.name, it.category, it.description, it.format).any { value -> value.lowercase(Locale.ROOT).contains(query) }
            }
            summary.text = "${shown.size} catalog modules · ${installed.size} installed"
            if (shown.isEmpty()) emptyState("No modules match your search.")
            shown.forEach { module -> addModuleCard(module, installed.contains(fileName(module))) }
        } else {
            val files = installedFiles().filter { query.isBlank() || it.name.lowercase(Locale.ROOT).contains(query) }
            summary.text = "${files.size} installed file(s) · stored privately on this phone"
            if (files.isEmpty()) emptyState(if (query.isBlank()) "No downloaded modules yet. Open Discover to browse available models." else "No installed modules match your search.")
            files.forEach { file -> addInstalledCard(file) }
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
