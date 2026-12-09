package io.github.kylian1999.shutterbridge.transfer

import io.github.kylian1999.shutterbridge.tr
import io.github.kylian1999.shutterbridge.R
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.system.Os
import androidx.exifinterface.media.ExifInterface
import io.github.kylian1999.shutterbridge.camera.CameraFile
import io.github.kylian1999.shutterbridge.camera.MediaKind
import io.github.kylian1999.shutterbridge.camera.FileSource
import io.github.kylian1999.shutterbridge.data.AppSettings
import io.github.kylian1999.shutterbridge.data.ImportedStore
import io.github.kylian1999.shutterbridge.data.MediaLog
import io.github.kylian1999.shutterbridge.data.PlacedMedia
import io.github.kylian1999.shutterbridge.geo.CaptureTime
import io.github.kylian1999.shutterbridge.geo.Fix
import io.github.kylian1999.shutterbridge.geo.Mp4Location
import io.github.kylian1999.shutterbridge.geo.RandomAccess
import io.github.kylian1999.shutterbridge.geo.Track
import io.github.kylian1999.shutterbridge.geo.XmpSidecar
import java.io.FileDescriptor
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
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
    val photoFolder: String = "",
    val rawFolder: String = "",
)

/** The camera an import reads from, replaced when the connection is made again. */
private class Source(var camera: FileSource, val reconnect: (() -> FileSource?)?) {
    var reconnected = false
}

class Importer(context: Context) {
    private val resolver = context.contentResolver
    private val filesDir = context.filesDir
    private var photoFolder = photoFolder("")
    private var rawFolder = rawFolder("")

    /** Imports [files] one by one. Blocking: run it on the camera's thread. */
    fun importAll(
        camera: FileSource,
        files: List<CameraFile>,
        settings: AppSettings,
        track: Track?,
        imported: ImportedStore,
        cancelled: AtomicBoolean,
        /** Connects again after the connection dropped (Wi-Fi); null when that is not possible. */
        reconnect: (() -> FileSource?)? = null,
        onProgress: (ImportProgress) -> Unit,
    ): ImportResult {
        val source = Source(camera, reconnect)
        val model = (camera as? io.github.kylian1999.shutterbridge.camera.CameraSource)?.model ?: ""
        photoFolder = photoFolder(model)
        rawFolder = rawFolder(model)
        val totalBytes = files.sumOf { it.size }.coerceAtLeast(1)
        val start = SystemClock.elapsedRealtime()
        var finishedBytes = 0L
        var count = 0
        var withLocation = 0
        var wasCancelled = false
        val failed = ArrayList<String>()
        var failedInARow = 0

        for ((i, file) in files.withIndex()) {
            if (cancelled.get()) { wasCancelled = true; break }
            try {
                val located = importOne(source, file, settings, track, cancelled) { bytes ->
                    val done = finishedBytes + bytes
                    val seconds = (SystemClock.elapsedRealtime() - start) / 1000.0
                    onProgress(
                        ImportProgress(i, files.size, file.name, done, totalBytes,
                            if (seconds > 0.5) done / seconds else 0.0)
                    )
                }
                imported.add(file.key)
                failedInARow = 0
                count++
                if (located) withLocation++
            } catch (e: CancellationException) {
                wasCancelled = true
                break
            } catch (e: Exception) {
                if (cancelled.get()) { wasCancelled = true; break }
                failed += "${file.name}: ${e.message ?: e.javaClass.simpleName}"
                // Two in a row: the connection is gone; trying every other file would only hang.
                if (++failedInARow >= 2 || e is java.net.SocketException) {
                    files.drop(i + 1).forEach { failed += "${it.name}: ${tr(R.string.err_connection_lost)}" }
                    break
                }
            }
            finishedBytes += file.size
        }
        return ImportResult(count, withLocation, failed, wasCancelled, photoFolder, rawFolder)
    }

    /**
     * Downloads [file]; when the connection drops, connects again and carries on from the last
     * byte that arrived instead of failing the rest of the import.
     */
    private fun download(source: Source, file: CameraFile, fd: android.os.ParcelFileDescriptor, cancelled: AtomicBoolean, onBytes: (Long) -> Unit) {
        var target = if (source.reconnected) source.camera.relocate(file) ?: throw IOException(tr(R.string.err_file_gone, file.name)) else file
        var got = 0L
        // Tries since the last real progress: a long video may drop many times and still get
        // there, as long as each new connection brings in data.
        var tries = 0
        var gotAtLastTry = 0L
        while (true) {
            try {
                source.camera.download(target, fd, cancelled, { b -> got = b; onBytes(b) }, got)
                return
            } catch (e: IOException) {
                val reconnect = source.reconnect
                val lost = e is java.net.SocketException || e is java.net.SocketTimeoutException ||
                    (source.camera as? io.github.kylian1999.shutterbridge.camera.CameraSource)?.alive == false
                if (got - gotAtLastTry >= PROGRESS_RESETS_TRIES) tries = 0
                gotAtLastTry = got
                if (cancelled.get() || reconnect == null || !lost || ++tries > MAX_TRIES_WITHOUT_PROGRESS) throw e
                android.util.Log.w("ShutterBuddy", "Connection lost during ${file.name} at $got bytes (${e.message}); connecting again")
                source.camera = reconnect() ?: throw e
                source.reconnected = true
                target = source.camera.relocate(file) ?: throw IOException(tr(R.string.err_file_gone, file.name))
            }
        }
    }

    /** Returns true if a location was written. */
    private fun importOne(
        source: Source,
        file: CameraFile,
        settings: AppSettings,
        track: Track?,
        cancelled: AtomicBoolean,
        onBytes: (Long) -> Unit,
    ): Boolean {
        val (uri, folder) = createPending(file)
        var success = false
        try {
            resolver.openFileDescriptor(uri, "rw")!!.use { fd -> download(source, file, fd, cancelled, onBytes) }

            val local = cameraClock(uri, file).plusMinutes(settings.clockOffsetMinutes.toLong())
            val taken = CaptureTime.resolve(local, track)
            val takenAt = taken.epochMillis
            writeTime(uri, file, taken)
            var located = false
            // With the Bluetooth location link the camera already wrote GPS into photos; keep it.
            var place: Pair<Double, Double>? = cameraGps(uri, file)
            if (place != null) located = true
            else if (settings.geotag && track != null) {
                val fix = track.locate(takenAt, settings.maxGapMinutes * 60_000L)
                if (fix != null) {
                    located = writeLocation(uri, file, fix, folder)
                    if (located) place = fix.lat to fix.lon
                }
            }
            place?.let { (lat, lon) ->
                runCatching {
                    MediaLog.add(filesDir, PlacedMedia(takenAt, lat, lon, file.kind == MediaKind.VIDEO, uri.toString(), file.name))
                }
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
                Target(images, photoFolder, if (file.extension.startsWith("H")) "image/heif" else "image/jpeg")
            )
            MediaKind.VIDEO -> listOf(
                Target(videos, photoFolder, when (file.extension) {
                    "MOV" -> "video/quicktime"
                    "MTS" -> "video/mp2t"
                    else -> "video/mp4"
                })
            )
            // RAW files sit in Documents so their .xmp sidecars can sit right next to them.
            MediaKind.RAW -> listOf(
                Target(files, rawFolder, "image/x-sony-arw"),
                Target(files, rawFolder, "application/octet-stream"),
                Target(images, photoFolder, "image/x-sony-arw"),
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
        throw IOException(tr(R.string.err_create_file), lastError)
    }

    /**
     * The time the camera's clock showed when the picture was taken: EXIF for photos, the
     * camera's own date for videos (Android reads MTP dates in the phone's time zone, so
     * reading it back in that zone gives the camera's clock again).
     */
    private fun cameraClock(uri: Uri, file: CameraFile): LocalDateTime {
        val fromCamera = LocalDateTime.ofInstant(Instant.ofEpochMilli(file.captureTime), ZoneId.systemDefault())
        if (file.kind == MediaKind.VIDEO) return fromCamera
        return runCatching {
            resolver.openFileDescriptor(uri, "r")!!.use { pfd ->
                val exif = ExifInterface(pfd.fileDescriptor)
                val text = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                    ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
                text?.let { LocalDateTime.parse(it.trim(), EXIF_DATE) }
            }
        }.getOrNull() ?: fromCamera
    }

    /**
     * Writes the real moment into the file, so galleries show the right time even when the
     * camera's time zone setting was wrong. RAW files are left untouched.
     */
    private fun writeTime(uri: Uri, file: CameraFile, taken: CaptureTime.Resolved) {
        runCatching {
            when {
                file.kind == MediaKind.PHOTO && (file.extension == "JPG" || file.extension == "JPEG") ->
                    resolver.openFileDescriptor(uri, "rw")!!.use { pfd ->
                        val exif = ExifInterface(pfd.fileDescriptor)
                        val offset = taken.offsetText
                        exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, offset)
                        exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED, offset)
                        exif.setAttribute(ExifInterface.TAG_OFFSET_TIME, offset)
                        exif.saveAttributes()
                    }
                file.kind == MediaKind.VIDEO && (file.extension == "MP4" || file.extension == "MOV") ->
                    resolver.openFileDescriptor(uri, "rw")!!.use { pfd ->
                        Mp4Location.writeCreationTime(FdRandomAccess(pfd.fileDescriptor), taken.epochMillis)
                    }
            }
        } // a file with the camera's own time is still a good file
    }

    /** GPS position the camera itself put in a photo's EXIF, if any. */
    private fun cameraGps(uri: Uri, file: CameraFile): Pair<Double, Double>? {
        if (file.kind == MediaKind.VIDEO) return null
        return runCatching {
            resolver.openFileDescriptor(uri, "r")!!.use { pfd ->
                ExifInterface(pfd.fileDescriptor).latLong?.let { it[0] to it[1] }
            }
        }.getOrNull()?.takeIf { (lat, lon) -> lat != 0.0 || lon != 0.0 }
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
                writeSidecar(savedName(uri) ?: file.name, if (folder == rawFolder) folder else rawFolder, fix)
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
            ?: throw IOException(tr(R.string.err_create_xmp))
        resolver.openOutputStream(uri)!!.use { it.write(XmpSidecar.build(fix).toByteArray()) }
    }

    companion object {
        /** A new connection that brought in this much counts as progress: the tries start over. */
        private const val PROGRESS_RESETS_TRIES = 4L * 1024 * 1024
        private const val MAX_TRIES_WITHOUT_PROGRESS = 4
        private val EXIF_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")
        /** A folder name from the camera's model, e.g. "ZV-E10" or "ILCE-7M3". */
        fun folderName(model: String): String =
            model.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().ifBlank { "Camera" }

        /** Photos and videos go to the gallery, one folder per camera model. */
        fun photoFolder(model: String) = "DCIM/${folderName(model)}"

        /** RAW files sit in Documents so their .xmp sidecars can sit right next to them. */
        fun rawFolder(model: String) = "Documents/${folderName(model)} RAW"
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
            if (n <= 0) throw IOException(tr(R.string.err_unexpected_eof))
            off += n
        }
        return buf
    }

    override fun write(position: Long, data: ByteArray) {
        var off = 0
        while (off < data.size) off += Os.pwrite(fd, data, off, data.size - off, position + off)
    }
}
