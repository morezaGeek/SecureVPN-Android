package com.vpnapp.vpn.xray

import android.content.Context
import android.util.Log
import com.vpnapp.data.VpnProfile
import com.vpnapp.util.FileLogger
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * Manages the bundled native libxray.so (XTLS/Xray-core) child process for Android dual-core
 * mode and real-delay latency probes.
 */
class XrayEngine(
    private val context: Context,
    private val protectFd: ((Int) -> Boolean)? = null,
    private val onLog: (String) -> Unit = {}
) : Closeable {
    companion object {
        private const val TAG = "XrayEngine"

        fun binaryFile(context: Context): File =
            File(context.applicationInfo.nativeLibraryDir, "libxray.so")

        fun isAvailable(context: Context): Boolean = binaryFile(context).let { it.isFile && it.canExecute() }

        fun detectVersion(context: Context): String {
            val bin = binaryFile(context)
            if (!bin.isFile) return VpnCoreEngine.XRAY_VERSION
            return runCatching {
                val proc = ProcessBuilder(bin.absolutePath, "version")
                    .redirectErrorStream(true)
                    .start()
                val out = proc.inputStream.bufferedReader().readText()
                proc.waitFor(2, TimeUnit.SECONDS)
                proc.destroyForcibly()
                Regex("Xray\\s+([0-9]+\\.[0-9]+\\.[0-9]+)").find(out)?.groupValues?.get(1)
                    ?: VpnCoreEngine.XRAY_VERSION
            }.getOrDefault(VpnCoreEngine.XRAY_VERSION)
        }

        fun allocateLoopbackPort(): Int =
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
    }

    @Volatile var socksPort: Int = 0
        private set
    @Volatile var httpPort: Int? = null
        private set
    @Volatile private var process: Process? = null
    private var protectServer: SocketProtectServer? = null
    private var configFile: File? = null
    private var logThread: Thread? = null

    @Synchronized
    fun start(
        profile: VpnProfile,
        resolvedServerAddress: String? = null,
        includeHttpInbound: Boolean = false,
        chainEntryProfile: VpnProfile? = null,
        resolvedChainAddress: String? = null
    ): Int {
        stop()
        val bin = binaryFile(context)
        require(bin.isFile) { "Bundled Xray-core binary (${bin.name}) is missing" }

        val localSocksPort = allocateLoopbackPort()
        val localHttpPort = if (includeHttpInbound) allocateLoopbackPort() else null
        val configJson = XrayConfigGenerator.generate(
            profile = profile,
            socksPort = localSocksPort,
            httpPort = localHttpPort,
            resolvedServerAddress = resolvedServerAddress,
            chainEntryProfile = chainEntryProfile,
            resolvedChainAddress = resolvedChainAddress
        )

        val cfg = File(context.cacheDir, "xray-${UUID.randomUUID()}.json")
        cfg.writeText(configJson)
        configFile = cfg

        val protect = protectFd?.let { SocketProtectServer(context.cacheDir, it) }
        protectServer = protect

        val pb = ProcessBuilder(bin.absolutePath, "run", "-c", cfg.absolutePath)
            .redirectErrorStream(true)
        pb.environment()["XRAY_LOCATION_ASSET"] = context.cacheDir.absolutePath
        if (protect != null) {
            pb.environment()["XRAY_PROTECT_SOCK"] = protect.socketFile.absolutePath
        }

        val recentErrors = CopyOnWriteArrayList<String>()
        val proc = pb.start()
        process = proc

        logThread = Thread({
            runCatching {
                proc.inputStream.bufferedReader().forEachLine { line ->
                    val trimmed = line.trim()
                    if (trimmed.isNotEmpty()) {
                        Log.d(TAG, "xray: $trimmed")
                        if (recentErrors.size < 12) recentErrors.add(trimmed)
                        if (trimmed.contains("Error", ignoreCase = true) ||
                            trimmed.contains("Failed", ignoreCase = true) ||
                            trimmed.contains("Warning", ignoreCase = true)) {
                            FileLogger.write("xray: $trimmed")
                            onLog("Xray: $trimmed")
                        }
                    }
                }
            }
        }, "xray-log-reader").apply {
            isDaemon = true
            start()
        }

        // Wait up to 5 seconds for Xray's local SOCKS5 inbound to accept connections.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        var ready = false
        while (System.nanoTime() < deadline) {
            if (!proc.isAlive) {
                val detail = recentErrors.takeLast(3).joinToString(" | ").ifBlank { "exit code ${proc.exitValue()}" }
                stop()
                throw IllegalStateException("Xray-core exited during startup: $detail")
            }
            val connected = runCatching {
                Socket().use { it.connect(InetSocketAddress("127.0.0.1", localSocksPort), 100) }
                true
            }.getOrDefault(false)
            if (connected) {
                ready = true
                break
            }
            Thread.sleep(40)
        }

        if (!ready) {
            val detail = recentErrors.takeLast(3).joinToString(" | ").ifBlank { "listener timed out" }
            stop()
            throw IllegalStateException("Xray-core SOCKS5 listener did not become ready: $detail")
        }

        socksPort = localSocksPort
        httpPort = localHttpPort
        onLog("Xray-core ${VpnCoreEngine.XRAY_VERSION} started on 127.0.0.1:$localSocksPort")
        return localSocksPort
    }

    fun isAlive(): Boolean = process?.isAlive == true

    @Synchronized
    fun stop() {
        socksPort = 0
        httpPort = null
        val proc = process
        process = null
        if (proc != null) {
            runCatching {
                proc.destroy()
                if (!proc.waitFor(300, TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly()
                }
            }
        }
        runCatching { protectServer?.close() }
        protectServer = null
        runCatching { configFile?.delete() }
        configFile = null
        logThread = null
    }

    override fun close() = stop()
}
