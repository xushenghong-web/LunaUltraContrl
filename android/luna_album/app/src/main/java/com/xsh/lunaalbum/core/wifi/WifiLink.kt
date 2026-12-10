// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.wifi
import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import com.xsh.lunaalbum.core.log.L
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Joins the camera AP through [WifiNetworkSpecifier] (peer-to-peer network, no
 * internet). The system shows a one-tap confirmation dialog; approval resumes
 * the coroutine in [onAvailable]. After joining, the process is bound to the
 * camera network so TCP 6666 traffic goes over it.
 */
class WifiLink(private val context: Context) {

    @Volatile
    private var activeNetwork: Network? = null
    private var activeCallback: ConnectivityManager.NetworkCallback? = null

    /**
     * Requests a connection to the camera AP; throws [WifiJoinException] when
     * the dialog is dismissed, the network is unavailable, or it times out.
     */
    suspend fun connectToCameraAp(ssid: String, password: String, timeoutMs: Long = JOIN_TIMEOUT_MS): Network =
        withContext(Dispatchers.Main.immediate) {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                // WifiNetworkSpecifier ships with Android 10; the target device
                // (OPPO Ace2, API 33) is well above — fail honestly otherwise.
                throw WifiJoinException("camera AP join requires Android 10+")
            }
            val specifier = WifiNetworkSpecifier.Builder()
                .setSsid(ssid)
                .setWpa2Passphrase(password)
                .build()
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(specifier)
                .build()
            val result = CompletableDeferred<Network>()
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    activeNetwork = network
                    manager.bindProcessToNetwork(network)
                    if (!result.isCompleted) {
                        result.complete(network)
                    } else {
                        L.i(TAG, "camera AP network re-available, process re-bound")
                    }
                }

                override fun onLost(network: Network) {
                    if (activeNetwork == network) {
                        activeNetwork = null
                        // allow-runcatching: non-suspending ConnectivityManager callback cleanup
                        runCatching { manager.bindProcessToNetwork(null) }
                        L.w(TAG, "camera AP network lost, process unbound")
                    }
                }

                override fun onUnavailable() {
                    if (!result.isCompleted) {
                        result.completeExceptionally(WifiJoinException("user dismissed or network unavailable"))
                    }
                }
            }
            // If the phone already sits on the camera AP (manual join or a
            // previous grant), skip the specifier dialog entirely — ColorOS
            // needs location ON for the dialog, the fallback does not.
            val existing = findExistingCameraNetwork(manager, ssid)
            if (existing != null) {
                L.i(TAG, "already on camera network, binding directly")
                manager.bindProcessToNetwork(existing)
                activeNetwork = existing
                return@withContext existing
            }
            activeCallback = callback
            L.i(TAG, "requesting camera AP join ssid=$ssid (location must be ON)")
            manager.requestNetwork(request, callback)
            // allow-runcatching: 接入超时（TimeoutCancellationException）按业务失败处理
            val outcome = runCatching { withTimeout(timeoutMs) { result.await() } }
            outcome.onFailure {
                // allow-runcatching: 非挂起清理 lambda，无取消语义
                runCatching { manager.unregisterNetworkCallback(callback) }
                activeCallback = null
            }
            val network = outcome.getOrThrow()
            // Bind the process so the camera-only network (no internet) still
            // carries our TCP session instead of falling back to cellular.
            manager.bindProcessToNetwork(network)
            activeNetwork = network
            L.i(TAG, "camera AP joined, process bound")
            network
        }

    /**
     * Silently reuses an already-associated camera Wi-Fi network without
     * showing any OS dialog. Returns true if the process is bound to [ssid].
     */
    fun bindExistingCameraNetwork(ssid: String): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val existing = findExistingCameraNetwork(manager, ssid) ?: return false
        manager.bindProcessToNetwork(existing)
        activeNetwork = existing
        return true
    }

    /** True when this process currently holds a live bound camera Wi-Fi network. */
    fun hasBoundNetwork(): Boolean {
        val network = activeNetwork ?: return false
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val alive = manager.getNetworkCapabilities(network)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        if (!alive) {
            activeNetwork = null
            // allow-runcatching: non-suspending cleanup on stale network handle
            runCatching { manager.bindProcessToNetwork(null) }
        }
        return alive
    }

    /**
     * Triggers a best-effort Wi-Fi scan so a rebooted camera AP is discovered
     * while the phone is sitting on another Wi-Fi network. Callers must
     * throttle calls to stay within Android's 4 scans / 2 min foreground cap.
     */
    @Suppress("DEPRECATION")
    fun requestScan(): Boolean {
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE)
            as android.net.wifi.WifiManager
        // allow-runcatching: non-suspending best-effort system scan request
        return runCatching { wifiManager.startScan() }.getOrDefault(false)
    }

    /**
     * True when [ssid] appears in Wi-Fi scan results observed at or after
     * [minTimestampUs] (boot-relative microseconds, matching [ScanResult.timestamp])
     * and within [MAX_SCAN_AGE_US].
     */
    @SuppressLint("MissingPermission") // ACCESS_FINE_LOCATION already granted before connect
    fun isCameraApVisibleSince(ssid: String, minTimestampUs: Long): Boolean {
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE)
            as android.net.wifi.WifiManager
        val nowUs = android.os.SystemClock.elapsedRealtimeNanos() / NANOS_PER_MICRO
        // allow-runcatching: non-suspending system scan query
        val results = runCatching { wifiManager.scanResults }.getOrNull().orEmpty()
        return results.any { result ->
            val ageUs = nowUs - result.timestamp
            result.ssidName() == ssid &&
                result.timestamp >= minTimestampUs &&
                ageUs in 0L..MAX_SCAN_AGE_US
        }
    }

    @Suppress("DEPRECATION")
    private fun android.net.wifi.ScanResult.ssidName(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            wifiSsid?.bytes?.toString(Charsets.UTF_8).orEmpty()
        } else {
            SSID.orEmpty()
        }

    /** Finds an already-connected Wi-Fi network whose SSID matches the camera. */
    private fun findExistingCameraNetwork(
        manager: ConnectivityManager,
        ssid: String,
    ): Network? {
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE)
            as android.net.wifi.WifiManager
        val current = runCatching { wifiManager.connectionInfo }.getOrNull()
        val currentSsid = current?.ssid?.removeSurrounding("\"").orEmpty()
        if (currentSsid.isNotEmpty() && currentSsid == ssid) {
            for (network in manager.allNetworks) {
                val caps = manager.getNetworkCapabilities(network) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                ) {
                    return network
                }
            }
        }
        return null
    }

    /** Unbinds and forgets the camera network (called on disconnect/teardown). */
    fun release() {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = activeCallback
        if (callback != null) runCatching { manager.unregisterNetworkCallback(callback) }
        activeCallback = null
        if (activeNetwork != null) {
            runCatching { manager.bindProcessToNetwork(null) }
            activeNetwork = null
        }
    }

    class WifiJoinException(message: String) : Exception(message)

    private companion object {
        const val TAG = "WifiLink"

        /** System dialog + DHCP can be slow on OEM builds; generous but bounded. */
        const val JOIN_TIMEOUT_MS = 90_000L
        const val NANOS_PER_MICRO = 1_000L
        const val MAX_SCAN_AGE_US = 20_000_000L
    }
}
