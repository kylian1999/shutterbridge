package io.github.kylian1999.shutterbridge.ui

import android.content.Context
import android.provider.MediaStore
import io.github.kylian1999.shutterbridge.data.MediaLog
import io.github.kylian1999.shutterbridge.geo.TrackStore
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

const val TAB_HOME = 0
const val TAB_IMPORT = 1
const val TAB_REMOTE = 2
const val TAB_MAP = 3
const val TAB_LOCATION = 4
const val TAB_SETTINGS = 5

data class RecentMedia(val uri: String, val name: String, val mime: String)

data class Overview(
    val recent: List<RecentMedia> = emptyList(),
    val importedCount: Int = 0,
    val placedCount: Int = 0,
    val todayPoints: Int = 0,
    val todayMeters: Double = 0.0,
)

/** Gathers the numbers for the overview screen. Blocking: run off the main thread. */
fun loadOverview(context: Context, importedCount: Int): Overview {
    val dir = context.filesDir
    val today = dayKey(System.currentTimeMillis())
    val fixes = TrackStore.load(dir).fixes.filter { dayKey(it.time) == today }
    var meters = 0.0
    for (i in 1 until fixes.size) meters += distance(fixes[i - 1].lat, fixes[i - 1].lon, fixes[i].lat, fixes[i].lon)
    return Overview(
        recent = recentMedia(context),
        importedCount = importedCount,
        placedCount = MediaLog.load(dir).size,
        todayPoints = fixes.size,
        todayMeters = meters,
    )
}

/** The newest photos and videos the app imported. Without a media permission the app only sees its own files. */
private fun recentMedia(context: Context): List<RecentMedia> = runCatching {
    val out = ArrayList<RecentMedia>()
    val uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    context.contentResolver.query(
        uri,
        arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE),
        "(${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? OR ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?) AND " +
            "(${MediaStore.MediaColumns.MIME_TYPE} LIKE 'image/%' OR ${MediaStore.MediaColumns.MIME_TYPE} LIKE 'video/%')",
        arrayOf("DCIM/%", "Documents/% RAW%"),
        "${MediaStore.MediaColumns.DATE_ADDED} DESC",
    )?.use { c ->
        while (c.moveToNext() && out.size < 12) {
            out += RecentMedia(android.content.ContentUris.withAppendedId(uri, c.getLong(0)).toString(),
                c.getString(1) ?: "", c.getString(2) ?: "image/*")
        }
    }
    out
}.getOrDefault(emptyList())

private fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6_371_000.0
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
    return 2 * r * asin(sqrt(a))
}
