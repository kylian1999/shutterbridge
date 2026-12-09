package io.github.kylian1999.shutterbridge.camera

import io.github.kylian1999.shutterbridge.data.Diagnostics
import io.github.kylian1999.shutterbridge.tr
import io.github.kylian1999.shutterbridge.R
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.mtp.MtpConstants
import android.mtp.MtpDevice
import android.mtp.MtpObjectInfo
import android.os.ParcelFileDescriptor
import android.system.Os
import android.util.Log
import java.io.Closeable
import java.io.FileOutputStream
import java.io.IOException
import java.util.ArrayDeque
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.min

enum class MediaKind { PHOTO, RAW, VIDEO }

data class CameraFile(
    val handle: Int,
    val name: String,
    val size: Long,
    /** Capture time as reported by the camera (camera clock, read in the phone's time zone). */
    val captureTime: Long,
    val kind: MediaKind,
    /** Separate thumbnail file on the card (Sony stores video thumbnails in M4ROOT/THMBNL). */
    val thumbHandle: Int?,
) {
    /** Identifies a file across sessions, to remember what was already imported. */
    val key: String get() = "$name|$size|$captureTime"
    val extension: String get() = name.substringAfterLast('.', "").uppercase()
}

/** Something files can be copied from: the camera over USB now, Wi-Fi later. */
interface FileSource {
    /** Copies [file] to [target], starting at byte [startAt] (to carry on after reconnecting). */
    fun download(file: CameraFile, target: ParcelFileDescriptor, cancelled: AtomicBoolean, onProgress: (Long) -> Unit, startAt: Long = 0)

    /** The same file in this session: after reconnecting the camera may number files differently. */
    fun relocate(file: CameraFile): CameraFile? = file
}

/**
 * A camera connected over USB in MTP mode. Not thread-safe: call it from one thread only.
 */
class MtpCamera private constructor(
    val device: UsbDevice,
    private val connection: UsbDeviceConnection,
    private val mtp: MtpDevice,
    /** Read before the MTP session opened: android.mtp has no call for device properties. */
    private val batteryPercent: Int?,
) : CameraSource {

    override val viaWifi: Boolean get() = false

    override val model: String =
        mtp.deviceInfo?.model?.takeIf { it.isNotBlank() } ?: device.productName ?: "Camera"

    private var partialReadWorks: Boolean? = null

    override val firmware: String? get() = mtp.deviceInfo?.version?.takeIf { it.isNotBlank() }

    /** Lists all photos and videos on every card. */
    override fun listFiles(onProgress: (Int) -> Unit): List<CameraFile> {
        val infos = HashMap<Int, MtpObjectInfo>()
        val visited = HashSet<Int>()
        var seen = 0
        var unreadable = 0

        for (storageId in mtp.storageIds ?: IntArray(0)) {
            // 0xFFFFFFFF = objects in the storage root; some devices only answer to 0.
            var roots = CameraIo.locked { mtp.getObjectHandles(storageId, 0, ROOT) } ?: IntArray(0)
            if (roots.isEmpty()) roots = CameraIo.locked { mtp.getObjectHandles(storageId, 0, 0) } ?: IntArray(0)

            val queue = ArrayDeque<Pair<Int, Int>>() // handle to depth
            roots.forEach { queue.add(it to 0) }
            while (queue.isNotEmpty()) {
                val (handle, depth) = queue.removeFirst()
                if (!visited.add(handle)) continue
                val info = CameraIo.locked { mtp.getObjectInfo(handle) } ?: run { unreadable++; null } ?: continue
                infos[handle] = info
                onProgress(++seen)
                if (info.format == MtpConstants.FORMAT_ASSOCIATION) {
                    if (depth < MAX_DEPTH && info.name.uppercase() !in SKIPPED_FOLDERS) {
                        CameraIo.locked { mtp.getObjectHandles(storageId, 0, handle) }?.forEach { queue.add(it to depth + 1) }
                    }
                }
            }
        }

        // Video thumbnails: M4ROOT/THMBNL/C0001T01.JPG belongs to M4ROOT/CLIP/C0001.MP4
        val videoThumbs = HashMap<String, Int>()
        for ((handle, info) in infos) {
            val parent = infos[info.parent]?.name?.uppercase()
            val name = info.name.uppercase()
            if (parent == "THMBNL" && name.endsWith("T01.JPG")) {
                videoThumbs[name.removeSuffix("T01.JPG")] = handle
            }
        }

        val files = infos.mapNotNull { (handle, info) ->
            if (info.format == MtpConstants.FORMAT_ASSOCIATION) return@mapNotNull null
            if (infos[info.parent]?.name?.uppercase() == "THMBNL") return@mapNotNull null
            val ext = info.name.substringAfterLast('.', "").uppercase()
            val kind = when (ext) {
                "JPG", "JPEG", "HIF", "HEIF" -> MediaKind.PHOTO
                "ARW" -> MediaKind.RAW
                "MP4", "MOV", "MTS" -> MediaKind.VIDEO
                else -> return@mapNotNull null
            }
            val time = info.dateCreated.takeIf { it > 0 } ?: info.dateModified
            CameraFile(
                handle = handle,
                name = info.name,
                size = info.compressedSizeLong,
                captureTime = time,
                kind = kind,
                thumbHandle = if (kind == MediaKind.VIDEO)
                    videoThumbs[info.name.substringBeforeLast('.').uppercase()] else null,
            )
        }.sortedByDescending { it.captureTime }

        // Seen on a ZV-E10 with a damaged image database: the folders list thousands of
        // objects, but the camera cannot describe any of them.
        if (files.isEmpty() && unreadable > 0) {
            throw IOException(
                tr(R.string.err_db, unreadable)
            )
        }
        return files
    }

    /** JPEG thumbnail bytes, or null if the camera has none. */
    override fun thumbnail(file: CameraFile): ByteArray? = try { CameraIo.locked {
        if (file.thumbHandle != null) {
            val info = mtp.getObjectInfo(file.thumbHandle)
            info?.let { mtp.getObject(file.thumbHandle, it.compressedSize) }
        } else {
            mtp.getThumbnail(file.handle)
        }
    } } catch (e: Exception) {
        null
    }

    /**
     * Copies [file] to [target], reporting the bytes written so far. Reads in parts so that
     * progress can be shown; falls back to a single transfer if the camera does not support that.
     */
    override fun download(
        file: CameraFile,
        target: ParcelFileDescriptor,
        cancelled: AtomicBoolean,
        onProgress: (Long) -> Unit,
        startAt: Long,
    ) {
        val started = android.os.SystemClock.elapsedRealtime()
        downloadNow(file, target, cancelled, onProgress)
        val seconds = (android.os.SystemClock.elapsedRealtime() - started) / 1000.0
        Log.i(TAG, "Downloaded ${file.name} over USB: ${file.size} bytes in %.1f s (%.2f MB/s)".format(seconds, file.size / seconds / 1e6))
    }

    private fun downloadNow(
        file: CameraFile,
        target: ParcelFileDescriptor,
        cancelled: AtomicBoolean,
        onProgress: (Long) -> Unit,
    ) {
        // USB does not reconnect mid-import, so a download always starts at the beginning.
        if (file.size in 1 until MAX_PARTIAL_OFFSET && partialReadWorks != false) {
            val out = FileOutputStream(target.fileDescriptor)
            val buffer = ByteArray(CHUNK)
            var offset = 0L
            try {
                while (offset < file.size) {
                    if (cancelled.get()) throw CancellationException()
                    val want = min(CHUNK.toLong(), file.size - offset)
                    val read = CameraIo.locked { mtp.getPartialObject(file.handle, offset, want, buffer) }
                    if (read <= 0) throw IOException(tr(R.string.err_read_failed, file.name))
                    out.write(buffer, 0, read.toInt())
                    offset += read
                    onProgress(offset)
                }
                out.flush()
                partialReadWorks = true
                return
            } catch (e: IOException) {
                // Nothing written yet: the camera does not support partial reads. Try in one go.
                if (offset > 0 || partialReadWorks == true) throw e
                partialReadWorks = false
            }
        }

        // One transfer: watch the file grow to show progress.
        val done = AtomicBoolean(false)
        val watcher = thread(isDaemon = true) {
            while (!done.get()) {
                runCatching { onProgress(Os.fstat(target.fileDescriptor).st_size) }
                Thread.sleep(300)
            }
        }
        val ok = try {
            CameraIo.locked { mtp.importFile(file.handle, target) }
        } finally {
            done.set(true)
            watcher.join(500)
        }
        if (!ok) throw IOException(tr(R.string.err_transfer_failed, file.name))
        onProgress(file.size)
    }

    override fun status(): CameraStatus = CameraIo.locked { statusNow() }

    private fun statusNow(): CameraStatus {
        var free = 0L
        var capacity = 0L
        for (id in mtp.storageIds ?: IntArray(0)) {
            val info = mtp.getStorageInfo(id) ?: continue
            free += info.freeSpace
            capacity += info.maxCapacity
        }
        Log.i(TAG, "Status: battery $batteryPercent, free $free of $capacity")
        return CameraStatus(batteryPercent, free.takeIf { capacity > 0 }, capacity.takeIf { it > 0 })
    }

    override fun close() {
        runCatching { mtp.close() }
        runCatching { connection.close() }
    }

    companion object {
        const val SONY_VENDOR_ID = 0x054C
        private const val TAG = "ShutterBuddy"
        private const val OPEN_ATTEMPTS = 3
        private const val ROOT = -1 // 0xFFFFFFFF
        private const val MAX_DEPTH = 6
        private const val CHUNK = 4 * 1024 * 1024
        private const val MAX_PARTIAL_OFFSET = 0xFFFFFFFFL // GetPartialObject uses 32-bit offsets
        /** Proxy clips, database and system folders that hold nothing to import. */
        private val SKIPPED_FOLDERS = setOf("SUB", "AVF_INFO", "GENERAL", "MISC", "CUEUP", "TAKE", "SONY")

        fun isCamera(device: UsbDevice): Boolean =
            device.vendorId == SONY_VENDOR_ID ||
                (0 until device.interfaceCount).any {
                    device.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE
                }

        fun open(usb: UsbManager, device: UsbDevice): MtpCamera {
            val hasPtp = (0 until device.interfaceCount).any {
                device.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE
            }
            if (!hasPtp) throw IOException(
                tr(R.string.err_mass_storage)
            )
            // After an app kill or a refused request the camera's pipes can be stuck; MtpDevice
            // then "opens" but answers nothing. Clean up and try again, each time on a fresh
            // connection because closing an MtpDevice may take its connection with it.
            var battery: Int? = null
            for (attempt in 1..OPEN_ATTEMPTS) {
                val connection = usb.openDevice(device)
                    ?: throw IOException(tr(R.string.err_usb_open))
                recoverPipes(connection, device)
                if (attempt == 1 && battery == null) {
                    // Right after a reset the camera can refuse the first transfer; try twice.
                    battery = runCatching { readBattery(connection, device) }
                        .recoverCatching { Thread.sleep(300); recoverPipes(connection, device); readBattery(connection, device) }
                        .onFailure { Log.w(TAG, "Battery read failed: ${it.message}") }.getOrNull() ?: -1
                    Log.i(TAG, "Battery: $battery")
                    recoverPipes(connection, device) // leave no session behind for MtpDevice
                }
                val mtp = MtpDevice(device)
                if (!mtp.open(connection)) {
                    Log.w(TAG, "MtpDevice.open failed (attempt $attempt)")
                } else if (mtp.deviceInfo != null && mtp.storageIds != null) {
                    Log.i(TAG, "Connected to ${mtp.deviceInfo?.model} (attempt $attempt)")
                    mtp.deviceInfo?.let { d ->
                        Diagnostics.record("usb", listOf(
                            "Model: ${d.manufacturer} ${d.model}, firmware ${d.version}",
                            "USB: %04X:%04X".format(device.vendorId, device.productId),
                            "Operations: ${Diagnostics.hex(d.operationsSupported?.toList() ?: emptyList())}",
                            "Events: ${Diagnostics.hex(d.eventsSupported?.toList() ?: emptyList())}",
                            "Battery: ${battery ?: "?"}",
                        ))
                    }
                    return MtpCamera(device, connection, mtp, battery?.takeIf { it >= 0 })
                } else {
                    Log.w(TAG, "Camera did not answer after open (attempt $attempt)")
                    runCatching { mtp.close() }
                }
                runCatching { connection.close() }
                Thread.sleep(300L * attempt)
            }
            throw IOException(
                tr(R.string.err_usb_no_answer)
            )
        }

        /**
         * Brings the camera's bulk pipes back to a clean state. When an earlier session ended
         * badly (app killed, cable pulled, a request the camera refused) the ZV-E10 leaves both
         * bulk endpoints halted, and android.mtp.MtpDevice then fails every request without an
         * error. Clearing the halt and sending the still-image class reset fixes that.
         */
        private fun recoverPipes(conn: UsbDeviceConnection, device: UsbDevice) {
            val intf = (0 until device.interfaceCount).map { device.getInterface(it) }
                .firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE }
                ?: return
            if (!conn.claimInterface(intf, true)) return
            try {
                for (i in 0 until intf.endpointCount) {
                    val ep = intf.getEndpoint(i)
                    if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                        // CLEAR_FEATURE(ENDPOINT_HALT)
                        conn.controlTransfer(0x02, 0x01, 0, ep.address, null, 0, 1000)
                    }
                }
                // PTP class request: Device Reset
                conn.controlTransfer(0x21, 0x66, 0, intf.id, null, 0, 1000)
                waitUntilReady(conn, intf.id)
                // Throw away whatever is left of an answer to the previous session.
                val bulkIn = (0 until intf.endpointCount).map { intf.getEndpoint(it) }.firstOrNull {
                    it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_IN
                }
                if (bulkIn != null) {
                    val junk = ByteArray(16384)
                    var reads = 0
                    while (reads++ < 64 && conn.bulkTransfer(bulkIn, junk, junk.size, 50) > 0) Unit
                }
            } finally {
                conn.releaseInterface(intf)
            }
        }

        /**
         * One short raw PTP session: OpenSession, GetDevicePropDesc(BatteryLevel), CloseSession.
         * Returns the battery percentage, or null if the camera does not offer it.
         */
        private fun readBattery(conn: UsbDeviceConnection, device: UsbDevice): Int? {
            val intf = (0 until device.interfaceCount).map { device.getInterface(it) }
                .firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE } ?: return null
            val eps = (0 until intf.endpointCount).map { intf.getEndpoint(it) }.filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
            val out = eps.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT } ?: return null
            val inp = eps.firstOrNull { it.direction == UsbConstants.USB_DIR_IN } ?: return null
            if (!conn.claimInterface(intf, true)) return null
            try {
                fun transaction(code: Int, tid: Int, vararg params: Int): Pair<Int, ByteArray> {
                    val len = 12 + 4 * params.size
                    val cmd = java.nio.ByteBuffer.allocate(len).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        .putInt(len).putShort(1).putShort(code.toShort()).putInt(tid)
                    params.forEach { cmd.putInt(it) }
                    if (conn.bulkTransfer(out, cmd.array(), len, 1000) != len) throw IOException("send")
                    val buf = ByteArray(16384)
                    var data = ByteArray(0)
                    repeat(6) {
                        val n = conn.bulkTransfer(inp, buf, buf.size, 2000)
                        if (n < 12) throw IOException("read $n")
                        val bb = java.nio.ByteBuffer.wrap(buf, 0, n).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        val type = bb.getShort(4).toInt()
                        val rc = bb.getShort(6).toInt() and 0xFFFF
                        if (type == 2) data = buf.copyOfRange(12, n)
                        if (type == 3) return rc to data
                    }
                    throw IOException("no response")
                }
                val open = transaction(0x1002, 0, 1).first
                if (open != 0x2001 && open != 0x201E) return null
                val (rc, desc) = transaction(0x1014, 1, WifiCamera.PROP_BATTERY_LEVEL)
                runCatching { transaction(0x1003, 2) }
                Log.i(TAG, "BatteryLevel desc rc=%04x ".format(rc) + desc.joinToString(" ") { "%02x".format(it) })
                return if (rc == 0x2001) PtpData.batteryPercent(desc) else null
            } finally {
                conn.releaseInterface(intf)
            }
        }

        /** Polls the class Get Device Status request until the camera reports OK (0x2001). */
        private fun waitUntilReady(conn: UsbDeviceConnection, interfaceId: Int) {
            val status = ByteArray(32)
            repeat(20) {
                val n = conn.controlTransfer(0xA1, 0x67, 0, interfaceId, status, status.size, 1000)
                if (n >= 4 && (status[2].toInt() and 0xFF or (status[3].toInt() and 0xFF shl 8)) == 0x2001) return
                Thread.sleep(100)
            }
        }
    }
}
