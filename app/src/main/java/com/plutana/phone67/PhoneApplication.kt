package com.plutana.phone67

import android.app.Application
import android.content.SharedPreferences

class PhoneApplication : Application() {
    private val settingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        SettingsBackup.onSettingsChanged(this, key)
    }

    override fun onCreate() {
        super.onCreate()
        DebugLog.install(this)
        DebugLog.info("APP_PROCESS_START package=$packageName manufacturer=${android.os.Build.MANUFACTURER} device=${android.os.Build.DEVICE} sdk=${android.os.Build.VERSION.SDK_INT}")
        // Diagnostics are initialized before settings restore, activities, permissions, and overlays.
        try {
            val restored = SettingsBackup.initialize(this)
            DebugLog.info(if (restored) "Portable layout/settings restored from Downloads" else "Settings backup checked; current layout retained")
        } catch (e: Exception) {
            DebugLog.error("STARTUP_SETTINGS_RESTORE_FAILED", e)
        }
        getSharedPreferences("screen_points", MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(settingsListener)
        DebugLog.info("APP_STARTUP_COMPLETE overlay=not_started capture=not_started")
    }
}
