package com.vpnapp.vpn

import android.content.Context
import android.content.Intent
import android.util.AtomicFile
import com.vpnapp.data.ProfileRepository
import com.vpnapp.vpn.singbox.TunnelDnsSettings
import java.io.File

/** Private, non-backed-up connection state used only when Android starts Always-on VPN. */
object LastVpnConnection {
    private fun file(context: Context)=AtomicFile(File(context.noBackupFilesDir,"last-vpn-connection"))
    fun save(context: Context,intent: Intent) {
        val target=file(context);val stream=target.startWrite()
        try {
            val selection=Intent().putExtra(VpnConnectionService.EXTRA_PROFILE_ID, intent.getStringExtra(VpnConnectionService.EXTRA_PROFILE_ID))
            stream.write(selection.toUri(Intent.URI_INTENT_SCHEME).toByteArray());target.finishWrite(stream)
        }
        catch(error: Exception) { target.failWrite(stream);throw error }
    }
    fun restore(context: Context): Intent? = runCatching {
        val saved=Intent.parseUri(String(file(context).readFully()),Intent.URI_INTENT_SCHEME)
        val id=saved.getStringExtra(VpnConnectionService.EXTRA_PROFILE_ID)
        val profile=ProfileRepository.getInstance(context).loadProfiles().firstOrNull { it.id==id } ?: return null
        val intent=Intent(context,VpnConnectionService::class.java).setAction(VpnConnectionService.ACTION_CONNECT)
        ProfileConnectionExtras.write(intent, profile)
        val prefs=context.getSharedPreferences("vpn_app_prefs",0)
        TunnelDnsSettings.fromPreferences(prefs).writeTo(intent)
        LanShareSettings.read(context).writeTo(intent)
        intent.putExtra("bypass_iran",prefs.getBoolean(TunnelPreferences.BYPASS_IRAN_KEY,false))
            .putExtra("bypass_private_ips",prefs.getBoolean("bypass_private_ips",true))
            .putExtra("block_ads",prefs.getBoolean(TunnelPreferences.BLOCK_ADS_KEY,false))
            .putExtra("block_malware",prefs.getBoolean(TunnelPreferences.BLOCK_MALWARE_KEY,false))
            .putExtra("auto_failover",prefs.getBoolean(TunnelPreferences.AUTO_FAILOVER_KEY,false))
            .putExtra("tls_fragment",prefs.getBoolean(TunnelPreferences.TLS_FRAGMENT_KEY,false))
            .putExtra("tls_fragment_packets",prefs.getString(TunnelPreferences.TLS_FRAGMENT_PACKETS_KEY,"tlshello"))
            .putExtra("tls_fragment_length",prefs.getString(TunnelPreferences.TLS_FRAGMENT_LENGTH_KEY,"10-50"))
            .putExtra("tls_fragment_interval",prefs.getString(TunnelPreferences.TLS_FRAGMENT_INTERVAL_KEY,"10-20"))
            .putExtra("tls_record_fragment",prefs.getBoolean(TunnelPreferences.TLS_RECORD_FRAGMENT_KEY,false))
            .putExtra("chain_proxy_profile_id",prefs.getString(TunnelPreferences.CHAIN_PROXY_PROFILE_ID_KEY,""))
            .putExtra("custom_bypass_domains",prefs.getString(TunnelPreferences.CUSTOM_BYPASS_DOMAINS_KEY,""))
            .putExtra("custom_bypass_ips",prefs.getString(TunnelPreferences.CUSTOM_BYPASS_IPS_KEY,""))
            .putExtra(VpnConnectionService.EXTRA_MTU,TunnelPreferences.mtu(prefs, profile.protocol.usesV2RaySettings))
            .putExtra(VpnConnectionService.EXTRA_BUFFER_SIZE,prefs.getInt("buffer_size",2*1024*1024))
            .putExtra(VpnConnectionService.EXTRA_TCP_NODELAY,prefs.getBoolean("tcp_no_delay",true))
            .putStringArrayListExtra(VpnConnectionService.EXTRA_EXCLUDED_APPS,ArrayList(prefs.getStringSet("excluded_apps",emptySet()).orEmpty()))
        intent
    }.getOrNull()
}
