package com.vpnapp.vpn.xray

import com.vpnapp.data.VpnProfile
import com.vpnapp.data.VpnProtocol
import com.vpnapp.vpn.VpnPrivateRouteExcluder
import com.vpnapp.vpn.singbox.ProbeEndpoint
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class XrayConfigGeneratorTest {

    private fun baseVlessXhttp() = VpnProfile(
        name = "DE XHTTP",
        serverAddress = "edge.example.com",
        port = 443,
        protocol = VpnProtocol.VLESS,
        v2rayUuid = "11111111-2222-3333-4444-555555555555",
        v2rayNetwork = "xhttp",
        v2rayType = "stream-up",
        v2rayPath = "/xhttp",
        v2rayHost = "edge.example.com",
        v2raySni = "edge.example.com",
        v2rayTls = "tls",
        v2raySecurity = "tls",
        v2rayFp = "chrome",
        skipCertificateVerification = false,
        v2rayXhttpExtra = """{"scMaxEachPostBytes":1000000,"noGRPCHeader":true}"""
    )

    @Test
    fun coreEngineAutoSelectsXrayForCleanXhttpAndSingBoxOtherwise() {
        val xhttp = baseVlessXhttp()
        assertEquals(ActiveCoreEngine.XRAY, VpnCoreEngine.resolve(xhttp, VpnCoreMode.AUTO))
        assertEquals(ActiveCoreEngine.SINGBOX, VpnCoreEngine.resolve(xhttp, VpnCoreMode.SINGBOX))
        assertEquals(ActiveCoreEngine.XRAY, VpnCoreEngine.resolve(xhttp, VpnCoreMode.XRAY))

        // Insecure TLS or ECH falls back to sing-box in Auto mode
        assertEquals(
            ActiveCoreEngine.SINGBOX,
            VpnCoreEngine.resolve(xhttp.copy(skipCertificateVerification = true), VpnCoreMode.AUTO)
        )
        assertEquals(
            ActiveCoreEngine.SINGBOX,
            VpnCoreEngine.resolve(xhttp.copy(v2rayEch = "ech.example.com"), VpnCoreMode.AUTO)
        )

        val ws = xhttp.copy(v2rayNetwork = "ws")
        assertEquals(ActiveCoreEngine.SINGBOX, VpnCoreEngine.resolve(ws, VpnCoreMode.AUTO))
        assertEquals(ActiveCoreEngine.XRAY, VpnCoreEngine.resolve(ws, VpnCoreMode.XRAY))

        // Hysteria2 & OpenConnect always use sing-box
        val hy2 = xhttp.copy(protocol = VpnProtocol.HYSTERIA2, password = "secret")
        assertEquals(ActiveCoreEngine.SINGBOX, VpnCoreEngine.resolve(hy2, VpnCoreMode.XRAY))
        val oc = xhttp.copy(protocol = VpnProtocol.OPENCONNECT, username = "u", password = "p")
        assertEquals(ActiveCoreEngine.SINGBOX, VpnCoreEngine.resolve(oc, VpnCoreMode.XRAY))
    }

    @Test
    fun generatesValidVlessXhttpWithExtraAndNeverEmitsRemovedAllowInsecure() {
        val profile = baseVlessXhttp().copy(skipCertificateVerification = true)
        val raw = XrayConfigGenerator.generate(
            profile = profile,
            socksPort = 18080,
            httpPort = 18081,
            resolvedServerAddress = "104.21.58.52"
        )
        val json = JSONObject(raw)
        assertEquals(2, json.getJSONArray("inbounds").length())
        val proxy = json.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("vless", proxy.getString("protocol"))
        val settings = proxy.getJSONObject("settings")
        assertFalse("Xray v26.12+ removed VLESS settings.vnext", settings.has("vnext"))
        assertEquals("104.21.58.52", settings.getString("address"))
        assertEquals(443, settings.getInt("port"))
        assertEquals("11111111-2222-3333-4444-555555555555", settings.getString("id"))
        assertEquals("none", settings.getString("encryption"))

        val stream = proxy.getJSONObject("streamSettings")
        assertEquals("xhttp", stream.getString("network"))
        assertEquals("tls", stream.getString("security"))
        val tls = stream.getJSONObject("tlsSettings")
        assertEquals("edge.example.com", tls.getString("serverName"))
        assertFalse("Xray v26+ rejects allowInsecure", tls.has("allowInsecure"))
        assertEquals("chrome", tls.getString("fingerprint"))

        val xhttp = stream.getJSONObject("xhttpSettings")
        assertEquals("/xhttp", xhttp.getString("path"))
        assertEquals("stream-up", xhttp.getString("mode"))
        assertEquals(1000000, xhttp.getJSONObject("extra").getInt("scMaxEachPostBytes"))
    }

    @Test
    fun generatesValidRealityAndShadowsocksAndTrojanConfigs() {
        val reality = baseVlessXhttp().copy(
            v2rayNetwork = "tcp",
            v2raySecurity = "reality",
            v2rayTls = "tls",
            v2rayFlow = "xtls-rprx-vision",
            v2rayPbk = "testPublicKey123",
            v2rayShortId = "abcd",
            v2rayFp = "invalid_fp"
        )
        val realityJson = JSONObject(XrayConfigGenerator.generate(reality, socksPort = 19000))
        val rStream = realityJson.getJSONArray("outbounds").getJSONObject(0).getJSONObject("streamSettings")
        assertEquals("raw", rStream.getString("network"))
        assertEquals("reality", rStream.getString("security"))
        assertEquals("chrome", rStream.getJSONObject("realitySettings").getString("fingerprint"))
        assertEquals("testPublicKey123", rStream.getJSONObject("realitySettings").getString("publicKey"))

        val ss = VpnProfile(
            name = "SS",
            serverAddress = "1.2.3.4",
            port = 8388,
            protocol = VpnProtocol.SHADOWSOCKS,
            username = "aes-256-gcm",
            password = "pass"
        )
        val ssJson = JSONObject(XrayConfigGenerator.generate(ss, socksPort = 19001))
        val ssOut = ssJson.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("shadowsocks", ssOut.getString("protocol"))
        val ssSettings = ssOut.getJSONObject("settings")
        assertFalse("Xray v26.12+ uses flat Shadowsocks settings", ssSettings.has("servers"))
        assertEquals("1.2.3.4", ssSettings.getString("address"))
        assertEquals(8388, ssSettings.getInt("port"))
        assertEquals("aes-256-gcm", ssSettings.getString("method"))
        assertEquals("pass", ssSettings.getString("password"))

        val vmess = VpnProfile(
            name = "VMess",
            serverAddress = "1.2.3.5",
            port = 443,
            protocol = VpnProtocol.VMESS,
            v2rayUuid = "11111111-2222-3333-4444-555555555555",
            v2rayNetwork = "ws",
            v2rayTls = "tls",
            v2raySecurity = "auto"
        )
        val vmessOut = JSONObject(XrayConfigGenerator.generate(vmess, socksPort = 19002))
            .getJSONArray("outbounds").getJSONObject(0)
        val vmessSettings = vmessOut.getJSONObject("settings")
        assertFalse("Xray v26.12+ removed VMess settings.vnext", vmessSettings.has("vnext"))
        assertEquals("1.2.3.5", vmessSettings.getString("address"))
        assertEquals("11111111-2222-3333-4444-555555555555", vmessSettings.getString("id"))

        val trojan = VpnProfile(
            name = "Trojan",
            serverAddress = "1.2.3.6",
            port = 443,
            protocol = VpnProtocol.TROJAN,
            password = "secret"
        )
        val trojanOut = JSONObject(XrayConfigGenerator.generate(trojan, socksPort = 19003))
            .getJSONArray("outbounds").getJSONObject(0)
        val trojanSettings = trojanOut.getJSONObject("settings")
        assertFalse("Xray v26.12+ uses flat Trojan settings", trojanSettings.has("servers"))
        assertEquals("1.2.3.6", trojanSettings.getString("address"))
        assertEquals("secret", trojanSettings.getString("password"))

        val wg = VpnProfile(
            name = "WARP",
            serverAddress = "162.159.192.1",
            port = 2408,
            protocol = VpnProtocol.WIREGUARD,
            mtu = 1280,
            wgPrivateKey = "gA8Q2sL9zT4nV7bC1xE6rM0wK5jH3pF8yD2uN4vB9mQ=",
            wgPublicKey = "bF3kM9pW2xL7vN4qT8rH1cJ5yD6sA0eG3uZ8wB2nK4Y=",
            wgAddress = "172.16.0.2/32,2606:4700:110::2/128",
            wgReserved = "12,34,56",
            wgKeepalive = 25
        )
        assertEquals(ActiveCoreEngine.SINGBOX, VpnCoreEngine.resolve(wg, VpnCoreMode.AUTO))
        assertEquals(ActiveCoreEngine.XRAY, VpnCoreEngine.resolve(wg, VpnCoreMode.XRAY))
        val wgOut = JSONObject(XrayConfigGenerator.generate(wg, socksPort = 19004))
            .getJSONArray("outbounds").getJSONObject(0)
        assertEquals("wireguard", wgOut.getString("protocol"))
        val wgSettings = wgOut.getJSONObject("settings")
        assertTrue(wgSettings.getBoolean("noKernelTun"))
        assertEquals(1280, wgSettings.getInt("mtu"))
        assertEquals(3, wgSettings.getJSONArray("reserved").length())
        assertEquals("162.159.192.1:2408", wgSettings.getJSONArray("peers").getJSONObject(0).getString("endpoint"))

        // Phase 3: Xray finalmask.tcp fragment + dialerProxy chaining
        val entry = baseVlessXhttp().copy(id = "entry-id", serverAddress = "192.0.2.70")
        val exit = baseVlessXhttp().copy(
            id = "exit-id",
            serverAddress = "192.0.2.71",
            tlsFragment = true,
            tlsFragmentPackets = "tlshello",
            tlsFragmentLength = "10-50",
            tlsFragmentInterval = "10-20"
        )
        val chainJson = JSONObject(XrayConfigGenerator.generate(exit, socksPort = 19005, chainEntryProfile = entry))
        val outs = chainJson.getJSONArray("outbounds")
        val proxyOut = outs.getJSONObject(0)
        val chainOut = outs.getJSONObject(1)
        assertEquals("chain-entry", proxyOut.getJSONObject("streamSettings").getJSONObject("sockopt").getString("dialerProxy"))
        assertFalse("Inner hop must not duplicate finalmask fragment", proxyOut.getJSONObject("streamSettings").has("finalmask"))
        assertEquals("chain-entry", chainOut.getString("tag"))
        val tcpMasks = chainOut.getJSONObject("streamSettings").getJSONObject("finalmask").getJSONArray("tcp")
        assertEquals("fragment", tcpMasks.getJSONObject(0).getString("type"))
        assertEquals("tlshello", tcpMasks.getJSONObject(0).getJSONObject("settings").getString("packets"))
    }

    @Test
    fun probeEndpointParsesIpv4Ipv6AndDomainProperly() {
        val v4 = ProbeEndpoint.parseNumericAddress("192.168.43.1")
        assertNotNull(v4)
        assertEquals(4, v4!!.size)
        assertEquals(192.toByte(), v4[0])

        val v6 = ProbeEndpoint.parseNumericAddress("2606:4700:4700::1111")
        assertNotNull(v6)
        assertEquals(16, v6!!.size)

        assertNull(ProbeEndpoint.parseNumericAddress("www.google.com"))
        assertNull(ProbeEndpoint.parseNumericAddress("999.1.1.1"))
    }

    @Test
    fun privateIpv6ExcludesCoverLoopbackUlaAndLinkLocal() {
        val prefixes = VpnPrivateRouteExcluder.PRIVATE_IPV6_EXCLUDES
        assertTrue(prefixes.contains("::1" to 128))
        assertTrue(prefixes.contains("fc00::" to 7))
        assertTrue(prefixes.contains("fe80::" to 10))
    }
}
