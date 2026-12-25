package com.vpnapp.vpn

import android.content.SharedPreferences
import com.vpnapp.data.VpnProtocol

internal object TunnelPreferences {
    // Start a new opt-in at 1.1.11. The old bypass_iran preference defaulted to on.
    // Both the UI and Always-on use the new key so a later opt-in persists.
    const val BYPASS_IRAN_KEY = "bypass_iran_enabled"
    const val BLOCK_ADS_KEY = "block_ads_enabled"
    const val BLOCK_MALWARE_KEY = "block_malware_enabled"
    const val AUTO_FAILOVER_KEY = "auto_failover_enabled"
    const val AUTO_CONNECT_LAUNCH_KEY = "auto_connect_launch"
    const val AUTO_CONNECT_BOOT_KEY = "auto_connect_boot"
    const val TLS_FRAGMENT_KEY = "tls_fragment_enabled"
    const val TLS_FRAGMENT_PACKETS_KEY = "tls_fragment_packets"
    const val TLS_FRAGMENT_LENGTH_KEY = "tls_fragment_length"
    const val TLS_FRAGMENT_INTERVAL_KEY = "tls_fragment_interval"
    const val TLS_RECORD_FRAGMENT_KEY = "tls_record_fragment"
    const val CHAIN_PROXY_PROFILE_ID_KEY = "chain_proxy_profile_id"
    const val CUSTOM_BYPASS_DOMAINS_KEY = "custom_bypass_domains"
    const val CUSTOM_BYPASS_IPS_KEY = "custom_bypass_ips"
    const val APP_LANGUAGE_KEY = "app_language"
    const val OTHER_MTU_KEY = "mtu_size"
    const val V2RAY_MTU_KEY = "v2ray_mtu_size"
    val mtuRange = 1200..1500

    fun parseBypassDomains(raw: String): List<String> = raw
        .split('\n', ',', ';')
        .map { entry ->
            entry.trim()
                .replace(Regex("^https?://", RegexOption.IGNORE_CASE), "")
                .substringBefore('/')
                .substringBefore(':')
                .replace(Regex("^\\*+\\.?"), "")
                .trimStart('.')
                .trim()
                .lowercase()
        }
        .filter { it.isNotEmpty() && !it.any(Char::isWhitespace) }
        .distinct()

    fun parseBypassIps(raw: String): List<String> = raw
        .split('\n', ',', ';')
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.any(Char::isWhitespace) }
        .map { item ->
            when {
                '/' in item -> item
                ':' in item -> "$item/128"
                else -> "$item/32"
            }
        }
        .distinct()

    fun mtu(prefs: SharedPreferences, forV2Ray: Boolean): Int {
        val key = if (forV2Ray) V2RAY_MTU_KEY else OTHER_MTU_KEY
        val defaultMtu = if (forV2Ray) 1500 else 1400
        return prefs.getInt(key, defaultMtu).takeIf { it in mtuRange } ?: defaultMtu
    }
}

internal val VpnProtocol.usesV2RaySettings: Boolean
    get() = when (this) {
        VpnProtocol.VLESS, VpnProtocol.VMESS, VpnProtocol.TROJAN,
        VpnProtocol.SHADOWSOCKS, VpnProtocol.HYSTERIA2,
        VpnProtocol.TUIC, VpnProtocol.ANYTLS, VpnProtocol.WIREGUARD -> true
        VpnProtocol.OPENCONNECT, VpnProtocol.IKEV2, VpnProtocol.SSTP -> false
    }
