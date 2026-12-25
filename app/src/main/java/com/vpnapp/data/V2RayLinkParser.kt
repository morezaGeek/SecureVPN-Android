package com.vpnapp.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.net.ssl.HttpsURLConnection

object V2RayLinkParser {

    private const val MAX_SUBSCRIPTION_REDIRECTS = 5

    private val SUPPORTED_SCHEMES = listOf(
        "vless://", "vmess://", "trojan://", "ss://",
        "hysteria2://", "hy2://", "tuic://", "anytls://",
        "wireguard://", "wg://", "ikev2://"
    )

    /** Subscription URLs can contain provider credentials, so they must never be sent over cleartext HTTP. */
    internal fun validateSecureSubscriptionUrl(value: String): java.net.URL {
        val uri = URI(value.trim())
        require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()) {
            "Subscription links must use HTTPS"
        }
        return uri.toURL()
    }

    internal fun resolveSecureSubscriptionRedirect(base: java.net.URL, location: String): java.net.URL =
        validateSecureSubscriptionUrl(base.toURI().resolve(location.trim()).toString())

    // --- Pure JVM lenient URI & Base64 helpers (safe for Base64 `+` in keys & works in unit tests) ---

    private data class LenientUri(
        val scheme: String,
        val rawUserInfo: String?,
        val host: String,
        val port: Int?,
        val params: Map<String, String>,
        val fragment: String?
    )

    internal fun percentDecode(input: String): String {
        if ('%' !in input) return input
        val out = ByteArrayOutputStream(input.length)
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (c == '%' && i + 2 < input.length) {
                val hi = Character.digit(input[i + 1], 16)
                val lo = Character.digit(input[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            val bytes = c.toString().toByteArray(StandardCharsets.UTF_8)
            out.write(bytes)
            i++
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }

    internal fun decodeBase64Bytes(raw: String): ByteArray? = runCatching {
        val clean = raw.trim().replace(Regex("\\s+"), "").replace('-', '+').replace('_', '/')
        val padLen = (4 - (clean.length % 4)) % 4
        val padded = clean + "=".repeat(padLen)
        Base64.getDecoder().decode(padded)
    }.getOrNull()

    internal fun decodeBase64Text(raw: String): String? =
        decodeBase64Bytes(raw)?.let { String(it, StandardCharsets.UTF_8) }

    internal fun splitHostPort(endpoint: String, defaultPort: Int?): Pair<String, Int?>? {
        val trimmed = endpoint.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("[")) {
            val close = trimmed.indexOf(']')
            if (close < 0) return null
            val host = trimmed.substring(1, close)
            if (host.isBlank()) return null
            val rest = trimmed.substring(close + 1)
            if (rest.isEmpty()) return host to defaultPort
            if (!rest.startsWith(":")) return null
            val port = rest.substring(1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            return host to port
        }
        val colonCount = trimmed.count { it == ':' }
        if (colonCount == 0) return trimmed to defaultPort
        if (colonCount > 1) return trimmed to defaultPort // raw IPv6 without port
        val idx = trimmed.lastIndexOf(':')
        val host = trimmed.substring(0, idx)
        if (host.isBlank()) return null
        val port = trimmed.substring(idx + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        return host to port
    }

    private fun parseLenientUri(link: String): LenientUri? {
        val schemeSep = link.indexOf("://")
        if (schemeSep <= 0) return null
        val scheme = link.substring(0, schemeSep).lowercase()
        var rest = link.substring(schemeSep + 3)

        var fragment: String? = null
        val hashIdx = rest.indexOf('#')
        if (hashIdx >= 0) {
            fragment = percentDecode(rest.substring(hashIdx + 1))
            rest = rest.substring(0, hashIdx)
        }

        val params = LinkedHashMap<String, String>()
        val qIdx = rest.indexOf('?')
        if (qIdx >= 0) {
            val queryStr = rest.substring(qIdx + 1)
            rest = rest.substring(0, qIdx)
            for (pair in queryStr.split('&')) {
                if (pair.isEmpty()) continue
                val eq = pair.indexOf('=')
                if (eq > 0) {
                    val k = percentDecode(pair.substring(0, eq))
                    val v = percentDecode(pair.substring(eq + 1))
                    params[k] = v
                } else {
                    params[percentDecode(pair)] = ""
                }
            }
        }

        // Strip trailing path after authority if present
        val slashIdx = rest.indexOf('/')
        val authority = if (slashIdx >= 0) rest.substring(0, slashIdx) else rest

        val atIdx = authority.lastIndexOf('@')
        val rawUserInfo = if (atIdx >= 0) authority.substring(0, atIdx) else null
        val hostPortStr = if (atIdx >= 0) authority.substring(atIdx + 1) else authority
        val (host, port) = splitHostPort(hostPortStr, null) ?: return null
        if (host.isBlank()) return null

        return LenientUri(scheme, rawUserInfo, host, port, params, fragment)
    }

    private fun parseBool(value: String?): Boolean =
        value?.trim()?.lowercase() in setOf("1", "true", "yes")

    internal fun parseWireGuardReserved(value: Any?): String {
        when (value) {
            is JSONArray -> {
                if (value.length() == 3) {
                    val nums = (0 until 3).map { value.optInt(it, -1) }
                    if (nums.all { it in 0..255 }) return nums.joinToString(",")
                }
            }
            is List<*> -> {
                if (value.size == 3) {
                    val nums = value.mapNotNull { it?.toString()?.trim()?.toIntOrNull() }
                    if (nums.size == 3 && nums.all { it in 0..255 }) return nums.joinToString(",")
                }
            }
            is String -> {
                val trimmed = value.trim()
                if (trimmed.isEmpty()) return ""
                if (',' in trimmed) {
                    val nums = trimmed.split(',').mapNotNull { it.trim().toIntOrNull() }
                    if (nums.size == 3 && nums.all { it in 0..255 }) return nums.joinToString(",")
                    return ""
                }
                val bytes = decodeBase64Bytes(trimmed)
                if (bytes != null && bytes.size == 3) {
                    return bytes.joinToString(",") { (it.toInt() and 0xFF).toString() }
                }
            }
        }
        return ""
    }

    internal fun normalizeWireGuardAddresses(rawList: List<String>): String {
        val out = mutableListOf<String>()
        for (raw in rawList) {
            for (part in raw.split(',')) {
                val trimmed = part.trim()
                if (trimmed.isEmpty()) continue
                val normalized = when {
                    '/' in trimmed -> trimmed
                    ':' in trimmed -> "$trimmed/128"
                    else -> "$trimmed/32"
                }
                if (normalized !in out) out.add(normalized)
            }
        }
        return out.joinToString(",")
    }

    /**
     * Parse any supported single share link
     */
    fun parseLink(link: String): VpnProfile? {
        val trimmedLink = link.trim()
        val lower = trimmedLink.lowercase()
        return when {
            lower.startsWith("vless://") -> parseVless(trimmedLink)
            lower.startsWith("vmess://") -> parseVmess(trimmedLink)
            lower.startsWith("trojan://") -> parseTrojan(trimmedLink)
            lower.startsWith("ss://") -> parseShadowsocks(trimmedLink)
            lower.startsWith("hysteria2://") || lower.startsWith("hy2://") -> parseHysteria2(trimmedLink)
            lower.startsWith("tuic://") -> parseTuic(trimmedLink)
            lower.startsWith("anytls://") -> parseAnyTls(trimmedLink)
            lower.startsWith("wireguard://") || lower.startsWith("wg://") -> parseWireGuard(trimmedLink)
            lower.startsWith("ikev2://") -> parseIkev2(trimmedLink)
            else -> null
        }
    }

    /**
     * Parse IKEv2 share link
     * Format: ikev2://username:password@host[:500]?auth=eap&remoteId=gw.example.com#name
     * Or PSK: ikev2://psk@host[:500]?auth=psk&remoteId=gw.example.com#name
     */
    private fun parseIkev2(link: String): VpnProfile? {
        return try {
            val uri = parseLenientUri(link) ?: return null
            val host = uri.host
            val port = uri.port ?: 500
            val name = uri.fragment?.takeIf { it.isNotBlank() } ?: "IKEv2-$host"
            val p = uri.params
            val auth = (p["auth"] ?: p["authType"] ?: "eap").trim().lowercase().let {
                if (it == "psk") "psk" else "eap"
            }
            val rawInfo = uri.rawUserInfo.orEmpty()
            val colonIdx = rawInfo.indexOf(':')
            val username: String
            val password: String
            if (auth == "psk") {
                username = ""
                password = if (colonIdx >= 0) percentDecode(rawInfo.substring(colonIdx + 1)) else percentDecode(rawInfo)
            } else {
                username = if (colonIdx >= 0) percentDecode(rawInfo.substring(0, colonIdx)) else percentDecode(rawInfo)
                password = if (colonIdx >= 0) percentDecode(rawInfo.substring(colonIdx + 1)) else ""
            }
            val remoteId = (p["remoteId"] ?: p["remote_id"] ?: p["identity"] ?: "").trim()
            val mtu = p["mtu"]?.toIntOrNull()?.coerceIn(1280, 1500) ?: 1400
            VpnProfile(
                name = name,
                serverAddress = host,
                protocol = VpnProtocol.IKEV2,
                port = port,
                username = username,
                password = password,
                mtu = mtu,
                ikev2AuthType = auth,
                ikev2RemoteId = remoteId
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parse VLESS link
     */
    private fun parseVless(link: String): VpnProfile? {
        return try {
            val uri = parseLenientUri(link) ?: return null
            val uuid = uri.rawUserInfo?.let(::percentDecode)?.takeIf { it.isNotEmpty() } ?: return null
            val host = uri.host
            val port = uri.port ?: 443
            val name = uri.fragment?.takeIf { it.isNotBlank() } ?: "VLESS-$host"
            val p = uri.params

            val type = p["type"] ?: "tcp"
            val security = p["security"] ?: "none"
            val sni = p["sni"] ?: ""
            val alpn = p["alpn"] ?: ""
            val path = p["path"] ?: p["serviceName"] ?: ""
            var wsHost = p["host"] ?: ""
            if (wsHost.isEmpty() && (type == "ws" || type == "xhttp" || type == "splithttp" || type == "httpupgrade")) {
                wsHost = sni.ifEmpty { host }
            }
            val fp = p["fp"] ?: "chrome"
            val flow = p["flow"] ?: ""
            val pbk = p["pbk"] ?: ""
            val sid = p["sid"] ?: ""
            val extra = p["extra"] ?: ""

            val xhttpMode = if (type == "xhttp" || type == "splithttp") {
                p["mode"] ?: p["xhttpMode"] ?:
                    runCatching { JSONObject(extra.ifEmpty { "{}" }).optString("mode", "auto") }.getOrDefault("auto")
            } else {
                p["headerType"] ?: "none"
            }

            VpnProfile(
                name = name,
                serverAddress = host,
                protocol = VpnProtocol.VLESS,
                port = port,
                v2rayUuid = uuid,
                v2rayNetwork = type,
                v2rayType = xhttpMode,
                v2rayXhttpExtra = extra,
                v2raySecurity = if (security == "tls") "none" else security,
                vlessEncryption = p["encryption"]?.trim()?.ifEmpty { "none" } ?: "none",
                v2rayEch = p["ech"] ?: "",
                v2raySni = sni,
                v2rayAlpn = alpn,
                v2rayPath = path,
                v2rayHost = wsHost,
                v2rayFp = fp,
                v2rayFlow = flow,
                v2rayPbk = pbk,
                v2rayShortId = sid,
                v2rayTls = if (security == "tls" || security == "reality") "tls" else "none",
                skipCertificateVerification = parseBool(p["insecure"]) || parseBool(p["allowInsecure"])
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parse VMess link (base64 encoded JSON)
     */
    private fun parseVmess(link: String): VpnProfile? {
        return try {
            val base64 = link.substring(link.indexOf("://") + 3)
            val jsonStr = decodeBase64Text(base64) ?: return null
            val json = JSONObject(jsonStr)

            val serverAddress = json.optString("add")
            if (serverAddress.isBlank()) return null
            val port = json.optString("port").toIntOrNull() ?: 443
            val decodedName = json.optString("ps", "VMess-$serverAddress").ifBlank { "VMess-$serverAddress" }
            val uuid = json.optString("id")
            val net = json.optString("net", "tcp")
            var type = json.optString("type", "none")
            if ((net == "xhttp" || net == "splithttp") && type == "none") {
                type = json.optString("mode", "auto")
            }
            val sni = json.optString("sni", "")
            var host = json.optString("host", "")
            if (host.isEmpty() && (net == "ws" || net == "xhttp" || net == "splithttp" || net == "httpupgrade")) {
                host = sni.ifEmpty { serverAddress }
            }
            val path = json.optString("path", "")
            val tls = json.optString("tls", "")
            val alpn = json.optString("alpn", "")
            val fp = json.optString("fp", "")

            VpnProfile(
                name = decodedName,
                serverAddress = serverAddress,
                port = port,
                protocol = VpnProtocol.VMESS,
                v2rayUuid = uuid,
                v2rayAlterId = json.optInt("aid", 0),
                v2rayXhttpExtra = json.optString("extra", ""),
                v2rayNetwork = net,
                v2rayType = type,
                v2rayHost = host,
                v2rayPath = path,
                v2rayTls = tls,
                v2raySni = sni,
                v2rayAlpn = alpn,
                v2rayFp = fp,
                v2raySecurity = json.optString("scy", "auto"),
                skipCertificateVerification = json.optBoolean("allowInsecure", false)
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parse Trojan link
     */
    private fun parseTrojan(link: String): VpnProfile? {
        return try {
            val uri = parseLenientUri(link) ?: return null
            val password = uri.rawUserInfo?.let(::percentDecode)?.takeIf { it.isNotEmpty() } ?: return null
            val host = uri.host
            val port = uri.port ?: 443
            val name = uri.fragment?.takeIf { it.isNotBlank() } ?: "Trojan-$host"
            val p = uri.params

            val type = p["type"] ?: "tcp"
            val security = p["security"] ?: "tls"
            val sni = p["sni"] ?: host
            val alpn = p["alpn"] ?: ""
            val path = p["path"] ?: p["serviceName"] ?: ""
            var wsHost = p["host"] ?: ""
            if (wsHost.isEmpty() && (type == "ws" || type == "xhttp" || type == "splithttp" || type == "httpupgrade")) {
                wsHost = sni.ifEmpty { host }
            }
            val fp = p["fp"] ?: "chrome"
            val extra = p["extra"] ?: ""
            val mode = if (type == "xhttp" || type == "splithttp") {
                p["mode"] ?: p["xhttpMode"] ?:
                    runCatching { JSONObject(extra.ifEmpty { "{}" }).optString("mode", "auto") }.getOrDefault("auto")
            } else {
                "none"
            }

            VpnProfile(
                name = name,
                serverAddress = host,
                protocol = VpnProtocol.TROJAN,
                port = port,
                password = password,
                v2rayUuid = password,
                v2rayNetwork = type,
                v2rayType = mode,
                v2rayXhttpExtra = extra,
                v2raySecurity = security,
                v2rayEch = p["ech"] ?: "",
                v2raySni = sni,
                v2rayAlpn = alpn,
                v2rayPath = path,
                v2rayHost = wsHost,
                v2rayFp = fp,
                v2rayPbk = p["pbk"] ?: "",
                v2rayShortId = p["sid"] ?: "",
                v2rayTls = if (security == "tls" || security == "reality") "tls" else "none",
                skipCertificateVerification = parseBool(p["insecure"]) || parseBool(p["allowInsecure"])
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parse Shadowsocks link (SIP002 or Legacy)
     */
    private fun parseShadowsocks(link: String): VpnProfile? {
        return try {
            var raw = link.substring(link.indexOf("://") + 3)
            var name = ""

            val hashIdx = raw.indexOf('#')
            if (hashIdx >= 0) {
                name = percentDecode(raw.substring(hashIdx + 1))
                raw = raw.substring(0, hashIdx)
            }
            val queryIdx = raw.indexOf('?')
            if (queryIdx >= 0) {
                raw = raw.substring(0, queryIdx)
            }

            val serverInfoString = if ('@' in raw) {
                val atIdx = raw.lastIndexOf('@')
                val userPart = raw.substring(0, atIdx)
                val hostPort = raw.substring(atIdx + 1).trimEnd('/')
                val decodedUser = percentDecode(userPart)
                val creds = if (':' in decodedUser) decodedUser else decodeBase64Text(userPart) ?: return null
                "$creds@$hostPort"
            } else {
                decodeBase64Text(raw) ?: return null
            }

            val lastAt = serverInfoString.lastIndexOf('@')
            if (lastAt <= 0) return null
            val hostPortStr = serverInfoString.substring(lastAt + 1).substringBefore('/').substringBefore('?')
            val (host, port) = splitHostPort(hostPortStr, null) ?: return null
            if (port == null || port !in 1..65535) return null
            val methodPassword = serverInfoString.substring(0, lastAt)
            val colonIdx = methodPassword.indexOf(':')
            if (colonIdx <= 0) return null
            val method = methodPassword.substring(0, colonIdx)
            val password = methodPassword.substring(colonIdx + 1)

            if (name.isBlank()) name = "SS-$host"

            VpnProfile(
                name = name,
                serverAddress = host,
                protocol = VpnProtocol.SHADOWSOCKS,
                port = port,
                password = password,
                username = method,
                v2raySecurity = "none",
                v2rayNetwork = "tcp",
                skipCertificateVerification = false
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parse Hysteria2 link (supports both hysteria2:// and hy2://, mport, pinSHA256, ech, obfs)
     */
    private fun parseHysteria2(link: String): VpnProfile? {
        return try {
            val uri = parseLenientUri(link) ?: return null
            val password = uri.rawUserInfo?.let(::percentDecode)?.takeIf { it.isNotEmpty() } ?: return null
            val host = uri.host
            val port = uri.port ?: 443
            val name = uri.fragment?.takeIf { it.isNotBlank() } ?: "Hysteria2-$host"
            val p = uri.params

            val alpn = p["alpn"] ?: ""
            val fp = p["fp"] ?: ""
            val obfs = p["obfs"] ?: ""
            val obfsPassword = p["obfs-password"] ?: ""
            val sni = p["sni"] ?: host
            val mport = p["mport"] ?: ""
            val pinSha256 = p["pinSHA256"] ?: p["pinsha256"] ?: ""

            VpnProfile(
                name = name,
                serverAddress = host,
                port = port,
                protocol = VpnProtocol.HYSTERIA2,
                password = password,
                v2raySni = sni,
                v2rayEch = p["ech"] ?: "",
                v2rayAlpn = alpn,
                v2rayFp = fp,
                hysteriaObfs = obfs,
                hysteriaObfsPassword = obfsPassword,
                hysteriaObfsMinPacketSize = p["minPacketSize"]?.toIntOrNull() ?: 512,
                hysteriaObfsMaxPacketSize = p["maxPacketSize"]?.toIntOrNull() ?: 1200,
                hysteriaMport = mport,
                hysteriaPinSha256 = pinSha256,
                skipCertificateVerification = parseBool(p["insecure"]) || parseBool(p["allowInsecure"]) || parseBool(p["allow_insecure"])
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parse TUIC v5 link
     * Format: tuic://uuid:password@host:port?congestion_control=bbr&udp_relay_mode=native&alpn=h3&sni=...#name
     */
    private fun parseTuic(link: String): VpnProfile? {
        return try {
            val uri = parseLenientUri(link) ?: return null
            val userInfo = uri.rawUserInfo ?: return null
            val colonIdx = userInfo.indexOf(':')
            val uuid = percentDecode(if (colonIdx >= 0) userInfo.substring(0, colonIdx) else userInfo)
            val password = if (colonIdx >= 0) percentDecode(userInfo.substring(colonIdx + 1)) else ""
            if (uuid.isBlank()) return null

            val host = uri.host
            val port = uri.port ?: 443
            val name = uri.fragment?.takeIf { it.isNotBlank() } ?: "TUIC-$host"
            val p = uri.params

            VpnProfile(
                name = name,
                serverAddress = host,
                port = port,
                protocol = VpnProtocol.TUIC,
                v2rayUuid = uuid,
                password = password,
                v2raySni = p["sni"] ?: host,
                v2rayAlpn = p["alpn"]?.ifBlank { "h3" } ?: "h3",
                v2rayTls = "tls",
                tuicCongestionControl = p["congestion_control"]?.trim()?.ifEmpty { "bbr" } ?: "bbr",
                tuicUdpRelayMode = p["udp_relay_mode"]?.trim()?.ifEmpty { "native" } ?: "native",
                tuicZeroRttHandshake = parseBool(p["zero_rtt_handshake"]) || parseBool(p["reduce_rtt"]),
                tuicHeartbeat = p["heartbeat"]?.trim() ?: "",
                skipCertificateVerification = parseBool(p["allow_insecure"]) || parseBool(p["insecure"]) || parseBool(p["allowInsecure"])
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parse AnyTLS link
     * Format: anytls://password@host:port?sni=...&insecure=1&fp=chrome&alpn=...#name
     */
    private fun parseAnyTls(link: String): VpnProfile? {
        return try {
            val uri = parseLenientUri(link) ?: return null
            val password = uri.rawUserInfo?.let(::percentDecode)?.takeIf { it.isNotEmpty() } ?: return null
            val host = uri.host
            val port = uri.port ?: 443
            val name = uri.fragment?.takeIf { it.isNotBlank() } ?: "AnyTLS-$host"
            val p = uri.params

            VpnProfile(
                name = name,
                serverAddress = host,
                port = port,
                protocol = VpnProtocol.ANYTLS,
                password = password,
                v2rayUuid = password,
                v2raySni = p["sni"] ?: host,
                v2rayAlpn = p["alpn"] ?: "",
                v2rayFp = p["fp"] ?: "chrome",
                v2rayTls = "tls",
                anytlsIdleCheckInterval = p["idle_session_check_interval"] ?: "",
                anytlsIdleTimeout = p["idle_session_timeout"] ?: "",
                anytlsMinIdleSession = p["min_idle_session"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                skipCertificateVerification = parseBool(p["insecure"]) || parseBool(p["allowInsecure"]) || parseBool(p["allow_insecure"])
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parse WireGuard share link (wireguard:// or wg://)
     * Format: wireguard://privateKey@host:port?publickey=...&address=172.16.0.2/32&mtu=1280&reserved=1,2,3#name
     */
    private fun parseWireGuard(link: String): VpnProfile? {
        return try {
            val uri = parseLenientUri(link) ?: return null
            val privateKey = uri.rawUserInfo?.let(::percentDecode)?.trim().orEmpty()
            val p = uri.params
            val publicKey = (p["publickey"] ?: p["publicKey"] ?: p["pbk"] ?: "").trim()
            if (privateKey.isEmpty() || publicKey.isEmpty()) return null

            val host = uri.host
            val port = uri.port ?: 51820
            val name = uri.fragment?.takeIf { it.isNotBlank() } ?: "WireGuard-$host"
            val psk = (p["presharedkey"] ?: p["presharedKey"] ?: p["psk"] ?: "").trim()
            val addresses = normalizeWireGuardAddresses(listOfNotNull(p["address"] ?: p["ip"])).ifEmpty { "10.0.0.2/32" }
            val mtu = p["mtu"]?.toIntOrNull()?.takeIf { it in 1280..1500 } ?: 1408
            val reserved = parseWireGuardReserved(p["reserved"])
            val keepalive = (p["keepalive"] ?: p["persistent_keepalive"])?.toIntOrNull()?.takeIf { it > 0 } ?: 0

            VpnProfile(
                name = name,
                serverAddress = host,
                port = port,
                protocol = VpnProtocol.WIREGUARD,
                mtu = mtu,
                wgPrivateKey = privateKey,
                wgPublicKey = publicKey,
                wgPresharedKey = psk,
                wgAddress = addresses,
                wgReserved = reserved,
                wgKeepalive = keepalive,
                skipCertificateVerification = false
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parse standard WireGuard .conf INI file ([Interface] + [Peer])
     */
    fun parseWireGuardConf(raw: String, defaultName: String? = null): VpnProfile? {
        if (!Regex("(?im)^\\s*\\[Interface\\]").containsMatchIn(raw) ||
            !Regex("(?im)^\\s*\\[Peer\\]").containsMatchIn(raw)) {
            return null
        }
        var section = ""
        var privateKey = ""
        var publicKey = ""
        var presharedKey = ""
        val rawAddresses = mutableListOf<String>()
        var endpoint = ""
        var mtu = 1408
        var keepalive = 0
        var reserved = ""

        for (rawLine in raw.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("#") || trimmed.startsWith(";")) {
                val match = Regex("^[#;]\\s*reserved\\s*=\\s*(.+)$", RegexOption.IGNORE_CASE).matchEntire(trimmed)
                if (match != null && reserved.isEmpty()) {
                    reserved = parseWireGuardReserved(match.groupValues[1])
                }
                continue
            }
            val secMatch = Regex("^\\[([^\\]]+)]$").matchEntire(trimmed)
            if (secMatch != null) {
                section = secMatch.groupValues[1].trim().lowercase()
                continue
            }
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx <= 0) continue
            val key = trimmed.substring(0, eqIdx).trim().lowercase()
            val value = trimmed.substring(eqIdx + 1).trim()
            when (section) {
                "interface" -> when (key) {
                    "privatekey" -> privateKey = value
                    "address" -> rawAddresses.add(value)
                    "mtu" -> value.toIntOrNull()?.takeIf { it in 1280..1500 }?.let { mtu = it }
                    "reserved" -> reserved = parseWireGuardReserved(value)
                }
                "peer" -> when (key) {
                    "publickey" -> publicKey = value
                    "presharedkey" -> presharedKey = value
                    "endpoint" -> endpoint = value
                    "persistentkeepalive" -> value.toIntOrNull()?.takeIf { it > 0 }?.let { keepalive = it }
                    "reserved" -> reserved = parseWireGuardReserved(value)
                }
            }
        }

        val (host, port) = splitHostPort(endpoint, 51820) ?: return null
        if (privateKey.isBlank() || publicKey.isBlank() || port == null) return null
        val addressCsv = normalizeWireGuardAddresses(rawAddresses).ifEmpty { "10.0.0.2/32" }

        return VpnProfile(
            name = defaultName?.trim()?.ifEmpty { null } ?: "WireGuard-$host",
            serverAddress = host,
            port = port,
            protocol = VpnProtocol.WIREGUARD,
            mtu = mtu,
            wgPrivateKey = privateKey,
            wgPublicKey = publicKey,
            wgPresharedKey = presharedKey,
            wgAddress = addressCsv,
            wgReserved = reserved,
            wgKeepalive = keepalive,
            skipCertificateVerification = false
        )
    }

    /**
     * Parse sing-box JSON configuration (`outbounds` + sing-box 1.14 `endpoints`)
     */
    fun parseSingboxJson(raw: String): List<VpnProfile> {
        val trimmed = raw.trim()
        val outboundsArray: JSONArray?
        val endpointsArray: JSONArray?
        try {
            if (trimmed.startsWith("{")) {
                val doc = JSONObject(trimmed)
                endpointsArray = doc.optJSONArray("endpoints")
                outboundsArray = doc.optJSONArray("outbounds")
            } else if (trimmed.startsWith("[")) {
                endpointsArray = null
                outboundsArray = JSONArray(trimmed)
            } else return emptyList()
        } catch (_: Exception) {
            return emptyList()
        }

        val results = mutableListOf<VpnProfile>()

        fun convertWireGuard(item: JSONObject): VpnProfile? {
            val peers = item.optJSONArray("peers")
            val peer = if (peers != null && peers.length() > 0) peers.optJSONObject(0) ?: item else item
            val host = peer.optString("address").ifBlank { peer.optString("server").ifBlank { item.optString("server") } }.trim()
            val port = peer.optInt("port", peer.optInt("server_port", item.optInt("server_port", 51820)))
            val privKey = item.optString("private_key").trim()
            val pubKey = peer.optString("public_key").ifBlank { item.optString("peer_public_key") }.trim()
            if (host.isBlank() || privKey.isBlank() || pubKey.isBlank()) return null
            val psk = peer.optString("pre_shared_key").ifBlank { item.optString("pre_shared_key") }.trim()
            val addrList = mutableListOf<String>()
            val addrArr = item.optJSONArray("address") ?: item.optJSONArray("local_address")
            if (addrArr != null) {
                for (i in 0 until addrArr.length()) addrList.add(addrArr.optString(i))
            } else if (item.has("address")) {
                addrList.add(item.optString("address"))
            }
            val addressCsv = normalizeWireGuardAddresses(addrList).ifEmpty { "10.0.0.2/32" }
            val mtu = item.optInt("mtu", 1408).takeIf { it in 1280..1500 } ?: 1408
            val reserved = parseWireGuardReserved(peer.opt("reserved") ?: item.opt("reserved"))
            val keepalive = peer.optInt("persistent_keepalive_interval", 0).coerceAtLeast(0)
            val name = item.optString("tag").ifBlank { "WireGuard-$host" }
            return VpnProfile(
                name = name,
                serverAddress = host,
                port = port,
                protocol = VpnProtocol.WIREGUARD,
                mtu = mtu,
                wgPrivateKey = privKey,
                wgPublicKey = pubKey,
                wgPresharedKey = psk,
                wgAddress = addressCsv,
                wgReserved = reserved,
                wgKeepalive = keepalive,
                skipCertificateVerification = false
            )
        }

        if (endpointsArray != null) {
            for (i in 0 until endpointsArray.length()) {
                val ep = endpointsArray.optJSONObject(i) ?: continue
                if (ep.optString("type").equals("wireguard", ignoreCase = true)) {
                    convertWireGuard(ep)?.let(results::add)
                }
            }
        }

        if (outboundsArray != null) {
            for (i in 0 until outboundsArray.length()) {
                val ob = outboundsArray.optJSONObject(i) ?: continue
                val type = ob.optString("type").lowercase()
                if (type == "wireguard") {
                    convertWireGuard(ob)?.let(results::add)
                    continue
                }
                val address = ob.optString("server").trim()
                val port = ob.optInt("server_port", 443)
                if (address.isBlank() || port !in 1..65535) continue
                val name = ob.optString("tag").ifBlank { "$type-$address" }
                val tls = ob.optJSONObject("tls")
                val reality = tls?.optJSONObject("reality")?.takeIf { it.optBoolean("enabled", false) }
                val tlsEnabled = tls?.optBoolean("enabled", false) == true
                val sni = tls?.optString("server_name").orEmpty()
                val fp = tls?.optJSONObject("utls")?.optString("fingerprint").orEmpty().ifBlank { "chrome" }
                val alpnArr = tls?.optJSONArray("alpn")
                val alpn = if (alpnArr != null) {
                    (0 until alpnArr.length()).map { alpnArr.optString(it).trim() }.filter { it.isNotEmpty() }.joinToString(",")
                } else ""
                val insecure = tls?.optBoolean("insecure", false) == true
                val tr = ob.optJSONObject("transport")
                val trType = tr?.optString("type")?.lowercase()?.takeIf { it in setOf("ws", "grpc", "httpupgrade", "xhttp") } ?: "tcp"
                val trPath = tr?.optString("path").orEmpty()
                val trHeaders = tr?.optJSONObject("headers")
                val trHost = trHeaders?.optString("Host").orEmpty()
                    .ifBlank { trHeaders?.optString("host").orEmpty() }
                    .ifBlank { tr?.optString("host").orEmpty() }
                val grpcService = tr?.optString("service_name").orEmpty()

                when (type) {
                    "vless" -> {
                        val uuid = ob.optString("uuid")
                        if (uuid.isBlank()) continue
                        results.add(VpnProfile(
                            name = name, serverAddress = address, port = port, protocol = VpnProtocol.VLESS,
                            v2rayUuid = uuid, vlessEncryption = ob.optString("encryption", "none").ifBlank { "none" },
                            v2rayNetwork = trType, v2rayType = tr?.optString("mode", "none").orEmpty().ifBlank { "none" },
                            v2rayPath = if (trType == "grpc") grpcService else trPath, v2rayHost = trHost,
                            v2raySecurity = if (reality != null) "reality" else "none",
                            v2rayTls = if (tlsEnabled || reality != null) "tls" else "none",
                            v2raySni = sni, v2rayAlpn = alpn, v2rayFp = fp,
                            v2rayFlow = ob.optString("flow"),
                            v2rayPbk = reality?.optString("public_key").orEmpty(),
                            v2rayShortId = reality?.optString("short_id").orEmpty(),
                            skipCertificateVerification = insecure
                        ))
                    }
                    "vmess" -> {
                        val uuid = ob.optString("uuid")
                        if (uuid.isBlank()) continue
                        results.add(VpnProfile(
                            name = name, serverAddress = address, port = port, protocol = VpnProtocol.VMESS,
                            v2rayUuid = uuid, v2raySecurity = ob.optString("security", "auto"),
                            v2rayNetwork = trType, v2rayPath = if (trType == "grpc") grpcService else trPath,
                            v2rayHost = trHost, v2rayTls = if (tlsEnabled) "tls" else "none",
                            v2raySni = sni, v2rayAlpn = alpn, v2rayFp = fp, skipCertificateVerification = insecure
                        ))
                    }
                    "trojan" -> {
                        val pw = ob.optString("password")
                        if (pw.isBlank()) continue
                        results.add(VpnProfile(
                            name = name, serverAddress = address, port = port, protocol = VpnProtocol.TROJAN,
                            password = pw, v2rayUuid = pw, v2rayNetwork = trType,
                            v2rayPath = if (trType == "grpc") grpcService else trPath, v2rayHost = trHost,
                            v2raySecurity = if (reality != null) "reality" else "tls",
                            v2rayTls = "tls", v2raySni = sni.ifBlank { address }, v2rayAlpn = alpn, v2rayFp = fp,
                            v2rayPbk = reality?.optString("public_key").orEmpty(),
                            v2rayShortId = reality?.optString("short_id").orEmpty(),
                            skipCertificateVerification = insecure
                        ))
                    }
                    "shadowsocks" -> {
                        val method = ob.optString("method")
                        val pw = ob.optString("password")
                        if (method.isBlank() || pw.isBlank()) continue
                        results.add(VpnProfile(
                            name = name, serverAddress = address, port = port, protocol = VpnProtocol.SHADOWSOCKS,
                            username = method, password = pw, v2raySecurity = "none", v2rayNetwork = "tcp",
                            skipCertificateVerification = false
                        ))
                    }
                    "hysteria2" -> {
                        val pw = ob.optString("password")
                        if (pw.isBlank()) continue
                        val portsArr = ob.optJSONArray("server_ports")
                        val mport = if (portsArr != null) {
                            (0 until portsArr.length()).map { portsArr.optString(it).replace(':', '-') }.joinToString(",")
                        } else ""
                        val pinArr = tls?.optJSONArray("certificate_public_key_sha256")
                        val pin = if (pinArr != null && pinArr.length() > 0) pinArr.optString(0) else ""
                        val obfs = ob.optJSONObject("obfs")
                        results.add(VpnProfile(
                            name = name, serverAddress = address, port = port, protocol = VpnProtocol.HYSTERIA2,
                            password = pw, v2raySni = sni.ifBlank { address }, v2rayAlpn = alpn,
                            hysteriaObfs = obfs?.optString("type").orEmpty(),
                            hysteriaObfsPassword = obfs?.optString("password").orEmpty(),
                            hysteriaObfsMinPacketSize = obfs?.optInt("min_packet_size", 512) ?: 512,
                            hysteriaObfsMaxPacketSize = obfs?.optInt("max_packet_size", 1200) ?: 1200,
                            hysteriaMport = mport, hysteriaPinSha256 = pin,
                            skipCertificateVerification = insecure
                        ))
                    }
                    "tuic" -> {
                        val uuid = ob.optString("uuid")
                        if (uuid.isBlank()) continue
                        results.add(VpnProfile(
                            name = name, serverAddress = address, port = port, protocol = VpnProtocol.TUIC,
                            v2rayUuid = uuid, password = ob.optString("password"),
                            v2raySni = sni.ifBlank { address }, v2rayAlpn = alpn.ifBlank { "h3" }, v2rayTls = "tls",
                            tuicCongestionControl = ob.optString("congestion_control", "bbr"),
                            tuicUdpRelayMode = ob.optString("udp_relay_mode", "native"),
                            tuicZeroRttHandshake = ob.optBoolean("zero_rtt_handshake", false),
                            tuicHeartbeat = ob.optString("heartbeat"),
                            skipCertificateVerification = insecure
                        ))
                    }
                    "anytls" -> {
                        val pw = ob.optString("password")
                        if (pw.isBlank()) continue
                        results.add(VpnProfile(
                            name = name, serverAddress = address, port = port, protocol = VpnProtocol.ANYTLS,
                            password = pw, v2rayUuid = pw, v2raySni = sni.ifBlank { address },
                            v2rayAlpn = alpn, v2rayFp = fp, v2rayTls = "tls",
                            anytlsIdleCheckInterval = ob.optString("idle_session_check_interval"),
                            anytlsIdleTimeout = ob.optString("idle_session_timeout"),
                            anytlsMinIdleSession = ob.optInt("min_idle_session", 0),
                            skipCertificateVerification = insecure
                        ))
                    }
                }
            }
        }
        return results
    }

    // --- Zero-dependency Clash / Clash.Meta / Mihomo YAML `proxies:` parser ---

    private fun stripYamlComment(line: String): String {
        var quote: Char? = null
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (quote != null) {
                if (ch == '\\' && quote == '"') { i += 2; continue }
                if (ch == quote) quote = null
            } else if (ch == '"' || ch == '\'') {
                quote = ch
            } else if (ch == '#' && (i == 0 || line[i - 1].isWhitespace())) {
                return line.substring(0, i).trimEnd()
            }
            i++
        }
        return line.trimEnd()
    }

    private fun splitTopLevel(input: String, delimiter: Char): List<String> {
        val parts = mutableListOf<String>()
        var depthBrace = 0
        var depthBracket = 0
        var quote: Char? = null
        var start = 0
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (quote != null) {
                if (ch == '\\' && quote == '"') { i += 2; continue }
                if (ch == quote) quote = null
            } else when (ch) {
                '"', '\'' -> quote = ch
                '{' -> depthBrace++
                '}' -> depthBrace--
                '[' -> depthBracket++
                ']' -> depthBracket--
                delimiter -> if (depthBrace == 0 && depthBracket == 0) {
                    parts.add(input.substring(start, i).trim())
                    start = i + 1
                }
            }
            i++
        }
        val tail = input.substring(start).trim()
        if (tail.isNotEmpty()) parts.add(tail)
        return parts
    }

    private fun findKeyValueColon(line: String): Int {
        var quote: Char? = null
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (quote != null) {
                if (ch == '\\' && quote == '"') { i += 2; continue }
                if (ch == quote) quote = null
            } else if (ch == '"' || ch == '\'') {
                quote = ch
            } else if (ch == ':' && (i + 1 == line.length || line[i + 1].isWhitespace())) {
                return i
            }
            i++
        }
        return -1
    }

    private fun parseYamlKey(rawKey: String): String {
        val k = rawKey.trim()
        return if ((k.startsWith("\"") && k.endsWith("\"")) || (k.startsWith("'") && k.endsWith("'"))) {
            k.substring(1, k.length - 1)
        } else k
    }

    private fun parseYamlValue(rawVal: String): Any? {
        val v = rawVal.trim()
        if (v.isEmpty() || v == "~" || v == "null") return null
        if (v == "true") return true
        if (v == "false") return false
        if ((v.startsWith("\"") && v.endsWith("\"")) || (v.startsWith("'") && v.endsWith("'"))) {
            val inner = v.substring(1, v.length - 1)
            return if (v.startsWith("\"")) inner.replace("\\\"", "\"").replace("\\\\", "\\") else inner.replace("''", "'")
        }
        if (v.startsWith("{") && v.endsWith("}")) {
            val map = LinkedHashMap<String, Any?>()
            for (pair in splitTopLevel(v.substring(1, v.length - 1), ',')) {
                val colon = findKeyValueColon(pair)
                if (colon > 0) {
                    map[parseYamlKey(pair.substring(0, colon))] = parseYamlValue(pair.substring(colon + 1))
                }
            }
            return map
        }
        if (v.startsWith("[") && v.endsWith("]")) {
            val inner = v.substring(1, v.length - 1).trim()
            if (inner.isEmpty()) return emptyList<Any?>()
            return splitTopLevel(inner, ',').map { parseYamlValue(it) }
        }
        v.toIntOrNull()?.let { return it }
        return v
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseClashProxyMaps(raw: String): List<Map<String, Any?>> {
        val entries = mutableListOf<Map<String, Any?>>()
        var inProxies = false
        var proxiesIndent = -1
        var current: MutableMap<String, Any?>? = null
        var itemIndent = -1
        data class Frame(val indent: Int, val target: MutableMap<String, Any?>, val key: String? = null)
        val stack = ArrayDeque<Frame>()

        fun flush() {
            current?.let { entries.add(it) }
            current = null
            stack.clear()
        }

        for (rawLine in raw.lineSequence()) {
            val cleaned = stripYamlComment(rawLine)
            if (cleaned.isBlank()) continue
            val indent = cleaned.length - cleaned.trimStart().length
            val trimmed = cleaned.trim()

            if (!inProxies) {
                if (Regex("^proxies\\s*:\\s*$").matches(trimmed)) {
                    inProxies = true
                    proxiesIndent = indent
                }
                continue
            }

            if (indent <= proxiesIndent && !trimmed.startsWith("-")) break

            if (trimmed.startsWith("- ") || trimmed == "-") {
                if (current != null && itemIndent >= 0 && indent > itemIndent) {
                    while (stack.isNotEmpty() && stack.last().indent >= indent) stack.removeLast()
                    val parent = stack.lastOrNull()
                    if (parent?.key != null) {
                        val existing = parent.target[parent.key] as? MutableList<Any?>
                            ?: mutableListOf<Any?>().also { parent.target[parent.key] = it }
                        existing.add(parseYamlValue(trimmed.substring(1).trim()))
                    }
                    continue
                }
                flush()
                itemIndent = indent
                val afterDash = trimmed.substring(1).trim()
                if (afterDash.startsWith("{") && afterDash.endsWith("}")) {
                    (parseYamlValue(afterDash) as? Map<String, Any?>)?.let { entries.add(it) }
                    continue
                }
                current = LinkedHashMap()
                stack.addLast(Frame(indent, current!!))
                if (afterDash.isNotEmpty()) {
                    val colon = findKeyValueColon(afterDash)
                    if (colon > 0) {
                        val k = parseYamlKey(afterDash.substring(0, colon))
                        val rest = afterDash.substring(colon + 1).trim()
                        if (rest.isNotEmpty()) current!![k] = parseYamlValue(rest)
                        else {
                            current!![k] = LinkedHashMap<String, Any?>()
                            stack.addLast(Frame(indent + 2, current!!, k))
                        }
                    }
                }
                continue
            }

            val cur = current ?: continue
            while (stack.size > 1 && stack.last().indent >= indent) stack.removeLast()
            val top = stack.lastOrNull()
            val targetMap: MutableMap<String, Any?> = if (top?.key != null) {
                (top.target[top.key] as? MutableMap<String, Any?>)
                    ?: LinkedHashMap<String, Any?>().also { top.target[top.key] = it }
            } else cur

            val colon = findKeyValueColon(trimmed)
            if (colon > 0) {
                val k = parseYamlKey(trimmed.substring(0, colon))
                val rest = trimmed.substring(colon + 1).trim()
                if (rest.isNotEmpty()) targetMap[k] = parseYamlValue(rest)
                else {
                    targetMap[k] = LinkedHashMap<String, Any?>()
                    stack.addLast(Frame(indent, targetMap, k))
                }
            }
        }
        flush()
        return entries
    }

    /**
     * Parse Clash / Clash.Meta / Mihomo YAML subscription (`proxies:`)
     */
    @Suppress("UNCHECKED_CAST")
    fun parseClashYaml(raw: String): List<VpnProfile> {
        if (!Regex("(?m)^\\s*proxies\\s*:\\s*$").containsMatchIn(raw)) return emptyList()
        val proxies = parseClashProxyMaps(raw)
        val results = mutableListOf<VpnProfile>()

        fun str(m: Map<String, Any?>?, key: String): String = m?.get(key)?.toString()?.trim().orEmpty()
        fun boolVal(m: Map<String, Any?>?, key: String): Boolean = when (val v = m?.get(key)) {
            is Boolean -> v
            is String -> parseBool(v)
            else -> false
        }
        fun intVal(m: Map<String, Any?>?, key: String, fallback: Int): Int = when (val v = m?.get(key)) {
            is Number -> v.toInt()
            is String -> v.trim().toIntOrNull() ?: fallback
            else -> fallback
        }
        fun alpnStr(v: Any?): String = when (v) {
            is List<*> -> v.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }.joinToString(",")
            is String -> v.trim()
            else -> ""
        }

        for (p in proxies) {
            val type = str(p, "type").lowercase()
            val address = str(p, "server")
            val port = intVal(p, "port", 443)
            val name = str(p, "name").ifBlank { "$type-$address" }
            if (address.isBlank() || port !in 1..65535) continue

            val insecure = boolVal(p, "skip-cert-verify")
            val alpn = alpnStr(p["alpn"])
            val fp = str(p, "client-fingerprint").ifBlank { "chrome" }
            val rawNet = str(p, "network").lowercase().ifBlank { "tcp" }
            val net = when (rawNet) {
                "splithttp" -> "xhttp"
                "ws", "grpc", "httpupgrade", "xhttp" -> rawNet
                else -> "tcp"
            }
            val wsOpts = p["ws-opts"] as? Map<String, Any?>
            val wsHeaders = wsOpts?.get("headers") as? Map<String, Any?>
            val grpcOpts = p["grpc-opts"] as? Map<String, Any?>
            val realityOpts = p["reality-opts"] as? Map<String, Any?>
            val xhttpOpts = p["xhttp-opts"] as? Map<String, Any?>
            val path = str(wsOpts, "path").ifBlank { str(xhttpOpts, "path") }.ifBlank { str(grpcOpts, "grpc-service-name") }
            val host = str(wsHeaders, "Host").ifBlank { str(wsHeaders, "host") }.ifBlank { str(xhttpOpts, "host") }

            when (type) {
                "vless" -> {
                    val uuid = str(p, "uuid")
                    if (uuid.isBlank()) continue
                    val pbk = str(realityOpts, "public-key")
                    val tls = boolVal(p, "tls")
                    results.add(VpnProfile(
                        name = name, serverAddress = address, port = port, protocol = VpnProtocol.VLESS,
                        v2rayUuid = uuid, vlessEncryption = str(p, "encryption").ifBlank { "none" },
                        v2rayNetwork = net, v2rayType = str(xhttpOpts, "mode").ifBlank { "none" },
                        v2rayPath = path, v2rayHost = host,
                        v2raySecurity = if (pbk.isNotEmpty()) "reality" else "none",
                        v2rayTls = if (tls || pbk.isNotEmpty()) "tls" else "none",
                        v2raySni = str(p, "servername").ifBlank { str(p, "sni") },
                        v2rayAlpn = alpn, v2rayFp = fp, v2rayFlow = str(p, "flow"),
                        v2rayPbk = pbk, v2rayShortId = str(realityOpts, "short-id"),
                        skipCertificateVerification = insecure
                    ))
                }
                "vmess" -> {
                    val uuid = str(p, "uuid")
                    if (uuid.isBlank()) continue
                    results.add(VpnProfile(
                        name = name, serverAddress = address, port = port, protocol = VpnProtocol.VMESS,
                        v2rayUuid = uuid, v2raySecurity = str(p, "cipher").ifBlank { "auto" },
                        v2rayNetwork = net, v2rayPath = path, v2rayHost = host,
                        v2rayTls = if (boolVal(p, "tls")) "tls" else "none",
                        v2raySni = str(p, "servername").ifBlank { str(p, "sni") },
                        v2rayAlpn = alpn, v2rayFp = fp, skipCertificateVerification = insecure
                    ))
                }
                "trojan" -> {
                    val pw = str(p, "password")
                    if (pw.isBlank()) continue
                    val pbk = str(realityOpts, "public-key")
                    results.add(VpnProfile(
                        name = name, serverAddress = address, port = port, protocol = VpnProtocol.TROJAN,
                        password = pw, v2rayUuid = pw, v2rayNetwork = net, v2rayPath = path, v2rayHost = host,
                        v2raySecurity = if (pbk.isNotEmpty()) "reality" else "tls",
                        v2rayTls = "tls", v2raySni = str(p, "sni").ifBlank { str(p, "servername").ifBlank { address } },
                        v2rayAlpn = alpn, v2rayFp = fp, v2rayPbk = pbk, v2rayShortId = str(realityOpts, "short-id"),
                        skipCertificateVerification = insecure
                    ))
                }
                "ss" -> {
                    val cipher = str(p, "cipher")
                    val pw = str(p, "password")
                    if (cipher.isBlank() || pw.isBlank()) continue
                    results.add(VpnProfile(
                        name = name, serverAddress = address, port = port, protocol = VpnProtocol.SHADOWSOCKS,
                        username = cipher, password = pw, v2raySecurity = "none", v2rayNetwork = "tcp",
                        skipCertificateVerification = false
                    ))
                }
                "hysteria2" -> {
                    val pw = str(p, "password")
                    if (pw.isBlank()) continue
                    results.add(VpnProfile(
                        name = name, serverAddress = address, port = port, protocol = VpnProtocol.HYSTERIA2,
                        password = pw, v2raySni = str(p, "sni").ifBlank { address }, v2rayAlpn = alpn,
                        hysteriaObfs = str(p, "obfs"), hysteriaObfsPassword = str(p, "obfs-password"),
                        hysteriaMport = str(p, "ports"), hysteriaPinSha256 = str(p, "fingerprint"),
                        skipCertificateVerification = insecure
                    ))
                }
                "tuic" -> {
                    val uuid = str(p, "uuid")
                    if (uuid.isBlank()) continue
                    val hbMs = intVal(p, "heartbeat-interval", 0)
                    results.add(VpnProfile(
                        name = name, serverAddress = address, port = port, protocol = VpnProtocol.TUIC,
                        v2rayUuid = uuid, password = str(p, "password"),
                        v2raySni = str(p, "sni").ifBlank { address }, v2rayAlpn = alpn.ifBlank { "h3" }, v2rayTls = "tls",
                        tuicCongestionControl = str(p, "congestion-controller").ifBlank { "bbr" },
                        tuicUdpRelayMode = str(p, "udp-relay-mode").ifBlank { "native" },
                        tuicZeroRttHandshake = boolVal(p, "reduce-rtt"),
                        tuicHeartbeat = if (hbMs > 0) "${hbMs}ms" else "",
                        skipCertificateVerification = insecure
                    ))
                }
                "anytls" -> {
                    val pw = str(p, "password")
                    if (pw.isBlank()) continue
                    val checkSec = intVal(p, "idle-session-check-interval", 0)
                    val timeoutSec = intVal(p, "idle-session-timeout", 0)
                    results.add(VpnProfile(
                        name = name, serverAddress = address, port = port, protocol = VpnProtocol.ANYTLS,
                        password = pw, v2rayUuid = pw, v2raySni = str(p, "sni").ifBlank { address },
                        v2rayAlpn = alpn, v2rayFp = fp, v2rayTls = "tls",
                        anytlsIdleCheckInterval = if (checkSec > 0) "${checkSec}s" else "",
                        anytlsIdleTimeout = if (timeoutSec > 0) "${timeoutSec}s" else "",
                        anytlsMinIdleSession = intVal(p, "min-idle-session", 0),
                        skipCertificateVerification = insecure
                    ))
                }
                "wireguard" -> {
                    val priv = str(p, "private-key")
                    val pub = str(p, "public-key")
                    if (priv.isBlank() || pub.isBlank()) continue
                    val addrs = listOfNotNull(str(p, "ip").takeIf(String::isNotEmpty), str(p, "ipv6").takeIf(String::isNotEmpty))
                    val addressCsv = normalizeWireGuardAddresses(addrs).ifEmpty { "10.0.0.2/32" }
                    results.add(VpnProfile(
                        name = name, serverAddress = address, port = port, protocol = VpnProtocol.WIREGUARD,
                        mtu = intVal(p, "mtu", 1408).takeIf { it in 1280..1500 } ?: 1408,
                        wgPrivateKey = priv, wgPublicKey = pub, wgPresharedKey = str(p, "pre-shared-key"),
                        wgAddress = addressCsv, wgReserved = parseWireGuardReserved(p["reserved"]),
                        skipCertificateVerification = false
                    ))
                }
            }
        }
        return results
    }

    private fun parseDecodedPayload(text: String, defaultName: String? = null): List<VpnProfile> {
        val trimmed = text.trim().removePrefix("\uFEFF")
        if (trimmed.isEmpty()) return emptyList()

        // 1. WireGuard .conf INI
        if (Regex("(?im)^\\s*\\[Interface\\]").containsMatchIn(trimmed) &&
            Regex("(?im)^\\s*\\[Peer\\]").containsMatchIn(trimmed)) {
            return listOfNotNull(parseWireGuardConf(trimmed, defaultName))
        }

        // 2. sing-box JSON
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val sb = parseSingboxJson(trimmed)
            if (sb.isNotEmpty()) return sb
        }

        // 3. Clash / Mihomo YAML
        if (Regex("(?m)^\\s*proxies\\s*:\\s*$").containsMatchIn(trimmed)) {
            val clash = parseClashYaml(trimmed)
            if (clash.isNotEmpty()) return clash
        }

        // 4. Plain URI list
        val results = mutableListOf<VpnProfile>()
        for (rawLine in trimmed.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val lower = line.lowercase()
            if (SUPPORTED_SCHEMES.any { lower.startsWith(it) }) {
                parseLink(line)?.let(results::add)
            }
        }
        return results
    }

    /**
     * Universal payload parser supporting Plain/Base64 URIs, WireGuard .conf,
     * sing-box JSON (outbounds + endpoints), and Clash/Mihomo YAML (proxies:).
     */
    fun parseImportPayload(raw: String, defaultName: String? = null): List<VpnProfile> {
        val trimmed = raw.trim().removePrefix("\uFEFF")
        if (trimmed.isEmpty()) return emptyList()
        val direct = parseDecodedPayload(trimmed, defaultName)
        if (direct.isNotEmpty()) return direct
        val decoded = decodeBase64Text(trimmed) ?: return emptyList()
        return if (decoded != trimmed) parseDecodedPayload(decoded, defaultName) else emptyList()
    }

    /**
     * Download and parse a subscription URL
     * Returns a pair of VpnSubscription and list of parsed VpnProfiles.
     * This must be called from a background thread (Dispatchers.IO).
     */
    fun fetchSubscription(subscriptionUrl: String, subscriptionId: String, currentName: String? = null): Pair<VpnSubscription, List<VpnProfile>>? {
        return runCatching { fetchSubscriptionOrThrow(subscriptionUrl, subscriptionId, currentName) }.getOrNull()
    }

    fun fetchSubscriptionOrThrow(subscriptionUrl: String, subscriptionId: String, currentName: String? = null): Pair<VpnSubscription, List<VpnProfile>> {
        var conn: HttpsURLConnection? = null
        try {
            var url = validateSecureSubscriptionUrl(LinkImportInput.normalize(subscriptionUrl))
            var redirects = 0
            while (true) {
                val candidate = url.openConnection() as? HttpsURLConnection ?: throw SubscriptionImportException("Subscription links must use HTTPS")
                conn = candidate
                candidate.instanceFollowRedirects = false
                candidate.requestMethod = "GET"
                candidate.connectTimeout = 15000
                candidate.readTimeout = 15000
                candidate.setRequestProperty("User-Agent", "sing-box")

                val responseCode = candidate.responseCode
                if (responseCode in setOf(301, 302, 303, 307, 308)) {
                    val location = candidate.getHeaderField("Location") ?: throw SubscriptionImportException("The subscription server returned an invalid redirect")
                    if (redirects >= MAX_SUBSCRIPTION_REDIRECTS) throw SubscriptionImportException("The subscription server redirected too many times")
                    val redirectedUrl = resolveSecureSubscriptionRedirect(url, location)
                    candidate.disconnect()
                    conn = null
                    url = redirectedUrl
                    redirects++
                    continue
                }
                if (responseCode != HttpsURLConnection.HTTP_OK) throw SubscriptionImportException("Subscription server returned HTTP $responseCode")
                break
            }

            val response = conn ?: throw SubscriptionImportException("No response from subscription server")

            var upload = 0L
            var download = 0L
            var total = 0L
            var expire = 0L
            var name = currentName ?: url.host ?: "Subscription"

            for (key in response.headerFields.keys) {
                if (key == null) continue
                if (key.equals("subscription-userinfo", ignoreCase = true)) {
                    val value = response.getHeaderField(key) ?: continue
                    val parts = value.split(";")
                    for (part in parts) {
                        val kv = part.trim().split("=")
                        if (kv.size == 2) {
                            val k = kv[0].trim().lowercase()
                            val v = kv[1].trim().toLongOrNull() ?: 0L
                            when (k) {
                                "upload" -> upload = v
                                "download" -> download = v
                                "total" -> total = v
                                "expire" -> expire = v
                            }
                        }
                    }
                } else if (key.equals("profile-title", ignoreCase = true)) {
                    if (currentName == null) {
                        val value = response.getHeaderField(key) ?: continue
                        if (value.startsWith("base64:")) {
                            decodeBase64Text(value.removePrefix("base64:"))?.let { name = it }
                        } else {
                            name = value
                        }
                    }
                }
            }

            val content = response.inputStream.use { input ->
                val buffer = ByteArray(8192)
                val bytes = ByteArrayOutputStream()
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (bytes.size() + read > 4 * 1024 * 1024) throw SubscriptionImportException("Subscription is too large (maximum 4 MB)")
                    bytes.write(buffer, 0, read)
                }
                bytes.toString(StandardCharsets.UTF_8.name()).trim().removePrefix("\uFEFF")
            }

            val profiles = parseImportPayload(content).map { it.copy(subscriptionId = subscriptionId) }

            if (profiles.isEmpty()) throw SubscriptionImportException(
                if (content.startsWith("<")) "The server returned a web page instead of VPN configurations"
                else "No supported VPN configurations were found in this subscription")

            val subscription = VpnSubscription(
                id = subscriptionId,
                name = name,
                url = LinkImportInput.normalize(subscriptionUrl),
                upload = upload,
                download = download,
                total = total,
                expire = expire,
                lastUpdated = System.currentTimeMillis()
            )

            return Pair(subscription, profiles)
        } catch (e: SubscriptionImportException) {
            throw e
        } catch (_: java.net.UnknownHostException) {
            throw SubscriptionImportException("Could not resolve the subscription server. Check your Internet connection and DNS")
        } catch (_: java.net.SocketTimeoutException) {
            throw SubscriptionImportException("Subscription download timed out. Check your connection and try again")
        } catch (_: javax.net.ssl.SSLException) {
            throw SubscriptionImportException("Could not establish a secure connection to the subscription server")
        } catch (_: IllegalArgumentException) {
            throw SubscriptionImportException("Enter a valid HTTPS subscription URL")
        } catch (_: Exception) {
            throw SubscriptionImportException("Could not download the subscription. Check your connection and try again")
        } finally {
            conn?.disconnect()
        }
    }
}
