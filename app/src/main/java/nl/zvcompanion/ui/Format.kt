package nl.zvcompanion.ui

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private val dutch = Locale.forLanguageTag("nl-NL")

fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(dutch, "%.1f GB", bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> String.format(dutch, "%.0f MB", bytes / (1L shl 20).toDouble())
    else -> String.format(dutch, "%.0f kB", bytes / 1024.0)
}

fun formatDuration(seconds: Long): String = when {
    seconds < 60 -> "${seconds}s"
    seconds < 3600 -> "${seconds / 60} min"
    else -> "${seconds / 3600} u ${(seconds % 3600) / 60} min"
}

fun formatOffset(minutes: Int): String {
    if (minutes == 0) return "0 min"
    val sign = if (minutes > 0) "+" else "−"
    val h = abs(minutes) / 60
    val m = abs(minutes) % 60
    return sign + when {
        h == 0 -> "$m min"
        m == 0 -> "$h u"
        else -> "$h u $m min"
    }
}

fun formatTime(ms: Long): String = SimpleDateFormat("HH:mm", dutch).format(Date(ms))

/** Groups by calendar day. */
fun dayKey(ms: Long): Long {
    val c = Calendar.getInstance().apply { timeInMillis = ms }
    return c.get(Calendar.YEAR) * 1000L + c.get(Calendar.DAY_OF_YEAR)
}

fun dayLabel(ms: Long): String {
    val today = dayKey(System.currentTimeMillis())
    val yesterday = dayKey(System.currentTimeMillis() - 24 * 3600 * 1000)
    return when (dayKey(ms)) {
        today -> "Vandaag"
        yesterday -> "Gisteren"
        else -> SimpleDateFormat("EEEE d MMMM yyyy", dutch).format(Date(ms)).replaceFirstChar { it.uppercase() }
    }
}
