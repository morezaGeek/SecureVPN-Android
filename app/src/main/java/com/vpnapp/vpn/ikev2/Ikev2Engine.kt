package com.vpnapp.vpn.ikev2

import android.content.Context
import android.content.Intent
import android.net.Ikev2VpnProfile
import android.net.VpnManager
import android.os.Build
import androidx.annotation.RequiresApi
import com.vpnapp.data.VpnProfile

/**
 * Native Android 11+ (API 30+) IKEv2 / IPsec platform VPN engine backed by android.net.VpnManager.
 * Supports both EAP-MSCHAPv2 (Username & Password) and Pre-Shared Key (PSK).
 */
object Ikev2Engine {
    const val AUTH_EAP = "eap"
    const val AUTH_PSK = "psk"

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /** Pure-JVM validation shared by UI, TunnelEncryptionPolicy, and unit tests. */
    fun validateProfile(profile: VpnProfile): String? {
        val server = profile.serverAddress.trim()
        if (server.isEmpty()) return "IKEv2 server address is required."
        val auth = profile.ikev2AuthType.trim().lowercase().ifEmpty { AUTH_EAP }
        return when (auth) {
            AUTH_PSK -> {
                if (profile.password.isBlank()) "IKEv2 Pre-Shared Key (PSK) is required." else null
            }
            AUTH_EAP -> {
                if (profile.username.isBlank() || profile.password.isBlank()) {
                    "IKEv2 EAP-MSCHAPv2 requires both Username and Password."
                } else null
            }
            else -> "Unsupported IKEv2 auth type: $auth"
        }
    }

    /**
     * Provisions the IKEv2 profile with Android's VpnManager.
     * Returns a user-consent Intent if the user has not yet approved platform VPN for this app,
     * or null if consent is already granted and [start] can be called immediately.
     */
    @RequiresApi(Build.VERSION_CODES.R)
    fun provision(context: Context, profile: VpnProfile): Intent? {
        validateProfile(profile)?.let { throw IllegalArgumentException(it) }
        val vpnManager = context.getSystemService(VpnManager::class.java)
            ?: throw IllegalStateException("Android VpnManager is unavailable on this device")

        val server = profile.serverAddress.trim().removeSurrounding("[", "]")
        val remoteId = profile.ikev2RemoteId.trim().ifEmpty { server }
        val builder = Ikev2VpnProfile.Builder(server, remoteId)
            .setMaxMtu(profile.mtu.coerceIn(1280, 1500))
            .setBypassable(true)
            .setMetered(false)

        val auth = profile.ikev2AuthType.trim().lowercase().ifEmpty { AUTH_EAP }
        if (auth == AUTH_PSK) {
            builder.setAuthPsk(profile.password.toByteArray(Charsets.UTF_8))
        } else {
            builder.setAuthUsernamePassword(profile.username.trim(), profile.password, null)
        }

        return vpnManager.provisionVpnProfile(builder.build())
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun start(context: Context) {
        val vpnManager = context.getSystemService(VpnManager::class.java)
            ?: throw IllegalStateException("Android VpnManager is unavailable on this device")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vpnManager.startProvisionedVpnProfileSession()
        } else {
            @Suppress("DEPRECATION")
            vpnManager.startProvisionedVpnProfile()
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun stop(context: Context) {
        val vpnManager = context.getSystemService(VpnManager::class.java) ?: return
        runCatching { vpnManager.stopProvisionedVpnProfile() }
        runCatching { vpnManager.deleteProvisionedVpnProfile() }
    }
}
