package io.github.kylian1999.shutterbridge.camera

import io.github.kylian1999.shutterbridge.tr
import io.github.kylian1999.shutterbridge.R
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import javax.net.SocketFactory
import kotlin.concurrent.thread

/** A PTP response: its code and the data the camera sent with it (empty when streamed). */
class PtpResult(val code: Int, val data: ByteArray) {
    val ok: Boolean get() = code == PtpIp.RESPONSE_OK
}

/**
 * PTP over TCP (PTP/IP, CIPA DC-005), as Sony cameras offer on port 15740 in their Wi-Fi
 * modes. One command connection for requests and data, one event connection that only
 * needs to be drained. Not thread-safe: send operations from one thread.
 */
class PtpIp private constructor(
    private val command: Socket,
    private val event: Socket,
) : Closeable {
    private val input = DataInputStream(command.getInputStream().buffered(256 * 1024))
    private val output = command.getOutputStream()
    private var transaction = 0
    @Volatile private var closed = false

    /** Name the camera reported during the handshake. */
    var cameraName: String = ""
        private set

    init {
        // The camera sends events and keep-alive probes on the event connection; read them so
        // it never blocks, and answer probes.
        thread(isDaemon = true, name = "ptpip-events") {
            runCatching {
                val events = DataInputStream(event.getInputStream())
                val out = event.getOutputStream()
                while (!closed) {
                    val (type, payload) = readPacket(events)
                    if (type == PROBE_REQUEST) synchronized(out) { out.write(packet(PROBE_RESPONSE, ByteArray(0))) }
                    onEvent?.invoke(type, payload)
                }
            }
        }
    }

    /**
     * How long a request may wait for the next bytes from the camera. Downloads use a shorter
     * wait: a camera that goes quiet mid-file rarely recovers, and reconnecting is quicker.
     */
    var readTimeoutMs: Int
        get() = command.soTimeout
        set(value) { runCatching { command.soTimeout = value } }

    /** For diagnostics: called on the event thread for every event packet. */
    @Volatile var onEvent: ((Int, ByteArray) -> Unit)? = null

    /**
     * Sends operation [code] with [params]. Data the camera returns is collected and returned,
     * or, with [sink], written to it as it arrives (then [PtpResult.data] is empty).
     */
    /** False once a request failed or the connection was closed: then every request fails at once. */
    val alive: Boolean get() = !closed

    fun operation(code: Int, vararg params: Int, sink: OutputStream? = null): PtpResult =
        CameraIo.locked {
            if (closed) throw java.io.IOException(io.github.kylian1999.shutterbridge.tr(io.github.kylian1999.shutterbridge.R.string.err_connection_lost))
            try {
                traced(code, *params, sink = sink)
            } catch (e: java.io.IOException) {
                // A timeout or lost connection leaves requests and answers out of step: a late
                // answer would be taken for the next request's. Drop the connection instead.
                abort()
                throw e
            }
        }

    private fun traced(code: Int, vararg params: Int, sink: OutputStream?): PtpResult =
        run {
            if (!io.github.kylian1999.shutterbridge.data.DiagLog.on) return@run operationNow(code, *params, sink = sink)
            val started = android.os.SystemClock.elapsedRealtime()
            val args = params.joinToString(",") { "%X".format(it) }
            try {
                operationNow(code, *params, sink = sink).also { r ->
                    io.github.kylian1999.shutterbridge.data.DiagLog.trace("ptp") {
                        "%04X(%s) -> %04X %dB %dms".format(code, args, r.code, r.data.size, android.os.SystemClock.elapsedRealtime() - started)
                    }
                }
            } catch (e: Exception) {
                io.github.kylian1999.shutterbridge.data.DiagLog.trace("ptp") {
                    "%04X(%s) FAILED after %dms: %s".format(code, args, android.os.SystemClock.elapsedRealtime() - started, e)
                }
                throw e
            }
        }

    private fun operationNow(code: Int, vararg params: Int, sink: OutputStream? = null): PtpResult {
        val tid = ++transaction
        val body = ByteBuffer.allocate(10 + 4 * params.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(DATAPHASE_NONE_OR_IN).putShort(code.toShort()).putInt(tid)
        params.forEach { body.putInt(it) }
        output.write(packet(OPERATION_REQUEST, body.array()))
        output.flush()

        val collected = if (sink == null) ByteArrayOutputStream() else null
        val target: OutputStream = sink ?: collected!!
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val length = readIntLE(input)
            val type = readIntLE(input)
            var remaining = length - 8
            when (type) {
                START_DATA -> input.skipFully(remaining)
                DATA, END_DATA -> {
                    input.skipFully(4) // transaction id
                    remaining -= 4
                    while (remaining > 0) {
                        val n = input.read(buffer, 0, minOf(buffer.size, remaining))
                        if (n < 0) throw IOException(tr(R.string.err_connection_lost))
                        target.write(buffer, 0, n)
                        remaining -= n
                    }
                }
                OPERATION_RESPONSE -> {
                    val response = ByteArray(remaining).also { input.readFully(it) }
                    val resultCode = (response[0].toInt() and 0xFF) or ((response[1].toInt() and 0xFF) shl 8)
                    return PtpResult(resultCode, collected?.toByteArray() ?: ByteArray(0))
                }
                else -> input.skipFully(remaining)
            }
        }
    }

    /** Sends operation [code] with a data phase to the camera (e.g. setting a property). */
    fun operationOut(code: Int, data: ByteArray, vararg params: Int): PtpResult =
        CameraIo.locked { operationOutNow(code, data, *params) }

    private fun operationOutNow(code: Int, data: ByteArray, vararg params: Int): PtpResult {
        val tid = ++transaction
        val body = ByteBuffer.allocate(10 + 4 * params.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(DATAPHASE_OUT).putShort(code.toShort()).putInt(tid)
        params.forEach { body.putInt(it) }
        output.write(packet(OPERATION_REQUEST, body.array()))
        output.write(packet(START_DATA, ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(tid).putLong(data.size.toLong()).array()))
        output.write(packet(END_DATA, ByteBuffer.allocate(4 + data.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(tid).put(data).array()))
        output.flush()
        while (true) {
            val length = readIntLE(input)
            val type = readIntLE(input)
            val remaining = length - 8
            if (type == OPERATION_RESPONSE) {
                val response = ByteArray(remaining).also { input.readFully(it) }
                val resultCode = (response[0].toInt() and 0xFF) or ((response[1].toInt() and 0xFF) shl 8)
                return PtpResult(resultCode, ByteArray(0))
            }
            input.skipFully(remaining)
        }
    }

    /** Drops the connection at once, also while another thread waits for the camera. */
    fun abort() {
        closed = true
        runCatching { command.close() }
        runCatching { event.close() }
    }

    override fun close() {
        if (closed) return
        runCatching { operation(CLOSE_SESSION) }
        closed = true
        runCatching { command.close() }
        runCatching { event.close() }
    }

    companion object {
        const val PORT = 15740
        const val RESPONSE_OK = 0x2001
        const val CLOSE_SESSION = 0x1003
        const val DEFAULT_READ_TIMEOUT_MS = 45_000

        private const val INIT_COMMAND_REQUEST = 1
        private const val INIT_COMMAND_ACK = 2
        private const val INIT_EVENT_REQUEST = 3
        private const val INIT_EVENT_ACK = 4
        private const val INIT_FAIL = 5
        private const val OPERATION_REQUEST = 6
        private const val OPERATION_RESPONSE = 7
        private const val START_DATA = 9
        private const val DATA = 10
        private const val END_DATA = 12
        private const val PROBE_REQUEST = 13
        private const val PROBE_RESPONSE = 14
        private const val DATAPHASE_NONE_OR_IN = 1
        private const val DATAPHASE_OUT = 2

        /** Connects and does the PTP/IP handshake on both connections. */
        fun connect(
            factory: SocketFactory, host: String, clientName: String,
            timeoutMs: Int = 10_000, port: Int = PORT,
        ): PtpIp {
            val command = open(factory, host, port, timeoutMs)
            try {
                val uuid = UUID.randomUUID()
                val name = (clientName + "\u0000").toByteArray(Charsets.UTF_16LE)
                val init = ByteBuffer.allocate(16 + name.size + 4).order(ByteOrder.LITTLE_ENDIAN)
                    .putLong(uuid.mostSignificantBits).putLong(uuid.leastSignificantBits)
                    .put(name).putInt(0x00010000)
                command.getOutputStream().write(packet(INIT_COMMAND_REQUEST, init.array()))
                val cmdIn = DataInputStream(command.getInputStream())
                val (type, payload) = readPacket(cmdIn)
                if (type == INIT_FAIL) throw IOException(tr(R.string.err_camera_refuses))
                if (type != INIT_COMMAND_ACK || payload.size < 4) throw IOException(tr(R.string.err_unexpected_answer))
                val connection = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).int
                val cameraName = runCatching {
                    String(payload, 20, payload.size - 24, Charsets.UTF_16LE).trimEnd('\u0000')
                }.getOrDefault("")

                val event = open(factory, host, port, timeoutMs)
                event.getOutputStream().write(
                    packet(INIT_EVENT_REQUEST, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(connection).array())
                )
                val (eventType, _) = readPacket(DataInputStream(event.getInputStream()))
                if (eventType != INIT_EVENT_ACK) {
                    event.close()
                    throw IOException(tr(R.string.err_no_event_channel))
                }
                event.soTimeout = 0
                return PtpIp(command, event).also { it.cameraName = cameraName }
            } catch (e: Exception) {
                command.close()
                throw e
            }
        }

        private fun open(factory: SocketFactory, host: String, port: Int, timeoutMs: Int): Socket =
            factory.createSocket().apply {
                tcpNoDelay = true
                receiveBufferSize = 4 * 1024 * 1024
                connect(InetSocketAddress(host, port), timeoutMs)
                // A stalled camera ends a request after this, instead of hanging the import.
                soTimeout = DEFAULT_READ_TIMEOUT_MS
            }

        private fun packet(type: Int, payload: ByteArray): ByteArray =
            ByteBuffer.allocate(8 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(8 + payload.size).putInt(type).put(payload).array()

        private fun readPacket(input: DataInputStream): Pair<Int, ByteArray> {
            val length = readIntLE(input)
            val type = readIntLE(input)
            if (length < 8 || length > 64 * 1024 * 1024) throw IOException(tr(R.string.err_bad_packet))
            return type to ByteArray(length - 8).also { input.readFully(it) }
        }

        private fun readIntLE(input: DataInputStream): Int = Integer.reverseBytes(input.readInt())

        private fun DataInputStream.skipFully(n: Int) {
            var left = n
            while (left > 0) {
                val skipped = skipBytes(left)
                if (skipped <= 0) { readByte(); left-- } else left -= skipped
            }
        }
    }
}
