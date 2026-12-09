package io.github.kylian1999.shutterbridge.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import io.github.kylian1999.shutterbridge.widget.Widgets

/** What the app last heard from the camera, for the overview and the home screen widget. */
data class LastStatus(
    val model: String = "",
    val battery: Int? = null,
    val freeBytes: Long? = null,
    val capacityBytes: Long? = null,
    val shotsLeft: Long? = null,
    val via: String = "",
    val time: Long = 0,
    val firmware: String = "",
    /** Photos and videos on the card, and how many of them are not on the phone yet. */
    val cardFiles: Int? = null,
    val newFiles: Int? = null,
    /** When the camera's card was last read. */
    val cardTime: Long = 0,
)

object StatusStore {
    private const val PREFS = "camera_status"
    private val _state = MutableStateFlow<LastStatus?>(null)

    fun state(context: Context): StateFlow<LastStatus?> {
        if (_state.value == null) _state.value = load(context)
        return _state
    }

    fun load(context: Context): LastStatus {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        fun long(k: String) = if (p.contains(k)) p.getLong(k, 0) else null
        return LastStatus(
            model = p.getString("model", "")!!,
            battery = if (p.contains("battery")) p.getInt("battery", 0) else null,
            freeBytes = long("free"),
            capacityBytes = long("capacity"),
            shotsLeft = long("shots"),
            via = p.getString("via", "")!!,
            time = p.getLong("time", 0),
            firmware = p.getString("firmware", "")!!,
            cardFiles = if (p.contains("cardFiles")) p.getInt("cardFiles", 0) else null,
            newFiles = if (p.contains("newFiles")) p.getInt("newFiles", 0) else null,
            cardTime = p.getLong("cardTime", 0),
        )
    }

    /** Saves the fields that are known; null fields keep their previous value. */
    fun save(context: Context, model: String, battery: Int?, free: Long?, capacity: Long?, shots: Long?, via: String) {
        val e = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        e.putString("model", model).putString("via", via).putLong("time", System.currentTimeMillis())
        battery?.let { e.putInt("battery", it) }
        free?.let { e.putLong("free", it) }
        capacity?.let { e.putLong("capacity", it) }
        shots?.let { e.putLong("shots", it) }
        e.apply()
        _state.value = load(context)
        Widgets.update(context)
        CameraStore.seen(context, model, via, battery, free, capacity)
    }

    /** What is on the card, after reading it; and the firmware the camera reported. */
    fun saveCard(context: Context, model: String, firmware: String?, files: Int, newFiles: Int) {
        val e = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (load(context).model != model) e.remove("battery").remove("shots")
        e.putString("model", model).putInt("cardFiles", files).putInt("newFiles", newFiles)
            .putLong("cardTime", System.currentTimeMillis())
        firmware?.let { e.putString("firmware", it) }
        e.apply()
        _state.value = load(context)
        Widgets.update(context)
    }

    /** Fewer files are new after an import. */
    fun updateNew(context: Context, newFiles: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("newFiles", newFiles).apply()
        _state.value = load(context)
    }

    /** Shows another camera's last status, e.g. after switching cameras. */
    fun show(context: Context, s: LastStatus) {
        val e = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear()
        e.putString("model", s.model).putString("via", s.via).putLong("time", s.time)
        s.battery?.let { e.putInt("battery", it) }
        s.freeBytes?.let { e.putLong("free", it) }
        s.capacityBytes?.let { e.putLong("capacity", it) }
        s.shotsLeft?.let { e.putLong("shots", it) }
        e.apply()
        _state.value = s
        Widgets.update(context)
    }
}
