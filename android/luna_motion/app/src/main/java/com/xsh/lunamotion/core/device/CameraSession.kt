// Kotlin guideline compliant (android-kotlin-standard)
// wire-format/math: numeric literals are protocol layout constants
// documented in protocol/ucd2-frame.md — suppress MagicNumber file-wide
@file:Suppress("MagicNumber")

package com.xsh.lunamotion.core.device
import com.xsh.lunamotion.core.log.L
import com.xsh.lunamotion.core.protocol.CaptureStatus
import com.xsh.lunamotion.core.protocol.DeviceInfo
import com.xsh.lunamotion.core.protocol.Frame
import com.xsh.lunamotion.core.protocol.GimbalAngle
import com.xsh.lunamotion.core.protocol.Luna
import com.xsh.lunamotion.core.protocol.MalformedProtoException
import com.xsh.lunamotion.core.protocol.Reassembler
import com.xsh.lunamotion.core.protocol.Ucd2
import com.xsh.lunamotion.core.protocol.Ucd2Message
import com.xsh.lunamotion.core.transport.tcp.TcpTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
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
 * identity approved over BLE) → gimbal wake (cmd 118 {1:5}) → capture-status
 * poll (cmd 15, every 2 s) with 8208 push notifications. Ported from
 * host/luna_ctrl/camera.py; the caller wraps it in the reconnect loop.
 */
class CameraSession(
    private val identity: String,
    private val transport: TcpTransport,
    private val io: CoroutineDispatcher,
    @Volatile private var callbacks: Callbacks = Callbacks(),
) {
    /** Session phases reported during [runOnce]; Connected is the steady state. */
    enum class Phase { Connecting, Greeting, Authorizing, WakingGimbal, Connected }

    data class Callbacks(
        val onPhase: (Phase) -> Unit = {},
        val onConnected: (DeviceInfo) -> Unit = {},
        val onStatus: (CaptureStatus) -> Unit = {},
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

    /** Camera-side capture status snapshot (recording flag + seconds). */
    @Volatile
    var captureStatus: CaptureStatus = CaptureStatus(0, 0)
        private set

    /** Push-only capture-status updates for the UI. */
    private val mutableStatus = MutableSharedFlow<CaptureStatus>(extraBufferCapacity = FLOW_BUFFER)
    val statusEvents: SharedFlow<CaptureStatus> = mutableStatus

    private val preface = byteArrayOf(
        0x11, 0x00, 0x00, 0x00, 0x06, 0x00, 0x00, 0xaf.toByte(), 0xfa.toByte(),
        0xaf.toByte(), 0xfa.toByte(), 0xaf.toByte(), 0xfa.toByte(), 0xaf.toByte(),
        0xfa.toByte(), 0xaf.toByte(), 0xfa.toByte(),
    )

    /**
     * One connect attempt: runs the full spine and returns once Connected;
     * keeps polling/heartbeating until [close] or a transport failure.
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
            // (reference: camera.py starts the beat loop after the greeting)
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

            callbacks.onPhase(Phase.WakingGimbal)
            request(Luna.CMD_SET_ACCESS_CAMERA_FILE_STATE, Luna.wakeGimbalBody())

            connected = true
            callbacks.onPhase(Phase.Connected)
            callbacks.onConnected(info)
            pollStatusLoop()
            throw IOException("session stopped")
        } finally {
            connected = false
            jobs.forEach { it.cancel() }
            jobs = emptyList()
            transport.disconnect()
        }
    }

    fun close() {
        connected = false
        scope.cancel()
    }

    // ---- control surface (valid while Connected) ---------------------------

    suspend fun photo() {
        require(connected) { "not connected" }
        request(Luna.CMD_PHOTO, ByteArray(0))
    }

    suspend fun recordStart() {
        require(connected) { "not connected" }
        request(Luna.CMD_RECORD_START, Luna.recordStartBody())
        refreshStatus()
    }

    suspend fun recordStop() {
        require(connected) { "not connected" }
        request(Luna.CMD_RECORD_STOP, Luna.recordStopBody())
        refreshStatus()
    }

    suspend fun recenter() {
        require(connected) { "not connected" }
        request(Luna.CMD_GIMBAL_CONTROL, Luna.gimbalRecenterBody())
    }

    /** Readback pose; grf 0 means on-target, 1 means travelling/unreachable. */
    suspend fun getAngle(): GimbalAngle? {
        require(connected) { "not connected" }
        return Luna.parseGimbalAngleReply(
            request(Luna.CMD_GIMBAL_CONTROL, Luna.gimbalGetAngleBody()).body,
        )
    }

    /** Fire-and-forget SET_ANGLE for the 30 Hz motion stream. */
    fun setAngle(pitch: Float, yaw: Float) {
        if (!connected) return
        sendOnly(Luna.CMD_GIMBAL_CONTROL, Luna.gimbalSetAngleBody(pitch, yaw))
    }

    private suspend fun refreshStatus() {
        val status = Luna.parseCaptureStatus(request(Luna.CMD_GET_STATUS, ByteArray(0)).body)
        if (status != null) {
            captureStatus = status
            callbacks.onStatus(status)
            mutableStatus.emit(status)
        }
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
        } else if (message.code == Luna.NOTIFY_CAPTURE_STATUS) {
            val status = Luna.parseCaptureStatus(message.body)
            if (status != null) {
                captureStatus = status
                callbacks.onStatus(status)
                mutableStatus.tryEmit(status)
            }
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

    private suspend fun pollStatusLoop() {
        while (connected) {
            delay(HEARTBEAT_INTERVAL_MS)
            runCatching { refreshStatus() }
                .onFailure { L.w(TAG, "status poll failed: ${it.message}") }
        }
    }

    private suspend fun request(code: Int, body: ByteArray): Ucd2Message = requestMutex.withLock {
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

    private fun sendOnly(code: Int, body: ByteArray) {
        val identifier = messageIds.get() % 0x3FFFFFFE + 1
        messageIds.set(identifier)
        val sequence = frameSequences.getAndIncrement() and 0xFF
        scope.launch {
            runCatching {
                transport.send(Ucd2.encodePlainFrame(sequence, code, identifier, body))
            }.onFailure { L.d(TAG, "sendOnly failed: ${it.message}") }
        }
    }

    private companion object {
        const val TAG = "CameraSession"
        const val GREETING_TIMEOUT_MS = 8_000L
        const val REQUEST_TIMEOUT_MS = 8_000L
        const val HEARTBEAT_INTERVAL_MS = 2_000L
        const val AUTH_STATUS_OK = 0L
        const val FLOW_BUFFER = 32
    }
}

/** Model check prefix used by the TCP side (camera.py uses a substring check). */
const val MODEL_PREFIX = "Luna Ultra"
