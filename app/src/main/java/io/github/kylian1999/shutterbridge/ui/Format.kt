package io.github.kylian1999.shutterbridge.ui

import io.github.kylian1999.shutterbridge.trp
import io.github.kylian1999.shutterbridge.tr
import io.github.kylian1999.shutterbridge.R
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs


fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(Locale.getDefault(), "%.1f GB", bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> String.format(Locale.getDefault(), "%.0f MB", bytes / (1L shl 20).toDouble())
    else -> String.format(Locale.getDefault(), "%.0f kB", bytes / 1024.0)
}

fun formatDuration(seconds: Long): String = when {
    seconds < 60 -> tr(R.string.dur_seconds, seconds.toInt())
    seconds < 3600 -> tr(R.string.dur_minutes, (seconds / 60).toInt())
    else -> tr(R.string.dur_hours_minutes, (seconds / 3600).toInt(), ((seconds % 3600) / 60).toInt())
}

fun formatOffset(minutes: Int): String {
    if (minutes == 0) return tr(R.string.dur_minutes, 0)
    val sign = if (minutes > 0) "+" else "−"
    val h = abs(minutes) / 60
    val m = abs(minutes) % 60
    return sign + when {
        h == 0 -> tr(R.string.dur_minutes, m)
        m == 0 -> tr(R.string.dur_hours, h)
        else -> tr(R.string.dur_hours_minutes, h, m)
    }
}

fun formatTime(ms: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

/** Groups by calendar day. */
fun dayKey(ms: Long): Long {
    val c = Calendar.getInstance().apply { timeInMillis = ms }
    return c.get(Calendar.YEAR) * 1000L + c.get(Calendar.DAY_OF_YEAR)
}

fun dayLabel(ms: Long): String {
    val today = dayKey(System.currentTimeMillis())
    val yesterday = dayKey(System.currentTimeMillis() - 24 * 3600 * 1000)
    return when (dayKey(ms)) {
        today -> tr(R.string.today)
        yesterday -> tr(R.string.yesterday)
        else -> SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEEdMMMMyyyy"), Locale.getDefault()).format(Date(ms)).replaceFirstChar { it.uppercase() }
    }
}
