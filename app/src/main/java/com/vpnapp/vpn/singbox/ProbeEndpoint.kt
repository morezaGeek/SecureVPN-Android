package com.vpnapp.vpn.singbox

import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.io.DataInputStream
import java.util.UUID

/** An authenticated loopback listener owned by one running sing-box instance. */
data class ProbeEndpoint(val port: Int, val username: String, val password: String) {
    // Package-targeted status messages bridge the dedicated VPN process and UI process.
    fun writeTo(intent: android.content.Intent) {
        intent.putExtra("probe_port", port)
        intent.putExtra("probe_user", username)
        intent.putExtra("probe_password", password)
    }

    companion object {
        @Volatile var active: ProbeEndpoint? = null
            internal set
        fun readFrom(intent: android.content.Intent): ProbeEndpoint? {
            val port = intent.getIntExtra("probe_port", 0)
            val user = intent.getStringExtra("probe_user") ?: return null
            val password = intent.getStringExtra("probe_password") ?: return null
            return if (port in 1..65535 && user.isNotEmpty() && password.isNotEmpty())
                ProbeEndpoint(port, user, password) else null
        }
        fun create(): ProbeEndpoint = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use {
            ProbeEndpoint(it.localPort, UUID.randomUUID().toString(), UUID.randomUUID().toString())
        }

        private val ipv4Regex = Regex("^\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}$")
        internal fun parseNumericAddress(host: String): ByteArray? {
            if (ipv4Regex.matches(host)) {
                val parts = host.split('.')
                val out = ByteArray(4)
                for (i in 0 until 4) {
                    val v = parts[i].toIntOrNull() ?: return null
                    if (v !in 0..255) return null
                    out[i] = v.toByte()
                }
                return out
            }
            if (':' in host) {
                return runCatching {
                    val addr = java.net.InetAddress.getByName(host)
                    if (addr is java.net.Inet6Address) addr.address else null
                }.getOrNull()
            }
            return null
        }
    }

    fun connect(host: String, destinationPort: Int): Socket = connect(host, destinationPort, {}, 5000)
    fun connect(host: String, destinationPort: Int, registerSocket: (Socket) -> Unit): Socket =
        connect(host, destinationPort, registerSocket, 5000)
    fun connect(host: String, destinationPort: Int, registerSocket: (Socket) -> Unit, timeoutMs: Int): Socket {
        val socket = Socket()
        try {
            registerSocket(socket)
            socket.soTimeout = timeoutMs
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress("127.0.0.1", port), timeoutMs.coerceAtMost(5000))
            val input = DataInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            output.write(byteArrayOf(5, 1, 2)); output.flush()
            check(input.readUnsignedByte() == 5 && input.readUnsignedByte() == 2) { "SOCKS authentication unavailable" }
            val user = username.toByteArray(Charsets.UTF_8)
            val pass = password.toByteArray(Charsets.UTF_8)
            output.write(byteArrayOf(1, user.size.toByte()) + user + byteArrayOf(pass.size.toByte()) + pass)
            output.flush()
            check(input.readUnsignedByte() == 1 && input.readUnsignedByte() == 0) { "SOCKS authentication failed" }
            // Encode IPv4/IPv6 literals with their RFC 1928 ATYP and send domains as ATYP=3
            // so Android never resolves or caches FakeIP while literal IPs route cleanly.
            val cleanHost = host.trim().removeSurrounding("[", "]")
            val portBytes = byteArrayOf((destinationPort ushr 8).toByte(), destinationPort.toByte())
            val addressBytes = parseNumericAddress(cleanHost)?.let { raw ->
                val atyp: Byte = if (raw.size == 4) 1 else 4
                byteArrayOf(atyp) + raw
            } ?: run {
                val domain = cleanHost.toByteArray(Charsets.UTF_8)
                require(domain.size in 1..255)
                byteArrayOf(3, domain.size.toByte()) + domain
            }
            output.write(byteArrayOf(5, 1, 0) + addressBytes + portBytes)
            output.flush()
            check(input.readUnsignedByte() == 5 && input.readUnsignedByte() == 0) { "SOCKS connect failed" }
            input.readUnsignedByte()
            val length = when (input.readUnsignedByte()) {
                1 -> 4
                3 -> input.readUnsignedByte()
                4 -> 16
                else -> error("Invalid SOCKS address")
            }
            input.readFully(ByteArray(length + 2))
            return socket
        } catch (error: Throwable) {
            socket.close()
            throw error
        }
    }
}
