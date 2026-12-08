package io.github.kylian1999.shutterbridge.data

import android.content.Context
import android.content.Intent
import android.os.Build
import io.github.kylian1999.shutterbridge.App
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What each connection learned about the camera: model, firmware and the operations,
 * settings and Bluetooth services it offers. People with another camera share this report
 * so support can be added. It holds no serial numbers, addresses, network names or passwords.
 */
object Diagnostics {
    private const val PREFS = "diagnostics"
    private const val MAX_LINES = 400

    /** Saves what one connection type learned, replacing its previous report. */
    fun record(channel: String, lines: List<String>) {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date())
        val text = (listOf("[$channel] $stamp") + lines.take(MAX_LINES)).joinToString("\n")
        runCatching {
            App.instance.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(channel, text).apply()
        }
    }

    /** Adds one line, such as an error, to a channel's report. */
    fun note(channel: String, line: String) {
        val prefs = runCatching { App.instance.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }.getOrNull() ?: return
        val old = prefs.getString(channel, null) ?: "[$channel]"
        prefs.edit().putString(channel, "$old\n$line").apply()
    }

    fun hasAny(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.isNotEmpty()

    fun report(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        val head = listOf(
            "Shutterbridge $version",
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}",
        )
        val sections = listOf("usb", "wifi-import", "wifi-remote", "bluetooth").mapNotNull { prefs.getString(it, null) }
        return (head + "" + sections.joinToString("\n\n")).joinToString("\n")
    }

    fun share(context: Context) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Shutterbridge camera report")
            .putExtra(Intent.EXTRA_TEXT, report(context))
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun hex(codes: Collection<Int>): String = codes.sorted().joinToString(" ") { "%04X".format(it) }
}

/** The standard PTP DeviceInfo dataset (operation 0x1001), minus the serial number. */
data class PtpDeviceInfo(
    val vendorExtension: Int,
    val vendorExtensionVersion: Int,
    val operations: Set<Int>,
    val events: Set<Int>,
    val properties: Set<Int>,
    val manufacturer: String,
    val model: String,
    val version: String,
) {
    fun describe(): List<String> = listOf(
        "Model: $manufacturer $model, firmware $version",
        "Vendor extension: 0x%08X v%d".format(vendorExtension, vendorExtensionVersion),
        "Operations: ${Diagnostics.hex(operations)}",
        "Events: ${Diagnostics.hex(events)}",
        "Properties: ${Diagnostics.hex(properties)}",
    )

    companion object {
        fun parse(data: ByteArray): PtpDeviceInfo? = runCatching {
            val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            fun u16() = bb.short.toInt() and 0xFFFF
            fun str(): String {
                val n = bb.get().toInt() and 0xFF
                if (n == 0) return ""
                val chars = CharArray(n) { bb.short.toInt().toChar() }
                return String(chars).trimEnd('\u0000')
            }
            fun list(): Set<Int> = List(bb.int) { u16() }.toSet()
            u16() // standard version
            val ext = bb.int
            val extVersion = u16()
            str() // vendor extension description
            u16() // functional mode
            val ops = list(); val events = list(); val props = list()
            list(); list() // capture and image formats
            PtpDeviceInfo(ext, extVersion, ops, events, props, str(), str(), str())
        }.getOrNull()
    }
}
