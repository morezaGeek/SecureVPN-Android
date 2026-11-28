package com.vpnapp.vpn

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnPrivateRouteExcluderTest {
    private fun ipToLong(ip: String): Long {
        val parts = ip.split('.')
        var v = 0L
        for (p in parts) v = (v shl 8) or (p.toLong() and 0xffL)
        return v
    }

    private fun isCoveredByPublicRoutes(ip: String): Boolean {
        val target = ipToLong(ip)
        return VpnPrivateRouteExcluder.PUBLIC_IPV4_ROUTES.any { (cidrIp, prefix) ->
            val start = ipToLong(cidrIp)
            val size = 1L shl (32 - prefix)
            target in start until (start + size)
        }
    }

    @Test
    fun excludesAllPrivateHotspotCgnatLinkLocalAndLoopbackRanges() {
        val excludedIps = listOf(
            "0.0.0.1",
            "10.0.0.1",
            "10.255.255.254",
            "100.64.0.1",
            "100.127.255.254",
            "127.0.0.1",
            "169.254.1.1",
            "172.16.0.1",
            "172.31.255.254",
            "192.168.0.1",
            "192.168.43.1",
            "192.168.1.50",
            "224.0.0.1",
            "240.0.0.1"
        )
        for (ip in excludedIps) {
            assertFalse("Expected $ip to be excluded from VPN routes", isCoveredByPublicRoutes(ip))
        }
    }

    @Test
    fun coversPublicInternetAddressesAndAdjacentBoundaries() {
        val publicIps = listOf(
            "1.1.1.1",
            "8.8.8.8",
            "9.255.255.255",
            "11.0.0.1",
            "100.63.255.255",
            "100.128.0.1",
            "172.15.255.255",
            "172.32.0.1",
            "192.167.255.255",
            "192.169.0.1",
            "91.107.253.167",
            "223.255.255.254"
        )
        for (ip in publicIps) {
            assertTrue("Expected $ip to be covered by public VPN routes", isCoveredByPublicRoutes(ip))
        }
    }

    @Test
    fun generatedCidrsAreAlignedAndNonOverlapping() {
        var prevEnd = -1L
        for ((ip, prefix) in VpnPrivateRouteExcluder.PUBLIC_IPV4_ROUTES) {
            assertTrue("Invalid prefix $prefix", prefix in 1..32)
            val start = ipToLong(ip)
            val size = 1L shl (32 - prefix)
            assertTrue("CIDR $ip/$prefix is not aligned", (start and (size - 1L)) == 0L)
            assertTrue("CIDR $ip/$prefix overlaps previous range", start > prevEnd)
            prevEnd = start + size - 1L
        }
    }
}
