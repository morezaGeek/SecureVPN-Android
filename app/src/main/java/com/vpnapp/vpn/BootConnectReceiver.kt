package com.vpnapp.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.util.Log

/**
 * Starts the last used VPN profile automatically after device reboot when the user
 * explicitly enabled "Auto-Connect on Device Boot" and Android VPN consent is already granted.
 */
class BootConnectReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_LOCKED_BOOT_COMPLETED) return

        val prefs = context.getSharedPreferences("vpn_app_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean(TunnelPreferences.AUTO_CONNECT_BOOT_KEY, false)) return

        // Never attempt background start if user has not granted system VPN permission yet.
        if (VpnService.prepare(context) != null) {
            Log.i("BootConnectReceiver", "VPN permission not granted; skipping boot auto-connect")
            return
        }

        val connectIntent = LastVpnConnection.restore(context) ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(connectIntent)
            } else {
                context.startService(connectIntent)
            }
            Log.i("BootConnectReceiver", "Started VPN service automatically on boot")
        }.onFailure { err ->
            Log.w("BootConnectReceiver", "Could not auto-start VPN on boot: ${err.message}")
        }
    }
}
