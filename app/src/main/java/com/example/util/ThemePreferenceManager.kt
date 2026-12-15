package com.example.util

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class BondlyThemeMode(val key: String, val label: String) {
    SYSTEM("system", "System Default"),
    DARK("dark", "Dark"),
    LIGHT("light", "Light");

    companion object {
        fun fromKey(key: String?): BondlyThemeMode {
            return entries.firstOrNull { it.key == key } ?: DARK
        }
    }
}

object ThemePreferenceManager {
    private const val PREFS_NAME = "bondly_ui_prefs"
    private const val KEY_THEME_MODE = "theme_mode"

    private val _themeMode = MutableStateFlow(BondlyThemeMode.DARK)
    val themeMode: StateFlow<BondlyThemeMode> = _themeMode.asStateFlow()

    fun initialize(context: Context) {
        try {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _themeMode.value = BondlyThemeMode.fromKey(prefs.getString(KEY_THEME_MODE, BondlyThemeMode.DARK.key))
        } catch (_: Exception) {
            _themeMode.value = BondlyThemeMode.DARK
        }
    }

    fun setThemeMode(context: Context, mode: BondlyThemeMode) {
        _themeMode.value = mode
        try {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString(KEY_THEME_MODE, mode.key).apply()
        } catch (_: Exception) {}
    }
}
