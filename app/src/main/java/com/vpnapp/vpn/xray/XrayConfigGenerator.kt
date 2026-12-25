package com.vpnapp.vpn.xray

import com.vpnapp.data.TunnelEncryptionPolicy
import com.vpnapp.data.VpnProfile
import com.vpnapp.data.VpnProtocol
import org.json.JSONArray
import org.json.JSONObject

/**
 * Generates native XTLS/Xray-core v26.12.22 JSON configurations for Android dual-core mode
 * and Xray real-delay tests (using flat outbound "settings" required by Xray v26.12+).
 */
object XrayConfigGenerator {
    private val ipv4Literal = Regex("^\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}$")
    private val validFingerprints = setOf(
        "chrome", "firefox", "safari", "ios", "android", "edge",
        "360", "qq", "random", "randomized", "randomizednoalpn"
    )

    private fun normalizeFingerprint(raw: String): String {
        val candidate = raw.trim().lowercase()
        return if (candidate in validFingerprints) candidate else ""
    }

    private fun isIpAddress(addr: String): Boolean {
        val clean = addr.trim().trim('[', ']')
        return ipv4Literal.matches(clean) || clean.contains(':')
    }

    fun generate(
        profile: VpnProfile,
        socksPort: Int,
        httpPort: Int? = null,
        resolvedServerAddress: String? = null,
        chainEntryProfile: VpnProfile? = null,
        resolvedChainAddress: String? = null
    ): String {
        TunnelEncryptionPolicy.blockingReason(profile)?.let { throw IllegalArgumentException(it) }
        require(VpnCoreEngine.supportsXray(profile.protocol)) {
            "Protocol ${profile.protocol} is not supported by Xray-core"
        }

        val serverAddr = (resolvedServerAddress ?: profile.serverAddress).removeSurrounding("[", "]")
        val originalDomain = profile.v2raySni.ifEmpty {
            if (!isIpAddress(profile.serverAddress)) profile.serverAddress.removeSurrounding("[", "]") else ""
        }
        val effectiveProfile = profile.copy(
            serverAddress = serverAddr,
            v2raySni = originalDomain,
            v2rayHost = profile.v2rayHost.ifEmpty { originalDomain }
        )

        val inbounds = JSONArray().apply {
            put(JSONObject().apply {
                put("tag", "socks-in")
                put("listen", "127.0.0.1")
                put("port", socksPort)
                put("protocol", "socks")
                put("settings", JSONObject().apply {
                    put("auth", "noauth")
                    put("udp", true)
                    put("ip", "127.0.0.1")
                })
            })
            if (httpPort != null) {
                put(JSONObject().apply {
                    put("tag", "http-in")
                    put("listen", "127.0.0.1")
                    put("port", httpPort)
                    put("protocol", "http")
                    put("settings", JSONObject())
                })
            }
        }

        val outbounds = JSONArray().apply {
            val proxyOut = buildProxyOutbound(effectiveProfile)
            val canChain = chainEntryProfile != null &&
                chainEntryProfile.id != profile.id &&
                VpnCoreEngine.supportsXray(chainEntryProfile.protocol) &&
                proxyOut.has("streamSettings")
            if (canChain) {
                val cAddr = (resolvedChainAddress ?: chainEntryProfile!!.serverAddress).removeSurrounding("[", "]")
                val cOrigDom = chainEntryProfile.v2raySni.ifEmpty {
                    if (!isIpAddress(chainEntryProfile.serverAddress)) chainEntryProfile.serverAddress.removeSurrounding("[", "]") else ""
                }
                val effChain = chainEntryProfile.copy(
                    serverAddress = cAddr,
                    v2raySni = cOrigDom,
                    v2rayHost = chainEntryProfile.v2rayHost.ifEmpty { cOrigDom },
                    tlsFragment = profile.tlsFragment,
                    tlsFragmentPackets = profile.tlsFragmentPackets,
                    tlsFragmentLength = profile.tlsFragmentLength,
                    tlsFragmentInterval = profile.tlsFragmentInterval
                )
                val ss = proxyOut.getJSONObject("streamSettings")
                ss.remove("finalmask")
                val sockopt = ss.optJSONObject("sockopt") ?: JSONObject().also { ss.put("sockopt", it) }
                sockopt.put("dialerProxy", "chain-entry")
                ss.optJSONObject("xhttpSettings")
                    ?.optJSONObject("extra")
                    ?.optJSONObject("downloadSettings")
                    ?.let { dl ->
                        val dlSockopt = dl.optJSONObject("sockopt") ?: JSONObject().also { dl.put("sockopt", it) }
                        dlSockopt.put("dialerProxy", "chain-entry")
                    }
                put(proxyOut)
                put(buildProxyOutbound(effChain, tag = "chain-entry"))
            } else {
                put(proxyOut)
            }
            put(JSONObject().apply {
                put("tag", "direct")
                put("protocol", "freedom")
                put("settings", JSONObject())
            })
            put(JSONObject().apply {
                put("tag", "block")
                put("protocol", "blackhole")
                put("settings", JSONObject())
            })
        }

        val root = JSONObject().apply {
            put("log", JSONObject().put("loglevel", "warning"))
            put("inbounds", inbounds)
            put("outbounds", outbounds)
            put("routing", JSONObject().apply {
                put("domainStrategy", "AsIs")
                put("rules", JSONArray())
            })
        }
        return root.toString(2)
    }

    fun buildProxyOutbound(profile: VpnProfile, tag: String = "proxy"): JSONObject {
        val outbound = JSONObject().put("tag", tag)
        when (profile.protocol) {
            VpnProtocol.VLESS -> {
                val enc = profile.vlessEncryption.trim().ifEmpty { "none" }
                val rawNet = profile.v2rayNetwork.lowercase().ifBlank { "tcp" }
                outbound.put("protocol", "vless")
                outbound.put("settings", JSONObject().apply {
                    put("address", profile.serverAddress)
                    put("port", profile.port)
                    put("id", profile.v2rayUuid)
                    put("encryption", enc)
                    if ((rawNet == "tcp" || rawNet == "raw") && profile.v2rayFlow.isNotBlank()) {
                        put("flow", profile.v2rayFlow.trim())
                    }
                })
                outbound.put("streamSettings", buildStreamSettings(profile))
            }

            VpnProtocol.VMESS -> {
                outbound.put("protocol", "vmess")
                outbound.put("settings", JSONObject().apply {
                    put("address", profile.serverAddress)
                    put("port", profile.port)
                    put("id", profile.v2rayUuid)
                    put("security", profile.v2raySecurity.ifBlank { "auto" })
                })
                outbound.put("streamSettings", buildStreamSettings(profile))
            }

            VpnProtocol.TROJAN -> {
                outbound.put("protocol", "trojan")
                outbound.put("settings", JSONObject().apply {
                    put("address", profile.serverAddress)
                    put("port", profile.port)
                    put("password", profile.password)
                })
                outbound.put("streamSettings", buildStreamSettings(profile, defaultTls = true))
            }

            VpnProtocol.SHADOWSOCKS -> {
                outbound.put("protocol", "shadowsocks")
                outbound.put("settings", JSONObject().apply {
                    put("address", profile.serverAddress)
                    put("port", profile.port)
                    put("method", profile.username.ifBlank { "aes-256-gcm" })
                    put("password", profile.password)
                })
            }

            VpnProtocol.WIREGUARD -> {
                val host = profile.serverAddress.let { if (':' in it && !it.startsWith("[")) "[$it]" else it }
                val addresses = JSONArray().apply {
                    val items = profile.wgAddress.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                        .ifEmpty { listOf("10.0.0.2/32") }
                    for (item in items) {
                        put(when {
                            '/' in item -> item
                            ':' in item -> "$item/128"
                            else -> "$item/32"
                        })
                    }
                }
                val peer = JSONObject().apply {
                    put("endpoint", "$host:${profile.port}")
                    put("publicKey", profile.wgPublicKey.trim())
                    profile.wgPresharedKey.trim().takeIf { it.isNotEmpty() }?.let { put("preSharedKey", it) }
                    put("allowedIPs", JSONArray().put("0.0.0.0/0").put("::/0"))
                    if (profile.wgKeepalive in 1..65535) put("keepAlive", profile.wgKeepalive)
                }
                outbound.put("protocol", "wireguard")
                outbound.put("settings", JSONObject().apply {
                    put("secretKey", profile.wgPrivateKey.trim())
                    put("address", addresses)
                    put("peers", JSONArray().put(peer))
                    put("mtu", profile.mtu.takeIf { it in 1280..1500 } ?: 1408)
                    put("noKernelTun", true)
                    val reservedNums = profile.wgReserved.split(",").mapNotNull { it.trim().toIntOrNull() }
                    if (reservedNums.size == 3 && reservedNums.all { it in 0..255 }) {
                        put("reserved", JSONArray(reservedNums))
                    }
                })
            }

            else -> throw IllegalArgumentException("Unsupported Xray protocol: ${profile.protocol}")
        }
        return outbound
    }

    private fun buildStreamSettings(profile: VpnProfile, defaultTls: Boolean = false): JSONObject {
        val rawNetwork = profile.v2rayNetwork.lowercase().ifBlank { "tcp" }
        val xrayNetwork = when (rawNetwork) {
            "tcp", "raw" -> "raw"
            "ws", "websocket" -> "ws"
            "httpupgrade" -> "httpupgrade"
            "xhttp", "splithttp" -> "xhttp"
            "grpc" -> "grpc"
            "h2", "http" -> "xhttp"
            else -> "raw"
        }

        val security = when {
            profile.v2raySecurity.equals("reality", ignoreCase = true) ||
                profile.v2rayTls.equals("reality", ignoreCase = true) -> "reality"
            profile.v2raySecurity.equals("tls", ignoreCase = true) ||
                profile.v2rayTls.equals("tls", ignoreCase = true) ||
                defaultTls -> "tls"
            else -> "none"
        }

        val sni = profile.v2raySni.ifBlank { profile.v2rayHost }.ifBlank {
            if (!isIpAddress(profile.serverAddress)) profile.serverAddress else ""
        }
        val fallbackHost = profile.v2rayHost.ifBlank { sni }

        return JSONObject().apply {
            put("network", xrayNetwork)
            put("security", security)

            if (security == "tls") {
                put("tlsSettings", JSONObject().apply {
                    if (sni.isNotBlank() && !isIpAddress(sni)) put("serverName", sni)
                    // Xray-core v26+ removed "allowInsecure"; never emit it or config load fails.
                    val alpnArray = JSONArray()
                    when {
                        xrayNetwork == "ws" || xrayNetwork == "httpupgrade" -> alpnArray.put("http/1.1")
                        profile.v2rayAlpn.isNotBlank() -> profile.v2rayAlpn.split(",")
                            .map { it.trim() }.filter { it.isNotEmpty() }.forEach { alpnArray.put(it) }
                        else -> {
                            alpnArray.put("h2")
                            alpnArray.put("http/1.1")
                        }
                    }
                    if (alpnArray.length() > 0) put("alpn", alpnArray)
                    normalizeFingerprint(profile.v2rayFp).takeIf { it.isNotEmpty() }?.let {
                        put("fingerprint", it)
                    }
                })
            } else if (security == "reality") {
                put("realitySettings", JSONObject().apply {
                    if (sni.isNotBlank() && !isIpAddress(sni)) put("serverName", sni)
                    put("fingerprint", normalizeFingerprint(profile.v2rayFp).ifEmpty { "chrome" })
                    put("publicKey", profile.v2rayPbk.trim())
                    put("shortId", profile.v2rayShortId.trim())
                    put("spiderX", "/")
                })
            }

            when (xrayNetwork) {
                "ws" -> put("wsSettings", JSONObject().apply {
                    put("path", profile.v2rayPath.ifBlank { "/" })
                    if (fallbackHost.isNotBlank()) {
                        put("host", fallbackHost)
                    }
                })

                "httpupgrade" -> put("httpupgradeSettings", JSONObject().apply {
                    put("path", profile.v2rayPath.ifBlank { "/" })
                    if (fallbackHost.isNotBlank()) put("host", fallbackHost)
                })

                "xhttp" -> put("xhttpSettings", JSONObject().apply {
                    put("path", profile.v2rayPath.ifBlank { "/" })
                    if (fallbackHost.isNotBlank()) put("host", fallbackHost)
                    val mode = profile.v2rayType.trim().lowercase().takeIf {
                        it in setOf("auto", "packet-up", "stream-up", "stream-one")
                    } ?: "auto"
                    put("mode", mode)
                    val extraRaw = profile.v2rayXhttpExtra.trim()
                    if (extraRaw.startsWith("{")) {
                        runCatching { JSONObject(extraRaw) }.getOrNull()?.let { extraObj ->
                            put("extra", extraObj)
                        }
                    }
                })

                "grpc" -> put("grpcSettings", JSONObject().apply {
                    put("serviceName", profile.v2rayPath)
                    put("multiMode", profile.v2rayType.equals("multi", ignoreCase = true))
                })
            }

            put("sockopt", JSONObject().apply {
                put("tcpKeepAliveIdle", 30)
                put("tcpKeepAliveInterval", 15)
            })

            // Phase 3: Xray-core 26.12 native TLS fragment via `streamSettings.finalmask.tcp`
            if (profile.tlsFragment) {
                put("finalmask", JSONObject().put("tcp", JSONArray().put(JSONObject().apply {
                    put("type", "fragment")
                    put("settings", JSONObject().apply {
                        put("packets", profile.tlsFragmentPackets.trim().ifEmpty { "tlshello" })
                        put("length", profile.tlsFragmentLength.trim().ifEmpty { "10-50" })
                        put("interval", profile.tlsFragmentInterval.trim().ifEmpty { "10-20" })
                    })
                })))
            }
        }
    }
}
