package io.github.kylian1999.shutterbridge.data

import android.content.Context
import io.github.kylian1999.shutterbridge.camera.CameraFile
import io.github.kylian1999.shutterbridge.camera.MediaKind
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * What the app saw on a camera's card last time, so the gallery shows at once while the card
 * is read again. Files from the cache have no handle (-1): they can be looked at, not imported.
 */
object CardCache {
    private fun file(context: Context, model: String) =
        File(File(context.filesDir, "cards").apply { mkdirs() }, hash(model.ifBlank { "camera" }) + ".json")

    fun load(context: Context, model: String): List<CameraFile> = runCatching {
        val f = file(context, model)
        if (!f.exists()) return emptyList()
        val arr = JSONArray(f.readText())
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            CameraFile(
                handle = -1,
                name = o.getString("n"),
                size = o.getLong("s"),
                captureTime = o.getLong("t"),
                kind = MediaKind.valueOf(o.getString("k")),
                thumbHandle = null,
            )
        }
    }.getOrDefault(emptyList())

    fun save(context: Context, model: String, files: List<CameraFile>) {
        runCatching {
            val arr = JSONArray()
            files.forEach { arr.put(JSONObject().put("n", it.name).put("s", it.size).put("t", it.captureTime).put("k", it.kind.name)) }
            val f = file(context, model)
            val tmp = File(f.path + ".tmp")
            tmp.writeText(arr.toString())
            tmp.renameTo(f)
        }
    }
}

/** Thumbnails on disk, by file (name, size, date): they stay valid across sessions. */
object ThumbCache {
    private const val MAX_BYTES = 150L * 1024 * 1024

    private fun dir(context: Context) = File(context.cacheDir, "thumbs").apply { mkdirs() }
    private fun file(context: Context, f: CameraFile) = File(dir(context), hash(f.key) + ".jpg")

    fun get(context: Context, f: CameraFile): ByteArray? =
        runCatching { file(context, f).takeIf { it.exists() }?.readBytes() }.getOrNull()

    fun put(context: Context, f: CameraFile, bytes: ByteArray) {
        runCatching { file(context, f).writeBytes(bytes) }
    }

    /** Keeps the cache under its size limit, dropping the oldest thumbnails first. */
    fun trim(context: Context) {
        runCatching {
            val files = dir(context).listFiles()?.sortedBy { it.lastModified() } ?: return
            var total = files.sumOf { it.length() }
            for (f in files) {
                if (total <= MAX_BYTES) break
                total -= f.length()
                f.delete()
            }
        }
    }
}

private fun hash(text: String): String =
    MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
