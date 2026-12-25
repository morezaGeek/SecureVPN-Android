package com.vpnapp.vpn

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.vpnapp.MainActivity
import com.vpnapp.data.ProfileRepository
import com.vpnapp.data.TunnelEncryptionPolicy
import com.vpnapp.data.VpnProtocol
import com.vpnapp.vpn.ikev2.Ikev2Engine
import com.vpnapp.vpn.singbox.TunnelDnsSettings

/**
 * Android Quick Settings Tile (Phase 5) allowing one-tap VPN toggle directly from the shade.
 */
class SecureVpnTileService : TileService() {

    companion object {
        fun requestRefresh(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, SecureVpnTileService::class.java)
                )
            }
        }
    }

    private fun isVpnActive(): Boolean {
        if (VpnConnectionService.isRunning.value) return true
        val cm = getSystemService(ConnectivityManager::class.java) ?: return false
        val active = cm.activeNetwork ?: return false
        return cm.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val active = isVpnActive()
        val repo = ProfileRepository.getInstance(applicationContext)
        val profiles = repo.loadProfiles()
        val selectedId = repo.getSelectedProfileId()
        val selected = profiles.firstOrNull { it.id == selectedId } ?: profiles.firstOrNull()

        tile.state = when {
            active -> Tile.STATE_ACTIVE
            selected != null -> Tile.STATE_INACTIVE
            else -> Tile.STATE_UNAVAILABLE
        }
        tile.label = "SecureVPN"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                active -> selected?.name ?: "Connected"
                selected != null -> selected.name
                else -> "No profile"
            }
        }
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (isVpnActive()) {
            startService(Intent(applicationContext, VpnConnectionService::class.java).apply {
                action = VpnConnectionService.ACTION_DISCONNECT
            })
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching { Ikev2Engine.stop(applicationContext) }
            }
            qsTile?.apply {
                state = Tile.STATE_INACTIVE
                updateTile()
            }
            return
        }

        val repo = ProfileRepository.getInstance(applicationContext)
        val profiles = repo.loadProfiles()
        val selectedId = repo.getSelectedProfileId()
        val profile = profiles.firstOrNull { it.id == selectedId } ?: profiles.firstOrNull()
        val needsAppUi = profile == null ||
            profile.protocol == VpnProtocol.IKEV2 ||
            TunnelEncryptionPolicy.blockingReason(profile) != null ||
            VpnService.prepare(applicationContext) != null

        if (needsAppUi) {
            openApp()
            return
        }

        val prefs = applicationContext.getSharedPreferences("vpn_app_prefs", Context.MODE_PRIVATE)
        val connectIntent = Intent(applicationContext, VpnConnectionService::class.java).apply {
            action = VpnConnectionService.ACTION_CONNECT
            ProfileConnectionExtras.write(this, profile)
            TunnelDnsSettings.fromPreferences(prefs).writeTo(this)
            LanShareSettings.read(applicationContext).writeTo(this)
            putExtra("bypass_iran", prefs.getBoolean(TunnelPreferences.BYPASS_IRAN_KEY, false))
            putExtra("bypass_private_ips", prefs.getBoolean("bypass_private_ips", true))
            putExtra("block_ads", prefs.getBoolean(TunnelPreferences.BLOCK_ADS_KEY, false))
            putExtra("block_malware", prefs.getBoolean(TunnelPreferences.BLOCK_MALWARE_KEY, false))
            putExtra("auto_failover", prefs.getBoolean(TunnelPreferences.AUTO_FAILOVER_KEY, false))
            putExtra("tls_fragment", prefs.getBoolean(TunnelPreferences.TLS_FRAGMENT_KEY, false))
            putExtra("tls_fragment_packets", prefs.getString(TunnelPreferences.TLS_FRAGMENT_PACKETS_KEY, "tlshello"))
            putExtra("tls_fragment_length", prefs.getString(TunnelPreferences.TLS_FRAGMENT_LENGTH_KEY, "10-50"))
            putExtra("tls_fragment_interval", prefs.getString(TunnelPreferences.TLS_FRAGMENT_INTERVAL_KEY, "10-20"))
            putExtra("tls_record_fragment", prefs.getBoolean(TunnelPreferences.TLS_RECORD_FRAGMENT_KEY, false))
            putExtra("chain_proxy_profile_id", prefs.getString(TunnelPreferences.CHAIN_PROXY_PROFILE_ID_KEY, ""))
            putExtra("custom_bypass_domains", prefs.getString(TunnelPreferences.CUSTOM_BYPASS_DOMAINS_KEY, ""))
            putExtra("custom_bypass_ips", prefs.getString(TunnelPreferences.CUSTOM_BYPASS_IPS_KEY, ""))
            putExtra(VpnConnectionService.EXTRA_MTU, TunnelPreferences.mtu(prefs, profile.protocol.usesV2RaySettings))
            putExtra(VpnConnectionService.EXTRA_BUFFER_SIZE, prefs.getInt("buffer_size", 2 * 1024 * 1024))
            putExtra(VpnConnectionService.EXTRA_TCP_NODELAY, prefs.getBoolean("tcp_no_delay", true))
            putStringArrayListExtra(
                VpnConnectionService.EXTRA_EXCLUDED_APPS,
                ArrayList(prefs.getStringSet("excluded_apps", emptySet()).orEmpty())
            )
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(connectIntent)
            } else {
                startService(connectIntent)
            }
            qsTile?.apply {
                state = Tile.STATE_ACTIVE
                updateTile()
            }
        }.onFailure { openApp() }
    }

    private fun openApp() {
        val launch = Intent(applicationContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                applicationContext, 0, launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(launch)
        }
    }
}
