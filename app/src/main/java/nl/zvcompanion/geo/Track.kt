package nl.zvcompanion.geo

import java.io.File
import kotlin.math.abs

data class Fix(
    val time: Long,
    val lat: Double,
    val lon: Double,
    val alt: Double?,
    val accuracy: Float,
)

/** The recorded route, sorted by time. Looks up where you were at a given moment. */
class Track(fixes: List<Fix>) {
    private val fixes = fixes.sortedBy { it.time }
    val size: Int get() = fixes.size

    /**
     * Position at [time]: interpolated between the fixes before and after it when both are
     * within [maxGapMs], otherwise the nearest fix within [maxGapMs], otherwise null.
     */
    fun locate(time: Long, maxGapMs: Long): Fix? {
        if (fixes.isEmpty()) return null
        var lo = 0
        var hi = fixes.size - 1
        while (lo < hi) { // first fix with time >= target
            val mid = (lo + hi) / 2
            if (fixes[mid].time < time) lo = mid + 1 else hi = mid
        }
        val after = fixes[lo].takeIf { it.time >= time }
        val before = if (after == null) fixes.last() else fixes.getOrNull(lo - 1)

        val beforeOk = before != null && time - before.time <= maxGapMs
        val afterOk = after != null && after.time - time <= maxGapMs
        return when {
            beforeOk && afterOk -> {
                val span = (after!!.time - before!!.time).toDouble()
                val f = if (span <= 0) 0.0 else (time - before.time) / span
                Fix(
                    time = time,
                    lat = before.lat + (after.lat - before.lat) * f,
                    lon = before.lon + (after.lon - before.lon) * f,
                    alt = if (before.alt != null && after.alt != null)
                        before.alt + (after.alt - before.alt) * f else before.alt ?: after.alt,
                    accuracy = maxOf(before.accuracy, after.accuracy),
                )
            }
            beforeOk -> before
            afterOk -> after
            else -> null
        }
    }

    fun nearestGapMs(time: Long): Long? = fixes.minOfOrNull { abs(it.time - time) }
}

/** Stores the route as a CSV file in app storage. */
object TrackStore {
    private const val FILE = "track.csv"
    private const val KEEP_DAYS = 90L

    private fun file(dir: File) = File(dir, FILE)

    @Synchronized
    fun append(dir: File, fix: Fix) {
        file(dir).appendText(
            "${fix.time},${fix.lat},${fix.lon},${fix.alt ?: ""},${fix.accuracy}\n"
        )
    }

    @Synchronized
    fun load(dir: File): Track {
        val f = file(dir)
        if (!f.exists()) return Track(emptyList())
        val fixes = f.readLines().mapNotNull { line ->
            val p = line.split(',')
            if (p.size < 5) return@mapNotNull null
            runCatching {
                Fix(p[0].toLong(), p[1].toDouble(), p[2].toDouble(), p[3].toDoubleOrNull(), p[4].toFloat())
            }.getOrNull()
        }
        return Track(fixes)
    }

    /** Drops fixes older than [KEEP_DAYS] days so the file stays small. */
    @Synchronized
    fun prune(dir: File, now: Long = System.currentTimeMillis()) {
        val f = file(dir)
        if (!f.exists()) return
        val cutoff = now - KEEP_DAYS * 24 * 3600 * 1000
        val kept = f.readLines().filter { it.substringBefore(',').toLongOrNull()?.let { t -> t >= cutoff } == true }
        f.writeText(if (kept.isEmpty()) "" else kept.joinToString("\n", postfix = "\n"))
    }

    @Synchronized
    fun clear(dir: File) {
        file(dir).delete()
    }
}
