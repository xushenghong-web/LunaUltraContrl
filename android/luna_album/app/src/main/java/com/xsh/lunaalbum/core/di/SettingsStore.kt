// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.di
import android.content.Context
import android.content.SharedPreferences

/**
 * FR-017 settings persistence: download path preset and default strategy.
 * Values are stable string keys; the UI maps them to labels.
 */
class SettingsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** One of [PATH_DCIM]/[PATH_MOVIES]/[PATH_DOWNLOAD]; FR-017 default DCIM. */
    var downloadPath: String
        get() = prefs.getString(KEY_PATH, PATH_DCIM) ?: PATH_DCIM
        set(value) = prefs.edit().putString(KEY_PATH, value).apply()

    /** One of [STRATEGY_RAW]/[STRATEGY_PROXY]; FR-009 default raw (R1.2). */
    var downloadStrategy: String
        get() = prefs.getString(KEY_STRATEGY, STRATEGY_RAW) ?: STRATEGY_RAW
        set(value) = prefs.edit().putString(KEY_STRATEGY, value).apply()

    companion object {
        const val PATH_DCIM = "dcim"
        const val PATH_MOVIES = "movies"
        const val PATH_DOWNLOAD = "download"
        const val STRATEGY_RAW = "raw"
        const val STRATEGY_PROXY = "proxy"
        private const val PREFS_NAME = "luna_album_settings"
        private const val KEY_PATH = "download_path"
        private const val KEY_STRATEGY = "download_strategy"
    }
}
