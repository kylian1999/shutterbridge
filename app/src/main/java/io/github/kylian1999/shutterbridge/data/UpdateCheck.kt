package io.github.kylian1999.shutterbridge.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** A release on GitHub that is newer than the installed app. */
data class NewRelease(val version: String, val notes: String, val apkUrl: String, val pageUrl: String)

/**
 * Asks GitHub for the latest release of ShutterBuddy, only while the app is open: at most once a
 * day by itself, or when asked from Settings. Sends nothing but a plain request for the release.
 */
object UpdateCheck {
    private const val TAG = "ShutterBuddy"
    private const val API = "https://api.github.com/repos/kylian1999/shutterbuddy/releases/latest"
    private const val DAY = 24 * 60 * 60 * 1000L

    private val _available = MutableStateFlow<NewRelease?>(null)
    /** A newer release the user has not skipped yet; null when up to date or not checked. */
    val available: StateFlow<NewRelease?> = _available

    sealed interface Result {
        data class Newer(val release: NewRelease) : Result
        data object UpToDate : Result
        data class Failed(val message: String) : Result
    }

    /** The daily check when the app opens; quiet when it fails. */
    suspend fun checkIfDue(context: Context) {
        val prefs = prefs(context)
        if (System.currentTimeMillis() - prefs.getLong("lastCheck", 0) < DAY) {
            // Still show a newer version found earlier today, unless it was skipped.
            prefs.getString("found", null)?.let { restore(it) }?.takeIf { !skipped(context, it.version) && isNewer(it.version, installed(context)) }
                ?.let { _available.value = it }
            return
        }
        val r = check(context)
        if (r is Result.Newer && !skipped(context, r.release.version)) _available.value = r.release
    }

    /** Asks GitHub now. */
    suspend fun check(context: Context): Result = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL(API).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "ShutterBuddy")
            }
            try {
                if (conn.responseCode != 200) throw java.io.IOException("HTTP ${conn.responseCode}")
                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val release = parse(json) ?: throw java.io.IOException("no APK in the release")
                prefs(context).edit().putLong("lastCheck", System.currentTimeMillis()).putString("found", store(release)).apply()
                Log.i(TAG, "Update check: latest ${release.version}, installed ${installed(context)}")
                if (isNewer(release.version, installed(context))) Result.Newer(release) else Result.UpToDate
            } finally {
                conn.disconnect()
            }
        }.getOrElse { e ->
            Log.w(TAG, "Update check failed: ${e.message}")
            Result.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    /** "Later": hide until the next time the app opens. */
    fun dismiss() { _available.value = null }

    /** "Skip this version": no more reminders for it. */
    fun skip(context: Context, version: String) {
        prefs(context).edit().putString("skipped", version).apply()
        _available.value = null
    }

    fun parse(json: JSONObject): NewRelease? {
        val tag = json.optString("tag_name").removePrefix("v").ifBlank { return null }
        val assets = json.optJSONArray("assets") ?: return null
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
            .firstOrNull { it.optString("name").endsWith(".apk") }?.optString("browser_download_url") ?: return null
        return NewRelease(tag, json.optString("body"), apk, json.optString("html_url"))
    }

    /** True if [candidate] (like "0.5.0") is a later version than [current] (like "0.4.0"). */
    fun isNewer(candidate: String, current: String): Boolean {
        fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val a = parts(candidate); val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun installed(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "0"

    private fun skipped(context: Context, version: String) = prefs(context).getString("skipped", null) == version

    private fun prefs(context: Context) = context.getSharedPreferences("updates", Context.MODE_PRIVATE)

    private fun store(r: NewRelease) = JSONObject().put("v", r.version).put("n", r.notes).put("a", r.apkUrl).put("p", r.pageUrl).toString()
    private fun restore(s: String) = runCatching {
        val j = JSONObject(s); NewRelease(j.getString("v"), j.getString("n"), j.getString("a"), j.getString("p"))
    }.getOrNull()
}
