package io.github.kylian1999.shutterbridge.geo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.IBinder
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import io.github.kylian1999.shutterbridge.MainActivity
import io.github.kylian1999.shutterbridge.R
import java.text.DateFormat
import java.util.Date

/** Records the phone's position in the background while it runs, for geotagging later. */
class LocationService : Service(), LocationListener {

    private lateinit var locationManager: LocationManager
    private var lastSaved: Fix? = null
    private var count = 0
    private var cameraLink: CameraLink? = null
    private var cameraLinkSendsLocation = false
    private var cameraLinkAddress = ""
    /** True when location could not be used (no "Allow all the time" while started in the background). */
    private var locationBlocked = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(LocationManager::class.java)
        TrackStore.prune(filesDir)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { quit(); return START_NOT_STICKY }
            ACTION_CAMERA_ON -> cameraHere = true
            ACTION_CAMERA_OFF -> cameraHere = false
        }
        val s = io.github.kylian1999.shutterbridge.data.Settings(this).state.value
        val route = s.tracking
        val paired = s.bleAddress.isNotBlank()
        // Runs while the route is on, or while the paired camera is on.
        if (!route && !(cameraHere && paired)) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val wantLocation = route || s.locationToCamera
        val bluetooth = paired && CameraLink.hasPermission(this)
        createChannel()
        locationBlocked = false
        var locationOk = wantLocation
        var started = startForegroundWith(wantLocation, bluetooth)
        if (!started && wantLocation && bluetooth) {
            // Started by the camera in the background without "Allow all the time": remote only.
            started = startForegroundWith(false, true)
            locationOk = false
            locationBlocked = started
        }
        if (!started) {
            // No permission at all, or not allowed to start from the background.
            stopSelf()
            return START_NOT_STICKY
        }
        val linkWanted = paired && (cameraHere || s.locationToCamera)
        val sendLocation = s.locationToCamera && locationOk
        if (!linkWanted || cameraLinkSendsLocation != sendLocation || !cameraLinkAddress.equals(s.bleAddress, ignoreCase = true)) {
            cameraLink?.stop()
            cameraLink = null
        }
        if (linkWanted && cameraLink == null) {
            cameraLink = CameraLink(this, s.bleAddress, sendLocation).also { it.start() }
            cameraLinkSendsLocation = sendLocation
            cameraLinkAddress = s.bleAddress
        }
        locationManager.removeUpdates(this)
        if (locationOk && wantLocation) {
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .filter { locationManager.allProviders.contains(it) }
            // The camera gets a fresh position every few seconds, so ask the GPS more often then.
            val interval = if (sendLocation) LINKED_INTERVAL_MS else INTERVAL_MS
            try {
                for (p in providers) {
                    locationManager.requestLocationUpdates(p, interval, MIN_DISTANCE_M, this, Looper.getMainLooper())
                }
            } catch (e: SecurityException) {
                locationBlocked = true
            }
        }
        _running.value = route
        _active.value = true
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
        io.github.kylian1999.shutterbridge.widget.Widgets.update(this)
        // Never restarted by the system: it only runs while the user or the camera wants it to.
        return START_NOT_STICKY
    }

    /**
     * Becomes a foreground service of the needed types; false if Android refuses. Location from
     * the background needs "Allow all the time"; without it the caller retries without location.
     */
    private fun startForegroundWith(location: Boolean, bluetooth: Boolean): Boolean {
        var types = 0
        if (location) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        if (bluetooth) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (types == 0) return false
        return try {
            startForeground(NOTIFICATION_ID, notification(), types)
            true
        } catch (e: Exception) {
            android.util.Log.w("ShutterBuddy", "Foreground start (location=$location) refused: ${e.message}")
            false
        }
    }

    /** Swiping the app away from recent apps closes it completely, the route included. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        quit()
        super.onTaskRemoved(rootIntent)
    }

    /** Turns the route off for good (until switched on again) and stops the service. */
    private fun quit() {
        io.github.kylian1999.shutterbridge.data.Settings(this).update { it.copy(tracking = false) }
        cameraHere = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onLocationChanged(location: Location) {
        if (location.hasAccuracy() && location.accuracy > MAX_ACCURACY_M) return
        val fix = Fix(
            time = location.time,
            lat = location.latitude,
            lon = location.longitude,
            alt = if (location.hasAltitude()) location.altitude else null,
            accuracy = if (location.hasAccuracy()) location.accuracy else 50f,
            zone = java.util.TimeZone.getDefault().id,
        )
        val last = lastSaved
        if (last == null || fix.accuracy <= last.accuracy + 20 || fix.time - last.time > MIN_GAP_MS) cameraLink?.update(fix)
        // GPS and network both report: keep at most one fix per few seconds, the most accurate.
        // With the camera link the GPS runs faster; the route still needs only a point per 15 s.
        val gap = if (cameraLink != null) LINKED_SAVE_GAP_MS else MIN_GAP_MS
        if (last != null && fix.time - last.time < gap && (cameraLink != null || fix.accuracy >= last.accuracy)) return
        TrackStore.append(filesDir, fix)
        lastSaved = fix
        count++
        _lastFix.value = fix
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
    }

    override fun onDestroy() {
        locationManager.removeUpdates(this)
        cameraLink?.stop()
        cameraLink = null
        _running.value = false
        _active.value = false
        cameraHere = false
        io.github.kylian1999.shutterbridge.widget.Widgets.update(this)
        super.onDestroy()
    }

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val text = when {
            locationBlocked -> getString(R.string.notif_location_blocked)
            lastSaved != null -> getString(R.string.notif_points, count,
                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(lastSaved!!.time)))
            cameraLink != null && !cameraLinkSendsLocation -> getString(R.string.notif_remote_ready)
            else -> getString(R.string.notif_waiting)
        }
        val title = when {
            cameraLink != null && cameraLinkSendsLocation -> R.string.notif_to_camera
            cameraLink != null -> R.string.notif_camera_on
            else -> R.string.notif_tracking
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle(getString(title))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.w_stop),
                PendingIntent.getService(this, 1, Intent(this, LocationService::class.java).setAction(ACTION_STOP),
                    PendingIntent.FLAG_IMMUTABLE)).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "tracking"
        private const val ACTION_STOP = "stop"
        private const val ACTION_CAMERA_ON = "camera-on"
        private const val ACTION_CAMERA_OFF = "camera-off"

        /** Whether the paired camera is on, as Android's companion device service last said. */
        @Volatile private var cameraHere = false
        private const val NOTIFICATION_ID = 1
        private const val INTERVAL_MS = 30_000L
        private const val MIN_DISTANCE_M = 0f
        private const val MIN_GAP_MS = 5_000L
        private const val LINKED_INTERVAL_MS = 5_000L
        private const val LINKED_SAVE_GAP_MS = 15_000L
        private const val MAX_ACCURACY_M = 150f

        private val _running = MutableStateFlow(false)
        /** True while the route is being recorded. */
        val running: StateFlow<Boolean> = _running
        private val _active = MutableStateFlow(false)
        /** True while the service runs at all: for the route, the camera, or both. */
        val active: StateFlow<Boolean> = _active
        private val _lastFix = MutableStateFlow<Fix?>(null)
        val lastFix: StateFlow<Fix?> = _lastFix

        fun start(context: Context) {
            context.startForegroundService(Intent(context, LocationService::class.java))
        }

        /** Turns the route off; the service keeps running if the camera is on. */
        fun stop(context: Context) {
            if (cameraHere) start(context) else context.stopService(Intent(context, LocationService::class.java))
        }

        /** True while the service runs because the paired camera is on. */
        val cameraOn: Boolean get() = cameraHere && _active.value

        /** The paired camera turned on or off (from [CameraPresenceService]). */
        fun cameraPresent(context: Context, present: Boolean) {
            if (!present && !_active.value) { cameraHere = false; return }
            val intent = Intent(context, LocationService::class.java).setAction(if (present) ACTION_CAMERA_ON else ACTION_CAMERA_OFF)
            runCatching { context.startForegroundService(intent) }
                .onFailure { android.util.Log.w("ShutterBuddy", "Could not start for the camera: ${it.message}") }
        }
    }
}
