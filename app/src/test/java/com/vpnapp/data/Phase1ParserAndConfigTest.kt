package com.vpnapp.data

import com.vpnapp.vpn.singbox.SingBoxConfigGenerator
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class Phase1ParserAndConfigTest {

    @Test fun parsesHy2MportPinTuicAnyTlsWireGuardUrisAndGeneratesSingBoxSchemas() {
        val hy2 = V2RayLinkParser.parseLink(
            "hy2://user:pass@hy.example.com:443?mport=2000-3000&sni=hy.example.com&obfs=salamander&obfs-password=obfs1&pinSHA256=sha256%2F47DEQpj8HBSa%2B%2FTImW%2B5JCeuQeRkm5NMpJWZG3hSuFU%3D&insecure=1#HY2-DE"
        )!!
        assertEquals(VpnProtocol.HYSTERIA2, hy2.protocol)
        assertEquals("user:pass", hy2.password)
        assertEquals("2000-3000", hy2.hysteriaMport)
        assertEquals("sha256/47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU=", hy2.hysteriaPinSha256)
        val hy2Out = SingBoxConfigGenerator.buildOutbounds(hy2).getJSONObject(0)
        assertEquals("hysteria2", hy2Out.getString("type"))
        assertEquals("2000:3000", hy2Out.getJSONArray("server_ports").getString(0))
        assertEquals("30s", hy2Out.getString("hop_interval"))
        assertEquals(
            "47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU=",
            hy2Out.getJSONObject("tls").getJSONArray("certificate_public_key_sha256").getString(0)
        )

        val tuic = V2RayLinkParser.parseLink(
            "tuic://00000000-0000-4000-8000-000000000010:tuicpw@tuic.example.com:8443?congestion_control=bbr&udp_relay_mode=native&alpn=h3&sni=tuic.example.com&zero_rtt_handshake=1&heartbeat=10s&allow_insecure=1#TUIC-NL"
        )!!
        assertEquals(VpnProtocol.TUIC, tuic.protocol)
        assertEquals("tuicpw", tuic.password)
        assertTrue(tuic.tuicZeroRttHandshake)
        val tuicOut = SingBoxConfigGenerator.buildOutbounds(tuic).getJSONObject(0)
        assertEquals("tuic", tuicOut.getString("type"))
        assertEquals("bbr", tuicOut.getString("congestion_control"))
        assertEquals("h3", tuicOut.getJSONObject("tls").getJSONArray("alpn").getString(0))
        assertFalse(tuicOut.getJSONObject("tls").has("utls"))

        val anytls = V2RayLinkParser.parseLink(
            "anytls://anypw@any.example.com:443?sni=any.example.com&fp=chrome&idle_session_check_interval=30s&idle_session_timeout=45s&min_idle_session=2#AnyTLS-FR"
        )!!
        assertEquals(VpnProtocol.ANYTLS, anytls.protocol)
        assertEquals(2, anytls.anytlsMinIdleSession)
        val anyOut = SingBoxConfigGenerator.buildOutbounds(anytls).getJSONObject(0)
        assertEquals("anytls", anyOut.getString("type"))
        assertEquals("45s", anyOut.getString("idle_session_timeout"))
        assertEquals("chrome", anyOut.getJSONObject("tls").getJSONObject("utls").getString("fingerprint"))

        val wg = V2RayLinkParser.parseLink(
            "wg://gA8Q2sL9zT4nV7bC1xE6rM0wK5jH3pF8yD2uN4vB9mQ=@162.159.192.1:2408?publickey=bF3kM9pW2xL7vN4qT8rH1cJ5yD6sA0eG3uZ8wB2nK4Y=&address=172.16.0.2/32,2606:4700::2/128&mtu=1280&reserved=12,34,56&keepalive=25#WARP-1"
        )!!
        assertEquals(VpnProtocol.WIREGUARD, wg.protocol)
        assertEquals("12,34,56", wg.wgReserved)
        assertEquals(1280, wg.mtu)
        val wgEp = SingBoxConfigGenerator.buildWireGuardEndpoint(wg, preferIpv6 = false)
        assertEquals("wireguard", wgEp.getString("type"))
        assertFalse(wgEp.getBoolean("system"))
        assertEquals(1, wgEp.getJSONArray("address").length()) // IPv6 filtered when preferIpv6=false
        val peer = wgEp.getJSONArray("peers").getJSONObject(0)
        assertEquals("162.159.192.1", peer.getString("address"))
        assertEquals(2408, peer.getInt("port"))
        assertEquals(12, peer.getJSONArray("reserved").getInt(0))
    }

    @Test fun parsesWireGuardConfSingBoxJsonClashYamlAndBase64Payloads() {
        val wgConf = """
            [Interface]
            PrivateKey = gA8Q2sL9zT4nV7bC1xE6rM0wK5jH3pF8yD2uN4vB9mQ=
            Address = 172.16.0.2/32, 2606:4700:110::2/128
            MTU = 1280
            # reserved = 10, 20, 30
            [Peer]
            PublicKey = bF3kM9pW2xL7vN4qT8rH1cJ5yD6sA0eG3uZ8wB2nK4Y=
            Endpoint = 162.159.192.1:2408
            PersistentKeepalive = 25
        """.trimIndent()
        val parsedConf = V2RayLinkParser.parseImportPayload(wgConf, "MyWARP")
        assertEquals(1, parsedConf.size)
        assertEquals(VpnProtocol.WIREGUARD, parsedConf[0].protocol)
        assertEquals("10,20,30", parsedConf[0].wgReserved)

        val sbJson = JSONObject().apply {
            put("endpoints", org.json.JSONArray().put(JSONObject().apply {
                put("type", "wireguard"); put("tag", "WG-SB"); put("private_key", "privK=")
                put("address", org.json.JSONArray().put("172.16.0.2/32"))
                put("peers", org.json.JSONArray().put(JSONObject().apply {
                    put("address", "162.159.192.1"); put("port", 2408); put("public_key", "pubK=")
                    put("reserved", org.json.JSONArray().put(1).put(2).put(3))
                }))
            }))
            put("outbounds", org.json.JSONArray().apply {
                put(JSONObject().put("type", "direct").put("tag", "direct"))
                put(JSONObject().apply {
                    put("type", "tuic"); put("tag", "TUIC-SB"); put("server", "192.0.2.20"); put("server_port", 8443)
                    put("uuid", "u1"); put("password", "p1")
                    put("tls", JSONObject().put("enabled", true).put("server_name", "t.example.com"))
                })
                put(JSONObject().apply {
                    put("type", "anytls"); put("tag", "ANY-SB"); put("server", "192.0.2.21"); put("server_port", 443)
                    put("password", "ap"); put("tls", JSONObject().put("enabled", true).put("server_name", "a.example.com"))
                })
            })
        }.toString()
        val sbProfiles = V2RayLinkParser.parseImportPayload(sbJson)
        assertEquals(listOf("WIREGUARD:WG-SB", "TUIC:TUIC-SB", "ANYTLS:ANY-SB"), sbProfiles.map { "${it.protocol.name}:${it.name}" })

        val clashYaml = """
            proxies:
              - { name: "Flow-VLESS", type: vless, server: 192.0.2.30, port: 443, uuid: "00000000-0000-4000-8000-000000000099", tls: true, servername: v.example.com, network: ws, ws-opts: { path: /ws, headers: { Host: v.example.com } } }
              - name: "Block-HY2"
                type: hysteria2
                server: 192.0.2.31
                port: 443
                ports: 2000-3000
                password: secret
                sni: hy.example.com
                skip-cert-verify: true
              - name: "Block-WG"
                type: wireguard
                server: 162.159.192.1
                port: 2408
                ip: 172.16.0.2
                private-key: privK=
                public-key: pubK=
                reserved: [7, 8, 9]
            proxy-groups:
              - name: Auto
                type: url-test
        """.trimIndent()
        val clashProfiles = V2RayLinkParser.parseImportPayload(clashYaml)
        assertEquals(listOf("VLESS:Flow-VLESS", "HYSTERIA2:Block-HY2", "WIREGUARD:Block-WG"), clashProfiles.map { "${it.protocol.name}:${it.name}" })
        assertEquals("2000-3000", clashProfiles[1].hysteriaMport)
        assertEquals("7,8,9", clashProfiles[2].wgReserved)

        val b64Sub = Base64.getEncoder().encodeToString(
            "tuic://u1:p1@192.0.2.1:8443#T1\nanytls://ap@192.0.2.2:443#A1".toByteArray(Charsets.UTF_8)
        )
        assertEquals(2, V2RayLinkParser.parseImportPayload(b64Sub).size)
    }

    @Test fun buildsSingBoxUrltestFailoverGroupAcrossMixedProtocolsIncludingWireGuard() {
        val vless = V2RayLinkParser.parseLink("vless://00000000-0000-4000-8000-000000000050@192.0.2.50:443?security=tls&sni=a.example.com#N1")!!
        val tuic = V2RayLinkParser.parseLink("tuic://00000000-0000-4000-8000-000000000051:pw@192.0.2.51:8443?sni=b.example.com#N2")!!
        val wg = V2RayLinkParser.parseLink("wg://gA8Q2sL9zT4nV7bC1xE6rM0wK5jH3pF8yD2uN4vB9mQ=@192.0.2.52:2408?publickey=bF3kM9pW2xL7vN4qT8rH1cJ5yD6sA0eG3uZ8wB2nK4Y=&address=172.16.0.2/32#N3")!!

        val pair = SingBoxConfigGenerator.buildFailoverGroup(listOf(vless, tuic, wg), preferIpv6 = false)
        assertNotNull(pair)
        val (outs, eps) = pair!!
        assertEquals(1, eps.length())
        assertEquals("node-2", eps.getJSONObject(0).getString("tag"))
        val urltest = (0 until outs.length()).map { outs.getJSONObject(it) }
            .first { it.getString("type") == "urltest" && it.getString("tag") == "proxy" }
        assertEquals(3, urltest.getJSONArray("outbounds").length())
        assertEquals("node-0", urltest.getJSONArray("outbounds").getString(0))
        assertEquals("node-2", urltest.getJSONArray("outbounds").getString(2))
        assertFalse(urltest.getBoolean("interrupt_exist_connections"))
    }

    @Test fun appliesSingBoxTlsFragmentAndProxyChainingDetour() {
        val entry = V2RayLinkParser.parseLink("vless://00000000-0000-4000-8000-000000000060@192.0.2.60:443?security=tls&sni=entry.example.com#Entry")!!
            .copy(tlsFragment = true, tlsRecordFragment = true)
        val warpExit = V2RayLinkParser.parseLink("wg://gA8Q2sL9zT4nV7bC1xE6rM0wK5jH3pF8yD2uN4vB9mQ=@162.159.192.1:2408?publickey=bF3kM9pW2xL7vN4qT8rH1cJ5yD6sA0eG3uZ8wB2nK4Y=&address=172.16.0.2/32#WARP")!!
        val cfg = JSONObject().apply {
            put("endpoints", org.json.JSONArray().put(SingBoxConfigGenerator.buildWireGuardEndpoint(warpExit, false)))
            put("outbounds", org.json.JSONArray().put(JSONObject().put("type", "direct").put("tag", "direct")))
        }
        SingBoxConfigGenerator.applyProxyChaining(cfg, entry, false)
        assertEquals("chain-entry", cfg.getJSONArray("endpoints").getJSONObject(0).getString("detour"))
        val chainOut = (0 until cfg.getJSONArray("outbounds").length())
            .map { cfg.getJSONArray("outbounds").getJSONObject(it) }
            .first { it.getString("tag") == "chain-entry" }
        assertTrue(chainOut.getJSONObject("tls").getBoolean("fragment"))
        assertEquals("500ms", chainOut.getJSONObject("tls").getString("fragment_fallback_delay"))
        assertTrue(chainOut.getJSONObject("tls").getBoolean("record_fragment"))
    }

    @Test fun parsesIkev2LinksAndValidatesCustomBypassRules() {
        val eap = V2RayLinkParser.parseLink("ikev2://alice:s3cr3t@vpn.example.com:500?auth=eap&remoteId=gw.example.com#Office%20IKEv2")!!
        assertEquals(VpnProtocol.IKEV2, eap.protocol)
        assertEquals("alice", eap.username)
        assertEquals("s3cr3t", eap.password)
        assertEquals("eap", eap.ikev2AuthType)
        assertEquals("gw.example.com", eap.ikev2RemoteId)
        assertNull(TunnelEncryptionPolicy.blockingReason(eap))

        val psk = V2RayLinkParser.parseLink("ikev2://shared-key@198.51.100.10?auth=psk#PSK%20GW")!!
        assertEquals(VpnProtocol.IKEV2, psk.protocol)
        assertEquals("psk", psk.ikev2AuthType)
        assertEquals("shared-key", psk.password)
        assertNull(com.vpnapp.vpn.ikev2.Ikev2Engine.validateProfile(psk))

        val missingCreds = VpnProfile(name = "Bad", serverAddress = "vpn.example.com", protocol = VpnProtocol.IKEV2)
        assertNotNull(com.vpnapp.vpn.ikev2.Ikev2Engine.validateProfile(missingCreds))

        val domains = com.vpnapp.vpn.TunnelPreferences.parseBypassDomains("https://Soft98.ir/path\n*.internal.local, soft98.ir")
        assertEquals(listOf("soft98.ir", "internal.local"), domains)
        val ips = com.vpnapp.vpn.TunnelPreferences.parseBypassIps("1.1.1.1\n10.50.0.0/16\n2001:db8::1")
        assertEquals(listOf("1.1.1.1/32", "10.50.0.0/16", "2001:db8::1/128"), ips)

        val dnsRules = com.vpnapp.vpn.singbox.BypassRouting.customDnsRules(domains)
        assertEquals(2, dnsRules.length())
        assertEquals("direct-dns", dnsRules.getJSONObject(0).getString("server"))
        val domRouteRules = com.vpnapp.vpn.singbox.BypassRouting.customDomainRouteRules(domains)
        assertEquals(2, domRouteRules.length())
        assertEquals("direct", domRouteRules.getJSONObject(0).getString("outbound"))
        val ipRouteRules = com.vpnapp.vpn.singbox.BypassRouting.customIpRouteRules(ips)
        assertEquals(1, ipRouteRules.length())
        assertEquals("10.50.0.0/16", ipRouteRules.getJSONObject(0).getJSONArray("ip_cidr").getString(1))
    }
}
