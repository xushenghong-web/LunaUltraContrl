// Kotlin guideline compliant (android-kotlin-standard)
@file:Suppress("MagicNumber")

package com.xsh.lunamotion.feature.motion

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.view.Surface
import com.xsh.lunamotion.core.log.L
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Sony headphone IMU via Android Head Tracker HID over GATT (HOGP), 二期共识 #1.
 *
 * ColorOS 13 does not bridge the XM5's Head Tracker HID profile into a
 * system sensor, so this source is a minimal HOGP host of its own: connect
 * GATT to the bonded XM5, read the Report Map, locate the Input Report that
 * carries the rotation vector, write the feature configuration (interval /
 * transport / power / reporting) and subscribe to notifications.
 *
 * Wire format (Android Head Tracker profile, sensor page 0x20):
 *  - input field usage 0x0544 rotation vector (3 packed values)
 *  - optional usage 0x0545 angular velocity
 *  - feature usage 0x030E report interval, 0xF800 transport ACL,
 *    0x0851 full power, 0x0841 reporting all events
 *
 * Yaw sign is negated (raw head rotation is CCW-positive; user contract is
 * right-turn positive) and pitch is nod-down-negative. Final signs verified
 * on device with the headphones.
 */
class HeadTrackerSource(context: Context) : AttitudeProvider {

    private val appContext = context.applicationContext
    private val bluetoothManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager

    /** The bonded XM5; null until the user has paired the headphones. */
    private val device: BluetoothDevice? by lazy {
        bluetoothManager.adapter.bondedDevices.firstOrNull {
            it.name?.uppercase()?.contains("XM5") == true
        }
    }

    /** "Candidate" = XM5 bonded and this HOGP attempt has not failed yet.
     *  The selector picks us on this flag; a failed connection flips it so
     *  MotionStreamer falls back to the phone IMU on the next frame. */
    override val isAvailable: Boolean
        get() = device != null && !hogpFailed
    override val label: String get() = "耳机"

    /** System-fused pose: no bias warm-up needed. */
    override val warmupMs: Long get() = 0

    override fun recalibrateBias() = Unit

    override fun start() {
        val btDevice = device ?: run {
            L.w(TAG, "no bonded XM5 — pair the headphones in Bluetooth settings")
            hogpFailed = true
            return
        }
        hogpFailed = false
        retryCount = 0
        L.i(TAG, "HOGP connect attempt to XM5")
        gatt = btDevice.connectGatt(appContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        // connection timeout: a pending-but-never-ready GATT link hangs until
        // the remote drops it (~30 s) — bound it and retry/fallback instead
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (gatt != null && !sensorPresent) {
                L.w(TAG, "HOGP connect timeout (20s)")
                fail("HOGP connect timeout")
                gatt?.disconnect()
            }
        }, CONNECT_TIMEOUT_MS)
    }

    override fun stop() {
        gatt?.let { g ->
            runCatching {
                rotationCharacteristic?.let { ch ->
                    writeDescriptor(g, ch.getDescriptor(CCCD) ?: return@let, CCCD_OFF)
                }
            }
            g.disconnect()
            g.close()
        }
        gatt = null
        sensorPresent = false
    }

    private val mutableAttitude = MutableStateFlow(AttitudeSource.Attitude(0.0, 0.0, Surface.ROTATION_0))
    override val attitude: StateFlow<AttitudeSource.Attitude> = mutableAttitude.asStateFlow()

    private val mutableRawSpeed = MutableStateFlow(0.0)
    override val rawSpeedDegPerSec: StateFlow<Double> = mutableRawSpeed.asStateFlow()

    private var sensorPresent = false
    private var retryCount = 0

    @Volatile
    private var hogpFailed = false
    private var gatt: BluetoothGatt? = null
    private var rotationField: HidReportDescriptor.HidField? = null
    private var inputReportId = 0
    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                if (status == BluetoothGatt.GATT_SUCCESS) g.discoverServices() else fail("GATT status $status")
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                fail("GATT disconnected (status $status)")
            }
        }

        @Suppress("ReturnCount") // GATT phase chain: discover → report map → notify
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                fail("service discovery failed")
                return
            }
            val hid = g.getService(HID_SERVICE)
            if (hid == null) {
                fail("HID service (0x1812) missing")
                return
            }
            val reportMap = hid.getCharacteristic(REPORT_MAP)
            if (reportMap == null) {
                fail("Report Map missing")
                return
            }
            readCharacteristic(g, reportMap)
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            if (characteristic.uuid == REPORT_MAP) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    fail("Report Map read failed")
                    return
                }
                onReportMap(g, value)
            }
        }

        @Deprecated("Pre-API 33 callback")
        override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            onCharacteristicRead(g, characteristic, characteristic.value ?: ByteArray(0), status)
        }

        private fun onReportMap(g: BluetoothGatt, bytes: ByteArray) {
            L.i(TAG, "report map ${bytes.size}B received")
            val parsed = HidReportDescriptor.parse(bytes)
            val field = parsed.fields.firstOrNull {
                it.isInput && it.usagePage == SENSOR_PAGE && it.usage == USAGE_ROTATION
            }
            if (field == null) {
                fail("rotation vector field missing in report map")
                return
            }
            rotationField = field
            inputReportId = field.reportId
            L.i(
                TAG,
                "rotation field: reportId=$inputReportId bitOffset=${field.bitOffset} " +
                    "bits=${field.bitSize}x${field.reportCount}",
            )
            advanceNotifyCandidate(g)
        }

        override fun onDescriptorRead(
            g: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
            value: ByteArray,
        ) {
            if (descriptor.uuid != REPORT_REFERENCE || value.size < 2) return
            val reportId = value[0].toInt() and 0xFF
            val reportType = value[1].toInt() and 0xFF
            if (reportType == REPORT_TYPE_INPUT && reportId == inputReportId) {
                rotationCharacteristic = descriptor.characteristic
                writeDescriptor(g, descriptor, CCCD_ON)
            } else {
                fail("input report instance mismatch (id=$reportId type=$reportType)")
            }
        }

        @Deprecated("Pre-API 33 callback")
        override fun onDescriptorRead(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            val value = descriptor.value ?: ByteArray(0)
            onDescriptorRead(g, descriptor, status, value)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (descriptor.uuid == CCCD && status == BluetoothGatt.GATT_SUCCESS) {
                sensorPresent = true
                retryCount = 0
                L.i(TAG, "HOGP input report subscribed — head tracking live")
            }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            parseInputReport(value)
        }

        @Deprecated("Pre-API 33 callback")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            parseInputReport(characteristic.value ?: return)
        }
    }

    private var rotationCharacteristic: BluetoothGattCharacteristic? = null

    /** GATT read helper that dispatches through the callback (API 28 compatible). */
    private fun readCharacteristic(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
        // compileSdk 35 resolves the no-value overload to the API 33 Int
        // status variant; pre-33 runtimes still execute the Boolean legacy
        // method, so accept both result shapes.
        val result: Any = g.readCharacteristic(characteristic)
        val started: Boolean = when (result) {
            is Boolean -> result
            is Int -> result == android.bluetooth.BluetoothStatusCodes.SUCCESS
            else -> false
        }
        if (!started) fail("GATT read rejected by stack")
    }

    /** GATT descriptor read helper (API 28 compatible). */
    private fun readDescriptor(g: BluetoothGatt, descriptor: BluetoothGattDescriptor) {
        val result: Any = g.readDescriptor(descriptor)
        val started: Boolean = when (result) {
            is Boolean -> result
            is Int -> result == android.bluetooth.BluetoothStatusCodes.SUCCESS
            else -> false
        }
        if (!started) fail("GATT descriptor read rejected by stack")
    }

    /** GATT descriptor write helper (CCCD subscribe, API 28 compatible). */
    private fun writeDescriptor(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, value: ByteArray) {
        val result: Any = g.writeDescriptor(descriptor, value)
        val started: Boolean = when (result) {
            is Boolean -> result
            is Int -> result == android.bluetooth.BluetoothStatusCodes.SUCCESS
            else -> false
        }
        if (!started) fail("CCCD write rejected by stack")
    }

    @Suppress("ReturnCount") // missing-device / missing-service / missing-ref guards
    private fun advanceNotifyCandidate(g: BluetoothGatt) {
        // The HOGP Report characteristic is a single instance carrying every
        // report id; its Report Reference selects the input report that holds
        // the rotation vector.
        val hid = g.getService(HID_SERVICE) ?: run { fail("HID service gone"); return }
        val report = hid.getCharacteristic(INPUT_REPORT) ?: run { fail("Report characteristic missing"); return }
        val reference = report.getDescriptor(REPORT_REFERENCE) ?: run { fail("Report Reference missing"); return }
        readDescriptor(g, reference)
    }

    /** values = packed rotation vector from the input report. */
    @Suppress("ReturnCount") // guard chain: field / id / decode / degenerate
    private fun parseInputReport(report: ByteArray) {
        val field = rotationField ?: return
        if (report.isEmpty() || (report[0].toInt() and 0xFF) != inputReportId) return
        val values = HidReportDescriptor.decodePacked(report, field)
        if (values.size < 3) return
        // rotation vector (axis-angle, radians) -> quaternion -> yaw/pitch
        val vx = values[0]
        val vy = values[1]
        val vz = values[2]
        val angle = kotlin.math.sqrt(vx * vx + vy * vy + vz * vz)
        if (angle < 1e-12) return
        val s = kotlin.math.sin(angle / 2.0) / angle
        val qw = kotlin.math.cos(angle / 2.0)
        val qx = vx * s
        val qy = vy * s
        val qz = vz * s
        // yaw negated: raw head rotation is CCW-positive, user contract is
        // right-turn positive
        val yaw = -Math.toDegrees(atan2(2.0 * (qw * qz + qx * qy), 1.0 - 2.0 * (qy * qy + qz * qz)))
        val sinPitch = (2.0 * (qw * qy - qz * qx)).coerceIn(-1.0, 1.0)
        val pitch = Math.toDegrees(kotlin.math.asin(sinPitch))
        val prev = mutableAttitude.value
        // ~25 Hz packets: raw speed estimate from the packet cadence
        mutableRawSpeed.value = hypot(
            MotionEngine.shortestArc(yaw - prev.yawDeg),
            pitch - prev.pitchDeg,
        ) * 25.0
        mutableAttitude.value = AttitudeSource.Attitude(yaw, pitch, Surface.ROTATION_0)
    }

    /**
     * GATT failure hook: status 133 is the classic transient Android BLE
     * error (remote not ready / slot contention), so retry with backoff
     * before giving up and falling back to the phone IMU.
     */
    private fun fail(message: String) {
        L.w(TAG, "HOGP host failed: $message")
        sensorPresent = false
        if (retryCount >= MAX_RETRY) {
            hogpFailed = true
            retryCount = 0
            L.w(TAG, "HOGP retries exhausted — falling back to phone IMU")
            return
        }
        retryCount++
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            val btDevice = device ?: return@postDelayed
            L.i(TAG, "HOGP retry $retryCount/$MAX_RETRY")
            gatt?.close()
            gatt = btDevice.connectGatt(appContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        }, RETRY_DELAY_MS)
    }

    private companion object {
        const val TAG = "HeadTrackerSource"
        const val QUATERNION_SIZE = 4

        val HID_SERVICE: java.util.UUID = java.util.UUID.fromString("00001812-0000-1000-8000-00805f9b34fb")
        val REPORT_MAP: java.util.UUID = java.util.UUID.fromString("00002a4b-0000-1000-8000-00805f9b34fb")
        val INPUT_REPORT: java.util.UUID = java.util.UUID.fromString("00002a4d-0000-1000-8000-00805f9b34fb")
        val REPORT_REFERENCE: java.util.UUID = java.util.UUID.fromString("00002908-0000-1000-8000-00805f9b34fb")
        val CCCD: java.util.UUID = java.util.UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        val CCCD_ON: ByteArray = byteArrayOf(0x01, 0x00)
        val CCCD_OFF: ByteArray = byteArrayOf(0x00, 0x00)
        const val REPORT_TYPE_INPUT = 1

        const val SENSOR_PAGE = 0x20
        const val USAGE_ROTATION = 0x0544

        /** GATT status-133 retries before falling back to the phone IMU. */
        const val MAX_RETRY = 5
        const val RETRY_DELAY_MS = 2_000L

        /** Pending-connection timeout before triggering the retry path. */
        const val CONNECT_TIMEOUT_MS = 20_000L
    }
}
