package io.github.kylian1999.shutterbridge.camera

import java.io.Closeable

/** A connected camera, over USB or Wi-Fi. Not thread-safe: call it from one thread only. */
interface CameraSource : FileSource, Closeable {
    val model: String
    val viaWifi: Boolean

    /** Lists all photos and videos on the card, newest first. */
    fun listFiles(onProgress: (Int) -> Unit): List<CameraFile>

    /** JPEG thumbnail bytes, or null if the camera has none. */
    fun thumbnail(file: CameraFile): ByteArray?

    /** Battery and card space; fields the camera does not tell are null. */
    fun status(): CameraStatus

    /** Ends the connection at once, from any thread, even in the middle of a transfer. */
    fun abort() = close()

    /** False once the connection is lost; a new connection is needed then. */
    val alive: Boolean get() = true

    /** Firmware version the camera reported, if any. */
    val firmware: String? get() = null
}

data class CameraStatus(
    val batteryPercent: Int? = null,
    val freeBytes: Long? = null,
    val capacityBytes: Long? = null,
)
