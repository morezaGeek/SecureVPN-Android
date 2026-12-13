package com.vpnapp.vpn.xray

import com.vpnapp.data.TunnelEncryptionPolicy
import com.vpnapp.data.VpnProfile
import com.vpnapp.data.VpnProtocol
import org.json.JSONArray
import org.json.JSONObject

/**
 * Generates native XTLS/Xray-core v26.11.9 JSON configurations for Android dual-core mode
 * and Xray real-delay tests.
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
        resolvedServerAddress: String? = null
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
            put(buildProxyOutbound(effectiveProfile))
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

    fun buildProxyOutbound(profile: VpnProfile): JSONObject {
        val outbound = JSONObject().put("tag", "proxy")
        when (profile.protocol) {
            VpnProtocol.VLESS -> {
                val enc = profile.vlessEncryption.trim().ifEmpty { "none" }
                val user = JSONObject().apply {
                    put("id", profile.v2rayUuid)
                    put("encryption", enc)
                    if (profile.v2rayFlow.isNotBlank()) {
                        put("flow", profile.v2rayFlow.trim())
                    }
                }
                outbound.put("protocol", "vless")
                outbound.put("settings", JSONObject().put("vnext", JSONArray().put(JSONObject().apply {
                    put("address", profile.serverAddress)
                    put("port", profile.port)
                    put("users", JSONArray().put(user))
                })))
                outbound.put("streamSettings", buildStreamSettings(profile))
            }

            VpnProtocol.VMESS -> {
                val user = JSONObject().apply {
                    put("id", profile.v2rayUuid)
                    put("alterId", profile.v2rayAlterId)
                    put("security", profile.v2raySecurity.ifBlank { "auto" })
                }
                outbound.put("protocol", "vmess")
                outbound.put("settings", JSONObject().put("vnext", JSONArray().put(JSONObject().apply {
                    put("address", profile.serverAddress)
                    put("port", profile.port)
                    put("users", JSONArray().put(user))
                })))
                outbound.put("streamSettings", buildStreamSettings(profile))
            }

            VpnProtocol.TROJAN -> {
                outbound.put("protocol", "trojan")
                outbound.put("settings", JSONObject().put("servers", JSONArray().put(JSONObject().apply {
                    put("address", profile.serverAddress)
                    put("port", profile.port)
                    put("password", profile.password)
                })))
                outbound.put("streamSettings", buildStreamSettings(profile, defaultTls = true))
            }

            VpnProtocol.SHADOWSOCKS -> {
                outbound.put("protocol", "shadowsocks")
                outbound.put("settings", JSONObject().put("servers", JSONArray().put(JSONObject().apply {
                    put("address", profile.serverAddress)
                    put("port", profile.port)
                    put("method", profile.username)
                    put("password", profile.password)
                })))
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
        }
    }
}
