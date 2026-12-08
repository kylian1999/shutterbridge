package io.github.kylian1999.shutterbridge.geo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

class FileAccess(private val f: RandomAccessFile) : RandomAccess {
    override val size: Long get() = f.length()
    override fun read(position: Long, length: Int): ByteArray {
        val b = ByteArray(length); f.seek(position); f.readFully(b); return b
    }
    override fun write(position: Long, data: ByteArray) { f.seek(position); f.write(data) }
}

class GeotagTest {
    private fun hasFfmpeg() = runCatching { ProcessBuilder("ffmpeg", "-version").start().waitFor() == 0 }.getOrDefault(false)

    private fun run(vararg cmd: String): String {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        assertEquals("command failed: ${cmd.joinToString(" ")}\n$out", 0, p.waitFor())
        return out
    }

    private fun makeVideo(faststart: Boolean, extra: List<String> = emptyList()): File {
        val f = File.createTempFile("clip", ".mp4")
        run("ffmpeg", "-y", "-v", "error", "-f", "lavfi", "-i", "testsrc=duration=2:size=320x240:rate=25",
            "-f", "lavfi", "-i", "sine=duration=2", "-c:v", "libx264", "-c:a", "aac",
            *extra.toTypedArray(),
            *(if (faststart) arrayOf("-movflags", "+faststart") else emptyArray()), f.path)
        return f
    }

    private fun tagAndCheck(f: File) {
        val before = f.length()
        RandomAccessFile(f, "rw").use { Mp4Location.write(FileAccess(it), 52.370216, 4.895168, 12.5) }
        RandomAccessFile(f, "r").use { assertEquals("+52.3702+004.8952+12.5/", Mp4Location.read(FileAccess(it))) }
        assertTrue(f.length() >= before)
        // ffprobe reads ©xyz as the "location" tag, like Android's MediaMetadataRetriever.
        val probe = run("ffprobe", "-v", "error", "-show_entries", "format_tags=location", "-of", "default=nw=1", f.path)
        assertTrue(probe, probe.contains("location=+52.3702+004.8952+12.5/"))
        // The whole file must still decode without errors.
        val decode = run("ffmpeg", "-v", "error", "-i", f.path, "-f", "null", "-")
        assertEquals("", decode.trim())
        // Tagging twice replaces the location instead of adding a second one.
        RandomAccessFile(f, "rw").use { Mp4Location.write(FileAccess(it), -33.8688, 151.2093, null) }
        RandomAccessFile(f, "r").use { assertEquals("-33.8688+151.2093/", Mp4Location.read(FileAccess(it))) }
        assertEquals("", run("ffmpeg", "-v", "error", "-i", f.path, "-f", "null", "-").trim())
        f.delete()
    }

    private fun creationTimes(f: File): List<String> =
        run("ffprobe", "-v", "error", "-show_entries", "format_tags=creation_time:stream_tags=creation_time",
            "-of", "default=nw=1:nk=1", f.path).lines().filter { it.isNotBlank() }

    private fun timeAndCheck(f: File) {
        val moment = java.time.Instant.parse("2025-12-22T22:38:55Z").toEpochMilli()
        RandomAccessFile(f, "rw").use { Mp4Location.writeCreationTime(FileAccess(it), moment) }
        val times = creationTimes(f)
        assertTrue(times.toString(), times.size >= 3) // movie + video track + audio track
        times.forEach { assertEquals("2025-12-22T22:38:55.000000Z", it) }
        // Works together with the location tag, in either order.
        RandomAccessFile(f, "rw").use { Mp4Location.write(FileAccess(it), 52.370216, 4.895168, null) }
        creationTimes(f).forEach { assertEquals("2025-12-22T22:38:55.000000Z", it) }
        assertEquals("", run("ffmpeg", "-v", "error", "-i", f.path, "-f", "null", "-").trim())
        f.delete()
    }

    @Test fun creationTimeMoovAtEnd() { assumeTrue(hasFfmpeg()); timeAndCheck(makeVideo(faststart = false)) }

    @Test fun creationTimeMoovAtStart() { assumeTrue(hasFfmpeg()); timeAndCheck(makeVideo(faststart = true)) }

    @Test fun moovAtEnd() { assumeTrue(hasFfmpeg()); tagAndCheck(makeVideo(faststart = false)) }

    @Test fun moovAtStart() { assumeTrue(hasFfmpeg()); tagAndCheck(makeVideo(faststart = true)) }

    @Test fun existingUserData() {
        assumeTrue(hasFfmpeg())
        tagAndCheck(makeVideo(faststart = true, extra = listOf("-metadata", "title=Test", "-metadata", "location=+10.0000+020.0000/")))
    }

    @Test fun iso6709() {
        assertEquals("+52.3702+004.8952/", Mp4Location.iso6709(52.370216, 4.895168, null))
        assertEquals("-01.5000-070.2500-3.0/", Mp4Location.iso6709(-1.5, -70.25, -3.0))
    }

    @Test fun xmpCoordinate() {
        assertEquals("52,22.212960N", XmpSidecar.coordinate(52.370216, 'N', 'S'))
        assertEquals("4,53.710080W", XmpSidecar.coordinate(-4.895168, 'E', 'W'))
    }
}

class TrackTest {
    private fun fix(t: Long, lat: Double) = Fix(t, lat, 5.0, null, 10f)
    private val min = 60_000L

    @Test fun interpolatesBetweenPoints() {
        val track = Track(listOf(fix(0, 50.0), fix(10 * min, 51.0)))
        assertEquals(50.5, track.locate(5 * min, 15 * min)!!.lat, 1e-9)
    }

    @Test fun nearestWhenOtherSideTooFar() {
        val track = Track(listOf(fix(0, 50.0), fix(120 * min, 51.0)))
        assertEquals(50.0, track.locate(5 * min, 15 * min)!!.lat, 1e-9)
        assertEquals(51.0, track.locate(110 * min, 15 * min)!!.lat, 1e-9)
    }

    @Test fun nothingWhenNoPointClose() {
        val track = Track(listOf(fix(0, 50.0), fix(120 * min, 51.0)))
        assertNull(track.locate(60 * min, 15 * min))
        assertNull(Track(emptyList()).locate(0, 15 * min))
    }

    @Test fun afterLastAndBeforeFirst() {
        val track = Track(listOf(fix(10 * min, 50.0), fix(20 * min, 51.0)))
        assertNotNull(track.locate(25 * min, 15 * min))
        assertNotNull(track.locate(0, 15 * min))
        assertNull(track.locate(40 * min, 15 * min))
    }

    @Test fun storeRoundTrip() {
        val dir = createTempDirFor()
        TrackStore.append(dir, Fix(1000, 52.1, 4.2, 3.0, 8f))
        TrackStore.append(dir, Fix(2000, 52.2, 4.3, null, 9f))
        val t = TrackStore.load(dir)
        assertEquals(2, t.size)
        assertEquals(52.15, t.locate(1500, min)!!.lat, 1e-9)
        TrackStore.prune(dir, now = 2000 + 91L * 24 * 3600 * 1000)
        assertEquals(0, TrackStore.load(dir).size)
    }

    private fun createTempDirFor(): File = File.createTempFile("track", "").apply { delete(); mkdirs() }
}
