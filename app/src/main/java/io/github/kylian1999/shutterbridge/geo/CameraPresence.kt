package io.github.kylian1999.shutterbridge.geo

import android.bluetooth.le.ScanFilter
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.companion.CompanionDeviceService
import android.content.Context
import android.content.IntentSender
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import io.github.kylian1999.shutterbridge.data.Settings

/**
 * "Camera on = app active": the paired camera becomes a companion device, and Android tells the
 * app when it turns on (comes in range) or off. The app then runs only while the camera is on,
 * instead of all the time. Needs Android 13.
 */
object CameraPresence {
    private const val TAG = "ShutterbridgeBle"

    val supported: Boolean get() = Build.VERSION.SDK_INT >= 33

    private fun manager(context: Context): CompanionDeviceManager? =
        context.getSystemService(CompanionDeviceManager::class.java)

    @RequiresApi(33)
    private fun association(context: Context, address: String): AssociationInfo? =
        manager(context)?.myAssociations?.firstOrNull { it.deviceMacAddress?.toString().equals(address, ignoreCase = true) }

    /** True when Android already watches this camera for the app. */
    fun isSetUp(context: Context, address: String): Boolean =
        supported && address.isNotBlank() && association(context, address) != null

    /**
     * Asks Android (with its own confirmation dialog) to treat the camera as this app's
     * companion device. The camera must be on. [launch] shows the dialog; [done] reports success.
     */
    fun setUp(context: Context, address: String, launch: (IntentSender) -> Unit, done: (Boolean) -> Unit) {
        if (!supported) { done(false); return }
        val existing = association(context, address)
        if (existing != null) { observe(context, address); done(true); return }
        val filter = BluetoothLeDeviceFilter.Builder()
            .setScanFilter(ScanFilter.Builder().setDeviceAddress(address.uppercase()).build())
            .build()
        val request = AssociationRequest.Builder().addDeviceFilter(filter).setSingleDevice(true).build()
        manager(context)?.associate(request, context.mainExecutor, object : CompanionDeviceManager.Callback() {
            override fun onAssociationPending(intentSender: IntentSender) = launch(intentSender)
            override fun onAssociationCreated(associationInfo: AssociationInfo) {
                Log.i(TAG, "Camera is now a companion device")
                observe(context, address)
                done(true)
            }
            override fun onFailure(error: CharSequence?) {
                Log.w(TAG, "Companion setup failed: $error")
                done(false)
            }
        }) ?: done(false)
    }

    /** Starts (or restarts, e.g. after an update) watching the camera. */
    fun observe(context: Context, address: String) {
        if (!supported || !isSetUp(context, address)) return
        runCatching {
            @Suppress("DEPRECATION")
            manager(context)?.startObservingDevicePresence(address.uppercase())
        }.onFailure { Log.w(TAG, "Observe failed", it) }
    }

    /** Stops watching and forgets the companion device, e.g. when the camera is unpaired. */
    fun remove(context: Context, address: String) {
        if (!supported || address.isBlank()) return
        val info = association(context, address) ?: return
        runCatching {
            @Suppress("DEPRECATION")
            manager(context)?.stopObservingDevicePresence(address.uppercase())
            manager(context)?.disassociate(info.id)
        }
    }

    /** Called by [CameraPresenceService]; starts or stops the camera session. */
    internal fun onPresence(context: Context, address: String?, present: Boolean) {
        val s = Settings(context).state.value
        if (address != null && !address.equals(s.bleAddress, ignoreCase = true)) return
        Log.i(TAG, "Camera ${if (present) "turned on" else "turned off"}")
        if (present && !s.autoStart) return
        LocationService.cameraPresent(context, present)
    }
}

/** Android binds this while the paired camera is on (in range), and tells it when that changes. */
@RequiresApi(33)
class CameraPresenceService : CompanionDeviceService() {
    override fun onDeviceAppeared(associationInfo: AssociationInfo) =
        CameraPresence.onPresence(this, associationInfo.deviceMacAddress?.toString(), true)

    override fun onDeviceDisappeared(associationInfo: AssociationInfo) =
        CameraPresence.onPresence(this, associationInfo.deviceMacAddress?.toString(), false)
}
