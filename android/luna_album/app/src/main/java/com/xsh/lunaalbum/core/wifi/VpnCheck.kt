// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.wifi

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.xsh.lunaalbum.core.log.L

/**
 * Pre-connect VPN detector: an active Android VpnService (TUN/proxy) can hijack
 * camera AP traffic (192.168.42.1:6666 / HTTP 80) or conflict with
 * WifiNetworkSpecifier binding, causing connection failures on newer Android /
 * ColorOS builds.
 */
object VpnCheck {

    private const val TAG = "VpnCheck"

    /** Returns true when any active network reports [NetworkCapabilities.TRANSPORT_VPN]. */
    fun isVpnActive(context: Context): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val networks = collectNetworks(manager)
        val active = hasVpnTransport(
            networks.map { network ->
                val caps = runCatching { manager.getNetworkCapabilities(network) }.getOrNull()
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            },
        )
        if (active) L.w(TAG, "active VPN transport detected across ${networks.size} network(s)")
        return active
    }

    @Suppress("DEPRECATION") // allNetworks catches split-tunnel VPNs not set as activeNetwork
    private fun collectNetworks(manager: ConnectivityManager): List<Network> {
        val seen = LinkedHashSet<Network>()
        manager.activeNetwork?.let(seen::add)
        runCatching { manager.allNetworks }.getOrNull()?.forEach(seen::add)
        return seen.toList()
    }

    /** Pure predicate extracted for JVM unit tests. */
    internal fun hasVpnTransport(vpnFlags: List<Boolean>): Boolean = vpnFlags.any { it }
}
