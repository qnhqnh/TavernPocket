package app.tavernpocket.client.data

import android.content.Context
import android.content.SharedPreferences

class TavernPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var serverUrl: String
        get() = prefs.getString(KEY_SERVER_URL, DEFAULT_SERVER_URL) ?: DEFAULT_SERVER_URL
        set(value) = prefs.edit().putString(KEY_SERVER_URL, normalizeUrl(value)).apply()

    var immersiveFullscreen: Boolean
        get() = prefs.getBoolean(KEY_IMMERSIVE, true)
        set(value) = prefs.edit().putBoolean(KEY_IMMERSIVE, value).apply()

    var avoidDisplayCutout: Boolean
        get() = prefs.getBoolean(KEY_AVOID_CUTOUT, true)
        set(value) = prefs.edit().putBoolean(KEY_AVOID_CUTOUT, value).apply()

    var focusHideTopBar: Boolean
        get() = prefs.getBoolean(KEY_FOCUS_HIDE_TOPBAR, false)
        set(value) = prefs.edit().putBoolean(KEY_FOCUS_HIDE_TOPBAR, value).apply()

    var viewportScalePercent: Int
        get() = prefs.getInt(KEY_VIEWPORT_SCALE, 100).coerceIn(70, 120)
        set(value) = prefs.edit().putInt(KEY_VIEWPORT_SCALE, value.coerceIn(70, 120)).apply()

    var textZoomPercent: Int
        get() = prefs.getInt(KEY_TEXT_ZOOM, 100).coerceIn(80, 130)
        set(value) = prefs.edit().putInt(KEY_TEXT_ZOOM, value.coerceIn(80, 130)).apply()

    var hfMirrorEnabled: Boolean
        get() = prefs.getBoolean(KEY_HF_MIRROR, false)
        set(value) = prefs.edit().putBoolean(KEY_HF_MIRROR, value).apply()

    var keepAliveEnabled: Boolean
        get() = prefs.getBoolean(KEY_KEEP_ALIVE, false)
        set(value) = prefs.edit().putBoolean(KEY_KEEP_ALIVE, value).apply()

    var keepScreenOn: Boolean
        get() = prefs.getBoolean(KEY_KEEP_SCREEN_ON, false)
        set(value) = prefs.edit().putBoolean(KEY_KEEP_SCREEN_ON, value).apply()

    var notifyOnComplete: Boolean
        get() = prefs.getBoolean(KEY_NOTIFY_ON_COMPLETE, true)
        set(value) = prefs.edit().putBoolean(KEY_NOTIFY_ON_COMPLETE, value).apply()

    var notifyPrivacyMode: Boolean
        get() = prefs.getBoolean(KEY_NOTIFY_PRIVACY, true)
        set(value) = prefs.edit().putBoolean(KEY_NOTIFY_PRIVACY, value).apply()

    var fabOnRight: Boolean
        get() = prefs.getBoolean(KEY_FAB_ON_RIGHT, true)
        set(value) = prefs.edit().putBoolean(KEY_FAB_ON_RIGHT, value).apply()

    var fabYFraction: Float
        get() = prefs.getFloat(KEY_FAB_Y_FRACTION, 0.42f).coerceIn(0.12f, 0.82f)
        set(value) = prefs.edit().putFloat(KEY_FAB_Y_FRACTION, value.coerceIn(0.12f, 0.82f)).apply()

    var showLeftNavCapsule: Boolean
        get() = prefs.getBoolean(KEY_SHOW_LEFT_NAV, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_LEFT_NAV, value).apply()

    var leftNavYFraction: Float
        get() = prefs.getFloat(KEY_LEFT_NAV_Y_FRACTION, 0.58f).coerceIn(0.12f, 0.82f)
        set(value) = prefs.edit().putFloat(KEY_LEFT_NAV_Y_FRACTION, value.coerceIn(0.12f, 0.82f)).apply()

    var swipeRerollMode: String
        get() = when (prefs.getString(KEY_SWIPE_REROLL_MODE, SWIPE_MODE_OFF)) {
            SWIPE_MODE_STRICT -> SWIPE_MODE_STRICT
            SWIPE_MODE_DEFAULT -> SWIPE_MODE_DEFAULT
            else -> SWIPE_MODE_OFF
        }
        set(value) = prefs.edit().putString(KEY_SWIPE_REROLL_MODE, value).apply()

    companion object {
        private const val PREFS_NAME = "tavern_pocket_prefs"
        const val DEFAULT_SERVER_URL = "http://127.0.0.1:8000"
        const val SWIPE_MODE_OFF = "off"
        const val SWIPE_MODE_STRICT = "strict"
        const val SWIPE_MODE_DEFAULT = "default"

        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_IMMERSIVE = "immersive_fullscreen"
        private const val KEY_AVOID_CUTOUT = "avoid_display_cutout"
        private const val KEY_FOCUS_HIDE_TOPBAR = "focus_hide_topbar"
        private const val KEY_VIEWPORT_SCALE = "viewport_scale_percent"
        private const val KEY_TEXT_ZOOM = "text_zoom_percent"
        private const val KEY_HF_MIRROR = "hf_mirror_enabled"
        private const val KEY_KEEP_ALIVE = "keep_alive_enabled"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_NOTIFY_ON_COMPLETE = "notify_on_complete"
        private const val KEY_NOTIFY_PRIVACY = "notify_privacy_mode"
        private const val KEY_FAB_ON_RIGHT = "fab_on_right"
        private const val KEY_FAB_Y_FRACTION = "fab_y_fraction"
        private const val KEY_SHOW_LEFT_NAV = "show_left_nav_capsule"
        private const val KEY_LEFT_NAV_Y_FRACTION = "left_nav_y_fraction"
        private const val KEY_SWIPE_REROLL_MODE = "swipe_reroll_mode"

        fun normalizeUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return DEFAULT_SERVER_URL
            return if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                trimmed
            } else {
                "http://$trimmed"
            }
        }
    }
}
