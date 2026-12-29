package com.arknightslive.android.model

import android.content.Context
import android.content.SharedPreferences

class AppPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("arknights_live_prefs", Context.MODE_PRIVATE)

    var simSeeds: Int
        get() = prefs.getInt(KEY_SIM_SEEDS, 10)
        set(value) = prefs.edit().putInt(KEY_SIM_SEEDS, value.coerceIn(4, 30)).apply()

    var openingDurationSec: Int
        get() = prefs.getInt(KEY_OPENING_SEC, 5)
        set(value) = prefs.edit().putInt(KEY_OPENING_SEC, value.coerceIn(2, 15)).apply()

    var panelOpacity: Float
        get() = prefs.getFloat(KEY_PANEL_OPACITY, 0.82f)
        set(value) = prefs.edit().putFloat(KEY_PANEL_OPACITY, value.coerceIn(0.35f, 1.0f)).apply()

    var pathsEnabled: Boolean
        get() = prefs.getBoolean(KEY_PATHS_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_PATHS_ENABLED, value).apply()

    var panelX: Int
        get() = prefs.getInt(KEY_PANEL_X, 24)
        set(value) = prefs.edit().putInt(KEY_PANEL_X, value).apply()

    var panelY: Int
        get() = prefs.getInt(KEY_PANEL_Y, 90)
        set(value) = prefs.edit().putInt(KEY_PANEL_Y, value).apply()

    var ballX: Int
        get() = prefs.getInt(KEY_BALL_X, -1)
        set(value) = prefs.edit().putInt(KEY_BALL_X, value).apply()

    var ballY: Int
        get() = prefs.getInt(KEY_BALL_Y, 260)
        set(value) = prefs.edit().putInt(KEY_BALL_Y, value).apply()

    companion object {
        private const val KEY_SIM_SEEDS = "sim_seeds"
        private const val KEY_OPENING_SEC = "opening_sec"
        private const val KEY_PANEL_OPACITY = "panel_opacity"
        private const val KEY_PATHS_ENABLED = "paths_enabled"
        private const val KEY_PANEL_X = "panel_x"
        private const val KEY_PANEL_Y = "panel_y"
        private const val KEY_BALL_X = "ball_x"
        private const val KEY_BALL_Y = "ball_y"
    }
}
