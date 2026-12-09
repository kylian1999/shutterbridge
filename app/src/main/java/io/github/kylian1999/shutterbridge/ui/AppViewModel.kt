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
    ) : CameraState
    data class Failed(val message: String, val viaWifi: Boolean = false) : CameraState
}

sealed interface ImportState {
    data object Idle : ImportState
    data class Running(val progress: ImportProgress?) : ImportState
    data class Done(val result: ImportResult) : ImportState
}

enum class Filter(@androidx.annotation.StringRes val labelId: Int) {
    ALL(R.string.filter_all), PHOTOS(R.string.filter_photos), VIDEOS(R.string.filter_videos), NEW(R.string.filter_new);

    val label: String get() = tr(labelId)
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val usb = app.getSystemService(UsbManager::class.java)
    /** All camera calls go through this one thread: MTP does not allow parallel requests. */
    private val cameraThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private var camera: CameraSource? = null
    private val wifi = WifiLink(app)

    val settings = Settings(app)
    val imported = ImportedStore(app)
    val pairing = CameraPairing(app)
    val remote = RemoteController(app, viewModelScope, settings)
    private val importer = Importer(app)
    private val thumbs = LruCache<Int, ImageBitmap>(400)
    private var cancelFlag = AtomicBoolean(false)

    private val _camera = MutableStateFlow<CameraState>(CameraState.NoCamera)
    val cameraState: StateFlow<CameraState> = _camera
    private val _import = MutableStateFlow<ImportState>(ImportState.Idle)
    val importState: StateFlow<ImportState> = _import
    private val _selection = MutableStateFlow<Set<Int>>(emptySet())
    val selection: StateFlow<Set<Int>> = _selection
    private val _filter = MutableStateFlow(Filter.ALL)
    val filter: StateFlow<Filter> = _filter
    private val _overview = MutableStateFlow(Overview())
    val overview: StateFlow<Overview> = _overview
    private val _mapData = MutableStateFlow<MapData?>(null)
    val mapData: StateFlow<MapData?> = _mapData
    private val _trackPoints = MutableStateFlow(0)
    val trackPoints: StateFlow<Int> = _trackPoints

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            when (intent.action) {
                ACTION_PERMISSION -> if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) && device != null) {
                    connect(device)
                } else {
                    _camera.value = CameraState.Failed(tr(R.string.err_usb_denied))
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> device?.let { onDeviceAttached(it) }
                UsbManager.ACTION_USB_DEVICE_DETACHED ->
                    if (device != null && device == (camera as? MtpCamera)?.device) disconnect()
            }
        }
    }

    init {
        val filter = IntentFilter().apply {
            addAction(ACTION_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        findCamera()
        refreshTrackCount()
        // After an update Android forgets what to watch; ask again.
        CameraPresence.observeAll(app)
        // The route does not start by itself on opening the app: only the switch starts it.
        if (settings.state.value.tracking && !LocationService.running.value) {
            settings.update { it.copy(tracking = false) }
        }
    }

    /** Looks for a camera already plugged in. */
    fun findCamera() {
        if (camera != null) return
        val device = usb.deviceList.values.firstOrNull { MtpCamera.isCamera(it) }
        if (device == null) {
            _camera.value = CameraState.NoCamera
        } else {
            onDeviceAttached(device)
        }
    }

    fun onDeviceAttached(device: UsbDevice) {
        if (!MtpCamera.isCamera(device) || camera != null || connecting) return
        if (usb.hasPermission(device)) {
            connect(device)
        } else {
            _camera.value = CameraState.WaitingForPermission
            val app = getApplication<Application>()
            val intent = Intent(ACTION_PERMISSION).setPackage(app.packageName)
            val pending = PendingIntent.getBroadcast(app, 0, intent, PendingIntent.FLAG_MUTABLE)
            usb.requestPermission(device, pending)
        }
    }

    /**
     * True while a USB connection is being opened. Plugging in sends both the attach broadcast
     * and the activity intent; without this they would open the camera twice at once.
     */
    private var connecting = false

    private fun connect(device: UsbDevice) {
        if (connecting || camera != null) return
        connecting = true
        viewModelScope.launch {
            _camera.value = CameraState.Reading(0)
            try {
                val cam = withContext(cameraThread) { MtpCamera.open(usb, device) }
                camera = cam
                connecting = false
                loadFiles(cam)
            } catch (e: Exception) {
                _camera.value = CameraState.Failed(e.message ?: tr(R.string.err_connect))
            } finally {
                connecting = false
            }
        }
    }

    fun reload() {
        val cam = camera ?: return findCamera()
        viewModelScope.launch { loadFiles(cam) }
    }

    /** Joins the camera's Wi-Fi network and opens a PTP/IP session. */
    /** Remote control and Wi-Fi import share the camera's single connection: one at a time. */
    fun connectRemote() {
        if (camera?.viaWifi == true || _camera.value.let { it is CameraState.Reading && it.viaWifi }) disconnectWifi()
        remote.connect()
    }

    fun connectWifi() {
        if (camera != null) return
        if (remote.state.value !is RemoteState.Off) remote.disconnect()
        viewModelScope.launch {
            _camera.value = CameraState.Reading(0, viaWifi = true)
            // Over Bluetooth the camera hands over its network details: nothing to type.
            io.github.kylian1999.shutterbridge.geo.updateWifiFromCamera(settings)
            val s = settings.state.value
            if (s.wifiSsid.isBlank() || s.wifiPassword.isBlank()) {
                _camera.value = CameraState.Failed(tr(R.string.err_need_wifi_details), viaWifi = true)
                return@launch
            }
            try {
                val link = wifi.connect(s.wifiSsid.trim(), s.wifiPassword.trim()) {
                    viewModelScope.launch { if (camera?.viaWifi == true) disconnect() }
                }
                android.util.Log.i("ShutterBuddy", "Camera network up, camera at ${link.cameraAddress}")
                val cam = withContext(cameraThread) {
                    // Retry briefly: the camera's server can need a moment after the network is up.
                    var last: Exception? = null
                    repeat(3) { attempt ->
                        try {
                            return@withContext WifiCamera.open(link.network.socketFactory, link.cameraAddress)
                        } catch (e: Exception) {
                            android.util.Log.w("ShutterBuddy", "Wi-Fi camera open failed (attempt ${attempt + 1})", e)
                            last = e
                            Thread.sleep(1000L * (attempt + 1))
                        }
                    }
                    throw last!!
                }
                camera = cam
                loadFiles(cam)
            } catch (e: Exception) {
                android.util.Log.w("ShutterBuddy", "Wi-Fi connect failed", e)
                wifi.release()
                _camera.value = CameraState.Failed(e.message ?: tr(R.string.err_connect_wifi), viaWifi = true)
            }
        }
    }

    fun disconnectWifi() {
        if (camera?.viaWifi == true) disconnect() else wifi.release()
        _camera.value = CameraState.NoCamera
    }

    private suspend fun loadFiles(cam: CameraSource) {
        _camera.value = CameraState.Reading(0, cam.viaWifi)
        try {
            val files = withContext(cameraThread) {
                cam.listFiles { n -> if (n % 10 == 0) _camera.value = CameraState.Reading(n, cam.viaWifi) }
            }
            _selection.value = emptySet()
            val status = withContext(cameraThread) { cam.status() }
            io.github.kylian1999.shutterbridge.data.StatusStore.save(getApplication(), cam.model, status.batteryPercent,
                status.freeBytes, status.capacityBytes, null, if (cam.viaWifi) "wifi" else "USB")
            _camera.value = CameraState.Ready(cam.model, files, cam.viaWifi, status)
        } catch (e: Exception) {
            _camera.value = CameraState.Failed(tr(R.string.err_read_files, e.message ?: ""), cam.viaWifi)
        }
    }

    private fun disconnect() {
        cancelFlag.set(true)
        val cam = camera
        camera = null
        thumbs.evictAll()
        _selection.value = emptySet()
        _camera.value = CameraState.NoCamera
        viewModelScope.launch(cameraThread) {
            cam?.close()
            if (cam?.viaWifi == true) wifi.release()
        }
    }

    suspend fun thumbnail(file: CameraFile): ImageBitmap? {
        thumbs.get(file.handle)?.let { return it }
        val cam = camera ?: return null
        val bytes = withContext(cameraThread) { cam.thumbnail(file) } ?: return null
        val bitmap = withContext(kotlinx.coroutines.Dispatchers.Default) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 240) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?.asImageBitmap()
        } ?: return null
        thumbs.put(file.handle, bitmap)
        return bitmap
    }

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
        _selection.value = _selection.value.let { if (file.handle in it) it - file.handle else it + file.handle }
    }

    fun selectAll(files: List<CameraFile>) { _selection.value = files.map { it.handle }.toSet() }
    fun clearSelection() { _selection.value = emptySet() }

    fun newFiles(): List<CameraFile> {
        val ready = _camera.value as? CameraState.Ready ?: return emptyList()
        val keys = imported.keys.value
        val raw = settings.state.value.importRaw
        return ready.files.filter { it.key !in keys && (raw || it.kind != MediaKind.RAW) }
    }

    fun importSelected() {
        val ready = _camera.value as? CameraState.Ready ?: return
        val sel = _selection.value
        startImport(ready.files.filter { it.handle in sel })
    }

    fun importNew() = startImport(newFiles())

    private fun startImport(files: List<CameraFile>) {
        val cam = camera ?: return
        if (files.isEmpty() || _import.value is ImportState.Running) return
        cancelFlag = AtomicBoolean(false)
        val flag = cancelFlag
        _import.value = ImportState.Running(null)
        viewModelScope.launch {
            val s = settings.state.value
            val app = getApplication<Application>()
            val result = withContext(cameraThread) {
                val track = if (s.geotag) TrackStore.load(app.filesDir) else null
                // Oldest first, so the gallery fills up in shooting order.
                importer.importAll(cam, files.sortedBy { it.captureTime }, s, track, imported, flag) {
                    _import.value = ImportState.Running(it)
                }
            }
            _selection.value = emptySet()
            _import.value = ImportState.Done(result)
        }
    }

    fun cancelImport() = cancelFlag.set(true)
    fun dismissImportResult() { _import.value = ImportState.Idle }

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
        if (camera?.viaWifi == true) disconnectWifi()
        io.github.kylian1999.shutterbridge.data.CameraStore.activate(app, id)
        afterCameraChange()
    }

    /** Adds a new, empty camera and makes it the active one, ready to pair or set up Wi-Fi. */
    fun addCamera() {
        val app = getApplication<Application>()
        if (camera?.viaWifi == true) disconnectWifi()
        io.github.kylian1999.shutterbridge.data.CameraStore.add(app)
        afterCameraChange()
    }

    fun renameCamera(id: String, name: String) =
        io.github.kylian1999.shutterbridge.data.CameraStore.rename(getApplication(), id, name)

    fun removeCamera(id: String) {
        val app = getApplication<Application>()
        val store = io.github.kylian1999.shutterbridge.data.CameraStore
        store.current(app).cameras.firstOrNull { it.id == id }?.bleAddress?.let { CameraPresence.remove(app, it) }
        val wasActive = store.current(app).activeId == id
        if (wasActive && camera?.viaWifi == true) disconnectWifi()
        store.remove(app, id)
        if (wasActive) afterCameraChange()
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
        getApplication<Application>().unregisterReceiver(receiver)
        camera?.close()
        wifi.release()
        pairing.reset()
        remote.disconnect()
        cameraThread.close()
    }

    companion object {
        private const val ACTION_PERMISSION = "io.github.kylian1999.shutterbridge.USB_PERMISSION"
    }
}
