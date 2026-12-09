package io.github.kylian1999.shutterbridge.ui

import io.github.kylian1999.shutterbridge.trp
import io.github.kylian1999.shutterbridge.tr
import io.github.kylian1999.shutterbridge.R
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.kylian1999.shutterbridge.camera.CameraFile
import io.github.kylian1999.shutterbridge.camera.CameraSource
import io.github.kylian1999.shutterbridge.camera.MediaKind
import io.github.kylian1999.shutterbridge.camera.MtpCamera
import io.github.kylian1999.shutterbridge.camera.WifiCamera
import io.github.kylian1999.shutterbridge.camera.WifiLink
import io.github.kylian1999.shutterbridge.data.ImportedStore
import io.github.kylian1999.shutterbridge.data.Settings
import io.github.kylian1999.shutterbridge.geo.CameraPairing
import io.github.kylian1999.shutterbridge.geo.FoundCamera
import io.github.kylian1999.shutterbridge.geo.CameraPresence
import io.github.kylian1999.shutterbridge.geo.LocationService
import io.github.kylian1999.shutterbridge.geo.TrackStore
import io.github.kylian1999.shutterbridge.transfer.ImportProgress
import io.github.kylian1999.shutterbridge.transfer.ImportResult
import io.github.kylian1999.shutterbridge.transfer.Importer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

sealed interface CameraState {
    data object NoCamera : CameraState
    data object WaitingForPermission : CameraState
    data class Reading(val count: Int, val viaWifi: Boolean = false) : CameraState
    data class Ready(
        val model: String,
        val files: List<CameraFile>,
        val viaWifi: Boolean = false,
        val status: io.github.kylian1999.shutterbridge.camera.CameraStatus = io.github.kylian1999.shutterbridge.camera.CameraStatus(),
        /** Not null while [files] is the list from last time and the card is read again (files read so far). */
        val refreshing: Int? = null,
    ) : CameraState
    data class Failed(val message: String, val viaWifi: Boolean = false) : CameraState
}

sealed interface ImportState {
    data object Idle : ImportState
    data class Running(val progress: ImportProgress?, val total: Int, val stopping: Boolean = false, val reconnecting: Boolean = false) : ImportState
    data class Done(val result: ImportResult) : ImportState
}

enum class Filter(@androidx.annotation.StringRes val labelId: Int) {
    ALL(R.string.filter_all), PHOTOS(R.string.filter_photos), VIDEOS(R.string.filter_videos), NEW(R.string.filter_new);

    val label: String get() = tr(labelId)
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val settings = Settings(app)
    val imported = ImportedStore(app)
    val pairing = CameraPairing(app)
    val remote = RemoteController(app, viewModelScope, settings)

    /** The import connection lives in [CameraSession], so an import goes on when the screen goes. */
    val cameraState: StateFlow<CameraState> = CameraSession.state
    val importState: StateFlow<ImportState> = CameraSession.importState

    /** Selected files, by key: a selection survives the card being read again. */
    private val _selection = MutableStateFlow<Set<String>>(emptySet())
    val selection: StateFlow<Set<String>> = _selection
    private val _filter = MutableStateFlow(Filter.ALL)
    val filter: StateFlow<Filter> = _filter
    private val _overview = MutableStateFlow(Overview())
    val overview: StateFlow<Overview> = _overview
    private val _mapData = MutableStateFlow<MapData?>(null)
    val mapData: StateFlow<MapData?> = _mapData
    private val _trackPoints = MutableStateFlow(0)
    val trackPoints: StateFlow<Int> = _trackPoints

    init {
        CameraSession.init(app)
        CameraSession.findCamera()
        viewModelScope.launch {
            remote.state.collect { s ->
                io.github.kylian1999.shutterbridge.data.DiagLog.trace("remote") {
                    when (s) {
                        is RemoteState.Failed -> "Failed: ${s.message}"
                        is RemoteState.Live -> "Live ${s.model}"
                        RemoteState.Connecting -> "Connecting"
                        RemoteState.Off -> "Off"
                    }
                }
            }
        }
        refreshTrackCount()
        // After an update Android forgets what to watch; ask again.
        CameraPresence.observeAll(app)
        // The route does not start by itself on opening the app: only the switch starts it.
        if (settings.state.value.tracking && !LocationService.running.value) {
            settings.update { it.copy(tracking = false) }
        }
    }

    fun findCamera() = CameraSession.findCamera()
    fun onDeviceAttached(device: UsbDevice) = CameraSession.onDeviceAttached(device)
    fun reload() = CameraSession.reload()

    /** Remote control and Wi-Fi import share the camera's single connection: one at a time. */
    fun connectRemote() {
        if (CameraSession.viaWifi || cameraState.value.let { it is CameraState.Reading && it.viaWifi }) disconnectWifi()
        remote.connect()
    }

    fun connectWifi() {
        if (remote.state.value !is RemoteState.Off) remote.disconnect()
        CameraSession.connectWifi()
    }

    fun disconnectWifi() = CameraSession.disconnectWifi()

    suspend fun thumbnail(file: CameraFile): ImageBitmap? = CameraSession.thumbnail(file)

    fun setFilter(f: Filter) { _filter.value = f }

    fun visibleFiles(all: List<CameraFile>, filter: Filter, importedKeys: Set<String>): List<CameraFile> {
        val s = settings.state.value
        return all.filter { f ->
            val isNew = f.key !in importedKeys
            (s.importRaw || f.kind != MediaKind.RAW) &&
                (!s.hideImported || isNew) &&
                when (filter) {
                    Filter.ALL -> true
                    Filter.PHOTOS -> f.kind != MediaKind.VIDEO
                    Filter.VIDEOS -> f.kind == MediaKind.VIDEO
                    Filter.NEW -> isNew
                }
        }
    }

    fun toggle(file: CameraFile) {
        _selection.value = _selection.value.let { if (file.key in it) it - file.key else it + file.key }
    }

    fun selectAll(files: List<CameraFile>) { _selection.value = files.map { it.key }.toSet() }
    fun clearSelection() { _selection.value = emptySet() }

    fun newFiles(): List<CameraFile> = CameraSession.newFiles()

    fun importSelected() {
        val ready = cameraState.value as? CameraState.Ready ?: return
        if (ready.refreshing != null) return
        val sel = _selection.value
        CameraSession.startImport(ready.files.filter { it.key in sel })
        _selection.value = emptySet()
    }

    fun importNew() = CameraSession.startImport(newFiles())
    fun cancelImport() = CameraSession.cancelImport()
    fun dismissImportResult() = CameraSession.dismissImportResult()

    fun setTracking(on: Boolean) {
        settings.update { it.copy(tracking = on) }
        val app = getApplication<Application>()
        if (on) LocationService.start(app) else LocationService.stop(app)
    }

    fun pairCamera(camera: FoundCamera) = pairing.pair(camera) { cam ->
        settings.update { it.copy(bleAddress = cam.address, bleName = cam.name, locationToCamera = true) }
        // Without "camera on = app active" the route carries the link; otherwise the screen
        // offers to set that up next, while the camera is still on.
        if (!CameraPresence.supported) setTracking(true)
    }

    fun setLocationToCamera(on: Boolean) {
        settings.update { it.copy(locationToCamera = on) }
        val app = getApplication<Application>()
        when {
            LocationService.active.value -> LocationService.start(app)
            on && !CameraPresence.isSetUp(app, settings.state.value.bleAddress) -> setTracking(true)
        }
    }

    /** Lets Android start the app when the camera turns on. [launch] shows Android's confirmation. */
    fun setUpCameraPresence(launch: (android.content.IntentSender) -> Unit, done: (Boolean) -> Unit) {
        val app = getApplication<Application>()
        CameraPresence.setUp(app, settings.state.value.bleAddress, launch) { ok ->
            if (ok) {
                settings.update { it.copy(autoStart = true) }
                // The camera is on right now (it had to be, to set this up): start the session.
                LocationService.cameraPresent(app, true)
            }
            done(ok)
        }
    }

    fun setAutoStart(on: Boolean) {
        settings.update { it.copy(autoStart = on) }
        if (!on && LocationService.active.value) LocationService.cameraPresent(getApplication(), false)
    }

    fun forgetCamera() {
        CameraPresence.remove(getApplication(), settings.state.value.bleAddress)
        settings.update { it.copy(bleAddress = "", bleName = "", locationToCamera = false) }
        pairing.reset()
        if (LocationService.active.value) LocationService.start(getApplication())
    }

    // ---------- Your cameras ----------

    val cameras = io.github.kylian1999.shutterbridge.data.CameraStore.state(app)

    /** Switches to another saved camera: its Bluetooth link and Wi-Fi details take over. */
    fun selectCamera(id: String) {
        val app = getApplication<Application>()
        if (io.github.kylian1999.shutterbridge.data.CameraStore.current(app).activeId == id) return
        if (CameraSession.viaWifi) disconnectWifi()
        io.github.kylian1999.shutterbridge.data.CameraStore.activate(app, id)
        afterCameraChange()
    }

    private var addingId: String? = null
    private var beforeAdding: String? = null

    /** Starts setting up a new camera: an empty one becomes active, ready to pair and set up Wi-Fi. */
    fun startAddCamera() {
        if (addingId != null) return
        val app = getApplication<Application>()
        if (CameraSession.viaWifi) disconnectWifi()
        val store = io.github.kylian1999.shutterbridge.data.CameraStore
        beforeAdding = store.current(app).activeId
        addingId = store.add(app)
        afterCameraChange()
    }

    /** Saves the new camera with its name and Wi-Fi details (Bluetooth was paired on the way). */
    fun finishAddCamera(name: String, ssid: String, password: String) {
        val id = addingId ?: return
        if (ssid.isNotBlank()) settings.update { it.copy(wifiSsid = ssid.trim(), wifiPassword = password.trim()) }
        if (name.isNotBlank()) renameCamera(id, name)
        addingId = null
        beforeAdding = null
    }

    /** Leaves the setup: the half-made camera goes and the previous one is active again. */
    fun cancelAddCamera() {
        val id = addingId ?: return
        addingId = null
        val app = getApplication<Application>()
        val store = io.github.kylian1999.shutterbridge.data.CameraStore
        removePresenceIfUnused(id)
        store.remove(app, id)
        beforeAdding?.let { store.activate(app, it) }
        beforeAdding = null
        afterCameraChange()
    }

    fun renameCamera(id: String, name: String) =
        io.github.kylian1999.shutterbridge.data.CameraStore.rename(getApplication(), id, name)

    fun removeCamera(id: String) {
        val app = getApplication<Application>()
        val store = io.github.kylian1999.shutterbridge.data.CameraStore
        removePresenceIfUnused(id)
        val wasActive = store.current(app).activeId == id
        if (wasActive && CameraSession.viaWifi) disconnectWifi()
        store.remove(app, id)
        if (wasActive) afterCameraChange()
    }

    /** Forgets the companion link of camera [id], unless another saved camera is the same body. */
    private fun removePresenceIfUnused(id: String) {
        val app = getApplication<Application>()
        val list = io.github.kylian1999.shutterbridge.data.CameraStore.current(app).cameras
        val address = list.firstOrNull { it.id == id }?.bleAddress?.takeIf { it.isNotBlank() } ?: return
        if (list.none { it.id != id && it.bleAddress.equals(address, ignoreCase = true) }) CameraPresence.remove(app, address)
    }

    private fun afterCameraChange() {
        val app = getApplication<Application>()
        pairing.reset()
        CameraPresence.observeAll(app)
        if (LocationService.active.value) LocationService.start(app)
        loadOverview()
    }

    fun loadOverview() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _overview.value = loadOverview(getApplication(), imported.keys.value.size)
        }
    }

    fun loadMap() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val dir = getApplication<Application>().filesDir
            _mapData.value = MapData(TrackStore.load(dir).fixes, io.github.kylian1999.shutterbridge.data.MediaLog.load(dir))
        }
    }

    fun refreshTrackCount() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _trackPoints.value = TrackStore.load(getApplication<Application>().filesDir).size
        }
    }

    fun clearTrack() {
        TrackStore.clear(getApplication<Application>().filesDir)
        _trackPoints.value = 0
    }

    override fun onCleared() {
        pairing.reset()
        remote.disconnect()
    }
}
