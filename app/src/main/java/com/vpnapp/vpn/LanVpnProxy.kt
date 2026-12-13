package com.vpnapp.vpn

import android.net.Network
import com.vpnapp.vpn.singbox.ProbeEndpoint
import java.io.Closeable
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Routes shared LAN traffic strictly through the active VPN:
 * - For sing-box protocols (VLESS, VMess, Trojan, Shadowsocks, Hysteria2, OpenConnect),
 *   forwards directly through the session's authenticated local sing-box mixed inbound so
 *   DNS resolution and outbound routing stay inside the core without Android netId EPERM errors.
 * - For legacy protocols (SSTP / Java OpenConnect), dials through the active VPN Network
 *   with IPv4 preference and default-VPN fallback.
 */
class LanVpnProxy(
    settings: LanShareSettings,
    probe: ProbeEndpoint?,
    network: Network?,
    protectClient: (Socket) -> Boolean,
    protectListener: (java.net.ServerSocket) -> Unit = {}
) : Closeable {
    private val server = LanProxyServer(
        settings = settings,
        createSocket = {
            if (network != null) runCatching { network.socketFactory.createSocket() }.getOrElse { Socket() }
            else Socket()
        },
        resolveHost = { host ->
            val vpn = checkNotNull(network) { "VPN network unavailable" }
            val all = vpn.getAllByName(host)
            all.firstOrNull { it is Inet4Address } ?: all.first()
        },
        prepareClient = protectClient,
        prepareListener = protectListener,
        connectTarget = if (probe != null) {
            { host, port ->
                probe.connect(host.trim().removeSurrounding("[", "]"), port, registerSocket = {}, timeoutMs = 15000)
                    .apply { soTimeout = 0 }
            }
        } else if (network != null) {
            { host, port ->
                val addresses = network.getAllByName(host).sortedBy { if (it is Inet4Address) 0 else 1 }
                var failure: Exception? = null
                var connected: Socket? = null
                for (address in addresses.take(3)) {
                    val socket = runCatching { network.socketFactory.createSocket() }.getOrElse { Socket() }
                    try {
                        socket.tcpNoDelay = true
                        socket.connect(InetSocketAddress(address, port), 15000)
                        connected = socket
                        break
                    } catch (e: Exception) {
                        runCatching { socket.close() }
                        // Retry with default route socket (follows this UID's VPN) if explicit netId bind returned EPERM
                        val fallback = Socket()
                        try {
                            fallback.tcpNoDelay = true
                            fallback.connect(InetSocketAddress(address, port), 15000)
                            connected = fallback
                            break
                        } catch (e2: Exception) {
                            runCatching { fallback.close() }
                            failure = e2
                        }
                    }
                }
                connected ?: throw (failure ?: java.io.IOException("VPN could not resolve or reach $host"))
            }
        } else null
    )

    fun status(): LanProxyStatus = server.status()
    override fun close() = server.close()
}
