package nl.zvcompanion.transfer

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.system.Os
import androidx.exifinterface.media.ExifInterface
import nl.zvcompanion.camera.CameraFile
import nl.zvcompanion.camera.MediaKind
import nl.zvcompanion.camera.FileSource
import nl.zvcompanion.data.AppSettings
import nl.zvcompanion.data.ImportedStore
import nl.zvcompanion.geo.Fix
import nl.zvcompanion.geo.Mp4Location
import nl.zvcompanion.geo.RandomAccess
import nl.zvcompanion.geo.Track
import nl.zvcompanion.geo.XmpSidecar
import java.io.FileDescriptor
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

data class ImportProgress(
    val index: Int,
    val total: Int,
    val fileName: String,
    val bytesDone: Long,
    val bytesTotal: Long,
    val bytesPerSecond: Double,
)

data class ImportResult(
    val imported: Int,
    val withLocation: Int,
    val failed: List<String>,
    val cancelled: Boolean,
)

class Importer(context: Context) {
    private val resolver = context.contentResolver

    /** Imports [files] one by one. Blocking: run it on the camera's thread. */
    fun importAll(
        camera: FileSource,
        files: List<CameraFile>,
        settings: AppSettings,
        track: Track?,
        imported: ImportedStore,
        cancelled: AtomicBoolean,
        onProgress: (ImportProgress) -> Unit,
    ): ImportResult {
        val totalBytes = files.sumOf { it.size }.coerceAtLeast(1)
        val start = SystemClock.elapsedRealtime()
        var finishedBytes = 0L
        var count = 0
        var withLocation = 0
        var wasCancelled = false
        val failed = ArrayList<String>()

        for ((i, file) in files.withIndex()) {
            if (cancelled.get()) { wasCancelled = true; break }
            try {
                val located = importOne(camera, file, settings, track, cancelled) { bytes ->
                    val done = finishedBytes + bytes
                    val seconds = (SystemClock.elapsedRealtime() - start) / 1000.0
                    onProgress(
                        ImportProgress(i, files.size, file.name, done, totalBytes,
                            if (seconds > 0.5) done / seconds else 0.0)
                    )
                }
                imported.add(file.key)
                count++
                if (located) withLocation++
            } catch (e: CancellationException) {
                wasCancelled = true
                break
            } catch (e: Exception) {
                failed += "${file.name}: ${e.message ?: e.javaClass.simpleName}"
            }
            finishedBytes += file.size
        }
        return ImportResult(count, withLocation, failed, wasCancelled)
    }

    /** Returns true if a location was written. */
    private fun importOne(
        camera: FileSource,
        file: CameraFile,
        settings: AppSettings,
        track: Track?,
        cancelled: AtomicBoolean,
        onBytes: (Long) -> Unit,
    ): Boolean {
        val (uri, folder) = createPending(file)
        var success = false
        try {
            resolver.openFileDescriptor(uri, "rw")!!.use { camera.download(file, it, cancelled, onBytes) }

            val takenAt = captureTime(uri, file) + settings.clockOffsetMinutes * 60_000L
            var located = false
            if (settings.geotag && track != null) {
                val fix = track.locate(takenAt, settings.maxGapMinutes * 60_000L)
                if (fix != null) located = writeLocation(uri, file, fix, folder)
            }

            resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
                put(MediaStore.MediaColumns.DATE_TAKEN, takenAt)
            }, null, null)
            success = true
            return located
        } finally {
            if (!success) runCatching { resolver.delete(uri, null, null) }
        }
    }

    private data class Target(val collection: Uri, val folder: String, val mime: String)

    private fun targets(file: CameraFile): List<Target> {
        val images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val videos = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        return when (file.kind) {
            MediaKind.PHOTO -> listOf(
                Target(images, PHOTO_FOLDER, if (file.extension.startsWith("H")) "image/heif" else "image/jpeg")
            )
            MediaKind.VIDEO -> listOf(
                Target(videos, PHOTO_FOLDER, when (file.extension) {
                    "MOV" -> "video/quicktime"
                    "MTS" -> "video/mp2t"
                    else -> "video/mp4"
                })
            )
            // RAW files sit in Documents so their .xmp sidecars can sit right next to them.
            MediaKind.RAW -> listOf(
                Target(files, RAW_FOLDER, "image/x-sony-arw"),
                Target(files, RAW_FOLDER, "application/octet-stream"),
                Target(images, PHOTO_FOLDER, "image/x-sony-arw"),
            )
        }
    }

    private fun createPending(file: CameraFile): Pair<Uri, String> {
        var lastError: Exception? = null
        for (t in targets(file)) {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                    put(MediaStore.MediaColumns.MIME_TYPE, t.mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, t.folder)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                resolver.insert(t.collection, values)?.let { return it to t.folder }
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw IOException("Kan geen bestand aanmaken op de telefoon", lastError)
    }

    /** Capture time in the camera's clock: from EXIF for photos, from the camera for videos. */
    private fun captureTime(uri: Uri, file: CameraFile): Long {
        if (file.kind == MediaKind.VIDEO) return file.captureTime
        return runCatching {
            resolver.openFileDescriptor(uri, "r")!!.use { pfd ->
                val exif = ExifInterface(pfd.fileDescriptor)
                val text = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                    ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
                // Read as the phone's local time, like the camera's MTP dates, so that one
                // clock correction setting works the same for photos and videos.
                text?.let { SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(it)?.time }
            }
        }.getOrNull() ?: file.captureTime
    }

    private fun writeLocation(uri: Uri, file: CameraFile, fix: Fix, folder: String): Boolean = try {
        when (file.kind) {
            MediaKind.PHOTO -> {
                if (file.extension != "JPG" && file.extension != "JPEG") false
                else resolver.openFileDescriptor(uri, "rw")!!.use { pfd ->
                    val exif = ExifInterface(pfd.fileDescriptor)
                    exif.setLatLong(fix.lat, fix.lon)
                    fix.alt?.let { exif.setAltitude(it) }
                    exif.saveAttributes()
                    true
                }
            }
            MediaKind.VIDEO -> {
                if (file.extension != "MP4" && file.extension != "MOV") false
                else resolver.openFileDescriptor(uri, "rw")!!.use { pfd ->
                    Mp4Location.write(FdRandomAccess(pfd.fileDescriptor), fix.lat, fix.lon, fix.alt)
                    true
                }
            }
            MediaKind.RAW -> {
                writeSidecar(savedName(uri) ?: file.name, if (folder == RAW_FOLDER) folder else RAW_FOLDER, fix)
                true
            }
        }
    } catch (e: Exception) {
        false // the file itself is fine; it just has no location
    }

    private fun savedName(uri: Uri): String? =
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    private fun writeSidecar(rawName: String, folder: String, fix: Fix) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, rawName.substringBeforeLast('.') + ".xmp")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
        }
        val uri = resolver.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IOException("Kan XMP-bestand niet aanmaken")
        resolver.openOutputStream(uri)!!.use { it.write(XmpSidecar.build(fix).toByteArray()) }
    }

    companion object {
        const val PHOTO_FOLDER = "DCIM/ZV-E10"
        const val RAW_FOLDER = "Documents/ZV-E10 RAW"
    }
}

/** [RandomAccess] over an open file descriptor. */
private class FdRandomAccess(private val fd: FileDescriptor) : RandomAccess {
    override val size: Long get() = Os.fstat(fd).st_size

    override fun read(position: Long, length: Int): ByteArray {
        val buf = ByteArray(length)
        var off = 0
        while (off < length) {
            val n = Os.pread(fd, buf, off, length - off, position + off)
            if (n <= 0) throw IOException("Onverwacht einde van het bestand")
            off += n
        }
        return buf
    }

    override fun write(position: Long, data: ByteArray) {
        var off = 0
        while (off < data.size) off += Os.pwrite(fd, data, off, data.size - off, position + off)
    }
}
