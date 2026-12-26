package com.dstoneham.intercom.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** SharedPreferences-backed settings exposed as hot flows. */
class SettingsStore(context: Context) : IntercomSettings {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _pttMode = MutableStateFlow(prefs.getBoolean(KEY_PTT, false))
    private val _preferWifi = MutableStateFlow(prefs.getBoolean(KEY_WIFI, false))
    private val _debugOverlay = MutableStateFlow(prefs.getBoolean(KEY_DEBUG, false))

    override val pttMode: StateFlow<Boolean> = _pttMode.asStateFlow()
    override val preferWifi: StateFlow<Boolean> = _preferWifi.asStateFlow()
    override val debugOverlay: StateFlow<Boolean> = _debugOverlay.asStateFlow()

    override fun setPttMode(value: Boolean) {
        prefs.edit().putBoolean(KEY_PTT, value).apply()
        _pttMode.value = value
    }

    override fun setPreferWifi(value: Boolean) {
        prefs.edit().putBoolean(KEY_WIFI, value).apply()
        _preferWifi.value = value
    }

    override fun setDebugOverlay(value: Boolean) {
        prefs.edit().putBoolean(KEY_DEBUG, value).apply()
        _debugOverlay.value = value
    }

    private companion object {
        const val PREFS = "intercom_settings"
        const val KEY_PTT = "ptt_mode"
        const val KEY_WIFI = "prefer_wifi"
        const val KEY_DEBUG = "debug_overlay"
    }
}
