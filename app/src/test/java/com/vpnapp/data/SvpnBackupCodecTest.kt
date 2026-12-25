package com.vpnapp.data

import org.junit.Assert.*
import org.junit.Test

class SvpnBackupCodecTest {
    @Test fun roundTripsEncryptedSvpnBackupAndRejectsWrongPassword() {
        val vlessUri = "vless://00000000-0000-4000-8000-000000000010@192.0.2.10:443?type=ws&security=tls&sni=a.example.com#DE%20VLESS"
        val ikev2Uri = "ikev2://alice:s3cr3t@vpn.example.com:500?auth=eap&remoteId=gw.example.com#Office%20IKEv2"
        val p1 = V2RayLinkParser.parseLink(vlessUri)!!
        val p2 = V2RayLinkParser.parseLink(ikev2Uri)!!
        val subs = listOf(VpnSubscription(name = "MainSub", url = "https://example.com/sub"))

        val encrypted = SvpnBackupCodec.encrypt(
            profiles = listOf(p1, p2),
            subscriptions = subs,
            password = "MySecretPassword!",
            iterations = 10_000,
            uriExporter = { p -> if (p.protocol == VpnProtocol.IKEV2) ikev2Uri else vlessUri }
        )

        val env = org.json.JSONObject(encrypted)
        assertEquals("svpn-v1", env.getString("format"))
        assertEquals("PBKDF2-SHA256", env.getString("kdf"))
        assertEquals("AES-256-GCM", env.getString("cipher"))

        val restored = SvpnBackupCodec.decrypt(encrypted, "MySecretPassword!")
        assertEquals(2, restored.profiles.size)
        assertEquals(VpnProtocol.VLESS, restored.profiles[0].protocol)
        assertEquals(VpnProtocol.IKEV2, restored.profiles[1].protocol)
        assertEquals("alice", restored.profiles[1].username)
        assertEquals(1, restored.subscriptions.size)
        assertEquals("https://example.com/sub", restored.subscriptions[0].url)

        val wrong = runCatching { SvpnBackupCodec.decrypt(encrypted, "WrongPassword") }
        assertTrue(wrong.isFailure)
        assertTrue(wrong.exceptionOrNull()?.message?.contains("Incorrect password") == true)
    }
}
