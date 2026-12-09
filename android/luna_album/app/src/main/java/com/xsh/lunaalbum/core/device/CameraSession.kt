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
import com.xsh.lunaalbum.core.protocol.Proto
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
    private val filesDir: java.io.File? = null,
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

    /** insta360-luna-downloader AUTH_PAYLOADS verbatim — the only fw 1.2.7 field-verified link holder. */
    private val downloaderAuth1 = byteArrayOf(
        0x55, 0x43, 0x44, 0x32, 0x01, 0x0C, 0x05, 0x0F, 0x00, 0x00, 0x00, 0x00,
        0x37, 0x05, 0x47, 0x7C,
    )

    private val downloaderAuth2 = byteArrayOf(
        0x55, 0x43, 0x44, 0x32, 0x01, 0x0C, 0x04, 0x10, 0x0F, 0x00, 0x00, 0x00,
        0x08, 0x00, 0x02, 0x01, 0x00, 0x00, (0x80).toByte(), 0x00, 0x00,
        0x08, 0x30, 0x08, 0x0F, 0x08, 0x0B, 0x7C, 0x00, (0x8E).toByte(), 0x7C,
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
        // fw 1.2.7 field matrix (2026-12-09): preface alone -> EOF at 5 s;
        // preface + cmd 8 -> RST at 5 s; beat loop -> RST at 6 s; the
        // downloader's verbatim two frames (heartbeat seq 0F + cmd 8
        // [48,15,11] id 0x80000001) are the ONLY traffic that kept the link
        // open (2+ min). Send those, then probe whether the nginx file
        // server answers — that is what the album app actually needs.
        transport.send(downloaderAuth1)
        transport.send(downloaderAuth2)
        L.i(TAG, "downloader-auth frames sent (link holder)")
        val httpProbe = scope.launch(io) {
            delay(PROBE_DELAY_MS)
            // allow-runcatching: 探针内为阻塞式网络 IO（无挂起点），失败仅记日志
            runCatching {
                val connection = java.net.URL(INDEX_URL).openConnection() as java.net.HttpURLConnection
                connection.connectTimeout = PROBE_TIMEOUT_MS
                connection.readTimeout = PROBE_TIMEOUT_MS
                connection.setRequestProperty("User-Agent", "LunaAlbum/1.0")
                L.i(TAG, "HTTP probe: response ${connection.responseCode}")
                if (connection.responseCode == 200) {
                    val text = connection.inputStream.bufferedReader().use { it.readText() }
                    L.i(TAG, "HTTP index ${text.length}B: ${text.take(160)}")
                }
            }.onFailure { L.w(TAG, "HTTP probe failed: ${it.message}") }
        }
        jobs = listOf(receiveJob, httpProbe)
        try {
            callbacks.onPhase(Phase.Authorizing)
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

            val heartbeatJob = scope.launch { heartbeatLoop() }
            jobs = listOf(receiveJob, heartbeatJob)

            callbacks.onPhase(Phase.EnteringMedia)
            request(Luna.CMD_SET_ACCESS_CAMERA_FILE_STATE, Luna.mediaLibraryBody())

            connected = true
            callbacks.onPhase(Phase.Connected)
            callbacks.onConnected(info)
            scope.launch(io) { probeMediaCommands() }
            holdOpen()
            throw IOException("session stopped")
        } finally {
            connected = false
            jobs.forEach { it.cancel() }
            jobs = emptyList()
            transport.disconnect()
        }
    }

    /**
     * Stage 3 field calibration (cmd 13/38 bodies): the nginx autoindex is
     * off on fw 1.2.7 (403 on every directory), so the file list must come
     * from UCD2. Semantics are documented (media type 2/3/6, limit
     * INT32_MAX, location 2/3) but field numbers are not — send candidates
     * and hex-dump whatever the camera answers.
     */
    internal suspend fun probeMediaCommands() {
        val intMax = 2_147_483_647
        val candidates: List<Pair<String, Pair<Int, ByteArray>>> = listOf(
            Pair("13/empty", Pair(13, ByteArray(0))),
            Pair("13/f1=2", Pair(13, Proto.integer(1, 2))),
            Pair("13/f1=2,f2=MAX,f3=2", Pair(13, Proto.integer(1, 2) + Proto.integer(2, intMax) + Proto.integer(3, 2))),
            Pair("13/f2=MAX", Pair(13, Proto.integer(2, intMax))),
            Pair("38/empty", Pair(38, ByteArray(0))),
            Pair("38/f1=2", Pair(38, Proto.integer(1, 2))),
        )
        for ((label, command) in candidates) {
            val (code, body) = command
            val reply = try {
                probeRequest(code, body)
            } catch (error: IOException) {
                L.w(TAG, "probe $label: ${error.message}")
                continue
            }
            L.i(TAG, "probe $label -> code=${reply.code} body=${reply.body.size}B")
            L.i(TAG, "probe $label hex: ${reply.body.toHexPreview()}")
            if (reply.body.size > 1_000) {
                // 一次性校准落盘：adb exec-out run-as com.xsh.lunaalbum cat files/calib_cmd38.bin
                // allow-runcatching: writeBytes 无挂起点，失败仅记日志
                runCatching {
                    val out = java.io.File(checkNotNull(filesDir) { "no dump dir" }, "calib_cmd38.bin")
                    out.writeBytes(reply.body)
                    L.i(TAG, "calibration dump saved: ${out.path} (${reply.body.size}B)")
                }
            }
        }
    }

    /** Raw request that returns ANY reply code (500 included) for probing. */
    private suspend fun probeRequest(code: Int, body: ByteArray): Ucd2Message = requestMutex.withLock {
        val identifier = messageIds.get() % 0x3FFFFFFE + 1
        messageIds.set(identifier)
        val sequence = frameSequences.getAndIncrement() and 0xFF
        val deferred = CompletableDeferred<Ucd2Message>()
        pending[identifier] = deferred
        try {
            transport.send(Ucd2.encodePlainFrame(sequence, code, identifier, body))
            withTimeout(REQUEST_TIMEOUT_MS) { deferred.await() }
        } finally {
            pending.remove(identifier)
        }
    }

    private fun ByteArray.toHexPreview(): String =
        take(240).joinToString(" ") { "%02X".format(it) } + if (size > 240) " …(${size}B)" else ""

    /**
     * FR-004 file list via cmd 38 (empty body — the full metadata list is the
     * reply; nginx autoindex is off on fw 1.2.7). Requires [connected].
     */
    internal suspend fun fileListRaw(): ByteArray {
        require(connected) { "fileListRaw: session not connected" }
        return request(Luna.CMD_GET_FILEINFO_LIST, ByteArray(0)).body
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
            val reply = try {
                withTimeout(REQUEST_TIMEOUT_MS) { deferred.await() }
            } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
                // runProvisioning rethrows CancellationException unchanged, so a
                // bare request timeout would silently kill the connect job and
                // leave the UI stuck on "连接中…" (field-found 2026-12-09).
                throw IOException("camera did not answer command $code within ${REQUEST_TIMEOUT_MS}ms")
            }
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
        const val INDEX_URL = "http://192.168.42.1/storage_internal/DCIM/Camera01/"
        const val PROBE_DELAY_MS = 500L
        const val PROBE_TIMEOUT_MS = 3_000
    }
}

/** Model check prefix used by the TCP side (camera.py uses a substring check). */
const val MODEL_PREFIX = "Luna Ultra"
