package io.github.kylian1999.shutterbridge.geo

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.abs

/** Random read/write access to a file, so the MP4 code works on Android and in plain JVM tests. */
interface RandomAccess {
    val size: Long
    fun read(position: Long, length: Int): ByteArray
    fun write(position: Long, data: ByteArray)
}

/**
 * Writes a location into an MP4/MOV file as a QuickTime `©xyz` entry in `moov/udta`,
 * the same tag phones use; Android, Google Photos, Apple Photos and Lightroom read it.
 *
 * The media data is never moved: if `moov` is not the last box, the new `moov` is
 * appended at the end and the old one is turned into a `free` box. Chunk offsets are
 * absolute and stay valid.
 */
object Mp4Location {

    fun write(file: RandomAccess, lat: Double, lon: Double, alt: Double?) {
        val moov = findTopLevel(file, "moov") ?: throw IOException("No 'moov' box in the video file")
        if (moov.size > Int.MAX_VALUE) throw IOException("'moov' box too large")
        val original = file.read(moov.offset, moov.size.toInt())
        val rebuilt = rebuildMoov(original, moov.headerSize, xyzBox(lat, lon, alt))

        val isLast = moov.offset + moov.size == file.size
        if (isLast && rebuilt.size >= original.size) {
            file.write(moov.offset, rebuilt)
        } else {
            file.write(file.size, rebuilt)
            file.write(moov.offset + 4, "free".toByteArray(Charsets.US_ASCII))
        }
    }

    /** Reads the `©xyz` location back, or null. Used by tests. */
    fun read(file: RandomAccess): String? {
        val moov = findTopLevel(file, "moov") ?: return null
        val data = file.read(moov.offset, moov.size.toInt())
        val udta = children(data, moov.headerSize, data.size).firstOrNull { it.type == "udta" } ?: return null
        val xyz = children(data, (udta.offset + udta.headerSize).toInt(), (udta.offset + udta.size).toInt())
            .firstOrNull { it.type == XYZ } ?: return null
        val start = (xyz.offset + xyz.headerSize).toInt()
        val len = ((data[start].toInt() and 0xFF) shl 8) or (data[start + 1].toInt() and 0xFF)
        return String(data, start + 4, len, Charsets.US_ASCII)
    }

    fun iso6709(lat: Double, lon: Double, alt: Double?): String {
        val sb = StringBuilder(String.format(Locale.US, "%+08.4f%+09.4f", lat, lon))
        if (alt != null) sb.append(String.format(Locale.US, "%+.1f", alt))
        return sb.append('/').toString()
    }

    /**
     * Sets the creation and modification time in `mvhd` and in every track's `tkhd` and
     * `mdhd` to [epochMillis]. These are UTC and are what galleries show as the video's date.
     * Changed in place: the boxes keep their size.
     */
    fun writeCreationTime(file: RandomAccess, epochMillis: Long) {
        val moov = findTopLevel(file, "moov") ?: throw IOException("No 'moov' box in the video file")
        if (moov.size > Int.MAX_VALUE) throw IOException("'moov' box too large")
        val data = file.read(moov.offset, moov.size.toInt())
        val seconds = epochMillis / 1000 + SECONDS_1904_TO_1970

        fun patch(box: Box) {
            val content = (box.offset + box.headerSize).toInt()
            if (content + 4 > box.offset + box.size) return
            val version = data[content].toInt()
            val at = moov.offset + content + 4 // after version and flags
            when (version) {
                0 -> if (seconds <= 0xFFFFFFFFL) {
                    val v = ByteBuffer.allocate(8).putInt(seconds.toInt()).putInt(seconds.toInt()).array()
                    file.write(at, v)
                }
                1 -> file.write(at, ByteBuffer.allocate(16).putLong(seconds).putLong(seconds).array())
            }
        }

        fun inside(box: Box) = children(data, (box.offset + box.headerSize).toInt(), (box.offset + box.size).toInt())

        for (child in children(data, moov.headerSize, data.size)) {
            when (child.type) {
                "mvhd" -> patch(child)
                "trak" -> for (t in inside(child)) {
                    when (t.type) {
                        "tkhd" -> patch(t)
                        "mdia" -> inside(t).firstOrNull { it.type == "mdhd" }?.let(::patch)
                    }
                }
            }
        }
    }

    private const val SECONDS_1904_TO_1970 = 2082844800L
    private const val XYZ = "©xyz"

    private data class Box(val offset: Long, val size: Long, val headerSize: Int, val type: String)

    private fun findTopLevel(file: RandomAccess, type: String): Box? {
        var pos = 0L
        while (pos + 8 <= file.size) {
            val box = readHeader(file.read(pos, minOf(16L, file.size - pos).toInt()), 0, pos, file.size - pos)
                ?: return null
            if (box.type == type) return box
            pos += box.size
        }
        return null
    }

    private fun readHeader(buf: ByteArray, at: Int, absoluteOffset: Long, remaining: Long): Box? {
        if (buf.size - at < 8) return null
        val bb = ByteBuffer.wrap(buf)
        var size = bb.getInt(at).toLong() and 0xFFFFFFFFL
        val type = String(buf, at + 4, 4, Charsets.ISO_8859_1)
        var header = 8
        if (size == 1L) {
            if (buf.size - at < 16) return null
            size = bb.getLong(at + 8)
            header = 16
        } else if (size == 0L) {
            size = remaining
        }
        if (size < header || size > remaining) return null
        return Box(absoluteOffset, size, header, type)
    }

    /** Child boxes of the range [from, to) in [data]; offsets are relative to [data]. */
    private fun children(data: ByteArray, from: Int, to: Int): List<Box> {
        val list = ArrayList<Box>()
        var pos = from
        while (pos + 8 <= to) {
            val box = readHeader(data, pos, pos.toLong(), (to - pos).toLong()) ?: return list
            list.add(box)
            pos += box.size.toInt()
        }
        return list
    }

    private fun rebuildMoov(moov: ByteArray, headerSize: Int, xyz: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        var hasUdta = false
        for (child in children(moov, headerSize, moov.size)) {
            val start = child.offset.toInt()
            val end = (child.offset + child.size).toInt()
            if (child.type == "udta" && !hasUdta) {
                hasUdta = true
                body.write(rebuildUdta(moov, start + child.headerSize, end, xyz))
            } else {
                body.write(moov, start, end - start)
            }
        }
        if (!hasUdta) body.write(box("udta", xyz))
        return box("moov", body.toByteArray())
    }

    private fun rebuildUdta(data: ByteArray, from: Int, to: Int, xyz: ByteArray): ByteArray {
        val content = ByteArrayOutputStream()
        content.write(xyz) // first, so readers find it before anything they cannot parse
        val kids = children(data, from, to)
        val parsedEnd = kids.lastOrNull()?.let { (it.offset + it.size).toInt() } ?: from
        for (k in kids) {
            // Replace any earlier location: our own tag, or a 3GPP "loci" box.
            if (k.type != XYZ && k.type != "loci") content.write(data, k.offset.toInt(), k.size.toInt())
        }
        // Keep anything that did not parse as boxes (e.g. a 32-bit zero terminator).
        if (parsedEnd < to) content.write(data, parsedEnd, to - parsedEnd)
        return box("udta", content.toByteArray())
    }

    private fun xyzBox(lat: Double, lon: Double, alt: Double?): ByteArray {
        val text = iso6709(lat, lon, alt).toByteArray(Charsets.US_ASCII)
        val payload = ByteBuffer.allocate(4 + text.size)
            .putShort(text.size.toShort())
            .putShort(0x15C7) // language: undetermined
            .put(text)
            .array()
        return box(XYZ, payload)
    }

    private fun box(type: String, payload: ByteArray): ByteArray =
        ByteBuffer.allocate(8 + payload.size)
            .putInt(8 + payload.size)
            .put(type.toByteArray(Charsets.ISO_8859_1))
            .put(payload)
            .array()
}

/** XMP sidecar for RAW files, read by Lightroom, Capture One, darktable and others. */
object XmpSidecar {
    fun build(fix: Fix): String {
        val alt = fix.alt?.let {
            """
   exif:GPSAltitude="${Math.round(abs(it) * 10)}/10"
   exif:GPSAltitudeRef="${if (it < 0) 1 else 0}""""
        } ?: ""
        return """<?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/">
 <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
  <rdf:Description rdf:about=""
   xmlns:exif="http://ns.adobe.com/exif/1.0/"
   exif:GPSVersionID="2.2.0.0"
   exif:GPSLatitude="${coordinate(fix.lat, 'N', 'S')}"
   exif:GPSLongitude="${coordinate(fix.lon, 'E', 'W')}"$alt/>
 </rdf:RDF>
</x:xmpmeta>
<?xpacket end="w"?>
"""
    }

    /** XMP GPS notation: degrees,minutes.decimals followed by the hemisphere. */
    fun coordinate(value: Double, positive: Char, negative: Char): String {
        val a = abs(value)
        val degrees = a.toInt()
        val minutes = (a - degrees) * 60
        return String.format(Locale.US, "%d,%.6f%c", degrees, minutes, if (value < 0) negative else positive)
    }
}
