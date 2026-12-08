package nl.zvcompanion.geo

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
import nl.zvcompanion.MainActivity
import nl.zvcompanion.R
import java.text.DateFormat
import java.util.Date

/** Records the phone's position in the background while it runs, for geotagging later. */
class LocationService : Service(), LocationListener {

    private lateinit var locationManager: LocationManager
    private var lastSaved: Fix? = null
    private var count = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(LocationManager::class.java)
        TrackStore.prune(filesDir)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        try {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .filter { locationManager.allProviders.contains(it) }
            for (p in providers) {
                locationManager.requestLocationUpdates(p, INTERVAL_MS, MIN_DISTANCE_M, this, Looper.getMainLooper())
            }
            _running.value = true
        } catch (e: SecurityException) {
            // Location permission missing, or started from the background: stop quietly.
            stopSelf()
        }
        return START_STICKY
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
        // GPS and network both report: keep at most one fix per few seconds, the most accurate.
        if (last != null && fix.time - last.time < MIN_GAP_MS && fix.accuracy >= last.accuracy) return
        TrackStore.append(filesDir, fix)
        lastSaved = fix
        count++
        _lastFix.value = fix
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
    }

    override fun onDestroy() {
        locationManager.removeUpdates(this)
        _running.value = false
        super.onDestroy()
    }

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL, "Locatie bijhouden", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val text = lastSaved?.let {
            "$count punten deze sessie · laatste om ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it.time))}"
        } ?: "Wachten op de eerste locatie…"
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Locatie wordt bijgehouden voor je camera")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "tracking"
        private const val NOTIFICATION_ID = 1
        private const val INTERVAL_MS = 30_000L
        private const val MIN_DISTANCE_M = 0f
        private const val MIN_GAP_MS = 5_000L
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
