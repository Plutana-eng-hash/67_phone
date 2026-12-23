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
        // Restore a newer portable settings file before any activity builds its UI.
        val restored = SettingsBackup.initialize(this)
        getSharedPreferences("screen_points", MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(settingsListener)
        DebugLog.info(if (restored) "Portable layout/settings restored from Downloads" else "Settings backup checked; current layout retained")
    }
}
