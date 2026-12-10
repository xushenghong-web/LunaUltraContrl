// Kotlin guideline compliant (android-kotlin-standard)
@file:Suppress("MagicNumber")

package com.xsh.lunaalbum.core.device

import com.xsh.lunaalbum.core.log.L
import com.xsh.lunaalbum.core.protocol.Luna
import com.xsh.lunaalbum.core.protocol.Proto
import com.xsh.lunaalbum.core.protocol.Reassembler
import com.xsh.lunaalbum.core.protocol.Ucd2
import com.xsh.lunaalbum.core.transport.tcp.TcpTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * FR-010 reconnect stability gate tests against a real loopback TCP server:
 * verifies dying-camera shutdown windows never emit false `onConnected`, while
 * genuinely recovered links promote to Connected after the stability probe.
 */
class CameraSessionReconnectStabilityTest {

    @Before
    fun setUp() {
        L.logcatEnabled = false
    }

    @After
    fun tearDown() {
        L.logcatEnabled = true
    }

    @Test
    fun `FR-010 相机关机窗口内断开不得误报重连成功`() = runBlocking {
        val connectedCount = AtomicInteger(0)
        val server = startFakeCamera(dropAfterMediaEnterMs = 150L)
        try {
            val transport = TcpTransport("127.0.0.1", server.port, Dispatchers.IO)
            val session = CameraSession("test-id", transport, Dispatchers.IO)
            var threw = false
            try {
                session.runOnce(
                    callbacks = CameraSession.Callbacks(
                        onConnected = { connectedCount.incrementAndGet() },
                    ),
                    connectTimeoutMs = 2_000L,
                    stabilizeMs = 600L,
                )
            } catch (_: IOException) {
                threw = true
            } finally {
                session.close()
            }
            assertTrue("expected IOException when camera drops during stability window", threw)
            assertEquals("must not emit false onConnected during shutdown window", 0, connectedCount.get())
        } finally {
            server.stop()
        }
    }

    @Test
    fun `FR-010 稳定恢复通过二次探查后正常回调已连接`() = runBlocking {
        val connectedCount = AtomicInteger(0)
        val server = startFakeCamera(dropAfterMediaEnterMs = null)
        try {
            val transport = TcpTransport("127.0.0.1", server.port, Dispatchers.IO)
            val session = CameraSession("test-id", transport, Dispatchers.IO)
            var threw = false
            try {
                session.runOnce(
                    callbacks = CameraSession.Callbacks(
                        onConnected = {
                            connectedCount.incrementAndGet()
                            session.close()
                        },
                    ),
                    connectTimeoutMs = 2_000L,
                    stabilizeMs = 250L,
                )
            } catch (_: IOException) {
                threw = true
            } finally {
                session.close()
            }
            assertTrue("session should exit cleanly once closed after connect", threw)
            assertEquals("expected onConnected once after stability check", 1, connectedCount.get())
        } finally {
            server.stop()
        }
    }

    private class FakeCameraServer(private val socket: ServerSocket, private val worker: Thread) {
        val port: Int get() = socket.localPort
        fun stop() {
            runCatching { socket.close() }
            worker.join(1_000L)
        }
    }

    private fun startFakeCamera(dropAfterMediaEnterMs: Long?): FakeCameraServer {
        val serverSocket = ServerSocket(0)
        val worker = thread(isDaemon = true) {
            runCatching {
                serverSocket.accept().use { client ->
                    val input = client.getInputStream()
                    val output = client.getOutputStream()
                    val reassembler = Reassembler()
                    val buffer = ByteArray(4096)
                    var seq = 0
                    while (!serverSocket.isClosed) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        for (frame in reassembler.feed(buffer.copyOf(read))) {
                            val msg = if (frame.frameType == Ucd2.TYPE_MESSAGE) frame.plainMessage() else null
                            val body = msg?.let { replyBodyFor(it.code) }
                            if (msg != null && body != null) {
                                val reply = encodeReplyFrame(seq++ and 0xFF, Luna.REPLY_OK, msg.identifier, body)
                                output.write(reply)
                                output.flush()
                                val shouldDrop = msg.code == Luna.CMD_SET_ACCESS_CAMERA_FILE_STATE &&
                                    dropAfterMediaEnterMs != null
                                if (shouldDrop) {
                                    Thread.sleep(requireNotNull(dropAfterMediaEnterMs))
                                    return@use
                                }
                            }
                        }
                    }
                }
            }
        }
        return FakeCameraServer(serverSocket, worker)
    }

    private fun replyBodyFor(code: Int): ByteArray? = when (code) {
        Luna.CMD_GET_OPTIONS -> {
            val nested = Proto.blob(Luna.OPT_MODEL, "Luna Ultra".encodeToByteArray()) +
                Proto.blob(Luna.OPT_FIRMWARE, "1.2.7".encodeToByteArray())
            Proto.blob(2, nested)
        }
        Luna.CMD_CHECK_AUTHORIZATION -> Proto.integer(1, 0)
        Luna.CMD_SET_ACCESS_CAMERA_FILE_STATE -> ByteArray(0)
        Luna.CMD_GET_FILEINFO_LIST -> ByteArray(0)
        else -> null
    }

    private fun encodeReplyFrame(sequence: Int, code: Int, identifier: Int, body: ByteArray): ByteArray {
        val inner = ByteArray(9) + body
        inner[0] = (code and 0xFF).toByte()
        inner[1] = ((code ushr 8) and 0xFF).toByte()
        inner[2] = 2
        val bareId = identifier and 0x7FFFFFFF
        inner[3] = (bareId and 0xFF).toByte()
        inner[4] = ((bareId ushr 8) and 0xFF).toByte()
        inner[5] = ((bareId ushr 16) and 0xFF).toByte()
        inner[6] = ((bareId ushr 24) and 0xFF).toByte()
        val header = byteArrayOf(
            0x55, 0x43, 0x44, 0x32, Ucd2.VERSION.toByte(), Ucd2.HEADER_PLAIN.toByte(),
            Ucd2.TYPE_MESSAGE.toByte(), sequence.toByte(),
            (inner.size and 0xFF).toByte(),
            ((inner.size ushr 8) and 0xFF).toByte(),
            ((inner.size ushr 16) and 0xFF).toByte(),
            ((inner.size ushr 24) and 0xFF).toByte(),
        )
        val packet = header + inner
        val crc = Ucd2.checksum(packet)
        return packet + byteArrayOf(
            (crc and 0xFF).toByte(),
            ((crc ushr 8) and 0xFF).toByte(),
            ((crc ushr 16) and 0xFF).toByte(),
            ((crc ushr 24) and 0xFF).toByte(),
        )
    }
}
