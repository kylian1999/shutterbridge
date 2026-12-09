package io.github.kylian1999.shutterbridge.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class AppSettings(
    val geotag: Boolean = true,
    /** How far a photo may be from the nearest route point, in minutes, and still get a location. */
    val maxGapMinutes: Int = 15,
    /** Correction for the camera clock: minutes to add to the camera's time. */
    val clockOffsetMinutes: Int = 0,
    val importRaw: Boolean = true,
    val hideImported: Boolean = false,
    val tracking: Boolean = false,
    /** The camera's Wi-Fi network, as shown on its "Send to Smartphone" screen. */
    val wifiSsid: String = "",
    val wifiPassword: String = "",
    /** Paired camera for the Bluetooth location link, and whether to send it the location. */
    val bleAddress: String = "",
    val bleName: String = "",
    val locationToCamera: Boolean = false,
    /** Start in the background when the paired camera turns on, stop when it turns off. */
    val autoStart: Boolean = true,
    /** Import new photos and videos by itself as soon as a camera is connected (USB or Wi-Fi). */
    val autoImport: Boolean = false,
    /** The look of the app: one of the theme keys in ui/Theme.kt. */
    val theme: String = "original",
    /** The accent color of the original theme, as an index into its color list. */
    val accent: Int = 0,
    /** Look on GitHub for a newer version when the app opens (at most once a day). */
    val updateCheck: Boolean = true,
)

class Settings(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    /** Shared by every instance, so a change made anywhere (service, widget) shows everywhere. */
    private val _state: MutableStateFlow<AppSettings> = synchronized(Settings) {
        shared ?: MutableStateFlow(load()).also { shared = it }
    }
    val state: StateFlow<AppSettings> = _state

    private fun load() = AppSettings(
        geotag = prefs.getBoolean("geotag", true),
        maxGapMinutes = prefs.getInt("maxGap", 15),
        clockOffsetMinutes = prefs.getInt("clockOffset", 0),
        importRaw = prefs.getBoolean("importRaw", true),
        hideImported = prefs.getBoolean("hideImported", false),
        tracking = prefs.getBoolean("tracking", false),
        wifiSsid = prefs.getString("wifiSsid", "")!!,
        wifiPassword = prefs.getString("wifiPassword", "")!!,
        bleAddress = prefs.getString("bleAddress", "")!!,
        bleName = prefs.getString("bleName", "")!!,
        locationToCamera = prefs.getBoolean("locationToCamera", false),
        autoStart = prefs.getBoolean("autoStart", true),
        // New key: the first version had it on for a test; everyone starts with it off.
        autoImport = prefs.getBoolean("autoImportOn", false),
        theme = prefs.getString("theme", "original")!!,
        accent = prefs.getInt("accent", 0),
        updateCheck = prefs.getBoolean("updateCheck", true),
    )

    fun update(change: (AppSettings) -> AppSettings) {
        val s = change(_state.value)
        prefs.edit()
            .putBoolean("geotag", s.geotag)
            .putInt("maxGap", s.maxGapMinutes)
            .putInt("clockOffset", s.clockOffsetMinutes)
            .putBoolean("importRaw", s.importRaw)
            .putBoolean("hideImported", s.hideImported)
            .putBoolean("tracking", s.tracking)
            .putString("wifiSsid", s.wifiSsid)
            .putString("wifiPassword", s.wifiPassword)
            .putString("bleAddress", s.bleAddress)
            .putString("bleName", s.bleName)
            .putBoolean("locationToCamera", s.locationToCamera)
            .putBoolean("autoStart", s.autoStart)
            .putBoolean("autoImportOn", s.autoImport)
            .putString("theme", s.theme)
            .putInt("accent", s.accent)
            .putBoolean("updateCheck", s.updateCheck)
            .apply()
        _state.value = s
        CameraStore.syncFromSettings(appContext, s)
    }

    private companion object {
        var shared: MutableStateFlow<AppSettings>? = null
    }
}

/** Remembers which camera files were imported, by name, size and date. */
class ImportedStore(context: Context) {
    private val prefs = context.getSharedPreferences("imported", Context.MODE_PRIVATE)
    private val _keys = MutableStateFlow(prefs.getStringSet("keys", emptySet())!!.toSet())
    val keys: StateFlow<Set<String>> = _keys

    @Synchronized
    fun add(key: String) {
        val next = _keys.value + key
        prefs.edit().putStringSet("keys", next).apply()
        _keys.value = next
    }

    @Synchronized
    fun clear() {
        prefs.edit().remove("keys").apply()
        _keys.value = emptySet()
    }
}
