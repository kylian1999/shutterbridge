package io.github.kylian1999.shutterbridge.camera

import io.github.kylian1999.shutterbridge.data.Diagnostics
import io.github.kylian1999.shutterbridge.data.PtpDeviceInfo
import io.github.kylian1999.shutterbridge.tr
import io.github.kylian1999.shutterbridge.R
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory
import kotlin.math.min

/**
 * A Sony camera over Wi-Fi (PTP/IP), in "Send to Smartphone" mode.
 *
 * Sony keeps the card hidden until the session is switched to contents transfer:
 * SDIO_OpenSession in contents mode, the SDIO connect handshake (protocol version 300),
 * then SetContentsTransferMode for the whole card. Tested with a ZV-E10 (firmware 2.00).
 */
class WifiCamera private constructor(private val ptp: PtpIp) : CameraSource {
    override val viaWifi: Boolean get() = true
    override var model: String = ptp.cameraName.ifBlank { "Camera" }
        private set

    private var storage = 0
    private val report = ArrayList<String>()

    private fun start() {
        val infoResult = ptp.operation(GET_DEVICE_INFO)
        check(infoResult.ok, tr(R.string.err_not_responding))
        val info = PtpDeviceInfo.parse(infoResult.data)
        info?.model?.takeIf { it.isNotBlank() }?.let { model = it }
        firmware = info?.version?.takeIf { it.isNotBlank() }
        report += info?.describe() ?: listOf("DeviceInfo unreadable (${infoResult.data.size} bytes)")
        report += "PTP/IP name: ${ptp.cameraName}"
        val open = ptp.operation(SDIO_OPEN_SESSION, 1, FUNCTION_CONTENTS_TRANSFER)
        report += "SDIO_OpenSession(contents): 0x%04X".format(open.code)
        if (!open.ok) {
            throw IOException(tr(if (info != null && SDIO_OPEN_SESSION !in info.operations) R.string.err_wifi_protocol_unsupported else R.string.err_no_session))
        }
        check(ptp.operation(SDIO_CONNECT, 1, 0, 0).ok, tr(R.string.err_handshake))
        check(ptp.operation(SDIO_CONNECT, 2, 0, 0).ok, tr(R.string.err_handshake))
        ptp.operation(SDIO_GET_EXT_DEVICE_INFO, PROTOCOL_VERSION)
        check(ptp.operation(SDIO_CONNECT, 3, 0, 0).ok, tr(R.string.err_handshake))
        check(ptp.operation(SET_CONTENTS_TRANSFER_MODE, 2, 1, 0).ok, tr(R.string.err_card_not_released))

        // The card shows up a moment later.
        repeat(40) {
            val ids = PtpData.intArray(ptp.operation(GET_STORAGE_IDS).data)
            if (ids.isNotEmpty()) {
                storage = ids[0]
                report += "Storage: 0x%08X".format(storage)
                Diagnostics.record("wifi-import", report)
                Log.i(TAG, "Wi-Fi session ready: $model, storage 0x%08x".format(storage))
                return
            }
            Thread.sleep(250)
        }
        throw IOException(tr(R.string.err_card_not_released_send))
    }

    override fun listFiles(onProgress: (Int) -> Unit): List<CameraFile> {
        val files = ArrayList<CameraFile>()
        val queue = ArrayDeque<Pair<Int, Int>>()
        handles(ROOT).forEach { queue.add(it to 0); parents[it] = ROOT }
        var seen = 0
        while (queue.isNotEmpty()) {
            val (handle, depth) = queue.removeFirst()
            val result = ptp.operation(GET_OBJECT_INFO, handle)
            if (!result.ok) continue
            val info = PtpData.objectInfo(result.data) ?: continue
            onProgress(++seen)
            if (info.format == FORMAT_ASSOCIATION) {
                if (depth < 6) handles(handle).forEach { queue.add(it to depth + 1); parents[it] = handle }
                continue
            }
            val kind = mediaKind(info.name) ?: continue
            val size = if (info.size == 0xFFFFFFFFL) largeSize(handle) else info.size
            files += CameraFile(
                handle = handle,
                name = info.name,
                size = size,
                captureTime = PtpData.parseDate(info.captureDate ?: info.modificationDate),
                kind = kind,
                thumbHandle = null,
            )
        }
        return files.sortedByDescending { it.captureTime }
    }

    override fun thumbnail(file: CameraFile): ByteArray? =
        runCatching { ptp.operation(GET_THUMB, file.handle).takeIf { it.ok && it.data.isNotEmpty() }?.data }.getOrNull()

    override fun download(
        file: CameraFile,
        target: ParcelFileDescriptor,
        cancelled: AtomicBoolean,
        onProgress: (Long) -> Unit,
        startAt: Long,
    ) {
        val out = FileOutputStream(target.fileDescriptor)
        out.channel.position(startAt)
        var offset = startAt
        if (startAt > 0) Log.i(TAG, "Carrying on with ${file.name} at $startAt of ${file.size} bytes")
        val counting = object : OutputStream() {
            override fun write(b: Int) { out.write(b); offset++ }
            override fun write(b: ByteArray, off: Int, len: Int) {
                out.write(b, off, len)
                offset += len
                onProgress(offset)
            }
        }
        val chunk = CHUNK
        val started = SystemClock.elapsedRealtime()
        ptp.readTimeoutMs = DOWNLOAD_READ_TIMEOUT_MS
        try {
            while (offset < file.size) {
                if (cancelled.get()) throw CancellationException()
                val want = min(chunk, file.size - offset).toInt()
                val before = offset
                val result = ptp.operation(
                    GET_PARTIAL_LARGE_OBJECT, file.handle, offset.toInt(), (offset ushr 32).toInt(), want,
                    sink = counting,
                )
                if (!result.ok || offset == before) throw IOException(tr(R.string.err_transfer_failed, file.name))
            }
        } finally {
            ptp.readTimeoutMs = PtpIp.DEFAULT_READ_TIMEOUT_MS
        }
        out.flush()
        val seconds = (SystemClock.elapsedRealtime() - started) / 1000.0
        val got = file.size - startAt
        Log.i(TAG, "Downloaded ${file.name}: $got bytes in %.1f s (%.2f MB/s), parts of %d MB".format(
            seconds, got / seconds / 1e6, chunk / (1024 * 1024)))
    }

    private var relisted: List<CameraFile>? = null

    /** Lists the folders from the root down to [handle]'s folder, then describes the file. */
    private fun openFolders(handle: Int): PtpData.ObjectInfo? {
        val chain = ArrayList<Int>()
        var parent = parents[handle] ?: return null
        while (parent != ROOT && chain.size < 8) {
            chain += parent
            parent = parents[parent] ?: return null
        }
        handles(ROOT)
        chain.asReversed().forEach { handles(it) }
        val result = ptp.operation(GET_OBJECT_INFO, handle)
        return (if (result.ok) PtpData.objectInfo(result.data) else null).also {
            Log.i(TAG, "Listed ${chain.size} folders above the file; camera now says ${it?.name}")
        }
    }

    private fun sameFile(info: PtpData.ObjectInfo, file: CameraFile): Boolean {
        val sizeMatches = info.size == file.size || (info.size == 0xFFFFFFFFL && file.size >= 0xFFFFFFFFL)
        return sizeMatches && PtpData.parseDate(info.captureDate ?: info.modificationDate) == file.captureTime
    }

    /** Checks the file is still under its number; if not, reads the card once and looks it up. */
    override fun relocate(file: CameraFile): CameraFile? {
        val result = ptp.operation(GET_OBJECT_INFO, file.handle)
        var info = if (result.ok) PtpData.objectInfo(result.data) else null
        if (info == null || info.name.isEmpty()) {
            // Right after connecting, the camera describes a file only once its folder has been
            // listed. List just the folders above it rather than the whole card.
            info = openFolders(file.handle)
        }
        // Same file under the same number: same name, or (if the name reads differently) the
        // same size and date. Sony keeps numbers across sessions, so this is the usual case.
        if (info != null && (info.name.equals(file.name, ignoreCase = true) || sameFile(info, file))) return file
        Log.i(TAG, "${file.name} not found under its number (camera says ${info?.name}, ${info?.size} bytes, " +
            "answer %04X): reading the card again".format(result.code))
        val all = relisted ?: listFiles { }.also { relisted = it }
        return all.firstOrNull { it.key == file.key }
    }

    /**
     * Card space only. The battery level (GetDevicePropDesc 0x5001) is never answered by a
     * ZV-E10 in contents transfer mode: asking hangs the whole connection. The remote control
     * session reports the battery instead.
     */
    override fun status(): CameraStatus = runCatching {
        val storageInfo = ptp.operation(GET_STORAGE_INFO, storage).takeIf { it.ok }?.data?.let(PtpData::storageInfo)
        CameraStatus(null, storageInfo?.second, storageInfo?.first)
    }.getOrDefault(CameraStatus())

    override fun close() = ptp.close()
    override fun abort() = ptp.abort()
    override val alive: Boolean get() = ptp.alive
    override var firmware: String? = null
        private set

    private fun handles(parent: Int): IntArray {
        val r = ptp.operation(GET_OBJECT_HANDLES, storage, 0, parent)
        return if (r.ok) PtpData.intArray(r.data) else IntArray(0)
    }

    /** Files over 4 GB report 0xFFFFFFFF; ask for the 64-bit ObjectSize property instead. */
    private fun largeSize(handle: Int): Long {
        val r = ptp.operation(GET_OBJECT_PROP_VALUE, handle, PROP_OBJECT_SIZE)
        return if (r.ok && r.data.size >= 8) ByteBuffer.wrap(r.data).order(ByteOrder.LITTLE_ENDIAN).long else 0L
    }

    private fun check(ok: Boolean, message: String) { if (!ok) throw IOException(message) }

    companion object {
        private const val TAG = "ShutterBuddy"
        /** Each object's folder, from the last card listing: object numbers stay the same across connections. */
        private val parents = java.util.concurrent.ConcurrentHashMap<Int, Int>()
        /** A healthy camera pauses up to ~13 s per 8 MB part; past this it has stopped sending. */
        private const val DOWNLOAD_READ_TIMEOUT_MS = 20_000
        private const val GET_DEVICE_INFO = 0x1001
        private const val GET_STORAGE_IDS = 0x1004
        private const val GET_OBJECT_HANDLES = 0x1007
        private const val GET_OBJECT_INFO = 0x1008
        private const val GET_THUMB = 0x100A
        private const val GET_STORAGE_INFO = 0x1005
        private const val GET_DEVICE_PROP_DESC = 0x1014
        const val PROP_BATTERY_LEVEL = 0x5001
        private const val GET_OBJECT_PROP_VALUE = 0x9803
        private const val SDIO_CONNECT = 0x9201
        private const val SDIO_GET_EXT_DEVICE_INFO = 0x9202
        private const val SDIO_OPEN_SESSION = 0x9210
        private const val GET_PARTIAL_LARGE_OBJECT = 0x9211
        private const val SET_CONTENTS_TRANSFER_MODE = 0x9212
        private const val FUNCTION_CONTENTS_TRANSFER = 1
        private const val PROTOCOL_VERSION = 300
        private const val PROP_OBJECT_SIZE = 0xDC04
        private const val FORMAT_ASSOCIATION = 0x3001
        private const val ROOT = -1
        /** Bigger pieces mean fewer requests: the camera takes a moment to start each one. */
        /**
         * Part size per request. Tried 1, 4, 8 and 16 MB on 12 RAW files (Dec 2026): the camera's
         * own pauses swamp the difference; 16 MB came out a little ahead (1.6 vs 1.0-1.4 MB/s).
         */
        private const val CHUNK = 16L * 1024 * 1024

        fun open(factory: SocketFactory, host: String): WifiCamera {
            val ptp = PtpIp.connect(factory, host, "ShutterBuddy")
            val cam = WifiCamera(ptp)
            try {
                return cam.also { it.start() }
            } catch (e: Exception) {
                Diagnostics.record("wifi-import", cam.report + "Failed: ${e.message}")
                ptp.close()
                throw e
            }
        }

        fun mediaKind(name: String): MediaKind? = when (name.substringAfterLast('.', "").uppercase()) {
            "JPG", "JPEG", "HIF", "HEIF" -> MediaKind.PHOTO
            "ARW" -> MediaKind.RAW
            "MP4", "MOV", "MTS" -> MediaKind.VIDEO
            else -> null
        }
    }
}

/** Parsing of PTP datasets. */
object PtpData {
    class ObjectInfo(
        val format: Int,
        val size: Long,
        val parent: Int,
        val name: String,
        val captureDate: String?,
        val modificationDate: String?,
    )

    fun intArray(data: ByteArray): IntArray {
        if (data.size < 4) return IntArray(0)
        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val n = bb.int
        if (n < 0 || data.size < 4 + 4L * n) return IntArray(0)
        return IntArray(n) { bb.int }
    }

    fun objectInfo(data: ByteArray): ObjectInfo? = runCatching {
        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val format = bb.getShort(4).toInt() and 0xFFFF
        val size = bb.getInt(8).toLong() and 0xFFFFFFFFL
        val parent = bb.getInt(38)
        bb.position(52)
        val name = string(bb)
        val capture = string(bb).ifEmpty { null }
        val modified = string(bb).ifEmpty { null }
        ObjectInfo(format, size, parent, name, capture, modified)
    }.getOrNull()

    private fun string(bb: ByteBuffer): String {
        if (!bb.hasRemaining()) return ""
        val chars = bb.get().toInt() and 0xFF
        if (chars == 0) return ""
        val bytes = ByteArray(chars * 2).also { bb.get(it) }
        return String(bytes, Charsets.UTF_16LE).trimEnd('\u0000')
    }

    /** StorageInfo dataset: (capacity, free bytes). */
    fun storageInfo(data: ByteArray): Pair<Long, Long>? {
        if (data.size < 22) return null
        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        // Over Wi-Fi a ZV-E10 reports 0 for both: unknown rather than a full card.
        return (bb.getLong(6) to bb.getLong(14)).takeIf { it.first > 0 }
    }

    /**
     * Battery level from a DevicePropDesc dataset for BatteryLevel (0x5001), as a percentage.
     * Cameras give a range (often 0–100, sometimes a few bars); scale the current value in it.
     */
    fun batteryPercent(data: ByteArray): Int? = runCatching {
        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        if ((bb.getShort(0).toInt() and 0xFFFF) != 0x5001) return null
        val type = bb.getShort(2).toInt() and 0xFFFF
        val size = when (type) { 1, 2 -> 1; 3, 4 -> 2; 5, 6 -> 4; else -> return null }
        fun value(at: Int): Int = when (size) {
            1 -> if (type == 1) data[at].toInt() else data[at].toInt() and 0xFF
            2 -> if (type == 3) bb.getShort(at).toInt() else bb.getShort(at).toInt() and 0xFFFF
            else -> bb.getInt(at)
        }
        var at = 5 + size // code, type, get/set, factory default
        val current = value(at); at += size
        val form = data[at].toInt(); at += 1
        if (form == 1 && data.size >= at + 2 * size) {
            val min = value(at); val max = value(at + size)
            if (max > min) return ((current - min) * 100 / (max - min)).coerceIn(0, 100)
        }
        current.takeIf { it in 0..100 }
    }.getOrNull()

    private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")

    /**
     * A PTP date ("20210714T204954", maybe with tenths or a zone suffix) as the camera's clock
     * time, stored like Android stores MTP dates: read in the phone's time zone.
     */
    fun parseDate(text: String?, zone: ZoneId = ZoneId.systemDefault()): Long {
        if (text == null || text.length < 15) return 0L
        return runCatching {
            LocalDateTime.parse(text.substring(0, 15), DATE).atZone(zone).toInstant().toEpochMilli()
        }.getOrDefault(0L)
    }
}
