package io.github.kylian1999.shutterbridge.geo

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.ArrayDeque

/**
 * A GATT connection with a queue: Android allows one request at a time, so requests wait
 * for the previous answer. All callbacks arrive on the main thread.
 */
@SuppressLint("MissingPermission") // callers check BLUETOOTH_CONNECT
class GattSession(
    private val context: Context,
    private val device: BluetoothDevice,
    private val autoConnect: Boolean,
    private val listener: Listener,
) {
    interface Listener {
        /** Services are discovered and the MTU is set: the session can be used. */
        fun onReady(session: GattSession)
        fun onDisconnected(session: GattSession)
        fun onNotify(id: Int, value: ByteArray) {}
    }

    private val main = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private val queue = ArrayDeque<Op>()
    private var current: Op? = null
    @Volatile var connected = false
        private set

    private sealed class Op {
        class Read(val c: BluetoothGattCharacteristic, val done: (ByteArray?) -> Unit) : Op()
        class Write(val c: BluetoothGattCharacteristic, val value: ByteArray, val done: (Boolean) -> Unit) : Op()
        class Notify(val c: BluetoothGattCharacteristic, val done: (Boolean) -> Unit) : Op()
    }

    fun connect() {
        gatt = device.connectGatt(context, autoConnect, callback, BluetoothDevice.TRANSPORT_LE)
    }

    fun close() {
        main.post {
            queue.clear(); current = null; connected = false
            runCatching { gatt?.disconnect() }
            runCatching { gatt?.close() }
            gatt = null
        }
    }

    /** The characteristic with short id [id] (e.g. 0xDD11) in any service, or null. */
    fun find(id: Int): BluetoothGattCharacteristic? =
        gatt?.services?.firstNotNullOfOrNull { s -> s.characteristics.firstOrNull { SonyBle.shortId(it.uuid) == id } }

    fun hasService(uuid: java.util.UUID) = gatt?.getService(uuid) != null

    /** Services and their characteristics, for the diagnostics report. */
    fun describe(): List<String> = gatt?.services?.map { s ->
        s.uuid.toString().substring(0, 8) + ": " + s.characteristics.joinToString(" ") { it.uuid.toString().substring(4, 8) }
    } ?: emptyList()

    fun read(id: Int, done: (ByteArray?) -> Unit) {
        val c = find(id) ?: run { main.post { done(null) }; return }
        enqueue(Op.Read(c, done))
    }

    fun write(id: Int, value: ByteArray, done: (Boolean) -> Unit = {}) {
        val c = find(id) ?: run { main.post { done(false) }; return }
        enqueue(Op.Write(c, value, done))
    }

    fun enableNotify(id: Int, done: (Boolean) -> Unit = {}) {
        val c = find(id) ?: run { main.post { done(false) }; return }
        enqueue(Op.Notify(c, done))
    }

    /** Requests waiting or in flight; used to skip a location update when the link is slow. */
    val pending: Int get() = queue.size + if (current != null) 1 else 0

    private fun enqueue(op: Op) = main.post { queue.add(op); next() }

    private fun next() {
        if (current != null) return
        val g = gatt ?: return queue.clear()
        val op = queue.poll() ?: return
        current = op
        // A camera that is busy (e.g. bonding) may never answer; don't let one request block the rest.
        main.postDelayed({ if (current === op) { Log.w(TAG, "GATT request timed out"); finish(null, false) } }, OP_TIMEOUT_MS)
        val started = when (op) {
            is Op.Read -> g.readCharacteristic(op.c)
            is Op.Write -> {
                val type = if (op.c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0)
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                if (Build.VERSION.SDK_INT >= 33) {
                    g.writeCharacteristic(op.c, op.value, type) == android.bluetooth.BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    run { op.c.writeType = type; op.c.value = op.value; g.writeCharacteristic(op.c) }
                }
            }
            is Op.Notify -> {
                g.setCharacteristicNotification(op.c, true)
                val d = op.c.getDescriptor(SonyBle.CCCD)
                if (d == null) false
                else if (Build.VERSION.SDK_INT >= 33) {
                    g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == android.bluetooth.BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    run { d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(d) }
                }
            }
        }
        if (!started) finish(null, false)
    }

    private fun finish(value: ByteArray?, ok: Boolean) {
        val op = current ?: return
        current = null
        io.github.kylian1999.shutterbridge.data.DiagLog.trace("ble") {
            val (kind, c, data) = when (op) {
                is Op.Read -> Triple("read", op.c, value)
                is Op.Write -> Triple("write", op.c, op.value)
                is Op.Notify -> Triple("notify-on", op.c, null)
            }
            val id = SonyBle.shortId(c.uuid)
            "%s %04X %s%s".format(kind, id, if (ok) "ok" else "FAILED", traceValue(id, data))
        }
        when (op) {
            is Op.Read -> op.done(if (ok) value else null)
            is Op.Write -> op.done(ok)
            is Op.Notify -> op.done(ok)
        }
        next()
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) = main.post {
            io.github.kylian1999.shutterbridge.data.DiagLog.trace("ble") { "connection state $newState (status $status)" }
            Log.i(TAG, "GATT state $newState (status $status)")
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connected = true
                // The location packet is 95 bytes; ask for room for it in one write.
                if (!g.requestMtu(185)) g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val was = connected
                connected = false
                queue.clear(); current = null
                if (was || !autoConnect) listener.onDisconnected(this@GattSession)
            }
        }.let { }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) = main.post {
            Log.i(TAG, "MTU $mtu (status $status)")
            g.discoverServices()
        }.let { }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = main.post {
            Log.i(TAG, "Services: " + g.services.joinToString { it.uuid.toString().substring(0, 8) })
            if (status == BluetoothGatt.GATT_SUCCESS) listener.onReady(this@GattSession)
            else g.disconnect()
        }.let { }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
            main.post { finish(value, status == BluetoothGatt.GATT_SUCCESS) }.let { }

        @Deprecated("Before Android 13")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT >= 33) return
            @Suppress("DEPRECATION") val v = c.value
            main.post { finish(v, status == BluetoothGatt.GATT_SUCCESS) }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
            main.post {
                if (status != BluetoothGatt.GATT_SUCCESS) Log.w(TAG, "Write ${"%04X".format(SonyBle.shortId(c.uuid))} status $status")
                finish(null, status == BluetoothGatt.GATT_SUCCESS)
            }.let { }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) =
            main.post { finish(null, status == BluetoothGatt.GATT_SUCCESS) }.let { }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) =
            main.post {
                val id = SonyBle.shortId(c.uuid)
                io.github.kylian1999.shutterbridge.data.DiagLog.trace("ble") { "notify %04X%s".format(id, traceValue(id, value)) }
                listener.onNotify(id, value)
            }.let { }

        @Deprecated("Before Android 13")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= 33) return
            @Suppress("DEPRECATION") val v = c.value
            main.post { listener.onNotify(SonyBle.shortId(c.uuid), v) }
        }
    }

    companion object {
        /** Bytes for the diagnostics log; location, Wi-Fi name and password stay out. */
        private fun traceValue(id: Int, data: ByteArray?): String = when {
            data == null -> ""
            id == SonyBle.LOCATION || id == SonyBle.WIFI_SSID || id == SonyBle.WIFI_PASSWORD -> " (${data.size} bytes)"
            else -> ": " + data.take(24).joinToString(" ") { "%02x".format(it) } + if (data.size > 24) " …" else ""
        }
        private const val TAG = "ShutterBuddyBle"
        private const val OP_TIMEOUT_MS = 5_000L
    }
}
