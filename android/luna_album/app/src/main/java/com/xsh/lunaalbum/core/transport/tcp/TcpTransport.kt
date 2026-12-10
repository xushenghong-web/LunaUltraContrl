// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.transport.tcp
import com.xsh.lunaalbum.core.log.L
import com.xsh.lunaalbum.core.util.suspendRunCatching
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Byte-level TCP channel to the camera (192.168.42.1:6666, TCP_NODELAY).
 * Protocol semantics (preface/heartbeat/messages) live in the device layer —
 * this class only moves bytes and reports closure.
 */
class TcpTransport(
    private val host: String,
    private val port: Int,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val inbound = MutableSharedFlow<ByteArray>(extraBufferCapacity = FLOW_BUFFER)
    private val closed = MutableSharedFlow<Throwable?>(extraBufferCapacity = FLOW_BUFFER)
    private var socket: Socket? = null
    private var readerScope: CoroutineScope? = null

    /** Raw inbound bytes, split per socket read. */
    val incoming: SharedFlow<ByteArray> = inbound

    /** Completes with null on clean EOF, or the IO error that killed the link. */
    val onClosed: SharedFlow<Throwable?> = closed

    /** Opens the socket (bounded by [connectTimeoutMs]); TCP_NODELAY is mandatory. */
    suspend fun connect(connectTimeoutMs: Long = CONNECT_TIMEOUT_MS) = withContext(io) {
        disconnect()
        val s = Socket()
        try {
            s.connect(InetSocketAddress(host, port), connectTimeoutMs.toInt())
            s.tcpNoDelay = true
            s.soTimeout = READ_TIMEOUT_MS
        } catch (error: IOException) {
            suspendRunCatching { s.close() }
            throw IOException("TCP connect $host:$port failed: ${error.message}", error)
        }
        socket = s
        val scope = CoroutineScope(SupervisorJob() + io)
        readerScope = scope
        val input = s.getInputStream()
        scope.launch {
            val buffer = ByteArray(READ_BUFFER)
            L.i(TAG, "reader loop started (bound=${s.isBound}, connected=${s.isConnected})")
            try {
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) {
                        L.i(TAG, "reader: camera closed the connection (EOF)")
                        closed.emit(null) // camera closed the connection
                        break
                    }
                    inbound.emit(buffer.copyOf(count))
                }
            } catch (error: IOException) {
                L.w(TAG, "reader died: ${error.message}")
                closed.emit(error)
            }
        }
        L.i(TAG, "connected $host:$port")
    }

    suspend fun send(payload: ByteArray) = withContext(io) {
        val s = socket ?: throw IOException("socket closed")
        // a wedged camera-side stack must not hang the session coroutine forever
        // allow-runcatching: 发送超时（TimeoutCancellationException）按业务失败处理
        val outcome = runCatching {
            kotlinx.coroutines.withTimeout(SEND_TIMEOUT_MS) {
                s.getOutputStream().let { out ->
                    out.write(payload)
                    out.flush()
                }
            }
        }
        outcome.getOrElse { error ->
            throw IOException(
                when (error) {
                    is kotlinx.coroutines.TimeoutCancellationException ->
                        "TCP write timeout (${SEND_TIMEOUT_MS}ms)"
                    else -> "TCP write failed: ${error.message}"
                },
                error,
            )
        }
    }

    suspend fun disconnect() {
        readerScope?.cancel()
        readerScope = null
        socket?.let { s ->
            withContext(io) {
                suspendRunCatching { s.close() }
            }
        }
        socket = null
    }

    private companion object {
        const val TAG = "TcpTransport"
        const val CONNECT_TIMEOUT_MS = 6_000L
        const val READ_TIMEOUT_MS = 6_000
        const val SEND_TIMEOUT_MS = 5_000L
        const val READ_BUFFER = 65536
        const val FLOW_BUFFER = 64
    }
}
