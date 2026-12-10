package io.github.kylian1999.shutterbridge.camera

import io.github.kylian1999.shutterbridge.tr
import io.github.kylian1999.shutterbridge.R
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import java.net.Inet4Address
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Joins the camera's own Wi-Fi network for this app only. Android asks the user once to
 * allow it; the phone keeps using its normal network for everything else where it can.
 */
class WifiLink(context: Context) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null

    class Connected(val network: Network, val cameraAddress: String)

    /** Connects to [ssid]; [onLost] is called if the network goes away later. */
    suspend fun connect(ssid: String, password: String, onLost: () -> Unit): Connected =
        suspendCancellableCoroutine { cont ->
            release()
            val specifier = WifiNetworkSpecifier.Builder()
                .setSsid(ssid)
                .setWpa2Passphrase(password)
                .build()
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(specifier)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                private var resumed = false

                override fun onAvailable(network: Network) {
                    if (resumed) return
                    resumed = true
                    logLink(network)
                    cont.resume(Connected(network, cameraAddress(network)))
                }

                override fun onUnavailable() {
                    if (resumed) return
                    resumed = true
                    cont.resumeWithException(
                        IOException(tr(R.string.err_wifi_unavailable))
                    )
                }

                override fun onLost(network: Network) {
                    if (resumed) onLost()
                }
            }
            callback = cb
            connectivity.requestNetwork(request, cb, TIMEOUT_MS)
            cont.invokeOnCancellation { release() }
        }

    /**
     * How good the camera's Wi-Fi link is, for the log: band, speed, signal, and whether the
     * phone stays on another Wi-Fi network at the same time (that shares the radio and can
     * slow transfers down a lot).
     */
    @Volatile var alsoOnOtherWifi = false
        private set

    private fun logLink(network: Network) {
        runCatching {
            val caps = connectivity.getNetworkCapabilities(network)
            val info = caps?.transportInfo as? android.net.wifi.WifiInfo
            val other = connectivity.allNetworks.filter { it != network }.mapNotNull { connectivity.getNetworkCapabilities(it) }
                .any { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }
            alsoOnOtherWifi = other
            android.util.Log.i("ShutterBuddy", "Camera Wi-Fi: " + (info?.let {
                "${it.frequency} MHz, link ${it.linkSpeed} Mbps (rx ${if (android.os.Build.VERSION.SDK_INT >= 29) it.rxLinkSpeedMbps else -1}), RSSI ${it.rssi} dBm"
            } ?: "no details") + (if (other) "; phone also on another Wi-Fi network at the same time" else "") +
                if (vpnActive()) "; a VPN is active" else "")
        }
    }

    /** One line on the camera link now, for the import log: band, rates and signal. */
    fun linkNow(network: Network): String = runCatching {
        val info = connectivity.getNetworkCapabilities(network)?.transportInfo as? android.net.wifi.WifiInfo
            ?: return "camera Wi-Fi gone"
        val rx = if (android.os.Build.VERSION.SDK_INT >= 29) info.rxLinkSpeedMbps else -1
        val tx = if (android.os.Build.VERSION.SDK_INT >= 29) info.txLinkSpeedMbps else -1
        "${info.frequency} MHz, RSSI ${info.rssi} dBm, rx $rx / tx $tx Mbps"
    }.getOrDefault("no details")

    /** True while a VPN runs on the phone (for this app). */
    fun vpnActive(): Boolean = runCatching {
        val active = connectivity.activeNetwork?.let { connectivity.getNetworkCapabilities(it) }
        active?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true ||
            @Suppress("DEPRECATION")
            connectivity.allNetworks.any { connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
    }.getOrDefault(false)

    /**
     * When Android refused to let the app use the camera's network, a clear error to show
     * instead of [e]; null for any other failure. Android refuses with EPERM, most often
     * because a VPN runs with "Block connections without VPN" on. Retrying does not help.
     */
    fun blocked(e: Throwable): IOException? {
        if (!isPermissionDenied(e)) return null
        return IOException(tr(if (vpnActive()) R.string.err_vpn_blocks else R.string.err_network_blocked), e)
    }

    fun release() {
        callback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        callback = null
    }

    /** The camera is the network's DHCP server and gateway; a ZV-E10 uses 192.168.122.1. */
    private fun cameraAddress(network: Network): String {
        val props = connectivity.getLinkProperties(network)
        if (props != null) {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                props.dhcpServerAddress?.hostAddress?.let { return it }
            }
            props.routes.firstNotNullOfOrNull { r ->
                r.gateway?.takeIf { it is Inet4Address && !it.isAnyLocalAddress }?.hostAddress
            }?.let { return it }
        }
        return DEFAULT_CAMERA_ADDRESS
    }

    companion object {
        /** EPERM anywhere in the chain, as Network.bindSocket throws when the app may not use the network. */
        fun isPermissionDenied(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(8).any {
            (it is android.system.ErrnoException && it.errno == android.system.OsConstants.EPERM) ||
                it.message?.contains("EPERM") == true
        }

        private const val TIMEOUT_MS = 30_000
        const val DEFAULT_CAMERA_ADDRESS = "192.168.122.1"
    }
}
