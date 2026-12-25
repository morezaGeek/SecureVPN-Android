package com.vpnapp.vpn.singbox

import android.content.Context
import android.util.Log
import com.vpnapp.data.VpnProfile
import com.vpnapp.data.VpnProtocol
import com.vpnapp.data.TunnelEncryptionPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address

/**
 * Generates sing-box configuration JSON from a VpnProfile.
 * Supports VLESS, VMess, Trojan, and Shadowsocks protocols.
 */
object SingBoxConfigGenerator {

    private const val TAG = "SingBoxConfigGenerator"
    private const val TUN_IPV6_ADDRESS = "2001:db8:19::1/126"
    private val ipv4Literal = Regex("^\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}$")

    /**
     * Resolve domain to IP address to avoid DNS resolution issues inside sing-box's Go runtime.
     * The Go runtime cannot resolve domains properly when VPN is active, even with app exclusion.
     */
    internal fun resolveServerAddress(address: String, context: Context, preferIpv6: Boolean): String {
        return try {
            val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java)
            val network = connectivity.allNetworks.firstOrNull {
                val caps = connectivity.getNetworkCapabilities(it)
                caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
                    !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)
            }
            val addresses = network?.getAllByName(address).orEmpty()
            val inetAddress = (addresses.firstOrNull { it is Inet4Address }
                ?: addresses.firstOrNull().takeIf { preferIpv6 })
                ?: return address // Let the protected core resolve; never resolve through an old VPN.
            val resolvedIp = inetAddress.hostAddress ?: address
            Log.i(TAG, "Resolved $address to $resolvedIp")
            resolvedIp
        } catch (e: Exception) {
            Log.e(TAG, "Failed to resolve $address, using as-is: ${e.message}")
            address // Fallback to original if resolution fails
        }
    }

    fun generate(
        profile: VpnProfile,
        context: Context,
        probe: ProbeEndpoint? = null,
        runtimeDns: TunnelDnsSettings? = null,
        upstreamSocksPort: Int? = null,
        failoverCandidates: List<VpnProfile> = emptyList(),
        chainEntryProfile: VpnProfile? = null
    ): String {
        val config = JSONObject()
        val dns = runtimeDns ?: TunnelDnsSettings.fromPreferences(context.getSharedPreferences("vpn_app_prefs", 0))
        val fakeIp = dns.fakeIp
        val preferIpv6 = dns.preferIpv6
        val dnsStrategy = if (preferIpv6) "prefer_ipv6" else "ipv4_only"
        val proxyDns = TunnelDns.server(TunnelDns.validateUrl(dns.url), "proxy-dns", "proxy")
        val needsRulesDir = profile.bypassIranRoutes || profile.blockAds || profile.blockMalware
        val iranRulesDir = if (needsRulesDir) IranRulesManager.ensureRulesDir(context) else null

        val serverAddress = profile.serverAddress.removeSurrounding("[", "]")
        val isIp = ipv4Literal.matches(serverAddress) || ':' in serverAddress
        require(preferIpv6 || ':' !in serverAddress) { "Enable Prefer IPv6 to use this VPN server address" }
        require(preferIpv6 || ':' !in proxyDns.getString("server")) {
            "Enable Prefer IPv6 to use this DNS resolver address"
        }
        // PRE-RESOLVE the server address to IP to avoid Go runtime DNS issues
        val resolvedServerAddress = if (isIp) serverAddress else resolveServerAddress(serverAddress, context, preferIpv6)
        
        // Preserve original domain in v2raySni and v2rayHost if empty
        val originalDomain = profile.v2raySni.ifEmpty { if (!isIp) profile.serverAddress else "" }
        val resolvedProfile = profile.copy(
            serverAddress = resolvedServerAddress,
            v2raySni = originalDomain,
            v2rayHost = profile.v2rayHost.ifEmpty { originalDomain }
        )

        // Log configuration
        config.put("log", JSONObject().apply {
            put("level", "warn")
            put("timestamp", true)
        })

        // Applications can retain FakeIP answers after a VPN reconnect. Keep their domain mapping
        // across workers/profiles, using an absolute app-private path (never the core's working dir).
        config.put("experimental", JSONObject().put("cache_file", JSONObject().apply {
            put("enabled", true)
            put("path", java.io.File(context.noBackupFilesDir, "sing-box-fakeip.db").absolutePath)
            put("store_fakeip", true)
        }))

        // The DoH resolver returns real answers by default. FakeIP is opt-in.
        config.put("dns", JSONObject().apply {
            put("servers", JSONArray().apply {
                put(proxyDns)
                if (profile.v2rayEch.isNotBlank()) put(TunnelDns.echResolver(profile.v2rayEch))
                // FakeIP server: returns instant fake IPs with ZERO latency (IPv4 only)
                put(JSONObject().apply {
                    put("tag", "fakeip")
                    put("type", "fakeip")
                    // sing-box 1.12+: inet4_range inside server definition
                    put("inet4_range", "198.18.0.0/15")
                })
                // Direct DNS for Iran domains: using 8.8.8.8 via direct outbound. 
                // Iranian ISPs transparently hijack UDP 53 to 8.8.8.8 and route it to their internal DNS, 
                // guaranteeing 100% reliable resolution for internal/Iranian domains without relying on Shecan.
                put(JSONObject().apply {
                    put("tag", "direct-dns")
                    put("type", "udp")
                    put("server", "8.8.8.8")
                })
                put(JSONObject().apply {
                    put("tag", "direct-dns-secondary")
                    put("type", "udp")
                    put("server", "1.1.1.1")
                })
                put(JSONObject().apply {
                    put("tag", "direct-dns-fallback")
                    put("type", "udp")
                    put("server", "9.9.9.9")
                })
            })
            put("rules", JSONArray().apply {
                if (!preferIpv6) put(JSONObject()
                    .put("query_type", "AAAA")
                    .put("action", "predefined")
                    .put("rcode", "NOERROR"))
                // ECH must be bootstrapped before opening the proxy's TLS session.
                if (profile.v2rayEch.isNotBlank()) put(JSONObject().apply {
                    put("domain", JSONArray().put(TunnelDns.echQueryName(profile.v2rayEch)))
                    put("server", "ech-dns")
                })
                // Direct DNS for VPN server domain (prevents DNS resolution loop)
                if (profile.serverAddress.isNotEmpty() && !isIp) {
                    put(JSONObject().apply {
                        put("domain", JSONArray().apply { put(profile.serverAddress) })
                        put("server", "direct-dns")
                    })
                }
                if (profile.v2raySni.isNotEmpty() && !profile.v2raySni.matches(Regex("^\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}$"))) {
                    put(JSONObject().apply {
                        put("domain", JSONArray().apply { put(profile.v2raySni) })
                        put("server", "direct-dns")
                    })
                }
                // Phase 4: Custom user bypass domains always resolve directly
                val customDns = BypassRouting.customDnsRules(profile.customBypassDomains)
                for (i in 0 until customDns.length()) {
                    put(customDns.getJSONObject(i))
                }
                // AdBlock / Malware DNS rejection + Precision 3-layer Iran DNS routing:
                if (profile.bypassIranRoutes || profile.blockAds || profile.blockMalware) {
                    if (iranRulesDir != null) {
                        val precisionDns = BypassRouting.precisionDnsRules(
                            iran = profile.bypassIranRoutes,
                            blockAds = profile.blockAds,
                            blockMalware = profile.blockMalware
                        )
                        for (i in 0 until precisionDns.length()) {
                            put(precisionDns.getJSONObject(i))
                        }
                        Log.i(TAG, "Precision DNS rules enabled (iran=${profile.bypassIranRoutes}, ads=${profile.blockAds}, malware=${profile.blockMalware})")
                    } else if (profile.bypassIranRoutes) {
                        put(JSONObject().apply {
                            put("domain_suffix", JSONArray(BypassRouting.CRITICAL_DOMAIN_SUFFIXES))
                            put("server", "direct-dns")
                        })
                        Log.w(TAG, "Iran .srs rules unavailable; using fallback critical Iran DNS suffix rules")
                    }
                }
                // Use FakeIP for address answers only when enabled.
                put(JSONObject().apply {
                    put("query_type", JSONArray().apply {
                        put("A")
                        if (preferIpv6 && !fakeIp) put("AAAA")
                    })
                    put("server", if (fakeIp) "fakeip" else "proxy-dns")
                })
            })
            put("strategy", dnsStrategy)
            put("final", "proxy-dns")
        })

        // Inbounds - TUN interface
        config.put("inbounds", JSONArray().apply {
            // Authenticated, session-local probe traffic goes through the active proxy core.
            if (probe != null) put(JSONObject().apply {
                put("type", "mixed")
                put("tag", "app-probe")
                put("listen", "127.0.0.1")
                put("listen_port", probe.port)
                put("users", JSONArray().put(JSONObject()
                    .put("username", probe.username).put("password", probe.password)))
            })
            put(JSONObject().apply {
                put("type", "tun")
                put("tag", "tun-in")
                put("interface_name", "tun0")
                put("address", JSONArray().apply { 
                    put("172.19.0.1/30")
                    if (preferIpv6) put(TUN_IPV6_ADDRESS)
                })
                // Standard MTU 1400 to prevent packet fragmentation and buffering on mobile LTE carriers
                val safeMtu = if (profile.mtu in 1200..1500) profile.mtu else 1400
                put("mtu", if (preferIpv6) safeMtu.coerceAtLeast(1280) else safeMtu)
                put("auto_route", false) // Handled by Android VpnService Builder
                put("strict_route", false)
                put("stack", "mixed")
                put("endpoint_independent_nat", true)
            })
        })

        // Outbounds - use resolvedProfile with pre-resolved IP address (or Xray local SOCKS5 bridge / urltest failover)
        val effectiveFailover = if (upstreamSocksPort == null && profile.protocol != VpnProtocol.OPENCONNECT && failoverCandidates.size >= 2) {
            val resolvedCandidates = failoverCandidates.take(16).mapNotNull { cand ->
                if (TunnelEncryptionPolicy.blockingReason(cand) != null) return@mapNotNull null
                val cleanHost = cand.serverAddress.removeSurrounding("[", "]")
                val candIsIp = ipv4Literal.matches(cleanHost) || ':' in cleanHost
                if (!preferIpv6 && ':' in cleanHost) return@mapNotNull null
                val resolvedHost = if (candIsIp) cleanHost else resolveServerAddress(cleanHost, context, preferIpv6)
                if (!preferIpv6 && ':' in resolvedHost) return@mapNotNull null
                val origDom = cand.v2raySni.ifEmpty { if (!candIsIp) cleanHost else "" }
                cand.copy(
                    serverAddress = resolvedHost,
                    v2raySni = origDom,
                    v2rayHost = cand.v2rayHost.ifEmpty { origDom }
                )
            }
            if (resolvedCandidates.size >= 2) buildFailoverGroup(resolvedCandidates, preferIpv6) else null
        } else null

        if (upstreamSocksPort != null) {
            config.put("outbounds", JSONArray().apply {
                put(JSONObject().apply {
                    put("tag", "proxy")
                    put("type", "socks")
                    put("server", "127.0.0.1")
                    put("server_port", upstreamSocksPort)
                    put("version", "5")
                })
                put(JSONObject().apply {
                    put("type", "direct")
                    put("tag", "direct")
                })
                put(JSONObject().apply {
                    put("type", "block")
                    put("tag", "block")
                })
            })
        } else if (effectiveFailover != null) {
            val (failoverOutbounds, failoverEndpoints) = effectiveFailover
            if (failoverEndpoints.length() > 0) config.put("endpoints", failoverEndpoints)
            config.put("outbounds", failoverOutbounds)
            // Also ensure all failover server hostnames resolve via direct-dns
            val dnsRulesArr = config.getJSONObject("dns").getJSONArray("rules")
            val extraDomains = failoverCandidates.map { it.serverAddress.removeSurrounding("[", "]") }
                .filter { it.isNotBlank() && !ipv4Literal.matches(it) && ':' !in it }
                .distinct()
            if (extraDomains.isNotEmpty()) {
                val extraRule = JSONObject().put("domain", JSONArray(extraDomains)).put("server", "direct-dns")
                val reordered = JSONArray().put(extraRule)
                for (i in 0 until dnsRulesArr.length()) reordered.put(dnsRulesArr.get(i))
                config.getJSONObject("dns").put("rules", reordered)
            }
        } else if (profile.protocol == VpnProtocol.OPENCONNECT) {
            config.put("endpoints", JSONArray().put(JSONObject().apply {
                put("type", "openconnect"); put("tag", "proxy"); put("system", false)
                val host = resolvedProfile.serverAddress.let { if (it.contains(":")) "[$it]" else it }
                put("server", "https://$host:${profile.port}")
                put("username", profile.username); put("password", profile.password)
                profile.openConnectGroup.trim().ifEmpty { profile.openConnectGroupLabel.trim() }
                    .takeIf { it.isNotEmpty() }?.let { put("auth_group", it) }
                put("flavor", "anyconnect"); put("no_udp", profile.disableDtls)
                put("ipv6_disabled", !preferIpv6)
                put("mtu", profile.mtu); put("dpd_interval", "20s"); put("reconnect_timeout", "300s")
                put("tcp_keep_alive_enabled", true)
                put("tls", JSONObject().put("insecure", profile.skipCertificateVerification)
                    .put("server_name", originalDomain.ifEmpty { profile.serverAddress }))
            }))
            config.put("outbounds", JSONArray().put(JSONObject().put("type", "direct").put("tag", "direct")))
        } else if (profile.protocol == VpnProtocol.WIREGUARD) {
            config.put("endpoints", JSONArray().put(buildWireGuardEndpoint(resolvedProfile, preferIpv6)))
            config.put("outbounds", JSONArray().apply {
                put(JSONObject().put("type", "direct").put("tag", "direct"))
                put(JSONObject().put("type", "block").put("tag", "block"))
            })
        } else config.put("outbounds", buildOutbounds(resolvedProfile))

        // Phase 3: Proxy Chaining / WARP Relay (`detour: "chain-entry"`)
        if (upstreamSocksPort == null && chainEntryProfile != null &&
            chainEntryProfile.id != profile.id &&
            TunnelEncryptionPolicy.blockingReason(chainEntryProfile) == null
        ) {
            val cClean = chainEntryProfile.serverAddress.removeSurrounding("[", "]")
            val cIsIp = ipv4Literal.matches(cClean) || ':' in cClean
            if (preferIpv6 || ':' !in cClean) {
                val cResolved = if (cIsIp) cClean else resolveServerAddress(cClean, context, preferIpv6)
                if (preferIpv6 || ':' !in cResolved) {
                    val cOrigDom = chainEntryProfile.v2raySni.ifEmpty { if (!cIsIp) cClean else "" }
                    val resolvedChain = chainEntryProfile.copy(
                        serverAddress = cResolved,
                        v2raySni = cOrigDom,
                        v2rayHost = chainEntryProfile.v2rayHost.ifEmpty { cOrigDom },
                        tlsFragment = profile.tlsFragment,
                        tlsRecordFragment = profile.tlsRecordFragment
                    )
                    applyProxyChaining(config, resolvedChain, preferIpv6)
                    if (!cIsIp && cClean.isNotBlank()) {
                        val dnsRulesArr = config.getJSONObject("dns").getJSONArray("rules")
                        val chainDnsRule = JSONObject().put("domain", JSONArray().put(cClean)).put("server", "direct-dns")
                        val reordered = JSONArray().put(chainDnsRule)
                        for (i in 0 until dnsRulesArr.length()) reordered.put(dnsRulesArr.get(i))
                        config.getJSONObject("dns").put("rules", reordered)
                    }
                }
            }
        }

        // Route configuration
        val isL3Endpoint = upstreamSocksPort == null && (
            profile.protocol == VpnProtocol.OPENCONNECT ||
                profile.protocol == VpnProtocol.WIREGUARD ||
                (effectiveFailover != null && effectiveFailover.second.length() > 0)
            )
        config.put("route", JSONObject().apply {
            put("auto_detect_interface", true)
            put("override_android_vpn", true)
            put("default_domain_resolver", "direct-dns")
            put("final", "proxy")
            if (needsRulesDir && iranRulesDir != null) {
                val ruleSets = BypassRouting.precisionRuleSets(
                    rulesDir = iranRulesDir,
                    includeIran = profile.bypassIranRoutes,
                    includeAds = profile.blockAds,
                    includeMalware = profile.blockMalware
                )
                if (ruleSets.length() > 0) put("rule_set", ruleSets)
            }
            put("rules", JSONArray().apply {
                if (!preferIpv6) put(JSONObject().put("ip_version", 6).put("action", "reject"))
                // Route app-probe (GeoIP, Ping, and LAN/Hotspot proxy sharing) BEFORE sniff so
                // non-HTTP streams never stall on sniff. For proxy-protocol outbounds, send domains
                // straight to the proxy outbound (remote DNS); for L3 endpoints (OpenConnect / WireGuard),
                // resolve via proxy-dns (through the tunnel) first even when FakeIP is enabled.
                if (probe != null) {
                    if (isL3Endpoint) {
                        put(JSONObject().apply {
                            put("inbound", JSONArray().put("app-probe"))
                            put("action", "resolve")
                            put("server", "proxy-dns")
                            put("strategy", dnsStrategy)
                        })
                    }
                    put(JSONObject().apply {
                        put("inbound", JSONArray().put("app-probe"))
                        put("outbound", "proxy")
                    })
                }
                put(JSONObject().apply {
                    put("action", "sniff")
                    put("sniffer", JSONArray().apply {
                        put("http")
                        put("tls")
                        put("quic")
                        put("dns")
                    })
                })
                put(JSONObject().apply {
                    put("port", JSONArray().apply { put(53) })
                    put("action", "hijack-dns")
                })
                put(JSONObject().apply {
                    put("protocol", "dns")
                    put("action", "hijack-dns")
                })
                // FakeIP must never be re-resolved or mistaken for a local/reserved address.
                put(JSONObject().put("ip_cidr", JSONArray().put("198.18.0.0/15")).put("outbound", "proxy"))
                // Phase 4: Custom user bypass domains route directly before DNS resolution/proxy
                val customDomainRules = BypassRouting.customDomainRouteRules(profile.customBypassDomains)
                for (i in 0 until customDomainRules.length()) {
                    put(customDomainRules.getJSONObject(i))
                }
                // Direct route for local DNS servers (prevents routing loops and ensures resolution)
                put(JSONObject().apply {
                    put("ip_cidr", JSONArray().apply {
                        put("8.8.8.8/32")
                        put("1.1.1.1/32")
                        put("9.9.9.9/32")
                    })
                    put("outbound", "direct")
                })
                // Resolve real DNS answers locally. FakeIP keeps domain resolution on the VPN server
                // except for Iran Tier 1 / verified Tier 2 queries which returned real Iran IPs above.
                if (!fakeIp) put(JSONObject().apply {
                    put("action", "resolve")
                    put("strategy", dnsStrategy)
                })
                // Core sockets are protected by PlatformInterface.autoDetectInterfaceControl.
                // Client traffic must not bypass just because its destination shares the VPN
                // server's IP: an anti-sanction DNS relay can use that same address.
                val bypassRules = if (!needsRulesDir || iranRulesDir != null) {
                    BypassRouting.precisionRouteRules(
                        iran = profile.bypassIranRoutes,
                        lan = profile.bypassPrivateIps,
                        includeFakeIpRule = false,
                        blockAds = profile.blockAds && iranRulesDir != null,
                        blockMalware = profile.blockMalware && iranRulesDir != null
                    )
                } else {
                    BypassRouting.rules(
                        iran = profile.bypassIranRoutes,
                        lan = profile.bypassPrivateIps,
                        domains = emptyList(),
                        cidrs = IranIps.getCidrs(context)
                    )
                }
                for (index in 0 until bypassRules.length()) {
                    put(bypassRules.getJSONObject(index))
                }
                // Phase 4: Custom user bypass IPs & CIDR subnets
                val customIpRules = BypassRouting.customIpRouteRules(profile.customBypassIps)
                for (i in 0 until customIpRules.length()) {
                    put(customIpRules.getJSONObject(i))
                }

                // UDP/QUIC uses the same proxy policy as TCP; applications choose fallback themselves.
            })
        })

        val finalConfig = config.toString(2)
        Log.i(TAG, "Configuration generated: Iran=${profile.bypassIranRoutes}, LAN=${profile.bypassPrivateIps}, Ads=${profile.blockAds}, Malware=${profile.blockMalware}")
        return finalConfig
    }

    /** Builds a sing-box 1.14 top-level `endpoints` entry for WireGuard (`system: false`). */
    fun buildWireGuardEndpoint(profile: VpnProfile, preferIpv6: Boolean, tag: String = "proxy"): JSONObject {
        TunnelEncryptionPolicy.blockingReason(profile)?.let { throw IllegalArgumentException(it) }
        val rawAddrs = profile.wgAddress.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val addresses = JSONArray().apply {
            var added = 0
            for (addr in rawAddrs) {
                val normalized = when {
                    '/' in addr -> addr
                    ':' in addr -> "$addr/128"
                    else -> "$addr/32"
                }
                if (!preferIpv6 && ':' in normalized) continue
                put(normalized)
                added++
            }
            if (added == 0) put("10.0.0.2/32")
        }
        val allowedIps = JSONArray().apply {
            put("0.0.0.0/0")
            if (preferIpv6) put("::/0")
        }
        val peer = JSONObject().apply {
            put("address", profile.serverAddress)
            put("port", profile.port)
            put("public_key", profile.wgPublicKey.trim())
            put("allowed_ips", allowedIps)
            profile.wgPresharedKey.trim().takeIf { it.isNotEmpty() }?.let { put("pre_shared_key", it) }
            if (profile.wgKeepalive in 1..65535) {
                put("persistent_keepalive_interval", profile.wgKeepalive)
            }
            val reservedNums = profile.wgReserved.split(",").mapNotNull { it.trim().toIntOrNull() }
            if (reservedNums.size == 3 && reservedNums.all { it in 0..255 }) {
                put("reserved", JSONArray(reservedNums))
            }
        }
        return JSONObject().apply {
            put("type", "wireguard")
            put("tag", tag)
            put("system", false)
            put("mtu", profile.mtu.takeIf { it in 1280..1500 } ?: 1408)
            put("address", addresses)
            put("private_key", profile.wgPrivateKey.trim())
            put("peers", JSONArray().put(peer))
        }
    }

    private fun parseHysteriaMportRanges(raw: String): List<String> =
        raw.split(",").mapNotNull { part ->
            val p = part.trim()
            if (p.isEmpty()) return@mapNotNull null
            val sep = when {
                '-' in p -> '-'
                ':' in p -> ':'
                else -> null
            }
            if (sep != null) {
                val parts = p.split(sep, limit = 2)
                val start = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: return@mapNotNull null
                val end = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: return@mapNotNull null
                if (start in 1..65535 && end in start..65535) "$start:$end" else null
            } else {
                val single = p.toIntOrNull() ?: return@mapNotNull null
                if (single in 1..65535) "$single:$single" else null
            }
        }

    private fun normalizePinSha256(raw: String): String? {
        val stripped = raw.trim()
            .removePrefix("sha256/").removePrefix("SHA256/")
            .removePrefix("sha256:").removePrefix("SHA256:")
            .trim()
        if (stripped.isEmpty()) return null
        val decoded = com.vpnapp.data.V2RayLinkParser.decodeBase64Bytes(stripped)
        return if (decoded != null && decoded.size == 32) stripped else null
    }

    /**
     * Attaches `detour: "chain-entry"` to exit outbounds/endpoints and appends the entry relay node.
     */
    internal fun applyProxyChaining(config: JSONObject, chainEntry: VpnProfile, preferIpv6: Boolean) {
        val outbounds = config.optJSONArray("outbounds") ?: JSONArray().also { config.put("outbounds", it) }
        val endpoints = config.optJSONArray("endpoints")
        for (i in 0 until outbounds.length()) {
            val ob = outbounds.optJSONObject(i) ?: continue
            val t = ob.optString("type")
            if (t !in setOf("urltest", "selector", "direct", "block")) {
                ob.put("detour", "chain-entry")
            }
        }
        if (endpoints != null) {
            for (i in 0 until endpoints.length()) {
                endpoints.optJSONObject(i)?.put("detour", "chain-entry")
            }
        }
        if (chainEntry.protocol == VpnProtocol.WIREGUARD) {
            val eps = endpoints ?: JSONArray().also { config.put("endpoints", it) }
            eps.put(buildWireGuardEndpoint(chainEntry, preferIpv6, tag = "chain-entry"))
        } else {
            outbounds.put(buildProxyOutbound(chainEntry, tag = "chain-entry"))
        }
    }

    /**
     * Builds sing-box 1.14 `urltest` outbound group tagged "proxy" across multiple candidate profiles
     * (supporting both regular outbounds and WireGuard endpoints).
     */
    internal fun buildFailoverGroup(
        candidates: List<VpnProfile>,
        preferIpv6: Boolean,
        interval: String = "3m",
        tolerance: Int = 50
    ): Pair<JSONArray, JSONArray>? {
        val outbounds = JSONArray()
        val endpoints = JSONArray()
        val tags = mutableListOf<String>()
        candidates.take(16).forEachIndexed { idx, cand ->
            val tag = "node-$idx"
            runCatching {
                if (cand.protocol == VpnProtocol.WIREGUARD) {
                    endpoints.put(buildWireGuardEndpoint(cand, preferIpv6, tag = tag))
                } else {
                    outbounds.put(buildProxyOutbound(cand, tag = tag))
                }
                tags.add(tag)
            }
        }
        if (tags.size < 2) return null
        outbounds.put(JSONObject().apply {
            put("type", "urltest")
            put("tag", "proxy")
            put("outbounds", JSONArray(tags))
            put("url", "https://www.gstatic.com/generate_204")
            put("interval", interval)
            put("tolerance", tolerance)
            put("interrupt_exist_connections", false)
        })
        outbounds.put(JSONObject().put("type", "direct").put("tag", "direct"))
        outbounds.put(JSONObject().put("type", "block").put("tag", "block"))
        return outbounds to endpoints
    }

    fun buildOutbounds(profile: VpnProfile): JSONArray {
        TunnelEncryptionPolicy.blockingReason(profile)?.let { throw IllegalArgumentException(it) }
        return JSONArray().apply {
            // Main proxy outbound
            put(buildProxyOutbound(profile))

            // Direct outbound
            put(JSONObject().apply {
                put("type", "direct")
                put("tag", "direct")
            })

            // Block outbound
            put(JSONObject().apply {
                put("type", "block")
                put("tag", "block")
            })
        }
    }

    private fun buildProxyOutbound(profile: VpnProfile, tag: String = "proxy"): JSONObject {
        return JSONObject().apply {
            put("tag", tag)

            when (profile.protocol) {
                VpnProtocol.HYSTERIA2 -> {
                    put("type", "hysteria2")
                    put("server", profile.serverAddress)
                    val mportRanges = parseHysteriaMportRanges(profile.hysteriaMport)
                    if (mportRanges.isNotEmpty()) {
                        put("server_ports", JSONArray(mportRanges))
                        put("hop_interval", "30s")
                    } else {
                        put("server_port", profile.port)
                    }
                    put("password", profile.password)
                    if (profile.hysteriaObfs.lowercase() in listOf("salamander", "gecko")) {
                        put("obfs", JSONObject().apply {
                            put("type", profile.hysteriaObfs.lowercase())
                            put("password", profile.hysteriaObfsPassword)
                            if (profile.hysteriaObfs.lowercase() == "gecko") {
                                require(profile.hysteriaObfsMinPacketSize in 1..profile.hysteriaObfsMaxPacketSize &&
                                    profile.hysteriaObfsMaxPacketSize <= 65535) { "Invalid Gecko packet size range" }
                                put("min_packet_size", profile.hysteriaObfsMinPacketSize)
                                put("max_packet_size", profile.hysteriaObfsMaxPacketSize)
                            }
                        })
                    }
                    put("tls", JSONObject().apply {
                        put("enabled", true)
                        if (profile.v2raySni.isNotEmpty()) put("server_name", profile.v2raySni)
                        if (profile.v2rayEch.isNotBlank()) put("ech", JSONObject()
                            .put("enabled", true).put("query_server_name", TunnelDns.echQueryName(profile.v2rayEch)))
                        put("insecure", profile.skipCertificateVerification)
                        if (profile.v2rayAlpn.isNotEmpty()) {
                            val alpnList = JSONArray()
                            profile.v2rayAlpn.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { alpnList.put(it) }
                            if (alpnList.length() > 0) put("alpn", alpnList)
                        }
                        normalizePinSha256(profile.hysteriaPinSha256)?.let { pin ->
                            put("certificate_public_key_sha256", JSONArray().put(pin))
                        }
                    })
                }

                VpnProtocol.TUIC -> {
                    put("type", "tuic")
                    put("server", profile.serverAddress)
                    put("server_port", profile.port)
                    put("uuid", profile.v2rayUuid)
                    put("password", profile.password)
                    val cc = profile.tuicCongestionControl.trim().lowercase().takeIf { it in setOf("cubic", "new_reno", "bbr") } ?: "bbr"
                    val relay = profile.tuicUdpRelayMode.trim().lowercase().takeIf { it in setOf("native", "quic") } ?: "native"
                    put("congestion_control", cc)
                    put("udp_relay_mode", relay)
                    put("zero_rtt_handshake", profile.tuicZeroRttHandshake)
                    profile.tuicHeartbeat.trim().takeIf { it.isNotEmpty() }?.let { put("heartbeat", it) }
                    put("tls", JSONObject().apply {
                        put("enabled", true)
                        if (profile.v2raySni.isNotEmpty()) put("server_name", profile.v2raySni)
                        put("insecure", profile.skipCertificateVerification)
                        val alpnItems = profile.v2rayAlpn.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                            .ifEmpty { listOf("h3") }
                        put("alpn", JSONArray(alpnItems))
                    })
                }

                VpnProtocol.ANYTLS -> {
                    put("type", "anytls")
                    put("server", profile.serverAddress)
                    put("server_port", profile.port)
                    put("password", profile.password.ifEmpty { profile.v2rayUuid })
                    put("idle_session_check_interval", profile.anytlsIdleCheckInterval.trim().ifEmpty { "30s" })
                    put("idle_session_timeout", profile.anytlsIdleTimeout.trim().ifEmpty { "30s" })
                    put("min_idle_session", profile.anytlsMinIdleSession.coerceAtLeast(0))
                    put("tls", JSONObject().apply {
                        put("enabled", true)
                        if (profile.v2raySni.isNotEmpty()) put("server_name", profile.v2raySni)
                        put("insecure", profile.skipCertificateVerification)
                        val alpnItems = profile.v2rayAlpn.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                        if (alpnItems.isNotEmpty()) put("alpn", JSONArray(alpnItems))
                        val fp = profile.v2rayFp.trim().ifEmpty { "chrome" }
                        put("utls", JSONObject().put("enabled", true).put("fingerprint", fp))
                        if (profile.tlsFragment) {
                            put("fragment", true)
                            put("fragment_fallback_delay", "500ms")
                            if (profile.tlsRecordFragment) put("record_fragment", true)
                        }
                    })
                }

                VpnProtocol.VLESS -> {
                    put("type", "vless")
                    put("server", profile.serverAddress)
                    put("server_port", profile.port)
                    put("uuid", profile.v2rayUuid)
                    put("tcp_keep_alive", "30s")
                    put("tcp_keep_alive_interval", "15s")
                    profile.vlessEncryption.trim().takeIf { it.isNotEmpty() && it != "none" }?.let {
                        put("encryption", it)
                    }
                    put("packet_encoding", "xudp")
                    
                    if (profile.v2rayFlow.isNotEmpty()) {
                        put("flow", profile.v2rayFlow)
                    }

                    // TLS/Reality configuration
                    when (profile.v2raySecurity) {
                        "reality" -> put("tls", buildRealityTls(profile))
                        "tls" -> put("tls", buildTls(profile))
                    }
                    if (profile.v2rayTls == "tls" && profile.v2raySecurity != "reality") {
                        put("tls", buildTls(profile))
                    }

                    // Transport
                    buildTransport(profile)?.let { put("transport", it) }
                }

                VpnProtocol.VMESS -> {
                    put("type", "vmess")
                    put("server", profile.serverAddress)
                    put("server_port", profile.port)
                    put("uuid", profile.v2rayUuid)
                    put("alter_id", profile.v2rayAlterId)
                    put("security", profile.v2raySecurity.ifEmpty { "auto" })
                    put("packet_encoding", "xudp")
                    put("tcp_keep_alive", "30s")
                    put("tcp_keep_alive_interval", "15s")

                    if (profile.v2rayTls == "tls") {
                        put("tls", buildTls(profile))
                    }
                    buildTransport(profile)?.let { put("transport", it) }
                }

                VpnProtocol.TROJAN -> {
                    put("type", "trojan")
                    put("server", profile.serverAddress)
                    put("server_port", profile.port)
                    put("password", profile.password)
                    put("tcp_keep_alive", "30s")
                    put("tcp_keep_alive_interval", "15s")
                    put("tls", buildTls(profile))
                    buildTransport(profile)?.let { put("transport", it) }
                }

                VpnProtocol.SHADOWSOCKS -> {
                    put("type", "shadowsocks")
                    put("server", profile.serverAddress)
                    put("server_port", profile.port)
                    put("method", profile.username) // Method is stored in username field
                    put("password", profile.password)
                    put("tcp_keep_alive", "30s")
                    put("tcp_keep_alive_interval", "15s")
                }

                else -> throw IllegalArgumentException("Unsupported protocol: ${profile.protocol}")
            }
        }
    }

    private fun isIpAddress(addr: String): Boolean {
        val clean = addr.trim().trim('[', ']')
        return clean.matches(Regex("^\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}$")) || clean.contains(":")
    }

    private fun buildTls(profile: VpnProfile): JSONObject {
        return JSONObject().apply {
            put("enabled", true)
            if (profile.v2rayEch.isNotBlank()) put("ech", JSONObject()
                .put("enabled", true).put("query_server_name", TunnelDns.echQueryName(profile.v2rayEch)))
            val sni = profile.v2raySni.ifEmpty { profile.v2rayHost }.ifEmpty { profile.serverAddress }
            if (sni.isNotEmpty() && !isIpAddress(sni)) {
                put("server_name", sni)
            }
            put("insecure", profile.skipCertificateVerification)
            
            // Enforce correct ALPN based on network type to prevent misconfiguration and crashes
            val network = profile.v2rayNetwork.lowercase()
            if (network == "ws" || network == "websocket" || network == "httpupgrade") {
                put("alpn", JSONArray().apply { put("http/1.1") }) // ws/httpupgrade require http/1.1
            } else if (network == "h2" || network == "http") {
                put("alpn", JSONArray().apply { put("h2") })
            } else if (profile.v2rayAlpn.isNotEmpty()) {
                put("alpn", JSONArray().apply {
                    profile.v2rayAlpn.split(",").forEach { alpn ->
                        put(alpn.trim())
                    }
                })
            } else {
                put("alpn", JSONArray().apply {
                    put("h2")
                    put("http/1.1")
                })
            }
            
            if (profile.v2rayFp.isNotEmpty()) {
                put("utls", JSONObject().apply {
                    put("enabled", true)
                    put("fingerprint", profile.v2rayFp)
                })
            }
            if (profile.tlsFragment) {
                put("fragment", true)
                put("fragment_fallback_delay", "500ms")
                if (profile.tlsRecordFragment) put("record_fragment", true)
            }
        }
    }

    private fun buildRealityTls(profile: VpnProfile): JSONObject {
        return JSONObject().apply {
            put("enabled", true)
            val sni = profile.v2raySni.ifEmpty { profile.v2rayHost }.ifEmpty { profile.serverAddress }
            if (sni.isNotEmpty() && !isIpAddress(sni)) {
                put("server_name", sni)
            }
            put("reality", JSONObject().apply {
                put("enabled", true)
                put("public_key", profile.v2rayPbk)
                if (profile.v2rayShortId.isNotEmpty()) {
                    put("short_id", profile.v2rayShortId)
                }
            })
            
            // Enforce correct ALPN based on network type
            val network = profile.v2rayNetwork.lowercase()
            if (network == "ws" || network == "websocket" || network == "httpupgrade") {
                put("alpn", JSONArray().apply { put("http/1.1") })
            } else if (network == "h2" || network == "http") {
                put("alpn", JSONArray().apply { put("h2") })
            } else if (profile.v2rayAlpn.isNotEmpty()) {
                put("alpn", JSONArray().apply {
                    profile.v2rayAlpn.split(",").forEach { alpn ->
                        put(alpn.trim())
                    }
                })
            } else {
                put("alpn", JSONArray().apply {
                    put("h2")
                    put("http/1.1")
                })
            }
            
            if (profile.v2rayFp.isNotEmpty()) {
                put("utls", JSONObject().apply {
                    put("enabled", true)
                    put("fingerprint", profile.v2rayFp)
                })
            }
            if (profile.tlsFragment) {
                put("fragment", true)
                put("fragment_fallback_delay", "500ms")
                if (profile.tlsRecordFragment) put("record_fragment", true)
            }
        }
    }

    private fun buildTransport(profile: VpnProfile): JSONObject? {
        val fallbackHost = profile.v2rayHost.ifEmpty { 
            profile.v2raySni.ifEmpty { 
                if (!isIpAddress(profile.serverAddress)) profile.serverAddress else "" 
            } 
        }

        return when (profile.v2rayNetwork.lowercase()) {
            "ws", "websocket" -> JSONObject().apply {
                put("type", "ws")
                var path = profile.v2rayPath.ifEmpty { "/" }
                var maxEarlyData: Int? = null
                var earlyDataHeaderName: String? = null

                if (path.contains("ed=") || path.contains("eh=")) {
                    val uriParts = path.split("?", limit = 2)
                    val basePath = uriParts[0]
                    if (uriParts.size > 1) {
                        val queryParams = uriParts[1].split("&")
                        val remainingParams = mutableListOf<String>()
                        for (param in queryParams) {
                            when {
                                param.startsWith("ed=") -> {
                                    val edVal = param.substring(3).toIntOrNull()
                                    if (edVal != null && edVal > 0) {
                                        maxEarlyData = edVal
                                        earlyDataHeaderName = "Sec-WebSocket-Protocol"
                                    }
                                }
                                param.startsWith("eh=") -> {
                                    val rawEh = param.substring(3)
                                    earlyDataHeaderName = try {
                                        java.net.URLDecoder.decode(rawEh, "UTF-8")
                                    } catch (e: Exception) {
                                        rawEh
                                    }
                                }
                                param.isNotEmpty() -> remainingParams.add(param)
                            }
                        }
                        path = if (remainingParams.isEmpty()) {
                            basePath
                        } else {
                            "$basePath?${remainingParams.joinToString("&")}"
                        }
                    }
                }
                if (path.isEmpty()) path = "/"

                put("path", path)
                if (fallbackHost.isNotEmpty()) {
                    put("headers", JSONObject().put("Host", fallbackHost))
                }
                if (maxEarlyData != null && maxEarlyData > 0) {
                    put("max_early_data", maxEarlyData)
                    put("early_data_header_name", earlyDataHeaderName ?: "Sec-WebSocket-Protocol")
                }
            }
            "httpupgrade" -> JSONObject().apply {
                put("type", "httpupgrade")
                put("path", profile.v2rayPath.ifEmpty { "/" })
                if (fallbackHost.isNotEmpty()) {
                    put("host", fallbackHost)
                }
            }
            "xhttp", "splithttp" -> XHttpOptions.build(profile)
            "grpc" -> JSONObject().apply {
                put("type", "grpc")
                put("service_name", profile.v2rayPath)
                put("idle_timeout", "15s")
                put("ping_timeout", "10s")
            }
            "http", "h2" -> JSONObject().apply {
                put("type", "http")
                put("path", profile.v2rayPath.ifEmpty { "/" })
                if (profile.v2rayHost.isNotEmpty()) {
                    put("host", JSONArray().put(profile.v2rayHost))
                }
                put("idle_timeout", "15s")
                put("ping_timeout", "10s")
            }
            "tcp", "" -> null // TCP doesn't need transport config
            else -> null
        }
    }
}

