// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.wifi

import com.xsh.lunaalbum.core.device.FailureKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnCheckTest {

    @Test
    fun noNetworksMeansNoVpn() {
        assertFalse(VpnCheck.hasVpnTransport(emptyList()))
    }

    @Test
    fun wifiAndCellularOnlyMeansNoVpn() {
        assertFalse(VpnCheck.hasVpnTransport(listOf(false, false)))
    }

    @Test
    fun singleVpnTransportDetected() {
        assertTrue(VpnCheck.hasVpnTransport(listOf(true)))
    }

    @Test
    fun splitTunnelVpnAlongsideWifiDetected() {
        assertTrue(VpnCheck.hasVpnTransport(listOf(false, true, false)))
    }

    @Test
    fun vpnFailureKeyMatchesStringResourceKey() {
        assertEquals("err_vpn_active", FailureKeys.VPN_ACTIVE)
    }
}
