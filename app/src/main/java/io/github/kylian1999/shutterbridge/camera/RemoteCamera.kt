package io.github.kylian1999.shutterbridge.camera

import io.github.kylian1999.shutterbridge.data.Diagnostics
import io.github.kylian1999.shutterbridge.data.PtpDeviceInfo
import io.github.kylian1999.shutterbridge.tr
import io.github.kylian1999.shutterbridge.R
import android.util.Log
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.SocketFactory

/** One camera setting as the camera describes it. */
data class CameraProp(
    val code: Int,
    val type: Int,
    val writable: Boolean,
    val enabled: Boolean,
    val value: Long,
    /** Values the camera accepts now, for list settings. */
    val choices: List<Long> = emptyList(),
    val range: LongRange? = null,
    val step: Long = 1,
) {
    val canChange: Boolean get() = writable && enabled && (choices.size > 1 || range != null)
}

/**
 * A Sony camera in "Smartphone Connect" (remote) mode over Wi-Fi: settings, shutter, movie
 * recording and live view. Not thread-safe: call it from one thread.
 */
class RemoteCamera private constructor(private val ptp: PtpIp) : Closeable {
    var model: String = ptp.cameraName.ifBlank { "Camera" }
        private set
    private val report = ArrayList<String>()
    private val props = HashMap<Int, CameraProp>()

    private fun start() {
        val infoResult = ptp.operation(0x1001)
        if (!infoResult.ok) throw IOException(tr(R.string.err_not_responding))
        val info = PtpDeviceInfo.parse(infoResult.data)
        info?.model?.takeIf { it.isNotBlank() }?.let { model = it }
        report += info?.describe() ?: listOf("DeviceInfo unreadable (${infoResult.data.size} bytes)")
        report += "PTP/IP name: ${ptp.cameraName}"
        val open = ptp.operation(SDIO_OPEN_SESSION, 1, FUNCTION_REMOTE)
        report += "SDIO_OpenSession(remote): 0x%04X".format(open.code)
        if (!open.ok) {
            throw IOException(tr(if (info != null && SDIO_OPEN_SESSION !in info.operations) R.string.err_wifi_protocol_unsupported else R.string.err_not_smartphone_connect))
        }
        ptp.operation(SDIO_CONNECT, 1, 0, 0)
        ptp.operation(SDIO_CONNECT, 2, 0, 0)
        ptp.operation(SDIO_GET_EXT_DEVICE_INFO, 300)
        if (!ptp.operation(SDIO_CONNECT, 3, 0, 0).ok) throw IOException(tr(R.string.err_handshake))
        // The settings list fills a moment after the handshake.
        for (i in 0 until 10) {
            refresh()
            if (props.size > 10) break
            Thread.sleep(300)
        }
        report += "Settings (${props.size}): " + props.values.sortedBy { it.code }.joinToString(" ") {
            "%04X%s=%d".format(it.code, if (it.canChange) "*" else "", it.value)
        }
        val frame = runCatching { liveViewFrame() }.getOrNull()
        report += "Live view: ${frame?.let { "${it.size} byte JPEG" } ?: "none"}"
        Diagnostics.record("wifi-remote", report)
    }

    /** Reads settings that changed since the last call (the first call returns all) and merges them. */
    fun refresh(): Map<Int, CameraProp> {
        val r = ptp.operation(SDIO_GET_ALL_EXT_DEVICE_PROP_INFO, 1)
        if (r.ok) SonyProps.parseAll(r.data).forEach { props[it.code] = it }
        return HashMap(props)
    }

    fun setProp(code: Int, value: Long): Boolean {
        val prop = props[code] ?: return false
        val ok = ptp.operationOut(SDIO_SET_EXT_DEVICE_PROP_VALUE, SonyProps.encode(prop.type, value), code).ok
        if (!ok) Log.w(TAG, "Set %04X = %d refused".format(code, value))
        return ok
    }

    /** Presses (true) or releases (false) a camera button. */
    private fun button(code: Int, down: Boolean): Boolean =
        ptp.operationOut(SDIO_CONTROL_DEVICE, SonyProps.encode(0x0004, if (down) 2 else 1), code).ok

    /** Half press for focus, full press, release: one photo, saved on the card. */
    fun takePhoto(): Boolean {
        button(BUTTON_S1, true)
        Thread.sleep(350)
        val ok = button(BUTTON_S2, true)
        Thread.sleep(150)
        button(BUTTON_S2, false)
        button(BUTTON_S1, false)
        return ok
    }

    fun movie(start: Boolean): Boolean {
        val ok = button(BUTTON_MOVIE, true)
        Thread.sleep(100)
        button(BUTTON_MOVIE, false)
        Log.i(TAG, "Movie ${if (start) "start" else "stop"}: $ok")
        return ok
    }

    /** One live view frame as JPEG, or null when the camera has none ready. */
    fun liveViewFrame(): ByteArray? {
        val r = ptp.operation(GET_OBJECT, LIVE_VIEW_HANDLE)
        if (!r.ok || r.data.size < 8) return null
        return SonyProps.liveViewJpeg(r.data)
    }

    override fun close() = ptp.close()

    companion object {
        private const val TAG = "Shutterbridge"
        private const val GET_OBJECT = 0x1009
        private const val SDIO_CONNECT = 0x9201
        private const val SDIO_GET_EXT_DEVICE_INFO = 0x9202
        private const val SDIO_SET_EXT_DEVICE_PROP_VALUE = 0x9205
        private const val SDIO_CONTROL_DEVICE = 0x9207
        private const val SDIO_GET_ALL_EXT_DEVICE_PROP_INFO = 0x9209
        private const val SDIO_OPEN_SESSION = 0x9210
        private const val FUNCTION_REMOTE = 0
        private const val LIVE_VIEW_HANDLE = 0xFFFFC002.toInt()
        const val BUTTON_S1 = 0xD2C1
        const val BUTTON_S2 = 0xD2C2
        const val BUTTON_MOVIE = 0xD2C8

        fun open(factory: SocketFactory, host: String): RemoteCamera {
            val ptp = PtpIp.connect(factory, host, "Shutterbridge")
            val cam = RemoteCamera(ptp)
            try {
                return cam.also { it.start() }
            } catch (e: Exception) {
                Diagnostics.record("wifi-remote", cam.report + "Failed: ${e.message}")
                ptp.close()
                throw e
            }
        }
    }
}

/** Sony's extended property datasets, and how to show their values. */
object SonyProps {
    const val WHITE_BALANCE = 0x5005
    const val F_NUMBER = 0x5007
    const val FOCUS_MODE = 0x500A
    const val EXPOSURE_MODE = 0x500E
    const val EXPOSURE_BIAS = 0x5010
    const val SHUTTER = 0xD20D
    const val ISO = 0xD21E
    const val BATTERY = 0xD218
    const val SHOTS_LEFT = 0xD249
    const val MOVIE_RECORDING = 0xD21D

    private val SIZES = mapOf(1 to 1, 2 to 1, 3 to 2, 4 to 2, 5 to 4, 6 to 4, 7 to 8, 8 to 8)

    private fun read(bb: ByteBuffer, type: Int): Long = when (type) {
        1 -> bb.get().toLong()
        2 -> bb.get().toLong() and 0xFF
        3 -> bb.short.toLong()
        4 -> bb.short.toLong() and 0xFFFF
        5 -> bb.int.toLong()
        6 -> bb.int.toLong() and 0xFFFFFFFFL
        7, 8 -> bb.long
        0xFFFF -> { val n = bb.get().toInt() and 0xFF; bb.position(bb.position() + 2 * n); 0L }
        else -> if (type and 0x4000 != 0) {
            val n = bb.int
            repeat(n) { read(bb, type and 0x0FFF) }
            0L
        } else throw IOException("type %04x".format(type))
    }

    /** Parses SDIO_GetAllExtDevicePropInfo: a 64-bit count, then one descriptor per setting. */
    fun parseAll(data: ByteArray): List<CameraProp> {
        val out = ArrayList<CameraProp>()
        if (data.size < 8) return out
        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val count = bb.long
        try {
            repeat(count.toInt().coerceAtMost(1000)) {
                val code = bb.short.toInt() and 0xFFFF
                val type = bb.short.toInt() and 0xFFFF
                val getSet = bb.get().toInt()
                val enabled = bb.get().toInt()
                read(bb, type) // factory default
                val current = read(bb, type)
                when (bb.get().toInt()) {
                    1 -> {
                        val min = read(bb, type); val max = read(bb, type); val step = read(bb, type)
                        out += CameraProp(code, type, getSet == 1, enabled == 1, current,
                            range = if (max >= min) min..max else null, step = step.coerceAtLeast(1))
                    }
                    2 -> {
                        // Two lists: values that can be shown, and values that can be set now.
                        var settable = emptyList<Long>()
                        repeat(2) { i ->
                            val n = bb.short.toInt() and 0xFFFF
                            val values = List(n) { read(bb, type) }
                            if (i == 1) settable = values
                        }
                        out += CameraProp(code, type, getSet == 1, enabled == 1, current, choices = settable)
                    }
                    else -> out += CameraProp(code, type, getSet == 1, enabled == 1, current)
                }
            }
        } catch (e: Exception) {
            // Keep what was read; a later model may add a type we don't know.
        }
        return out
    }

    fun encode(type: Int, value: Long): ByteArray {
        val size = SIZES[type] ?: 4
        val bb = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        when (size) {
            1 -> bb.put(value.toByte())
            2 -> bb.putShort(value.toShort())
            4 -> bb.putInt(value.toInt())
            else -> bb.putLong(value)
        }
        return bb.array()
    }

    /** The JPEG inside a live view object: offset and size of the image come first. */
    fun liveViewJpeg(data: ByteArray): ByteArray? {
        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val offset = bb.getInt(0)
        val size = bb.getInt(4)
        if (offset < 8 || size <= 0 || offset.toLong() + size > data.size) return null
        return data.copyOfRange(offset, offset + size)
    }

    fun label(code: Int): String = when (code) {
        F_NUMBER -> tr(R.string.prop_aperture)
        SHUTTER -> tr(R.string.prop_shutter)
        ISO -> "ISO"
        EXPOSURE_BIAS -> tr(R.string.prop_exposure)
        WHITE_BALANCE -> tr(R.string.prop_wb)
        FOCUS_MODE -> tr(R.string.prop_focus)
        EXPOSURE_MODE -> tr(R.string.prop_mode)
        else -> "%04X".format(code)
    }

    /** A value as the camera would show it. */
    fun format(code: Int, value: Long): String = when (code) {
        F_NUMBER -> if (value == 0L || value >= 0xFFFE) "--" else "f/" + trim(value / 100.0)
        SHUTTER -> when {
            value == 0L -> "BULB"
            value == 0xFFFFFFFFL -> "--"
            else -> {
                val num = (value ushr 16) and 0xFFFF
                val den = value and 0xFFFF
                when {
                    den == 1L -> "${num}\""
                    num == 1L -> "1/$den"
                    num % den == 0L -> "${num / den}\""
                    else -> trim(num.toDouble() / den) + "\""
                }
            }
        }
        ISO -> {
            val iso = value and 0xFFFFFF
            if (iso == 0xFFFFFFL) "AUTO" else iso.toString()
        }
        EXPOSURE_BIAS -> {
            val v = value.toShort() / 1000.0
            when {
                v == 0.0 -> "±0"
                v > 0 -> "+" + trim(v)
                else -> "−" + trim(-v)
            }
        }
        WHITE_BALANCE -> when (value.toInt()) {
            0x0002 -> tr(R.string.wb_auto)
            0x0004 -> tr(R.string.wb_daylight)
            0x8011 -> tr(R.string.wb_shade)
            0x8010 -> tr(R.string.wb_cloudy)
            0x0006 -> tr(R.string.wb_incandescent)
            0x8001 -> tr(R.string.wb_fl_warm)
            0x8002 -> tr(R.string.wb_fl_cool)
            0x8003 -> tr(R.string.wb_fl_day_white)
            0x8004 -> tr(R.string.wb_fl_daylight)
            0x0007 -> tr(R.string.wb_flash)
            0x8030 -> tr(R.string.wb_underwater)
            0x8012 -> tr(R.string.wb_kelvin)
            0x8020, 0x8021, 0x8022, 0x8023 -> tr(R.string.wb_custom, value.toInt() - 0x801F)
            else -> "%04X".format(value)
        }
        FOCUS_MODE -> when (value.toInt()) {
            0x0001 -> "MF"
            0x0002 -> "AF-S"
            0x8004 -> "AF-C"
            0x8005 -> "AF-A"
            0x8006 -> "DMF"
            else -> "%04X".format(value)
        }
        EXPOSURE_MODE -> when (value.toInt()) {
            0x0001 -> "M"
            0x0002 -> "P"
            0x0003 -> "A"
            0x0004 -> "S"
            0x8000 -> "AUTO"
            0x8001 -> "AUTO+"
            0x8050 -> tr(R.string.mode_movie, "P")
            0x8051 -> tr(R.string.mode_movie, "A")
            0x8052 -> tr(R.string.mode_movie, "S")
            0x8053 -> tr(R.string.mode_movie, "M")
            0x8054 -> tr(R.string.mode_movie, "AUTO")
            0x8084 -> "S&Q P"
            0x8085 -> "S&Q A"
            0x8086 -> "S&Q S"
            0x8087 -> "S&Q M"
            else -> "%X".format(value)
        }
        else -> value.toString()
    }

    private fun trim(v: Double): String {
        val s = String.format(java.util.Locale.ROOT, "%.1f", v)
        val sep = java.text.DecimalFormatSymbols.getInstance().decimalSeparator
        return (if (s.endsWith(".0")) s.dropLast(2) else s).replace('.', sep)
    }
}
