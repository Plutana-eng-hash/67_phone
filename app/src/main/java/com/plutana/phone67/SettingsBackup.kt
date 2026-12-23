package com.plutana.phone67

import android.content.Context
import android.net.Uri
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Portable backup of user-facing settings. The user chooses a document with
 * Android's Storage Access Framework; no broad storage permission is needed.
 */
object SettingsBackup {
    private const val PREFS = "screen_points"
    private const val META_PREFS = "settings_backup_meta"
    private const val URI_KEY = "backup_document_uri"
    private const val TIMESTAMP_KEY = "settings_backup_timestamp"
    private val transientKeys = setOf("move_x", "move_y", "move_valid")
    private val io = Executors.newSingleThreadExecutor()

    fun initialize(context: Context): Boolean {
        val restored = restoreIfNewer(context)
        clearTransientTracking(context)
        return restored
    }

    fun onSettingsChanged(context: Context, key: String?) {
        if (key == null || key in transientKeys || key == TIMESTAMP_KEY) return
        // Android decides when to perform the cloud/device backup; this requests an update.
        if (Build.VERSION.SDK_INT >= 23) {
            runCatching { android.app.backup.BackupManager(context).dataChanged() }
        }
        val app = context.applicationContext
        if (backupUri(app) != null) io.execute { save(app) }
    }

    fun attachBackupUri(context: Context, uri: Uri, flags: Int): Boolean {
        return try {
            val access = flags and (android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            context.contentResolver.takePersistableUriPermission(uri, access)
            context.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE).edit()
                .putString(URI_KEY, uri.toString()).apply()
            save(context)
        } catch (_: Exception) {
            false
        }
    }

    fun restoreFromUri(context: Context, uri: Uri, flags: Int): Boolean {
        return try {
            val access = flags and (android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            context.contentResolver.takePersistableUriPermission(uri, access)
            context.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE).edit()
                .putString(URI_KEY, uri.toString()).apply()
            applyDocument(context, uri, force = true)
        } catch (_: Exception) {
            false
        }
    }

    fun save(context: Context): Boolean {
        val uri = backupUri(context) ?: return false
        return try {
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
            context.contentResolver.openOutputStream(uri, "rwt")?.bufferedWriter(Charsets.UTF_8)?.use {
                it.write(root.toString(2))
            } ?: return false
            true
        } catch (_: Exception) {
            false
        }
    }

    fun restoreIfNewer(context: Context): Boolean {
        val uri = backupUri(context) ?: return false
        return applyDocument(context, uri, force = false)
    }

    private fun applyDocument(context: Context, uri: Uri, force: Boolean): Boolean {
        return try {
            val raw = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: return false
            val root = JSONObject(raw)
            if (root.optString("format") != "67_phone-settings" || root.optInt("version") != 1) return false
            val timestamp = root.optLong("updatedAt", 0L)
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!force && timestamp <= prefs.getLong(TIMESTAMP_KEY, 0L)) return false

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

    private fun backupUri(context: Context): Uri? {
        val raw = context.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE).getString(URI_KEY, null)
            ?: return null
        return runCatching { Uri.parse(raw) }.getOrNull()
    }

    private fun clearTransientTracking(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove("move_x").remove("move_y").putBoolean("move_valid", false).apply()
    }
}
