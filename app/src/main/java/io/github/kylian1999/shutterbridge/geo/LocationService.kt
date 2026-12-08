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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(LocationManager::class.java)
        TrackStore.prune(filesDir)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            quit()
            return START_NOT_STICKY
        }
        createChannel()
        try {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            val s = io.github.kylian1999.shutterbridge.data.Settings(this).state.value
            val linked = s.locationToCamera && s.bleAddress.isNotBlank()
            if (linked && cameraLink == null) {
                cameraLink = CameraLink(this, s.bleAddress).also { it.start() }
            } else if (!linked) {
                cameraLink?.stop()
                cameraLink = null
            }
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .filter { locationManager.allProviders.contains(it) }
            locationManager.removeUpdates(this)
            // The camera gets a fresh position every few seconds, so ask the GPS more often then.
            val interval = if (linked) LINKED_INTERVAL_MS else INTERVAL_MS
            for (p in providers) {
                locationManager.requestLocationUpdates(p, interval, MIN_DISTANCE_M, this, Looper.getMainLooper())
            }
            _running.value = true
            io.github.kylian1999.shutterbridge.widget.Widgets.update(this)
        } catch (e: SecurityException) {
            // Location permission missing, or started from the background: stop quietly.
            stopSelf()
        }
        // Never restarted by the system: the route only runs while the user wants it to.
        return START_NOT_STICKY
    }

    /** Swiping the app away from recent apps closes it completely, the route included. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        quit()
        super.onTaskRemoved(rootIntent)
    }

    /** Turns the route off for good (until switched on again) and stops the service. */
    private fun quit() {
        io.github.kylian1999.shutterbridge.data.Settings(this).update { it.copy(tracking = false) }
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
        val text = lastSaved?.let {
            getString(R.string.notif_points, count, DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it.time)))
        } ?: getString(R.string.notif_waiting)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle(getString(if (cameraLink != null) R.string.notif_to_camera else R.string.notif_tracking))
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
        private const val NOTIFICATION_ID = 1
        private const val INTERVAL_MS = 30_000L
        private const val MIN_DISTANCE_M = 0f
        private const val MIN_GAP_MS = 5_000L
        private const val LINKED_INTERVAL_MS = 5_000L
        private const val LINKED_SAVE_GAP_MS = 15_000L
        private const val MAX_ACCURACY_M = 150f

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running
        private val _lastFix = MutableStateFlow<Fix?>(null)
        val lastFix: StateFlow<Fix?> = _lastFix

        fun start(context: Context) {
            context.startForegroundService(Intent(context, LocationService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LocationService::class.java))
        }
    }
}
