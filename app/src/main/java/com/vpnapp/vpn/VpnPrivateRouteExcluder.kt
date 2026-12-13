package com.vpnapp.vpn

/**
 * Computes IPv4 VPN routes that cover all public Internet addresses while leaving private/LAN,
 * hotspot, USB tethering, link-local, loopback, and multicast ranges on the local physical network.
 * Used on Android < 13 where VpnService.Builder.excludeRoute() is unavailable.
 */
object VpnPrivateRouteExcluder {
    val PRIVATE_EXCLUDES = listOf(
        "10.0.0.0" to 8,
        "100.64.0.0" to 10,
        "127.0.0.0" to 8,
        "169.254.0.0" to 16,
        "172.16.0.0" to 12,
        "192.168.0.0" to 16
    )

    val PRIVATE_IPV6_EXCLUDES = listOf(
        "::1" to 128,
        "fc00::" to 7,
        "fe80::" to 10
    )

    private val EXCLUDED_RANGES: List<Pair<Long, Long>> = (PRIVATE_EXCLUDES + listOf(
        "0.0.0.0" to 8,
        "224.0.0.0" to 4,
        "240.0.0.0" to 4
    )).map { (ip, prefix) -> cidrToRange(ip, prefix) }.sortedBy { it.first }

    val PUBLIC_IPV4_ROUTES: List<Pair<String, Int>> by lazy { computePublicRoutes() }

    private fun ipToLong(ip: String): Long {
        val parts = ip.split('.')
        require(parts.size == 4)
        var v = 0L
        for (p in parts) v = (v shl 8) or (p.toLong() and 0xffL)
        return v
    }

    private fun longToIp(v: Long): String =
        "${(v ushr 24) and 0xff}.${(v ushr 16) and 0xff}.${(v ushr 8) and 0xff}.${v and 0xff}"

    private fun cidrToRange(ip: String, prefix: Int): Pair<Long, Long> {
        val start = ipToLong(ip)
        val size = 1L shl (32 - prefix)
        return start to (start + size - 1L)
    }

    private fun computePublicRoutes(): List<Pair<String, Int>> {
        val result = mutableListOf<Pair<String, Int>>()
        var cursor = 0L
        val maxIp = 0xFFFFFFFFL
        for ((exStart, exEnd) in EXCLUDED_RANGES) {
            if (cursor < exStart) {
                appendRangeAsCidrs(cursor, exStart - 1L, result)
            }
            if (exEnd >= maxIp) {
                cursor = maxIp + 1L
                break
            }
            cursor = maxOf(cursor, exEnd + 1L)
        }
        if (cursor <= maxIp) {
            appendRangeAsCidrs(cursor, maxIp, result)
        }
        return result
    }

    private fun appendRangeAsCidrs(startIp: Long, endIp: Long, out: MutableList<Pair<String, Int>>) {
        var cur = startIp
        while (cur <= endIp) {
            var prefix = 32
            while (prefix > 0) {
                val blockSize = 1L shl (32 - (prefix - 1))
                if ((cur and (blockSize - 1L)) != 0L) break
                if (cur + blockSize - 1L > endIp) break
                prefix--
            }
            out.add(longToIp(cur) to prefix)
            cur += 1L shl (32 - prefix)
        }
    }
}
