package com.vpnapp.vpn.xray

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.ParcelFileDescriptor
import android.system.Os
import android.util.Log
import java.io.Closeable
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local filesystem Unix domain socket server that receives outbound socket FDs from the
 * child libxray.so process via SCM_RIGHTS and protects each FD through VpnService.protect(fd).
 * Works cleanly on Android 8-16 including Always-on + Lockdown mode with zero reflection.
 */
class SocketProtectServer(
    cacheDir: File,
    private val protectFd: (Int) -> Boolean
) : Closeable {
    companion object {
        private const val TAG = "SocketProtectServer"
    }

    val socketFile: File = File(cacheDir, "xray-protect-${UUID.randomUUID()}.sock")
    private val closed = AtomicBoolean(false)
    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "xray-protect").apply { isDaemon = true }
    }
    private val boundSocket: LocalSocket
    private val server: LocalServerSocket

    init {
        if (socketFile.exists()) socketFile.delete()
        boundSocket = LocalSocket(LocalSocket.SOCKET_STREAM)
        boundSocket.bind(LocalSocketAddress(socketFile.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
        server = LocalServerSocket(boundSocket.fileDescriptor)
        executor.execute { acceptLoop() }
    }

    private fun acceptLoop() {
        while (!closed.get()) {
            val client = try {
                server.accept()
            } catch (_: Exception) {
                break
            }
            executor.execute { handleClient(client) }
        }
    }

    private fun handleClient(client: LocalSocket) {
        client.use { sock ->
            runCatching {
                sock.soTimeout = 3000
                val trigger = sock.inputStream.read()
                if (trigger < 0) return
                val fds = sock.ancillaryFileDescriptors
                var allProtected = !fds.isNullOrEmpty()
                if (fds != null) {
                    for (fd in fds) {
                        try {
                            val ok = runCatching {
                                ParcelFileDescriptor.dup(fd).use { dup -> protectFd(dup.fd) }
                            }.getOrDefault(false)
                            if (!ok) allProtected = false
                        } finally {
                            // Always close the received FD from SCM_RIGHTS to avoid descriptor leaks.
                            runCatching { Os.close(fd) }
                        }
                    }
                }
                sock.outputStream.write(if (allProtected) 0 else 1)
                sock.outputStream.flush()
            }.onFailure { e ->
                if (!closed.get()) Log.w(TAG, "Protect request failed: ${e.message}")
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { server.close() }
        runCatching { boundSocket.close() }
        runCatching { socketFile.delete() }
        executor.shutdownNow()
    }
}
