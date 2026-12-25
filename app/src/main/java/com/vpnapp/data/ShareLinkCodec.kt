package com.vpnapp.data

import android.net.Uri
import android.util.Base64
import org.json.JSONObject

sealed interface LinkImport {
    data class Profile(val profile: VpnProfile) : LinkImport
    data class Subscription(val url: String) : LinkImport
}

/** Share connection parameters, never local IDs, timestamps or session statistics. */
object ShareLinkCodec {
    fun parseImport(text: String): LinkImport? {
        val raw = text.trim()
        if (raw.isEmpty() || raw.length > 32_768) return null
        // Allow multi-line WireGuard .conf pastes directly into Clipboard/Manual import
        V2RayLinkParser.parseWireGuardConf(raw)?.let { wg ->
            if (wg.serverAddress.isNotBlank() && wg.port in 1..65535 &&
                wg.wgPrivateKey.isNotBlank() && wg.wgPublicKey.isNotBlank()) {
                return LinkImport.Profile(wg)
            }
        }
        val value = LinkImportInput.normalize(text)
        if (value.isEmpty() || value.any { it.isWhitespace() }) return null
        val uri = Uri.parse(value)
        if (uri.scheme in listOf("https", "http")) {
            return if (!uri.host.isNullOrBlank() && uri.userInfo == null &&
                (uri.port == -1 || uri.port in 1..65535)) LinkImport.Subscription(value) else null
        }
        val profile = if (uri.scheme in listOf("openconnect", "sstp")) parsePasswordProfile(uri)
            else V2RayLinkParser.parseLink(value)
        return profile?.takeIf { p -> p.serverAddress.isNotBlank() && p.port in 1..65535 && when (p.protocol) {
            VpnProtocol.VLESS, VpnProtocol.VMESS, VpnProtocol.TUIC -> p.v2rayUuid.isNotBlank()
            VpnProtocol.TROJAN, VpnProtocol.SHADOWSOCKS, VpnProtocol.HYSTERIA2, VpnProtocol.ANYTLS -> p.password.isNotBlank()
            VpnProtocol.WIREGUARD -> p.wgPrivateKey.isNotBlank() && p.wgPublicKey.isNotBlank()
            VpnProtocol.IKEV2 -> com.vpnapp.vpn.ikev2.Ikev2Engine.validateProfile(p) == null
            else -> p.username.isNotBlank() && p.password.isNotBlank()
        } }?.let(LinkImport::Profile)
    }

    private fun parsePasswordProfile(uri: Uri): VpnProfile? {
        val user = uri.encodedUserInfo?.split(":", limit = 2) ?: return null
        if (user.size != 2) return null
        val host = uri.host?.removeSurrounding("[", "]") ?: return null
        return VpnProfile(name = uri.fragment ?: "${uri.scheme}-$host", serverAddress = host,
            protocol = if (uri.scheme == "sstp") VpnProtocol.SSTP else VpnProtocol.OPENCONNECT,
            username = Uri.decode(user[0]), password = Uri.decode(user[1]),
            port = uri.port.takeIf { it != -1 } ?: 443,
            skipCertificateVerification = uri.getQueryParameter("insecure") == "1",
            disableDtls = uri.getQueryParameter("dtls") == "0",
            useNative = uri.getQueryParameter("native") != "0",
            mtu = uri.getQueryParameter("mtu")?.toIntOrNull()?.coerceIn(1280, 1500) ?: 1400)
    }

    fun export(profile: VpnProfile): String {
        require(profile.serverAddress.isNotBlank() && profile.port in 1..65535)
        val host = profile.serverAddress.removeSurrounding("[", "]").let { if (':' in it) "[$it]" else it }
        fun link(scheme: String, credential: String, parameters: Map<String, String>): String {
            val query = parameters.filterValues { it.isNotEmpty() }.entries
                .joinToString("&") { (k, v) -> "${Uri.encode(k)}=${Uri.encode(v)}" }
            return "$scheme://$credential@$host:${profile.port}" +
                (if (query.isEmpty()) "" else "?$query") + "#${Uri.encode(profile.name)}"
        }
        val tls = when {
            profile.v2rayTls == "reality" || profile.v2rayPbk.isNotEmpty() || profile.v2raySecurity == "reality" -> "reality"
            profile.v2rayTls == "tls" -> "tls"
            else -> "none"
        }
        val mode = if (profile.v2rayXhttpModeOverride == "smart")
            profile.v2raySmartXhttpMode ?: profile.v2rayType else profile.v2rayType
        val transport = linkedMapOf("type" to profile.v2rayNetwork, "security" to tls,
            "ech" to profile.v2rayEch, "sni" to profile.v2raySni, "alpn" to profile.v2rayAlpn, "fp" to profile.v2rayFp,
            "host" to profile.v2rayHost, "path" to profile.v2rayPath,
            "serviceName" to profile.v2rayPath.takeIf { profile.v2rayNetwork == "grpc" }.orEmpty(),
            "flow" to profile.v2rayFlow, "pbk" to profile.v2rayPbk, "sid" to profile.v2rayShortId,
            "insecure" to if (profile.skipCertificateVerification) "1" else "0")
        if (XHttpModePolicy.isXHttp(profile)) {
            transport["mode"] = mode
            transport["extra"] = profile.v2rayXhttpExtra
        } else transport["headerType"] = mode
        return when (profile.protocol) {
            VpnProtocol.VLESS -> link("vless", Uri.encode(profile.v2rayUuid),
                transport + ("encryption" to profile.vlessEncryption))
            VpnProtocol.TROJAN -> link("trojan", Uri.encode(profile.password.ifEmpty { profile.v2rayUuid }), transport)
            VpnProtocol.VMESS -> {
                val json = JSONObject().apply {
                    put("v", "2"); put("ps", profile.name); put("add", profile.serverAddress.removeSurrounding("[", "]"))
                    put("port", profile.port); put("id", profile.v2rayUuid); put("aid", profile.v2rayAlterId)
                    put("scy", profile.v2raySecurity); put("net", profile.v2rayNetwork); put("type", mode)
                    put("host", profile.v2rayHost); put("path", profile.v2rayPath); put("tls", profile.v2rayTls)
                    put("sni", profile.v2raySni); put("alpn", profile.v2rayAlpn); put("fp", profile.v2rayFp)
                    put("extra", profile.v2rayXhttpExtra); put("allowInsecure", profile.skipCertificateVerification)
                }
                "vmess://" + Base64.encodeToString(json.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            }
            VpnProtocol.SHADOWSOCKS -> link("ss", Base64.encodeToString(
                "${profile.username}:${profile.password}".toByteArray(Charsets.UTF_8),
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), emptyMap())
            VpnProtocol.HYSTERIA2 -> link("hysteria2", Uri.encode(profile.password), linkedMapOf(
                "sni" to profile.v2raySni, "ech" to profile.v2rayEch, "alpn" to profile.v2rayAlpn, "fp" to profile.v2rayFp,
                "mport" to profile.hysteriaMport, "pinSHA256" to profile.hysteriaPinSha256,
                "obfs" to profile.hysteriaObfs, "obfs-password" to profile.hysteriaObfsPassword,
                "minPacketSize" to if (profile.hysteriaObfs == "gecko") profile.hysteriaObfsMinPacketSize.toString() else "",
                "maxPacketSize" to if (profile.hysteriaObfs == "gecko") profile.hysteriaObfsMaxPacketSize.toString() else "",
                "insecure" to if (profile.skipCertificateVerification) "1" else "0"))
            VpnProtocol.TUIC -> link(
                "tuic",
                if (profile.password.isNotEmpty()) "${Uri.encode(profile.v2rayUuid)}:${Uri.encode(profile.password)}"
                else Uri.encode(profile.v2rayUuid),
                linkedMapOf(
                    "congestion_control" to profile.tuicCongestionControl.ifBlank { "bbr" },
                    "udp_relay_mode" to profile.tuicUdpRelayMode.ifBlank { "native" },
                    "alpn" to profile.v2rayAlpn.ifBlank { "h3" },
                    "sni" to profile.v2raySni,
                    "allow_insecure" to if (profile.skipCertificateVerification) "1" else "",
                    "zero_rtt_handshake" to if (profile.tuicZeroRttHandshake) "1" else "",
                    "heartbeat" to profile.tuicHeartbeat
                )
            )
            VpnProtocol.ANYTLS -> link(
                "anytls",
                Uri.encode(profile.password.ifEmpty { profile.v2rayUuid }),
                linkedMapOf(
                    "sni" to profile.v2raySni,
                    "fp" to profile.v2rayFp,
                    "alpn" to profile.v2rayAlpn,
                    "insecure" to if (profile.skipCertificateVerification) "1" else "",
                    "idle_session_check_interval" to profile.anytlsIdleCheckInterval,
                    "idle_session_timeout" to profile.anytlsIdleTimeout,
                    "min_idle_session" to if (profile.anytlsMinIdleSession > 0) profile.anytlsMinIdleSession.toString() else ""
                )
            )
            VpnProtocol.WIREGUARD -> link(
                "wireguard",
                Uri.encode(profile.wgPrivateKey),
                linkedMapOf(
                    "publickey" to profile.wgPublicKey,
                    "presharedkey" to profile.wgPresharedKey,
                    "address" to profile.wgAddress.ifBlank { "10.0.0.2/32" },
                    "mtu" to profile.mtu.toString(),
                    "reserved" to profile.wgReserved,
                    "keepalive" to if (profile.wgKeepalive > 0) profile.wgKeepalive.toString() else ""
                )
            )
            VpnProtocol.IKEV2 -> {
                val auth = profile.ikev2AuthType.trim().lowercase().ifEmpty { "eap" }
                val cred = if (auth == "psk") Uri.encode(profile.password)
                    else "${Uri.encode(profile.username)}:${Uri.encode(profile.password)}"
                link("ikev2", cred, linkedMapOf(
                    "auth" to auth,
                    "remoteId" to profile.ikev2RemoteId,
                    "mtu" to profile.mtu.toString()
                ))
            }
            VpnProtocol.OPENCONNECT, VpnProtocol.SSTP -> link(profile.protocol.name.lowercase(),
                "${Uri.encode(profile.username)}:${Uri.encode(profile.password)}", mapOf(
                    "insecure" to if (profile.skipCertificateVerification) "1" else "0",
                    "dtls" to if (profile.disableDtls) "0" else "1", "mtu" to profile.mtu.toString(),
                    "native" to if (profile.useNative) "1" else "0"))
        }
    }
}
