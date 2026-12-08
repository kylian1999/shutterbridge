package nl.zvcompanion.camera

import java.io.Closeable

/** A connected camera, over USB or Wi-Fi. Not thread-safe: call it from one thread only. */
interface CameraSource : FileSource, Closeable {
    val model: String
    val viaWifi: Boolean

    /** Lists all photos and videos on the card, newest first. */
    fun listFiles(onProgress: (Int) -> Unit): List<CameraFile>

    /** JPEG thumbnail bytes, or null if the camera has none. */
    fun thumbnail(file: CameraFile): ByteArray?
}
