package com.vpnapp.vpn.xray

import android.content.Context
import android.content.SharedPreferences
import com.vpnapp.data.VpnProfile
import com.vpnapp.data.VpnProtocol

enum class VpnCoreMode(val key: String, val label: String, val description: String) {
    AUTO("auto", "Auto (Recommended)", "Xray-core for XHTTP, sing-box for all others"),
    SINGBOX("singbox", "sing-box", "sing-box for V2Ray, Hysteria2, TUIC v5, AnyTLS & WireGuard"),
    XRAY("xray", "Xray-core + sing-box TUN", "Xray-core transport bridged through sing-box TUN");

    companion object {
        fun parse(raw: String?): VpnCoreMode =
            entries.firstOrNull { it.key.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: AUTO
    }
}

enum class ActiveCoreEngine {
    SINGBOX,
    XRAY
}

object VpnCoreEngine {
    const val PREFERENCE_KEY = "vpn_core_engine"
    const val SINGBOX_VERSION = "1.14.10-lx.60"
    const val XRAY_VERSION = "26.12.22"

    fun supportsXray(protocol: VpnProtocol): Boolean = protocol in setOf(
        VpnProtocol.VLESS,
        VpnProtocol.VMESS,
        VpnProtocol.TROJAN,
        VpnProtocol.SHADOWSOCKS,
        VpnProtocol.WIREGUARD
    )

    fun resolve(profile: VpnProfile, mode: VpnCoreMode): ActiveCoreEngine {
        if (!supportsXray(profile.protocol)) return ActiveCoreEngine.SINGBOX
        return when (mode) {
            VpnCoreMode.SINGBOX -> ActiveCoreEngine.SINGBOX
            VpnCoreMode.XRAY -> ActiveCoreEngine.XRAY
            VpnCoreMode.AUTO -> {
                val net = profile.v2rayNetwork.lowercase()
                val needsSingBoxOnly = profile.skipCertificateVerification || profile.v2rayEch.isNotBlank()
                if (!needsSingBoxOnly && (net == "xhttp" || net == "splithttp")) ActiveCoreEngine.XRAY
                else ActiveCoreEngine.SINGBOX
            }
        }
    }

    fun displayLabel(engine: ActiveCoreEngine): String = when (engine) {
        ActiveCoreEngine.XRAY -> "Xray-core $XRAY_VERSION"
        ActiveCoreEngine.SINGBOX -> "sing-box $SINGBOX_VERSION"
    }

    fun readMode(prefs: SharedPreferences): VpnCoreMode =
        VpnCoreMode.parse(prefs.getString(PREFERENCE_KEY, VpnCoreMode.AUTO.key))

    fun readMode(context: Context): VpnCoreMode =
        readMode(context.getSharedPreferences("vpn_app_prefs", Context.MODE_PRIVATE))

    fun saveMode(context: Context, mode: VpnCoreMode) {
        context.getSharedPreferences("vpn_app_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString(PREFERENCE_KEY, mode.key)
            .apply()
    }
}
