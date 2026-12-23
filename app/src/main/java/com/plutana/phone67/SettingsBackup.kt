package com.plutana.phone67

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Keeps only user-facing layout/settings in a portable shared Downloads file.
 * Runtime tracking coordinates and selected model file paths are deliberately excluded.
 */
object SettingsBackup {
    private const val PREFS = "screen_points"
    private const val FILE_NAME = "67_phone_settings.json"
    private const val RELATIVE_PATH = "Download/67_phone/"
    private const val TIMESTAMP_KEY = "settings_backup_timestamp"
    private val transientKeys = setOf("move_x", "move_y", "move_valid")
    private val io = Executors.newSingleThreadExecutor()

    fun initialize(context: Context): Boolean {
        val restored = restoreIfNewer(context)
        clearTransientTracking(context)
        if (Build.VERSION.SDK_INT >= 29 && findBackup(context) == null) {
            io.execute { save(context.applicationContext) }
        }
        return restored
    }

    fun onSettingsChanged(context: Context, key: String?) {
        if (key == null || key in transientKeys || key == TIMESTAMP_KEY) return
        if (Build.VERSION.SDK_INT >= 29) {
            val app = context.applicationContext
            io.execute { save(app) }
        }
    }

    fun save(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = maxOf(System.currentTimeMillis(), prefs.getLong(TIMESTAMP_KEY, 0L) + 1L)
        if (!prefs.edit().putLong(TIMESTAMP_KEY, now).commit()) return false

        val values = JSONObject()
        for ((key, value) in prefs.all) {
            if (key in transientKeys || key == TIMESTAMP_KEY) continue
            val entry = JSONObject()
            when (value) {
                is Boolean -> entry.put("type", "boolean").put("value", value)
                is Int -> entry.put("type", "int").put("value", value)
                is Long -> entry.put("type", "long").put("value", value)
                is Float -> entry.put("type", "float").put("value", value.toDouble())
                is String -> entry.put("type", "string").put("value", value)
                is Set<*> -> {
                    entry.put("type", "string_set")
                    val array = JSONArray()
                    value.filterIsInstance<String>().sorted().forEach { array.put(it) }
                    entry.put("value", array)
                }
                else -> continue
            }
            values.put(key, entry)
        }
        val root = JSONObject().put("format", "67_phone-settings").put("version", 1)
            .put("updatedAt", now).put("settings", values)

        val resolver = context.contentResolver
        var uri = findBackup(context)
        var created = false
        if (uri == null) {
            val metadata = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, FILE_NAME)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                put(MediaStore.MediaColumns.RELATIVE_PATH, RELATIVE_PATH)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, metadata) ?: return false
            created = true
        }
        return try {
            resolver.openOutputStream(uri, "rwt")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(root.toString(2)) }
                ?: throw IllegalStateException("Unable to open settings backup")
            if (created) {
                val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                resolver.update(uri, ready, null, null)
            }
            true
        } catch (_: Exception) {
            if (created) try { resolver.delete(uri, null, null) } catch (_: Exception) {}
            false
        }
    }

    fun restoreIfNewer(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        val uri = findBackup(context) ?: return false
        return try {
            val raw = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: return false
            val root = JSONObject(raw)
            if (root.optString("format") != "67_phone-settings" || root.optInt("version") != 1) return false
            val timestamp = root.optLong("updatedAt", 0L)
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (timestamp <= prefs.getLong(TIMESTAMP_KEY, 0L)) return false

            val settings = root.getJSONObject("settings")
            val editor = prefs.edit()
            val iterator = settings.keys()
            while (iterator.hasNext()) {
                val key = iterator.next()
                if (key in transientKeys || key == TIMESTAMP_KEY) continue
                val item = settings.optJSONObject(key) ?: continue
                val value = item.opt("value")
                when (item.optString("type")) {
                    "boolean" -> if (value is Boolean) editor.putBoolean(key, value)
                    "int" -> if (value is Number) editor.putInt(key, value.toInt())
                    "long" -> if (value is Number) editor.putLong(key, value.toLong())
                    "float" -> if (value is Number) editor.putFloat(key, value.toFloat())
                    "string" -> if (value is String) editor.putString(key, value)
                    "string_set" -> if (value is JSONArray) {
                        val set = linkedSetOf<String>()
                        for (i in 0 until value.length()) if (value.opt(i) is String) set.add(value.getString(i))
                        editor.putStringSet(key, set)
                    }
                }
            }
            editor.putLong(TIMESTAMP_KEY, timestamp)
                .remove("move_x").remove("move_y").putBoolean("move_valid", false)
                .commit()
        } catch (_: Exception) {
            false
        }
    }

    private fun clearTransientTracking(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove("move_x").remove("move_y").putBoolean("move_valid", false).apply()
    }

    private fun findBackup(context: Context): Uri? {
        if (Build.VERSION.SDK_INT < 29) return null
        val resolver = context.contentResolver
        val projection = arrayOf(MediaStore.MediaColumns._ID)
        val selection = "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?"
        return resolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            arrayOf(FILE_NAME, RELATIVE_PATH),
            "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
        )?.use { cursor ->
            if (cursor.moveToFirst()) Uri.withAppendedPath(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                cursor.getLong(0).toString()
            ) else null
        }
    }
}
