// Kotlin guideline compliant (android-kotlin-standard)
// wire-format/math: numeric literals are protocol layout constants
// documented in protocol/ucd2-frame.md — suppress MagicNumber file-wide
@file:Suppress("MagicNumber")

package com.xsh.lunaalbum.core.device
import com.xsh.lunaalbum.core.log.L
import com.xsh.lunaalbum.core.protocol.DeviceInfo
import com.xsh.lunaalbum.core.protocol.Frame
import com.xsh.lunaalbum.core.protocol.Luna
import com.xsh.lunaalbum.core.protocol.MalformedProtoException
import com.xsh.lunaalbum.core.protocol.Reassembler
import com.xsh.lunaalbum.core.protocol.Ucd2
import com.xsh.lunaalbum.core.protocol.Ucd2Message
import com.xsh.lunaalbum.core.transport.tcp.TcpTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * One long-lived camera control session over TCP 6666 (UCD2, all plain).
 *
 * Session spine per protocol/ucd2-transport.md: preface → type-5 greeting →
 * heartbeats (2 s) → device info (cmd 8) → authorization check (cmd 39, the
 * identity approved over BLE) → media-library state (cmd 118 {1:1}, the
 * album's entry state per protocol/media.md) → Connected. Ported from
 * luna_motion's CameraSession; album drops the shooting-view wake, the
 * capture-status poll and all gimbal/capture commands — the session's only
 * duty here is staying alive (heartbeats gate the HTTP file server's 401) and
 * carrying media commands (Stage 2+).
 */
class CameraSession(
    private val identity: String,
    private val transport: TcpTransport,
    private val io: CoroutineDispatcher,
    @Volatile private var callbacks: Callbacks = Callbacks(),
) {
    /** Session phases reported during [runOnce]; Connected is the steady state. */
    enum class Phase { Connecting, Greeting, Authorizing, EnteringMedia, Connected }

    data class Callbacks(
        val onPhase: (Phase) -> Unit = {},
        val onConnected: (DeviceInfo) -> Unit = {},
    )

    private val scope = CoroutineScope(SupervisorJob() + io)

    private val parser = Reassembler()
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<Ucd2Message>>()
    private val requestMutex = Mutex()
    private val messageIds = AtomicInteger(0)
    private val frameSequences = AtomicInteger(0)

    private var greeting = CompletableDeferred<Unit>()
    private var jobs = listOf<Job>()

    @Volatile
    private var connected = false

    private val preface = byteArrayOf(
        0x11, 0x00, 0x00, 0x00, 0x06, 0x00, 0x00, 0xaf.toByte(), 0xfa.toByte(),
        0xaf.toByte(), 0xfa.toByte(), 0xaf.toByte(), 0xfa.toByte(), 0xaf.toByte(),
        0xfa.toByte(), 0xaf.toByte(), 0xfa.toByte(),
    )

    /**
     * One connect attempt: runs the full spine and returns once Connected;
     * keeps heartbeating until [close] or a transport failure. Exposed for
     * Stage 2+ media commands; the HTTP file fetch rides on this session
     * staying open (media.md: without it the server answers 401).
     */
    @Suppress("ThrowsCount") // each throw maps to one session-phase failure
    suspend fun runOnce(callbacks: Callbacks): DeviceInfo {
        this.callbacks = callbacks
        greeting = CompletableDeferred()
        parser.reset()
        pending.clear()

        callbacks.onPhase(Phase.Connecting)
        // subscribe BEFORE connect: SharedFlow has no replay, so the camera's
        // first bytes after TCP accept would otherwise be dropped
        val receiveJob = scope.launch { receiveLoop() }
        jobs = listOf(receiveJob)
        transport.connect()
        transport.send(preface)
        L.i(TAG, "preface sent, awaiting greeting")
        try {
            try {
                withTimeout(GREETING_TIMEOUT_MS) { greeting.await() }
            } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
                throw IOException("TCP greeting timeout — camera sent no heartbeat")
            }
            // Heartbeat only starts once the greeting proves the link is live
            val heartbeatJob = scope.launch { heartbeatLoop() }
            jobs = listOf(receiveJob, heartbeatJob)

            callbacks.onPhase(Phase.Authorizing)
            L.i(TAG, "greeting ok, requesting device info")
            val info = Luna.parseDeviceReply(
                request(Luna.CMD_GET_OPTIONS, Luna.getOptionsBody(listOf(Luna.OPT_MODEL, Luna.OPT_FIRMWARE))).body,
            ) ?: throw IOException("Device info reply missing")
            require(MODEL_PREFIX in info.model) { "Unexpected model: ${info.model}" }

            val authStatus = Luna.parseAuthorizationStatus(
                request(Luna.CMD_CHECK_AUTHORIZATION, Luna.checkAuthBody(identity)).body,
            )
            require(authStatus == AUTH_STATUS_OK) {
                "TCP authorization failed (status $authStatus); run the BLE bootstrap first"
            }

            callbacks.onPhase(Phase.EnteringMedia)
            request(Luna.CMD_SET_ACCESS_CAMERA_FILE_STATE, Luna.mediaLibraryBody())

            connected = true
            callbacks.onPhase(Phase.Connected)
            callbacks.onConnected(info)
            holdOpen()
            throw IOException("session stopped")
        } finally {
            connected = false
            jobs.forEach { it.cancel() }
            jobs = emptyList()
            transport.disconnect()
        }
    }

    /** Sends a UCD2 command and awaits its reply; media commands ride on this. */
    internal suspend fun request(code: Int, body: ByteArray): Ucd2Message = requestMutex.withLock {
        val identifier = messageIds.get() % 0x3FFFFFFE + 1
        messageIds.set(identifier)
        val sequence = frameSequences.getAndIncrement() and 0xFF
        val deferred = CompletableDeferred<Ucd2Message>()
        pending[identifier] = deferred
        try {
            transport.send(Ucd2.encodePlainFrame(sequence, code, identifier, body))
            val reply = withTimeout(REQUEST_TIMEOUT_MS) { deferred.await() }
            if (reply.code != Luna.REPLY_OK) {
                throw IOException("camera rejected command $code (code ${reply.code})")
            }
            reply
        } finally {
            pending.remove(identifier)
        }
    }

    fun close() {
        connected = false
        scope.cancel()
    }

    // ---- wire --------------------------------------------------------------

    private suspend fun receiveLoop() {
        try {
            transport.incoming.collect { chunk ->
                L.d(TAG, "TCP rx ${chunk.size}B")
                val frames = parser.feed(chunk)
                if (frames.isEmpty()) L.d(TAG, "feed -> 0 frames (pending bytes)")
                for (frame: Frame in frames) {
                    L.d(TAG, "frame type=${frame.frameType} seq=${frame.sequence}")
                    when (frame.frameType) {
                        Ucd2.TYPE_HEARTBEAT -> if (!greeting.isCompleted) greeting.complete(Unit)
                        Ucd2.TYPE_MESSAGE -> onMessage(frame)
                    }
                }
            }
        } catch (error: IOException) {
            L.w(TAG, "receive loop ended: ${error.message}")
        } catch (error: MalformedProtoException) {
            L.w(TAG, "receive loop ended on malformed frame: ${error.message}")
        }
    }

    private fun onMessage(frame: Frame) {
        val message = frame.plainMessage() ?: return
        val waiting = pending[message.identifier]
        if (waiting != null && !waiting.isCompleted &&
            (message.code == Luna.REPLY_OK || message.code == Luna.REPLY_REJECTED)
        ) {
            waiting.complete(message)
        }
    }

    private suspend fun heartbeatLoop() {
        try {
            while (true) {
                transport.send(Ucd2.heartbeatPacket(frameSequences.getAndIncrement() and 0xFF))
                delay(HEARTBEAT_INTERVAL_MS)
            }
        } catch (error: IOException) {
            L.w(TAG, "heartbeat loop ended: ${error.message}")
        }
    }

    /** Holds the session open after Connected (heartbeat loop runs in [jobs]). */
    private suspend fun holdOpen() {
        while (connected) delay(HOLD_POLL_MS)
    }

    private companion object {
        const val TAG = "CameraSession"
        const val GREETING_TIMEOUT_MS = 8_000L
        const val REQUEST_TIMEOUT_MS = 8_000L
        const val HEARTBEAT_INTERVAL_MS = 2_000L
        const val HOLD_POLL_MS = 1_000L
        const val AUTH_STATUS_OK = 0L
    }
}

/** Model check prefix used by the TCP side (camera.py uses a substring check). */
const val MODEL_PREFIX = "Luna Ultra"
