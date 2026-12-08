package io.github.kylian1999.shutterbridge.data

import java.io.File

/** An imported photo or video with the place it was taken, for the map. */
data class PlacedMedia(
    val time: Long,
    val lat: Double,
    val lon: Double,
    val video: Boolean,
    val uri: String,
    val name: String,
)

/** Remembers where imported files were taken, as a small CSV file in app storage. */
object MediaLog {
    private const val FILE = "media.csv"

    @Synchronized
    fun add(dir: File, m: PlacedMedia) {
        File(dir, FILE).appendText("${m.time},${m.lat},${m.lon},${if (m.video) 1 else 0},${m.uri},${m.name.replace(',', '_')}\n")
    }

    @Synchronized
    fun load(dir: File): List<PlacedMedia> {
        val f = File(dir, FILE)
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull { line ->
            val p = line.split(',', limit = 6)
            if (p.size < 6) return@mapNotNull null
            runCatching { PlacedMedia(p[0].toLong(), p[1].toDouble(), p[2].toDouble(), p[3] == "1", p[4], p[5]) }.getOrNull()
        }.distinctBy { it.uri }
    }
}
