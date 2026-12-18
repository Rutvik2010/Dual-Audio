package app.dualaudio.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Stores user preferences like Wired sync delay (ms), volume percentages, and mirror routing mode.
 * Also remembers the last local-file session so playback can be resumed if Android restarts the
 * foreground service (for example after aggressive battery management kills the process).
 */
object SettingsPreferences {
    private const val PREFS_NAME = "dualaudio_preferences"
    // Written only by the :audio process. SharedPreferences is not multi-process safe: sharing one file
    // made the service overwrite delay/volume changes saved by the UI process.
    private const val SESSION_PREFS_NAME = "dualaudio_session"
    private const val KEY_WIRED_DELAY_MS = "key_wired_delay_ms"
    private const val KEY_WIRED_VOLUME_PERCENT = "key_wired_volume_percent"
    private const val KEY_MIRROR_ROUTE = "key_mirror_route"
    private const val KEY_LAST_FILE_URI = "key_last_file_uri"
    private const val KEY_LAST_FILE_NAME = "key_last_file_name"
    private const val KEY_LAST_FILE_ROUTE = "key_last_file_route"
    private const val KEY_LAST_FILE_POS_MS = "key_last_file_pos_ms"
    private const val KEY_LAST_BRIDGE_URL = "key_last_bridge_url"
    private const val KEY_ROUTE_OVERRIDE = "key_route_override"
    private const val KEY_CONFIRMED_DUAL_BT = "key_confirmed_dual_bt"
    private const val KEY_ONBOARDING_DONE = "key_onboarding_done"
    private const val KEY_PERMISSIONS_PROMPTED = "key_permissions_prompted"
    private const val KEY_DEVICE_DELAY_PREFIX = "key_device_delay_"

    // Neutral default delay so every user starts aligned and can adjust for their hardware
    const val DEFAULT_WIRED_DELAY_MS = 0
    const val DEFAULT_WIRED_VOLUME_PERCENT = 100

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun getSessionPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(SESSION_PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun getWiredDelayMs(context: Context): Int {
        return getPrefs(context).getInt(KEY_WIRED_DELAY_MS, DEFAULT_WIRED_DELAY_MS)
    }

    fun setWiredDelayMs(context: Context, delayMs: Int) {
        getPrefs(context).edit().putInt(KEY_WIRED_DELAY_MS, delayMs.coerceIn(-300, 500)).apply()
    }

    fun getWiredVolumePercent(context: Context): Int {
        return getPrefs(context).getInt(KEY_WIRED_VOLUME_PERCENT, DEFAULT_WIRED_VOLUME_PERCENT)
    }

    fun setWiredVolumePercent(context: Context, percent: Int) {
        getPrefs(context).edit().putInt(KEY_WIRED_VOLUME_PERCENT, percent.coerceIn(0, 150)).apply()
    }

    fun getMirrorRoute(context: Context): MirrorRoute {
        val name = getPrefs(context).getString(KEY_MIRROR_ROUTE, MirrorRoute.BLUETOOTH_ONLY.name)
        return try {
            MirrorRoute.valueOf(name ?: MirrorRoute.BLUETOOTH_ONLY.name)
        } catch (_: Exception) {
            MirrorRoute.BLUETOOTH_ONLY
        }
    }

    fun setMirrorRoute(context: Context, route: MirrorRoute) {
        getPrefs(context).edit().putString(KEY_MIRROR_ROUTE, route.name).apply()
    }

    /** Remembers the local file and output route so they can be resumed after a process kill. */
    fun saveLastLocalFile(context: Context, uri: String, fileName: String, route: MirrorRoute) {
        getSessionPrefs(context).edit()
            .putString(KEY_LAST_FILE_URI, uri)
            .putString(KEY_LAST_FILE_NAME, fileName)
            .putString(KEY_LAST_FILE_ROUTE, route.name)
            .putLong(KEY_LAST_FILE_POS_MS, 0L)
            .apply()
    }

    fun saveLastLocalPositionMs(context: Context, positionMs: Long) {
        getSessionPrefs(context).edit().putLong(KEY_LAST_FILE_POS_MS, positionMs.coerceAtLeast(0L)).apply()
    }

    fun getLastLocalPositionMs(context: Context): Long {
        return getSessionPrefs(context).getLong(KEY_LAST_FILE_POS_MS, 0L).coerceAtLeast(0L)
    }

    /** Returns (uri, fileName, route) for the last local-file session, or null when nothing was playing. */
    fun getLastLocalFile(context: Context): Triple<String, String, MirrorRoute>? {
        val prefs = getSessionPrefs(context)
        val uri = prefs.getString(KEY_LAST_FILE_URI, null) ?: return null
        val name = prefs.getString(KEY_LAST_FILE_NAME, null) ?: "Audio File"
        val routeName = prefs.getString(KEY_LAST_FILE_ROUTE, MirrorRoute.BOTH_OUTPUTS.name)
        val route = try {
            MirrorRoute.valueOf(routeName ?: MirrorRoute.BOTH_OUTPUTS.name)
        } catch (_: Exception) {
            MirrorRoute.BOTH_OUTPUTS
        }
        return Triple(uri, name, route)
    }

    fun clearLastLocalFile(context: Context) {
        getSessionPrefs(context).edit()
            .remove(KEY_LAST_FILE_URI)
            .remove(KEY_LAST_FILE_NAME)
            .remove(KEY_LAST_FILE_ROUTE)
            .remove(KEY_LAST_FILE_POS_MS)
            .apply()
    }

    fun getLastBridgeUrl(context: Context): String {
        return getPrefs(context).getString(KEY_LAST_BRIDGE_URL, "") ?: ""
    }

    fun setLastBridgeUrl(context: Context, url: String) {
        getPrefs(context).edit().putString(KEY_LAST_BRIDGE_URL, url.trim()).apply()
    }

    /** The route picked by hand in Settings, or null to choose automatically. */
    fun getRouteOverride(context: Context): MirrorRoute? {
        val name = getPrefs(context).getString(KEY_ROUTE_OVERRIDE, null)
        return MirrorRoute.entries.firstOrNull { it.name == name }
    }

    fun setRouteOverride(context: Context, route: MirrorRoute?) {
        getPrefs(context).edit().putString(KEY_ROUTE_OVERRIDE, route?.name).apply()
    }

    fun isConfirmedDualBt(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_CONFIRMED_DUAL_BT, false)
    }

    fun setConfirmedDualBt(context: Context, confirmed: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_CONFIRMED_DUAL_BT, confirmed).apply()
    }

    fun isOnboardingDone(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_ONBOARDING_DONE, false)
    }

    fun setOnboardingDone(context: Context, done: Boolean = true) {
        getPrefs(context).edit().putBoolean(KEY_ONBOARDING_DONE, done).apply()
    }

    fun hasPromptedPermissions(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_PERMISSIONS_PROMPTED, false)
    }

    fun setPromptedPermissions(context: Context, prompted: Boolean = true) {
        getPrefs(context).edit().putBoolean(KEY_PERMISSIONS_PROMPTED, prompted).apply()
    }

    private fun deviceDelayKey(deviceName: String): String? {
        val cleaned = deviceName.trim()
        if (cleaned.isEmpty() || cleaned == "Default Audio Device") return null
        val slug = cleaned.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(64)
        return if (slug.isEmpty()) null else "$KEY_DEVICE_DELAY_PREFIX$slug"
    }

    fun getDelayForDevice(context: Context, deviceName: String): Int? {
        val key = deviceDelayKey(deviceName) ?: return null
        val prefs = getPrefs(context)
        return if (prefs.contains(key)) {
            prefs.getInt(key, DEFAULT_WIRED_DELAY_MS).coerceIn(-300, 500)
        } else {
            null
        }
    }

    fun setDelayForDevice(context: Context, deviceName: String, delayMs: Int) {
        val key = deviceDelayKey(deviceName) ?: return
        getPrefs(context).edit().putInt(key, delayMs.coerceIn(-300, 500)).apply()
    }
}
