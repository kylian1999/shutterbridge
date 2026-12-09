package io.github.kylian1999.shutterbridge.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** One of "your cameras": how to reach it and what it last reported. */
data class CameraProfile(
    val id: String,
    /** Name the user gave it; empty means "use the model". */
    val name: String = "",
    val model: String = "",
    val bleAddress: String = "",
    val bleName: String = "",
    val wifiSsid: String = "",
    val wifiPassword: String = "",
    val locationToCamera: Boolean = false,
    val battery: Int? = null,
    val freeBytes: Long? = null,
    val capacityBytes: Long? = null,
    val via: String = "",
    val lastSeen: Long = 0,
) {
    val label: String get() = name.ifBlank { model.ifBlank { bleName.ifBlank { "Camera" } } }
}

data class CameraList(val cameras: List<CameraProfile> = emptyList(), val activeId: String? = null) {
    val active: CameraProfile? get() = cameras.firstOrNull { it.id == activeId }
}

/**
 * The list of cameras. The active camera's connection details are mirrored in [AppSettings]
 * (bleAddress, wifiSsid, …), which is what the rest of the app reads; switching cameras
 * copies the chosen camera's details into the settings.
 */
object CameraStore {
    private const val PREFS = "cameras"
    private val _state = MutableStateFlow(CameraList())
    private var loaded = false

    fun state(context: Context): StateFlow<CameraList> {
        current(context)
        return _state
    }

    @Synchronized
    fun current(context: Context): CameraList {
        if (!loaded) {
            loaded = true
            _state.value = load(context) ?: migrate(context)
        }
        return _state.value
    }

    /** First start after the update: turn the one camera the app knew into the first list entry. */
    private fun migrate(context: Context): CameraList {
        val s = Settings(context).state.value
        val status = StatusStore.load(context)
        if (s.bleAddress.isBlank() && s.wifiSsid.isBlank() && status.model.isBlank()) return CameraList()
        val p = CameraProfile(
            id = newId(), model = status.model, bleAddress = s.bleAddress, bleName = s.bleName,
            wifiSsid = s.wifiSsid, wifiPassword = s.wifiPassword, locationToCamera = s.locationToCamera,
            battery = status.battery, freeBytes = status.freeBytes, capacityBytes = status.capacityBytes,
            via = status.via, lastSeen = status.time,
        )
        return CameraList(listOf(p), p.id).also { save(context, it) }
    }

    /** Called after every settings change: keeps the active camera's details in step. */
    @Synchronized
    fun syncFromSettings(context: Context, s: AppSettings) {
        val list = current(context)
        val active = list.active
        if (active == null) {
            if (s.bleAddress.isBlank() && s.wifiSsid.isBlank()) return
            val p = CameraProfile(newId()).withSettings(s)
            set(context, CameraList(list.cameras + p, p.id))
            return
        }
        val updated = active.withSettings(s)
        if (updated != active) set(context, list.copy(cameras = list.cameras.map { if (it.id == active.id) updated else it }))
    }

    /**
     * A camera connected over USB or Wi-Fi. It is the active camera if that one has this model
     * (or no model yet), otherwise a known camera of this model, otherwise a new one; it becomes active.
     */
    fun seen(context: Context, model: String, via: String, battery: Int?, free: Long?, capacity: Long?) {
        val target: CameraProfile
        synchronized(this) {
            val list = current(context)
            val active = list.active
            val match = when {
                active != null && (model.isBlank() || active.model.isBlank() || active.model == model) -> active
                else -> list.cameras.firstOrNull { it.model == model }
            }
            val base = match ?: CameraProfile(newId())
            target = base.copy(
                model = model.ifBlank { base.model }, via = via, lastSeen = System.currentTimeMillis(),
                battery = battery ?: base.battery, freeBytes = free ?: base.freeBytes, capacityBytes = capacity ?: base.capacityBytes,
            )
            val cameras = if (match == null) list.cameras + target else list.cameras.map { if (it.id == target.id) target else it }
            set(context, list.copy(cameras = cameras))
        }
        if (_state.value.activeId != target.id) activate(context, target.id)
    }

    /** Makes [id] the active camera: its details move into the settings. */
    fun activate(context: Context, id: String) {
        val p: CameraProfile
        synchronized(this) {
            val list = current(context)
            p = list.cameras.firstOrNull { it.id == id } ?: return
            set(context, list.copy(activeId = id))
        }
        Settings(context).update {
            it.copy(bleAddress = p.bleAddress, bleName = p.bleName, wifiSsid = p.wifiSsid,
                wifiPassword = p.wifiPassword, locationToCamera = p.locationToCamera)
        }
        StatusStore.show(context, LastStatus(p.model, p.battery, p.freeBytes, p.capacityBytes, null, p.via, p.lastSeen))
    }

    /** Adds an empty camera and makes it active, ready to pair or to enter its Wi-Fi details. */
    fun add(context: Context): String {
        val p = CameraProfile(newId())
        synchronized(this) {
            val list = current(context)
            set(context, list.copy(cameras = list.cameras + p))
        }
        activate(context, p.id)
        return p.id
    }

    @Synchronized
    fun rename(context: Context, id: String, name: String) {
        val list = current(context)
        set(context, list.copy(cameras = list.cameras.map { if (it.id == id) it.copy(name = name.trim()) else it }))
    }

    /** Removes a camera; if it was active, the next one becomes active (or none). */
    fun remove(context: Context, id: String) {
        val next: String?
        val wasActive: Boolean
        synchronized(this) {
            val list = current(context)
            val rest = list.cameras.filter { it.id != id }
            wasActive = list.activeId == id
            next = if (wasActive) rest.firstOrNull()?.id else list.activeId
            set(context, CameraList(rest, if (wasActive) null else list.activeId))
        }
        if (!wasActive) return
        if (next != null) {
            activate(context, next)
        } else {
            Settings(context).update { it.copy(bleAddress = "", bleName = "", wifiSsid = "", wifiPassword = "", locationToCamera = false) }
            StatusStore.show(context, LastStatus())
        }
    }

    fun byAddress(context: Context, address: String): CameraProfile? =
        current(context).cameras.firstOrNull { it.bleAddress.isNotBlank() && it.bleAddress.equals(address, ignoreCase = true) }

    private fun CameraProfile.withSettings(s: AppSettings) = copy(
        bleAddress = s.bleAddress, bleName = s.bleName, wifiSsid = s.wifiSsid,
        wifiPassword = s.wifiPassword, locationToCamera = s.locationToCamera,
    )

    private fun set(context: Context, list: CameraList) {
        _state.value = list
        save(context, list)
    }

    private fun newId() = UUID.randomUUID().toString()

    private fun load(context: Context): CameraList? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val json = prefs.getString("list", null) ?: return null
        return runCatching {
            val arr = JSONArray(json)
            val cameras = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                CameraProfile(
                    id = o.getString("id"), name = o.optString("name"), model = o.optString("model"),
                    bleAddress = o.optString("bleAddress"), bleName = o.optString("bleName"),
                    wifiSsid = o.optString("wifiSsid"), wifiPassword = o.optString("wifiPassword"),
                    locationToCamera = o.optBoolean("locationToCamera"),
                    battery = if (o.has("battery")) o.getInt("battery") else null,
                    freeBytes = if (o.has("free")) o.getLong("free") else null,
                    capacityBytes = if (o.has("capacity")) o.getLong("capacity") else null,
                    via = o.optString("via"), lastSeen = o.optLong("lastSeen"),
                )
            }
            CameraList(cameras, prefs.getString("active", null))
        }.getOrNull()
    }

    private fun save(context: Context, list: CameraList) {
        val arr = JSONArray()
        list.cameras.forEach { p ->
            arr.put(JSONObject().apply {
                put("id", p.id); put("name", p.name); put("model", p.model)
                put("bleAddress", p.bleAddress); put("bleName", p.bleName)
                put("wifiSsid", p.wifiSsid); put("wifiPassword", p.wifiPassword)
                put("locationToCamera", p.locationToCamera)
                p.battery?.let { put("battery", it) }
                p.freeBytes?.let { put("free", it) }
                p.capacityBytes?.let { put("capacity", it) }
                put("via", p.via); put("lastSeen", p.lastSeen)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("list", arr.toString()).putString("active", list.activeId).apply()
    }
}
