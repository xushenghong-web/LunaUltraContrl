// Kotlin guideline compliant (android-kotlin-standard)
// wire-format/math: numeric literals are protocol layout constants
// documented in protocol/ucd2-frame.md — suppress MagicNumber file-wide
@file:Suppress("MagicNumber")

package com.xsh.lunaalbum.core.transport.ble
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import com.xsh.lunaalbum.core.crypto.Scheme3
import com.xsh.lunaalbum.core.log.L
import com.xsh.lunaalbum.core.protocol.FrameUnsealer
import com.xsh.lunaalbum.core.protocol.Luna
import com.xsh.lunaalbum.core.protocol.Proto
import com.xsh.lunaalbum.core.protocol.Reassembler
import com.xsh.lunaalbum.core.protocol.Ucd2
import com.xsh.lunaalbum.core.protocol.Ucd2Message
import com.xsh.lunaalbum.core.util.suspendRunCatching
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** GATT fingerprint of the camera's provisioning service (protocol/ble.md). */
object BleSpec {
    val SERVICE_UUID: UUID = UUID.fromString("0000be80-0000-1000-8000-00805f9b34fb")
    val WRITE_UUID: UUID = UUID.fromString("0000be81-0000-1000-8000-00805f9b34fb")
    val NOTIFY_UUID: UUID = UUID.fromString("0000be82-0000-1000-8000-00805f9b34fb")
    val CCC_DESCRIPTOR_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    /** Conservative chunk size, source-backed (session.py WRITE_CHUNK). */
    const val WRITE_CHUNK = 206
    const val REQUEST_MTU = 517

    const val WRITE_TIMEOUT_MS = 10_000L
    const val REPLY_TIMEOUT_MS = 15_000L
    const val PROBE_REPLY_TIMEOUT_MS = 2_500L
    const val GREETING_TIMEOUT_MS = 5_000L
    const val APPROVAL_TIMEOUT_MS = 120_000L
    const val CONNECT_TIMEOUT_MS = 30_000L
    const val NOTIFY_SUBSCRIBE_TIMEOUT_MS = 10_000L
}

/** BLE scan candidate: strongest first (scanner picks index 0 automatically). */
data class BleCandidate(val name: String, val address: String, val rssi: Int)

/** BLE link failure; message is a stable machine key, not user-facing text. */
class BleException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Camera refused a command (reply code 500) or returned an unexpected status. */
class CameraRejectException(message: String) : Exception(message)

/**
 * One BLE connection's UCD2 message exchange over GATT: notification pump,
 * correlated request/reply, on-camera approval queue. Ported from
 * host/luna_ble_test/session.py — write BE81 WITH response in [BleSpec.WRITE_CHUNK]
 * chunks, subscribe BE82, scheme-3 encryption after key negotiation.
 *
 * BLE GATT ops are serialized by [requestMutex]; every suspend step is driven
 * by its own callback-completed continuation.
 */
@SuppressLint("MissingPermission") // permission flow is owned by the caller (FR-001)
class GattSession(private val context: Context) {

    /** AES-128-GCM session key; null until the cmd 241 exchange completes. */
    @Volatile
    var key: ByteArray? = null

    /** True while the underlying GATT link reports STATE_CONNECTED. */
    @Volatile
    var isConnected: Boolean = false
        private set

    private val parser = Reassembler()
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<Ucd2Message>>()
    private val pendingEncrypted = ConcurrentHashMap<Int, Boolean>()
    private val approvals = Channel<Ucd2Message>(APPROVAL_CHANNEL_CAPACITY)
    private val requestMutex = Mutex()
    private val messageIds = AtomicInteger(0)
    private val frameSequences = AtomicInteger(0)
    private var writeReady: CompletableDeferred<Unit>? = null
    private var failure: Throwable? = null

    // Sequential connect-phase continuations (each completes before the next starts)
    private var connectedDeferred = CompletableDeferred<Unit>()
    private var discoveredDeferred = CompletableDeferred<Unit>()
    private var mtuDeferred = CompletableDeferred<Unit>()
    private var notifyEnabledDeferred = CompletableDeferred<Unit>()
    private var firstNotify = CompletableDeferred<Unit>()

    private var gatt: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null

    val receivedNotifications = AtomicInteger(0)

    // ---- connect sequence -------------------------------------------------

    /** Connects, discovers the BE80 service, requests MTU, enables BE82 notify. */
    suspend fun connect(device: BluetoothDevice) {
        connectedDeferred = CompletableDeferred()
        discoveredDeferred = CompletableDeferred()
        mtuDeferred = CompletableDeferred()
        notifyEnabledDeferred = CompletableDeferred()
        firstNotify = CompletableDeferred()
        try {
            connectInner(device)
        } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
            throw BleException("GATT connect sequence timed out")
        }
    }

    private suspend fun connectInner(device: BluetoothDevice) {
        withTimeout(BleSpec.CONNECT_TIMEOUT_MS) {
            val callback = object : BluetoothGattCallback() {
                override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                    when (newState) {
                        BluetoothProfile.STATE_CONNECTED ->
                            if (status == BluetoothGatt.GATT_SUCCESS) {
                                isConnected = true
                                connectedDeferred.complete(Unit)
                                // Request shorter BLE connection interval (7.5–15ms) to speed up
                                // service discovery, MTU negotiation, and provisioning commands.
                                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                                g.discoverServices()
                            } else {
                                isConnected = false
                                fail(BleException("GATT status $status"))
                            }
                        BluetoothProfile.STATE_DISCONNECTED -> {
                            isConnected = false
                            fail(BleException("GATT disconnected (status $status)"))
                        }
                    }
                }

                override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        fail(BleException("Service discovery failed (status $status)"))
                        return
                    }
                    val service = g.getService(BleSpec.SERVICE_UUID)
                    val write = service?.getCharacteristic(BleSpec.WRITE_UUID)
                    val notify = service?.getCharacteristic(BleSpec.NOTIFY_UUID)
                    if (write == null || notify == null) {
                        fail(BleException("GATT fingerprint mismatch (BE81/BE82 missing)"))
                        return
                    }
                    writeCharacteristic = write
                    discoveredDeferred.complete(Unit)
                    g.requestMtu(BleSpec.REQUEST_MTU)
                }

                override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
                    // MTU is best effort; chunking stays at the conservative 206
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        L.i(TAG, "MTU negotiated: $mtu")
                        mtuDeferred.complete(Unit)
                    } else {
                        mtuDeferred.completeExceptionally(
                            BleException("MTU negotiation failed (status $status)"),
                        )
                    }
                    // allow-runcatching: GATT 回调线程非挂起上下文，无取消语义
                    runCatching { enableNotify(g) }
                        .onFailure { L.e(TAG, "enableNotify threw: ${it.javaClass.simpleName}: ${it.message}") }
                }

                override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                    L.i(TAG, "onDescriptorWrite status=$status")
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        notifyEnabledDeferred.complete(Unit)
                    } else {
                        fail(BleException("Notify subscribe failed (status $status)"))
                    }
                }

                @Deprecated("Pre-API 33 callback")
                override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
                    handleNotify(characteristic.value ?: return)
                }

                override fun onCharacteristicChanged(
                    g: BluetoothGatt,
                    characteristic: BluetoothGattCharacteristic,
                    value: ByteArray,
                ) {
                    handleNotify(value)
                }

                override fun onCharacteristicWrite(
                    g: BluetoothGatt,
                    characteristic: BluetoothGattCharacteristic,
                    status: Int,
                ) {
                    L.d(TAG, "onCharacteristicWrite status=$status")
                    val readyNow = writeReady
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        readyNow?.complete(Unit)
                    } else {
                        readyNow?.completeExceptionally(BleException("GATT write failed (status $status)"))
                    }
                }
            }
            gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            val outcome = suspendRunCatching {
                connectedDeferred.await()
                discoveredDeferred.await()
                mtuDeferred.await()
                // CCC write needs its own deadline: some stacks never call
                // onDescriptorWrite, and the 20s shell timeout hides the cause.
                L.i(TAG, "awaiting notify subscription (CCC deadline ${BleSpec.NOTIFY_SUBSCRIBE_TIMEOUT_MS}ms)")
                try {
                    withTimeout(BleSpec.NOTIFY_SUBSCRIBE_TIMEOUT_MS) { notifyEnabledDeferred.await() }
                    L.i(TAG, "notify subscription confirmed")
                } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
                    L.w(TAG, "CCC subscribe timed out")
                    throw BleException("notify subscribe timeout (no onDescriptorWrite)")
                }
            }
            outcome.onFailure { close() }
            outcome.getOrThrow()
        }
    }

    private fun enableNotify(g: BluetoothGatt, attempt: Int = 1) {
        val notify = g.getService(BleSpec.SERVICE_UUID)
            ?.getCharacteristic(BleSpec.NOTIFY_UUID)
        if (notify == null) {
            fail(BleException("BE82 notify characteristic missing"))
            return
        }
        g.setCharacteristicNotification(notify, true)
        val descriptor = notify.getDescriptor(BleSpec.CCC_DESCRIPTOR_UUID)
        if (descriptor == null) {
            fail(BleException("BE82 CCC descriptor missing"))
            return
        }
        // Some OEM stacks (ColorOS included) silently drop a CCC write issued
        // right after MTU negotiation; check the return and retry with a delay.
        // compileSdk 35: the 2-arg writeDescriptor returns Int status codes,
        // pre-T the deprecated overload returns Boolean
        val accepted: Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val status = g.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            L.i(TAG, "writeDescriptor(API33+) status=$status")
            status == android.bluetooth.BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            val ok = g.writeDescriptor(descriptor)
            L.i(TAG, "writeDescriptor(legacy) accepted=$ok")
            ok
        }
        if (!accepted) {
            L.w(TAG, "CCC write rejected (attempt $attempt)")
            if (attempt < CCC_MAX_ATTEMPTS) {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                    { enableNotify(g, attempt + 1) },
                    CCC_RETRY_DELAY_MS,
                )
            } else {
                fail(BleException("notify subscribe rejected after $attempt attempts"))
            }
        }
    }

    // ---- receive path -----------------------------------------------------

    private fun handleNotify(data: ByteArray) {
        receivedNotifications.incrementAndGet()
        L.d(TAG, "notify ${data.size}B first=${data.take(4).toList()}")
        if (!firstNotify.isCompleted) firstNotify.complete(Unit)
        val unsealer: FrameUnsealer? = key?.let { Scheme3.unsealer(it) }
        runCatching {
            for (frame in parser.feed(data)) {
                val message = if (unsealer != null && frame.scheme3Encrypted) {
                    frame.decryptMessage(unsealer)
                } else {
                    frame.plainMessage()
                } ?: continue // greeting (type 5) or other non-message frame
                if (message.contentType != 2) {
                    throw BleException("Unexpected response content type ${message.contentType}")
                }
                val waiting = pending[message.identifier]
                if (waiting != null && !waiting.isCompleted &&
                    (message.code == Luna.REPLY_OK || message.code == Luna.REPLY_REJECTED)
                ) {
                    val expectedEncrypted = pendingEncrypted[message.identifier]
                    if (expectedEncrypted != null && frame.scheme3Encrypted != expectedEncrypted) {
                        throw BleException("Response encryption does not match request")
                    }
                    waiting.complete(message)
                } else if (message.code == Luna.NOTIFY_AUTHORIZATION_RESULT ||
                    message.code == Luna.NOTIFY_CHECK_AUTHORIZATION_RESULT
                ) {
                    approvals.trySend(message)
                }
            }
        }.onFailure { failAll(it) }
    }

    /** Resolves when the camera's first notification arrives (type-5 greeting). */
    suspend fun awaitGreeting(): Boolean =
        withTimeoutOrNull(BleSpec.GREETING_TIMEOUT_MS) { firstNotify.await() } != null

    /**
     * Awaits the on-camera approval decision; returns the result code.
     * Non-approval notifications (operation not 0/1) are skipped.
     */
    suspend fun awaitApproval(): Long = try {
        withTimeout(BleSpec.APPROVAL_TIMEOUT_MS) { drainApproval() }
    } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
        throw CameraRejectException("authorization confirmation timed out on camera")
    }

    private suspend fun drainApproval(): Long {
        while (true) {
            val message = approvals.receive()
            val decision = Luna.parseApprovalDecision(message.body) ?: continue
            val (result, _) = decision
            if (result != 0L) throw CameraRejectException("Camera authorization failed: result $result")
            return result
        }
    }

    // ---- request path -----------------------------------------------------

    /**
     * Sends one command and awaits its correlated reply; throws
     * [CameraRejectException] when the reply code is not 200.
     */
    suspend fun request(
        code: Int,
        body: ByteArray = ByteArray(0),
        encrypted: Boolean = false,
        timeoutMs: Long = BleSpec.REPLY_TIMEOUT_MS,
    ): Ucd2Message =
        requestMutex.withLock {
            val currentKey = key
            require(!encrypted || currentKey != null) { "No negotiated key" }
            val identifier = messageIds.get() % 0x3FFFFFFE + 1
            messageIds.set(identifier)
            // Python reference: (seq + 1) & 255 — the first frame carries
            // sequence 1, never 0 (camera silently drops sequence 0)
            val sequence = (frameSequences.getAndIncrement() + 1) and 0xFF
            val packet = if (encrypted && currentKey != null) {
                Ucd2.encodeEncryptedFrame(sequence, code, identifier, body, Scheme3.sealer(currentKey))
            } else {
                Ucd2.encodePlainFrame(sequence, code, identifier, body)
            }
            val deferred = CompletableDeferred<Ucd2Message>()
            pending[identifier] = deferred
            pendingEncrypted[identifier] = encrypted
            L.d(TAG, "TX code=$code id=$identifier body=${body.size}B ${if (encrypted) "ENC" else "plain"}")
            try {
                writeChunked(packet)
                val reply = try {
                    withTimeout(timeoutMs) { deferred.await() }
                } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
                    throw BleException("no reply to cmd $code within ${timeoutMs}ms")
                }
                if (reply.code != Luna.REPLY_OK) {
                    throw CameraRejectException("Camera response ${reply.code} to command $code")
                }
                L.d(TAG, "RX code=${reply.code} id=$identifier body=${reply.body.size}B")
                reply
            } finally {
                pending.remove(identifier)
                pendingEncrypted.remove(identifier)
            }
        }

    private suspend fun writeChunked(packet: ByteArray) {
        var offset = 0
        while (offset < packet.size) {
            val end = minOf(offset + BleSpec.WRITE_CHUNK, packet.size)
            val chunk = packet.copyOfRange(offset, end)
            writeOne(chunk)
            offset = end
        }
    }

    @Suppress("ThrowsCount") // guard chain: gatt/char/stale/timeout/rejected
    private suspend fun writeOne(chunk: ByteArray) {
        val g = gatt ?: throw BleException("GATT not connected")
        val characteristic = writeCharacteristic ?: throw BleException("BE81 missing")
        val ready = CompletableDeferred<Unit>()
        writeReady = ready
        failure?.let { throw it }
        val sent = withTimeoutOrNull(BleSpec.WRITE_TIMEOUT_MS) {
            val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(characteristic, chunk, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
                    android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                characteristic.value = chunk
                @Suppress("DEPRECATION")
                characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                @Suppress("DEPRECATION")
                g.writeCharacteristic(characteristic)
            }
            if (!ok) {
                throw BleException("GATT write rejected by stack")
            }
            ready.await()
        }
        if (sent == null) throw BleException("GATT write timed out")
    }

    // ---- teardown ---------------------------------------------------------

    fun close() {
        isConnected = false
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
        failAll(BleException("Session closed"))
    }

    private fun fail(error: Throwable) {
        L.w(TAG, "BLE failure: ${error.message}")
        connectedDeferred.completeExceptionally(error)
        discoveredDeferred.completeExceptionally(error)
        mtuDeferred.completeExceptionally(error)
        notifyEnabledDeferred.completeExceptionally(error)
        failAll(error)
    }

    private fun failAll(error: Throwable) {
        if (failure == null) failure = error
        pending.values.forEach { if (!it.isCompleted) it.completeExceptionally(error) }
        pending.clear()
    }

    private companion object {
        const val TAG = "GattSession"
        const val APPROVAL_CHANNEL_CAPACITY = 16
        const val CCC_MAX_ATTEMPTS = 3
        const val CCC_RETRY_DELAY_MS = 400L
    }
}

/**
 * Orchestrates the BLE bootstrap: greeting → device info → capability query →
 * P-256 key exchange → encrypted readback proof → authorization (with optional
 * on-camera approval) → encrypted Wi-Fi credential read. Mirrors the nine-step
 * flow verified on fw v1.1.22 by luna_ble_test (memory: luna-ble-provisioning-verified).
 */
class BleProvisioner(private val context: Context) {

    /** Progress events for the P1 step list (UI-SPEC steps s2/s3). */
    enum class Stage { GREETING, KEY_EXCHANGE, AWAITING_APPROVAL, WIFI_CREDENTIALS }

    data class Result(
        val device: com.xsh.lunaalbum.core.protocol.DeviceInfo,
        val wifi: com.xsh.lunaalbum.core.protocol.WifiCredentials,
    )

    /** Cached Wi-Fi + firmware from an earlier successful bootstrap on this phone. */
    data class CachedHint(
        val wifi: com.xsh.lunaalbum.core.protocol.WifiCredentials,
        val firmware: String = "",
    )

    /** Held GATT link of the last keep-open provisioning (fw 1.2.7 anchor experiment). */
    @Volatile
    private var heldSession: GattSession? = null

    /**
     * fw 1.2.7 field evidence (2026-12-09/10):
     * 1. The camera drops Wi-Fi/TCP clients 5 s after connect when the BLE link
     *    is gone — [keepOpen] holds the GATT link open for the TCP session.
     * 2. After an earlier app session exits on fw 1.2.7, the camera's Wi-Fi AP
     *    stays up and BLE GATT still connects/heartbeats, but BE81 stops
     *    answering new cmd 8 probes until camera reboot. When [cachedWifi] is
     *    present, we probe cmd 8 briefly and fall back to [cachedWifi] while
     *    keeping the BLE GATT anchor alive.
     */
    suspend fun provision(
        device: BluetoothDevice,
        identity: String,
        onStage: (Stage) -> Unit = {},
        keepOpen: Boolean = false,
        cachedHint: CachedHint? = null,
    ): Result {
        release()
        val session = GattSession(context)
        if (keepOpen) heldSession = session
        var completed = false
        try {
            L.i(TAG, "GATT connect start")
            session.connect(device)
            L.i(TAG, "GATT connected, notify subscribed")
            onStage(Stage.GREETING)
            session.awaitGreeting() // tolerate silence, like the reference
            L.i(TAG, "greeting phase done")

            val info = probeDeviceInfo(session, cachedHint)
            if (info == null && cachedHint != null) {
                L.w(TAG, "BLE cmd 8 silent (fw 1.2.7 post-session); keeping GATT anchor and using cached Wi-Fi")
                onStage(Stage.WIFI_CREDENTIALS)
                completed = true
                return Result(
                    com.xsh.lunaalbum.core.protocol.DeviceInfo(EXPECTED_MODEL, "", cachedHint.firmware),
                    cachedHint.wifi,
                )
            }
            requireNotNull(info) { "Device info reply missing" }
            val result = completeProvisioning(session, info, identity, onStage)
            completed = true
            return result
        } finally {
            if (!keepOpen || !completed) {
                session.close()
                if (heldSession === session) heldSession = null
            }
        }
    }

    private suspend fun probeDeviceInfo(
        session: GattSession,
        cachedHint: CachedHint?,
    ): com.xsh.lunaalbum.core.protocol.DeviceInfo? {
        val timeout = if (cachedHint != null) BleSpec.PROBE_REPLY_TIMEOUT_MS else BleSpec.REPLY_TIMEOUT_MS
        val outcome = suspendRunCatching {
            val reply = session.request(
                code = Luna.CMD_GET_OPTIONS,
                body = Luna.getOptionsBody(listOf(48, 15, 30)),
                timeoutMs = timeout,
            )
            Luna.parseDeviceReply(reply.body)
        }
        return outcome.getOrElse { error ->
            if (cachedHint != null && error is BleException && "no reply to cmd 8" in (error.message ?: "")) {
                null
            } else {
                throw error
            }
        }
    }

    private suspend fun completeProvisioning(
        session: GattSession,
        info: com.xsh.lunaalbum.core.protocol.DeviceInfo,
        identity: String,
        onStage: (Stage) -> Unit,
    ): Result {
        require(info.model == EXPECTED_MODEL) { "Unexpected model: ${info.model}" }

        val schemes = Proto.encryptionSchemes(
            session.request(Luna.CMD_ENCRYPT_CAPABILITY_QUERY).body,
        )
        require(Scheme3.SCHEME_ID in schemes) { "Camera lacks scheme 3: $schemes" }

        onStage(Stage.KEY_EXCHANGE)
        val (privateKey, publicPoint) = Scheme3.generateKeyPair()
        val keyReply = Luna.parseKeyExchangeReply(
            session.request(Luna.CMD_ENCRYPT_KEY_EXCHANGE, Luna.keyExchangeBody(publicPoint)).body,
        )
        require(keyReply.errorCode == Scheme3.ENCRYPT_ERROR_NONE) {
            "Key exchange error ${keyReply.errorCode}"
        }
        val peer = requireNotNull(keyReply.peerPoint) { "Camera public point missing" }
        session.key = Scheme3.deriveSessionKey(privateKey, peer)

        val encryptedInfo = Luna.parseDeviceReply(
            session.request(Luna.CMD_GET_OPTIONS, Luna.getOptionsBody(listOf(48, 30)), encrypted = true).body,
        )
        require(encryptedInfo?.model == info.model) { "Encrypted identity mismatch" }

        val authStatus = Luna.parseAuthorizationStatus(
            session.request(Luna.CMD_CHECK_AUTHORIZATION, Luna.checkAuthBody(identity)).body,
        )
        if (authStatus == AUTH_STATUS_NEW_IDENTITY) {
            onStage(Stage.AWAITING_APPROVAL)
            session.request(Luna.CMD_REQUEST_AUTHORIZATION, Luna.requestAuthorizationBody())
            session.awaitApproval()
        }

        onStage(Stage.WIFI_CREDENTIALS)
        val wifi = Luna.parseWifiReply(
            session.request(
                Luna.CMD_GET_OPTIONS,
                Luna.getOptionsBody(listOf(Luna.OPT_WIFI_INFORMATION, 37, 43)),
                encrypted = true,
            ).body,
        )
        requireNotNull(wifi) { "No Wi-Fi credentials in reply" }
        return Result(info, wifi)
    }

    /** True when a kept-open BLE anchor link is still connected. */
    fun isAnchorConnected(): Boolean = heldSession?.isConnected == true

    /** Re-establishes only the BLE GATT anchor when the camera hard-rebooted. */
    suspend fun reconnectAnchor(device: BluetoothDevice) {
        release()
        val session = GattSession(context)
        suspendRunCatching { session.connect(device) }
            .onFailure { session.close() }
            .getOrThrow()
        heldSession = session
    }

    /** Drops the held GATT link (see [provision] keepOpen). */
    fun release() {
        heldSession?.close()
        heldSession = null
    }

    companion object {
        const val EXPECTED_MODEL = "Insta360 Luna Ultra"
        const val AUTH_STATUS_NEW_IDENTITY = 1L
        const val TAG = "BleProvisioner"

        /** BLE scan callback; stops early once a matching camera advertises. */
        fun scanOnce(
            context: Context,
            durationMs: Long,
            preferredAddress: String? = null,
            onResult: (List<BleCandidate>) -> Unit,
        ): ScannerHandle = ScannerHandle(
            context = context,
            durationMs = durationMs,
            preferredAddress = preferredAddress,
            onResult = onResult,
        )
    }
}

/**
 * Starts/stops a BLE scan; owns the callback lifecycle.
 *
 * Stops immediately when [preferredAddress] (last connected camera) is seen, or
 * after a brief [settleDelayMs] window once any BE80 camera advertises so
 * multiple nearby cameras can still be ranked by RSSI without waiting the full
 * [durationMs] fallback timeout.
 */
@SuppressLint("MissingPermission")
class ScannerHandle(
    context: Context,
    private val durationMs: Long,
    private val preferredAddress: String? = null,
    private val settleDelayMs: Long = DEFAULT_SETTLE_DELAY_MS,
    private val onResult: (List<BleCandidate>) -> Unit,
) {
    private val bluetooth = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val scanner = bluetooth.adapter?.bluetoothLeScanner
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val seen = LinkedHashMap<String, BleCandidate>()
    private val done = java.util.concurrent.atomic.AtomicBoolean(false)
    private val settleScheduled = java.util.concurrent.atomic.AtomicBoolean(false)
    private val timeoutRunnable = Runnable { finish() }
    private val settleRunnable = Runnable { finish() }

    // declared BEFORE init: the initializer starts the scan with this callback
    private val scanCallback = object : android.bluetooth.le.ScanCallback() {
        override fun onScanResult(callbackType: Int, result: android.bluetooth.le.ScanResult) {
            val serviceUuids = result.scanRecord?.serviceUuids ?: return
            if (serviceUuids.none { it.uuid == BleSpec.SERVICE_UUID }) return
            val name = result.scanRecord?.deviceName ?: result.device.name ?: "(unnamed)"
            val address = result.device.address
            val existing = seen[address]
            if (existing == null || result.rssi > existing.rssi) {
                seen[address] = BleCandidate(
                    if (name == "(unnamed)") existing?.name ?: name else name,
                    address,
                    result.rssi,
                )
            }
            if (preferredAddress != null && address.equals(preferredAddress, ignoreCase = true)) {
                L.i(TAG, "BLE scan matched cached camera $address, stopping early")
                finish()
            } else if (settleScheduled.compareAndSet(false, true)) {
                L.i(TAG, "BLE scan found $address, settling ${settleDelayMs}ms")
                handler.postDelayed(settleRunnable, settleDelayMs)
            }
        }
    }

    init {
        val filter = android.bluetooth.le.ScanFilter.Builder()
            .setServiceUuid(android.os.ParcelUuid(BleSpec.SERVICE_UUID))
            .build()
        val settings = android.bluetooth.le.ScanSettings.Builder()
            .setScanMode(android.bluetooth.le.ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner?.startScan(listOf(filter), settings, scanCallback)
        handler.postDelayed(timeoutRunnable, durationMs)
    }

    /** Stops the scan and reports candidates sorted by RSSI (strongest first). */
    fun finish() {
        if (!done.compareAndSet(false, true)) return
        handler.removeCallbacks(timeoutRunnable)
        handler.removeCallbacks(settleRunnable)
        runCatching { scanner?.stopScan(scanCallback) }
        onResult(seen.values.sortedByDescending { it.rssi })
    }

    private companion object {
        const val TAG = "BleScanner"
        const val DEFAULT_SETTLE_DELAY_MS = 300L
    }
}
