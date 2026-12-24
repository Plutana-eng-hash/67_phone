package com.plutana.phone67

import android.content.Context
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Persistent local diagnostic log. It never records screen pixels or screen text. */
object DebugLog {
    private const val TAG = "67_phone"
    private const val FILE_NAME = "diagnostics.log"
    private const val MAX_BYTES = 192 * 1024
    private val lock = Any()
    @Volatile private var appContext: Context? = null

    fun install(context: Context) {
        appContext = context.applicationContext
        record("INFO", "Diagnostics initialized; Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous !is LoggingExceptionHandler) Thread.setDefaultUncaughtExceptionHandler(LoggingExceptionHandler(previous))
    }

    fun info(message: String) = record("INFO", message)
    fun warn(message: String) = record("WARN", message)
    fun error(message: String, error: Throwable? = null) {
        val stack = error?.let {
            val writer = StringWriter()
            it.printStackTrace(PrintWriter(writer))
            writer.toString()
        }.orEmpty()
        record("ERROR", if (stack.isBlank()) message else "$message\n$stack")
    }

    fun read(): String = synchronized(lock) {
        val file = logFile() ?: return@synchronized "Diagnostics are not initialized yet."
        if (!file.exists()) "No diagnostic entries yet." else runCatching { file.readText() }.getOrElse { "Could not read diagnostic log: ${it.message}" }
    }

    fun readErrors(): String {
        val lines = read().lines()
        val report = ArrayList<String>()
        val diagnosticInfo = Regex("(?i)(mouse|aim|button|rmb|overlay|capture|permission|move|target|detection|accessibility|module|model|tflite|yolo|movenet|interpreter|tensor|inference|backend|adapter|bundle|download|validation|frame|pipeline)")
        var includeContinuation = false
        for (line in lines) {
            if (line.matches(Regex("^\\[\\d{2}:\\d{2}:\\d{2}\\.\\d{3}\\].*"))) {
                val isProblem = line.contains(": WARN:") || line.contains(": ERROR:")
                val isRelevantInfo = line.contains(": INFO:") && diagnosticInfo.containsMatchIn(line)
                includeContinuation = isProblem
                if (isProblem || isRelevantInfo) report.add(line)
            } else if (includeContinuation && line.isNotBlank()) {
                report.add(line)
            }
        }
        if (report.isEmpty()) return "No warnings, errors, or recorded input events yet. Reproduce the issue, then tap REFRESH ERRORS."
        return "67_PHONE DIAGNOSTICS (warnings/errors + relevant input events)\n" +
            report.joinToString("\n").takeLast(18000)
    }

    fun clear() = synchronized(lock) { logFile()?.delete() }

    private fun record(level: String, message: String) {
        Log.println(if (level == "ERROR") Log.ERROR else if (level == "WARN") Log.WARN else Log.INFO, TAG, message)
        synchronized(lock) {
            val file = logFile() ?: return
            runCatching {
                file.parentFile?.mkdirs()
                file.appendText("[${SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())}] $level: $message\n")
                if (file.length() > MAX_BYTES) file.writeText(file.readText().takeLast(MAX_BYTES / 2))
            }
        }
    }

    private fun logFile(): File? = appContext?.filesDir?.let { File(it, FILE_NAME) }

    private class LoggingExceptionHandler(private val previous: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, error: Throwable) {
            this@DebugLog.error("FATAL uncaught exception on thread ${thread.name}", error)
            previous?.uncaughtException(thread, error)
        }
    }
}
