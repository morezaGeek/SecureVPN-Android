package com.vpnapp.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.net.wifi.WifiManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.vpnapp.BuildConfig
import com.vpnapp.MainActivity
import com.vpnapp.R
import com.vpnapp.data.ConnectionState
import com.vpnapp.data.LogLevel
import com.vpnapp.data.VpnProfile
import com.vpnapp.data.VpnProtocol
import com.vpnapp.vpn.singbox.SingBoxConfigGenerator
import com.vpnapp.vpn.singbox.SingBoxEngine
import com.vpnapp.vpn.singbox.TunnelDns
import com.vpnapp.vpn.singbox.TunnelDnsSettings
import com.vpnapp.vpn.sstp.SstpEngine
import com.vpnapp.vpn.xray.ActiveCoreEngine
import com.vpnapp.vpn.xray.VpnCoreEngine
import com.vpnapp.vpn.xray.VpnCoreMode
import com.vpnapp.vpn.xray.XrayEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import android.content.pm.ServiceInfo
import com.vpnapp.util.FileLogger
import android.net.TrafficStats
import android.os.Process

/**
 * VPN Connection Service
 * 
 * Creates a VPN tunnel and routes traffic through the VPN server.
 */
class VpnConnectionService : VpnService() { //, V2RayVPNServiceSupportsSet { // Implement interface
    
    private var vpnInterface: ParcelFileDescriptor? = null
    private var vpnOutputStream: FileOutputStream? = null  // Cached output stream for writing to VPN
    private var currentProtocol: VpnProtocol = VpnProtocol.OPENCONNECT
    private var sstpEngine: SstpEngine? = null
    private var openConnectEngine: com.vpnapp.vpn.openconnect.OpenConnectEngine? = null
    private var nativeOpenConnectEngine: com.vpnapp.vpn.openconnect.NativeOpenConnectEngine? = null
    private var serviceScope: CoroutineScope? = null
    private var useNativeEngine = true
    private val routingLock = Any()
    private val tunnelLock = Any()
    private var usageSessionRecorded = false
    private fun recordSuccessfulSessionStart() {
        if (usageSessionRecorded || notificationSession <= 0) return
        runCatching { usage.record(usageSession, 0, 0, connectionStartTime) }
            .onSuccess { usageSessionRecorded = true }
            .onFailure { Log.w(TAG, "Could not record local usage start; VPN unaffected", it) }
    }
    private val notificationLock = Any()
    private var notificationMonitor: Job? = null
    private var sessionMonitor: Job? = null
    private var failoverWatchdogJob: Job? = null
    @Volatile private var failoverFromId: String? = null
    @Volatile private var failoverFromName: String? = null
    @Volatile private var failoverReason: String? = null
    @Volatile private var failoverLatencyMs: Int = 0
    @Volatile private var failoverTimestamp: Long = 0L
    private val failoverSwitchInProgress = java.util.concurrent.atomic.AtomicBoolean(false)
    private val uiVisible = MutableStateFlow(false)
    private var lanCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private var lastLanStatus: LanProxyStatus? = null
    private fun observeLanNetwork() {
        if (lanCallback != null) return
        val manager = getSystemService(android.net.ConnectivityManager::class.java)
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            private fun changed() {
                if (runtimeLan?.enabled == true && !isDisconnecting.get())
                    serviceScope?.launch { runCatching { syncLanProxy() } }
            }
            override fun onAvailable(network: android.net.Network) = changed()
            override fun onLost(network: android.net.Network) = changed()
            override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) = changed()
        }
        runCatching {
            manager.registerNetworkCallback(android.net.NetworkRequest.Builder().clearCapabilities()
                .addTransportType(android.net.NetworkCapabilities.TRANSPORT_VPN).build(), callback)
            lanCallback = callback
        }.onFailure { Log.w(TAG, "LAN network observation unavailable", it) }
    }
    private fun stopObservingLanNetwork() {
        lanCallback?.let { callback ->
            runCatching { getSystemService(android.net.ConnectivityManager::class.java).unregisterNetworkCallback(callback) }
        }
        lanCallback = null
    }
    private var lanProxy: LanVpnProxy? = null
    private var lanNetwork: android.net.Network? = null
    private var lanProbe: com.vpnapp.vpn.singbox.ProbeEndpoint? = null
    private var lanConfig: LanShareSettings? = null
    private var lanStartError: String? = null
    private val lanLock=Any()
    @Volatile private var runtimeLan: LanShareSettings? = null
    @Volatile private var runtimeDns: TunnelDnsSettings? = null
    private val usage by lazy { com.vpnapp.data.UsageHistory(this) }
    private var systemManaged = false
    private var usageSession = java.util.UUID.randomUUID().toString()
    private fun counters(): Pair<Long,Long> = singBoxEngine?.trafficTotals() ?: (rxBytes.get() to txBytes.get())
    private fun recordUsage() {
        if(connectionStartTime <= 0) return
        val (rx,tx)=counters()
        runCatching { usage.record(usageSession,rx,tx) }.onFailure { Log.w(TAG,"Usage checkpoint failed",it) }
    }
    private fun syncLanProxy(): Unit = synchronized(lanLock) {
        val config=runtimeLan ?: LanShareSettings.read(this)
        val cm=getSystemService(android.net.ConnectivityManager::class.java)
        val canRun = _isRunning.value && config.enabled && !isDisconnecting.get() && !isCancellationRequested.get() && !serviceDestroyed
        val probe = if (canRun) com.vpnapp.vpn.singbox.ProbeEndpoint.active else null
        val network = if (canRun && probe == null) cm.allNetworks.firstOrNull {
            cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)==true
        } else null
        val ready = probe != null || network != null
        if(config==lanConfig && probe==lanProbe && network==lanNetwork && (!ready || lanProxy!=null)) {
            publishLanStatus(config)
            return
        }
        runCatching { lanProxy?.close() };lanProxy=null;lanNetwork=network;lanProbe=probe;lanConfig=config
        lanStartError=null
        if(ready) runCatching {
            val lanRoutesExcluded = tunExcludedLan
            lanProxy=LanVpnProxy(
                settings = config,
                probe = probe,
                network = network,
                protectClient = { socket -> protect(socket) || lanRoutesExcluded },
                protectListener = ::protectServerSocket
            )
        }
            .onFailure { Log.w(TAG,"LAN proxy could not start",it)
                lanStartError="Could not open port ${config.port}. Choose another port or reconnect VPN."
                sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).putExtra(EXTRA_STATUS,"LOG")
                    .putExtra("message","LAN sharing could not start: ${it.message}")) }
        publishLanStatus(config)
    }
    private fun publishLanStatus(config: LanShareSettings = runtimeLan ?: LanShareSettings.read(this), force: Boolean = false) {
        val proxy=lanProxy
        val status=when {
            !config.enabled -> LanProxyStatus("OFF",config.protocol.name,config.port)
            isDisconnecting.get() || isCancellationRequested.get() || serviceDestroyed -> LanProxyStatus("OFF",config.protocol.name,config.port)
            proxy!=null -> proxy.status()
            lanStartError!=null -> LanProxyStatus("ERROR",config.protocol.name,config.port,lastError=lanStartError)
            else -> LanProxyStatus("WAITING",config.protocol.name,config.port)
        }
        if (force || status != lastLanStatus) {
            lastLanStatus = status
            sendBroadcast(Intent(ACTION_LAN_SHARE_STATUS).setPackage(packageName).also(status::writeTo))
        }
    }
    private fun startSessionMonitor() {
        sessionMonitor?.cancel()
        observeLanNetwork()
        sessionMonitor=serviceScope?.launch {
            while(isActive) {
                delay(30_000)
                recordUsage()
            }
        }
    }

    private val isConnecting = java.util.concurrent.atomic.AtomicBoolean(false)
    private val isCancellationRequested = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var serviceDestroyed = false
    private val shutdown = BoundedShutdown()
    
    // Wake locks to prevent disconnect when screen is off
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val sleepRecoveryPolicy = SleepRecoveryPolicy()
    private var powerStateReceiver: android.content.BroadcastReceiver? = null

    private fun registerPowerStateReceiver() {
        if (powerStateReceiver != null) return
        sleepRecoveryPolicy.reset()
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (!_isRunning.value || isDisconnecting.get() || isCancellationRequested.get() || serviceDestroyed) return
                val action = intent.action ?: return
                val now = android.os.SystemClock.elapsedRealtime()
                serviceScope?.launch(Dispatchers.IO) {
                    if (!_isRunning.value || isDisconnecting.get() || isCancellationRequested.get() || serviceDestroyed) return@launch
                    when (action) {
                        Intent.ACTION_SCREEN_OFF -> {
                            sleepRecoveryPolicy.onScreenOff(now)
                            singBoxEngine?.onScreenStateChanged(false)
                        }
                        PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> {
                            val idle = getSystemService(PowerManager::class.java)?.isDeviceIdleMode == true
                            when (sleepRecoveryPolicy.onDeviceIdleChanged(idle, now)) {
                                SleepRecoveryPolicy.Action.PAUSE -> singBoxEngine?.onDevicePaused()
                                SleepRecoveryPolicy.Action.RECOVER -> runWakeRecovery("doze-exit")
                                SleepRecoveryPolicy.Action.WAKE_ONLY -> singBoxEngine?.wakeOnly()
                                SleepRecoveryPolicy.Action.NONE -> Unit
                            }
                        }
                        Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                            singBoxEngine?.onScreenStateChanged(true)
                            when (sleepRecoveryPolicy.onScreenWakeOrUnlock(now)) {
                                SleepRecoveryPolicy.Action.RECOVER -> runWakeRecovery(
                                    if (action == Intent.ACTION_USER_PRESENT) "user-present" else "screen-on"
                                )
                                SleepRecoveryPolicy.Action.WAKE_ONLY -> singBoxEngine?.wakeOnly()
                                else -> Unit
                            }
                        }
                    }
                }
            }
        }
        val filter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
        }
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                this,
                receiver,
                filter,
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )
            powerStateReceiver = receiver
        }.onFailure { Log.w(TAG, "Power state receiver registration unavailable", it) }
    }

    private fun unregisterPowerStateReceiver() {
        powerStateReceiver?.let { receiver ->
            runCatching { unregisterReceiver(receiver) }
        }
        powerStateReceiver = null
        sleepRecoveryPolicy.reset()
    }

    private fun runWakeRecovery(reason: String) {
        val transientLock = runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SecureVPN::WakeRecovery").apply {
                acquire(5_000L)
            }
        }.getOrNull()
        try {
            if (!_isRunning.value || isDisconnecting.get() || isCancellationRequested.get() || serviceDestroyed) return
            singBoxEngine?.recoverAfterWake(reason)
            if (runtimeLan?.enabled == true) {
                runCatching { syncLanProxy() }
            }
        } finally {
            runCatching { if (transientLock?.isHeld == true) transientLock.release() }
        }
    }
    
    // Connection start time for timer display
    @Volatile private var connectionStartTime: Long = 0L
    private val sessionClock = SessionClock(android.os.SystemClock::elapsedRealtime, System::currentTimeMillis)
    @Volatile private var workerProcessVerified = false
    private fun markConnectionStarted() {
        sessionClock.start()
        connectionStartTime = sessionClock.startedWallMillis
        SecureVpnTileService.requestRefresh(this)
        if (BuildConfig.CONNECTED_CPU_LOCK) return
        // Setup is complete; permit screen-off suspend during the established session.
        try { if (wakeLock?.isHeld == true) wakeLock?.release() }
        catch (e: Exception) { Log.w(TAG, "Setup wake lock release failed", e) }
    }
    private fun terminateWorkerNow() {
        check(workerProcessVerified) { "Refusing to terminate the application process" }
        Process.killProcess(Process.myPid())
    }
    private var currentMtu = 1400
    
    // Stats broadcasting job for native engine
    private var statsBroadcasterJob: Job? = null
    
    // Traffic baseline for TrafficStats API
    private var baselineRxBytes: Long = 0L
    private var baselineTxBytes: Long = 0L
    
    // Public IP address (received from server)
    private var currentPublicIp: String = ""
    private var currentCountryCode: String? = null
    
    // V2Ray Profile Holder
    private var v2rayProfile: VpnProfile? = null
    private var singBoxEngine: SingBoxEngine? = null
    private var xrayEngine: XrayEngine? = null
    @Volatile private var currentCoreMode: VpnCoreMode = VpnCoreMode.AUTO
    @Volatile private var currentActiveCore: String = ""
    @Volatile private var tunExcludedLan: Boolean = false

    private fun protectServerSocket(server: java.net.ServerSocket) {
        runCatching {
            val getImpl = java.net.ServerSocket::class.java.getDeclaredMethod("getImpl").apply { isAccessible = true }
            val impl = getImpl.invoke(server) ?: return@runCatching
            val getFd = java.net.SocketImpl::class.java.getDeclaredMethod("getFileDescriptor").apply { isAccessible = true }
            val fd = getFd.invoke(impl) as? java.io.FileDescriptor ?: return@runCatching
            if (fd.valid()) {
                ParcelFileDescriptor.dup(fd).use { dup ->
                    val ok = protect(dup.fd)
                    Log.d(TAG, "LAN listener socket protected=$ok")
                }
            }
        }.onFailure {
            Log.d(TAG, "LAN listener pre-bind protect skipped (${it.javaClass.simpleName}); using TUN LAN exclusions")
        }
    }
    
    // Packet counters for logging
    private var packetsSent = 0
    private var packetsReceived = 0
    
    // ...

    // ...
    
    private fun startStatsBroadcaster() {
        stopStatsBroadcaster() // clear any existing job
        
        val isV2Ray = singBoxEngine != null
        serviceScope?.launch { runCatching { syncLanProxy() } }
        statsBroadcasterJob = serviceScope?.launch {
            uiVisible.collectLatest { visible ->
                if (!visible) return@collectLatest
                while (_isRunning.value && !isDisconnecting.get()) {
                
                    val rx: Long
                    val tx: Long
                    val transport: String
                
                    if (isV2Ray) {
                        val totals=counters()
                        rx=totals.first
                        tx=totals.second
                        rxBytes.set(rx);txBytes.set(tx)
                        transport = when (v2rayProfile?.v2rayNetwork?.lowercase()) {
                            "ws", "websocket" -> "WebSocket"
                            "grpc" -> "gRPC"
                            "h2", "http" -> "HTTP/2"
                            else -> "TCP"
                        }
                    } else {
                        // For OpenConnect/SSTP, use our tracked bytes
                        rx = rxBytes.get()
                        tx = txBytes.get()
                        transport = nativeOpenConnectEngine?.getActiveTransport() ?: "TCP"
                    }
                
                    val duration = sessionClock.durationSeconds()
                
                    sendBroadcast(Intent(ACTION_VPN_STATS).setPackage(packageName).apply {
                        putExtra(EXTRA_RX_BYTES, rx)
                        putExtra(EXTRA_TX_BYTES, tx)
                        putExtra(EXTRA_TRANSPORT, transport)
                        putExtra(EXTRA_CONNECTION_TIME, duration)
                    })
                    delay(1000)
                }
            }
        }
    }
    
    private fun stopStatsBroadcaster() {
        try {
            statsBroadcasterJob?.cancel()
            statsBroadcasterJob = null
        } catch (e: Exception) {
            Log.e(TAG, "Error cancelling stats job", e)
        }
    }
    
    /**
     * Convert subnet mask (e.g., "255.255.0.0") to prefix length (e.g., 16)
     * Also handles direct prefix length strings (e.g., "24")
     */
    private fun netmaskToPrefixLength(netmask: String): Int {
        // First, try to parse as integer (already prefix length)
        netmask.toIntOrNull()?.let { return it }
        
        // Parse as dotted decimal netmask
        return try {
            val parts = netmask.split(".")
            if (parts.size != 4) return -1
            
            var bits = 0
            for (part in parts) {
                val octet = part.toIntOrNull() ?: return -1
                // Count set bits in each octet
                var b = octet
                while (b != 0) {
                    bits += b and 1
                    b = b shr 1
                }
            }
            bits
        } catch (e: Exception) {
            -1
        }
    }

    private fun startPacketForwarding() {
        serviceScope?.launch(Dispatchers.IO) {
            val vpnFd = vpnInterface?.fileDescriptor ?: return@launch
            val inputStream = FileInputStream(vpnFd)
            val buffer = ByteArray(32767)
            
            Log.d(TAG, "Packet forwarding started - reading from VPN interface")
            
            
            // Stats Broadcaster moved to startStatsBroadcaster()
            
            try {
                while (_isRunning.value && vpnInterface != null) {
                    // Blocking read: waits until 1+ bytes are available
                    val length = inputStream.read(buffer)
                    if (length > 0) {
                        val packet = ByteArray(length)
                        System.arraycopy(buffer, 0, packet, 0, length)
                        
                        // TX (Upload to server)
                        txBytes.addAndGet(length.toLong())
                        packetsSent++
                        
                        // Log first few packets for debugging
                        if (packetsSent <= 5) {
                            Log.d(TAG, "TX Packet #$packetsSent: $length bytes")
                        }
                        
                        // Forward to active engine
                        sstpEngine?.sendDataPacket(packet)
                        // Use DTLS-aware send (auto-fallback to TLS if DTLS not active)
                        openConnectEngine?.sendDataPacketDtls(packet)
                        
                    } else if (length < 0) {
                        break // EOF
                    }
                }
            } catch (e: Exception) {
                if (_isRunning.value) Log.e(TAG, "Packet forwarding error", e)
            }
            Log.d(TAG, "Packet forwarding stopped. Total sent: $packetsSent")
        }
    }

    private val isDisconnecting = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun disconnect() {
        if (!isDisconnecting.compareAndSet(false, true)) return
        isCancellationRequested.set(true)
        stopFailoverWatchdog()
        connectionTimeoutJob?.cancel()
        connectionTimeoutJob = null
        beginShutdown()
    }

    private fun beginShutdown() {
        shutdown.begin(cleanup = {
            sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                putExtra(EXTRA_STATUS, "DISCONNECTING")
                putExtra("closed_worker_pid", Process.myPid())
            })
            runBlocking { sessionMonitor?.cancelAndJoin() }; sessionMonitor = null
            stopObservingLanNetwork()
            uiVisible.value = false
            notificationMonitor?.cancel(); notificationMonitor = null
            recordUsage()
            synchronized(lanLock) {
                runCatching { lanProxy?.close() }; lanProxy = null
                publishLanStatus()
            }
            synchronized(tunnelLock) {
                try { vpnInterface?.close() } catch (e: Exception) { Log.w(TAG, "TUN cleanup failed", e) }
                vpnInterface = null
            }
            releaseConnectionResources()
        }, terminate = {
            _isRunning.value = false
            isConnecting.set(false)
            serviceScope?.cancel()
            com.vpnapp.vpn.singbox.ProbeEndpoint.active = null
            try {
                synchronized(notificationLock) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
                }
                sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                    putExtra(EXTRA_STATUS, STATUS_DISCONNECTED)
                    putExtra("closed_worker_pid", Process.myPid())
                })
                stopSelf()
            } finally { terminateWorkerNow() }
        }, forceTerminate = { terminateWorkerNow() })
    }

    private fun releaseConnectionResources() = synchronized(routingLock) {
        _isRunning.value = false
        stopFailoverWatchdog()
        clearFailoverMeta()
        SecureVpnTileService.requestRefresh(this)
        connectionStartTime = 0L
        sessionClock.clear()
        unregisterPowerStateReceiver()
        stopStatsBroadcaster()
        // Each resource gets its own cleanup so one failure cannot skip the others.
        try { sstpEngine?.disconnect() } catch (e: Exception) { Log.w(TAG, "SSTP cleanup failed", e) }
        try { openConnectEngine?.disconnect() } catch (e: Exception) { Log.w(TAG, "OpenConnect cleanup failed", e) }
        try { nativeOpenConnectEngine?.disconnect() } catch (e: Exception) { Log.w(TAG, "Native cleanup failed", e) }
        try { singBoxEngine?.stop() } catch (e: Exception) { Log.w(TAG, "Sing-box cleanup failed", e) }
        try { xrayEngine?.stop() } catch (e: Exception) { Log.w(TAG, "Xray cleanup failed", e) }
        sstpEngine = null
        openConnectEngine = null
        nativeOpenConnectEngine = null
        singBoxEngine = null
        xrayEngine = null
        currentActiveCore = ""
        tunExcludedLan = false
        try { vpnOutputStream?.close() } catch (e: Exception) { Log.w(TAG, "Stream cleanup failed", e) }
        synchronized(tunnelLock) {
            try { vpnInterface?.close() } catch (e: Exception) { Log.w(TAG, "TUN cleanup failed", e) }
            vpnInterface = null
        }
        vpnOutputStream = null
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (e: Exception) { Log.w(TAG, "Wake lock cleanup failed", e) }
        try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (e: Exception) { Log.w(TAG, "Wi-Fi lock cleanup failed", e) }
        wakeLock = null
        wifiLock = null
        _privateIp.value = ""
        _serverIp.value = ""
        currentPublicIp = ""
    }
    companion object {
        private const val TAG = "VpnConnectionService"
        
        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning
        
        private val _privateIp = MutableStateFlow("")
        val privateIp: StateFlow<String> = _privateIp
        
        private val _serverIp = MutableStateFlow("")
        val serverIp: StateFlow<String> = _serverIp
        
        // Traffic Stats
        val rxBytes = java.util.concurrent.atomic.AtomicLong(0)
        val txBytes = java.util.concurrent.atomic.AtomicLong(0)
        
        const val ACTION_CONNECT = "com.vpnapp.CONNECT"
        const val ACTION_DISCONNECT = "com.vpnapp.DISCONNECT"
        const val ACTION_VPN_STATUS = "com.vpnapp.VPN_STATUS"
        const val ACTION_VPN_STATS = "com.vpnapp.VPN_STATS" // New stats broadcast
        const val ACTION_PROTECTION_STATE = "com.vpnapp.PROTECTION_STATE"
        const val ACTION_LAN_SHARE_CONFIG = "com.vpnapp.LAN_SHARE_CONFIG"
        const val ACTION_LAN_SHARE_STATUS = "com.vpnapp.LAN_SHARE_STATUS"
        const val ACTION_LAN_SHARE_STATUS_REQUEST = "com.vpnapp.LAN_SHARE_STATUS_REQUEST"
        const val ACTION_REQUEST_STATE = "com.vpnapp.REQUEST_STATE"
        const val ACTION_UI_VISIBILITY = "com.vpnapp.UI_VISIBILITY"
        const val EXTRA_UI_VISIBLE = "ui_visible"
        const val ACTION_UPDATE_ROUTING = "com.vpnapp.UPDATE_ROUTING"
        const val ACTION_UPDATE_FAILOVER = "com.vpnapp.UPDATE_FAILOVER"
        const val ACTION_SWITCH_PROFILE = "com.vpnapp.SWITCH_PROFILE"
        const val ACTION_RESTORE_NOTIFICATION = "com.vpnapp.RESTORE_NOTIFICATION"
        
        const val EXTRA_STATUS = "status"
        const val EXTRA_PRIVATE_IP = "private_ip"
        const val EXTRA_SERVER_IP = "server_ip" 
        
        const val EXTRA_RX_BYTES = "rx_bytes"
        const val EXTRA_TX_BYTES = "tx_bytes"
        const val EXTRA_MTU = "mtu"
        const val EXTRA_TRANSPORT = "transport"
        const val EXTRA_BUFFER_SIZE = "buffer_size"
        const val EXTRA_TCP_NODELAY = "tcp_nodelay"
        const val EXTRA_USE_NATIVE = "use_native"
        const val EXTRA_EXCLUDED_APPS = "excluded_apps"
        
        const val STATUS_CONNECTED = "CONNECTED"
        const val STATUS_DISCONNECTED = "DISCONNECTED"
        const val STATUS_ERROR = "ERROR"
        const val STATUS_CONNECTING = "CONNECTING"
        
        const val EXTRA_SERVER_IP_INPUT = "server_ip" 
        const val EXTRA_SERVER_PORT = "server_port"
        const val EXTRA_PROTOCOL = "protocol"
        const val EXTRA_USERNAME = "username"
        const val EXTRA_PASSWORD = "password"
        const val EXTRA_SKIP_CERT_VERIFY = "skip_cert_verify"
        const val EXTRA_PROFILE_NAME = "profile_name"
        const val EXTRA_PROFILE_ID = "profile_id"
        const val EXTRA_DISABLE_DTLS = "disable_dtls"
        const val EXTRA_OPENCONNECT_GROUP = "openconnect_group"
        const val EXTRA_OPENCONNECT_GROUP_LABEL = "openconnect_group_label"
        const val EXTRA_CONNECTION_TIME = "connection_time"
        const val EXTRA_PUBLIC_IP = "public_ip"
        const val EXTRA_CORE_ENGINE = "core_engine"
        const val EXTRA_ACTIVE_CORE = "active_core"
        const val EXTRA_FAILOVER_FROM_ID = "failover_from_id"
        const val EXTRA_FAILOVER_FROM_NAME = "failover_from_name"
        const val EXTRA_FAILOVER_REASON = "failover_reason"
        const val EXTRA_FAILOVER_LATENCY = "failover_latency"
        const val EXTRA_FAILOVER_TIMESTAMP = "failover_timestamp"
        
        private const val NOTIFICATION_CHANNEL_ID = "vpn_channel"
        private const val NOTIFICATION_ID = 1
        
        // New Action for GeoIP Updates
        const val ACTION_UPDATE_GEO_INFO = "com.vpnapp.UPDATE_GEO_INFO"
        const val EXTRA_COUNTRY_CODE = "country_code"
        
        // V2Ray Extras
        const val EXTRA_V2RAY_UUID = "v2ray_uuid"
        const val EXTRA_V2RAY_ALTERID = "v2ray_alterid"
        const val EXTRA_V2RAY_SECURITY = "v2ray_security"
        const val EXTRA_VLESS_ENCRYPTION = "vless_encryption"
        const val EXTRA_V2RAY_NETWORK = "v2ray_network"
        const val EXTRA_V2RAY_TYPE = "v2ray_type"
        const val EXTRA_V2RAY_HOST = "v2ray_host"
        const val EXTRA_V2RAY_PATH = "v2ray_path"
        const val EXTRA_V2RAY_TLS = "v2ray_tls"
        const val EXTRA_V2RAY_SNI = "v2ray_sni"
        const val EXTRA_V2RAY_ALPN = "v2ray_alpn"
        const val EXTRA_V2RAY_FP = "v2ray_fp"
        const val EXTRA_V2RAY_FLOW = "v2ray_flow"
        const val EXTRA_V2RAY_PBK = "v2ray_pbk"
        const val EXTRA_V2RAY_SHORT_ID = "v2ray_sid"
    }
    
    override fun onCreate() {
        super.onCreate()
        
        // Initialize FileLogger
        FileLogger.init(applicationContext)
        FileLogger.write("Service onCreate")
        
        // Set global exception handler for this service process
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            FileLogger.logException(e)
            defaultHandler?.uncaughtException(t, e)
        }
        
        createNotificationChannel()
        val processName = if (Build.VERSION.SDK_INT >= 28) android.app.Application.getProcessName()
            else (getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager)
                .runningAppProcesses?.firstOrNull { it.pid == Process.myPid() }?.processName
        workerProcessVerified = processName == "$packageName:vpn"
        serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
    
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.hasExtra(EXTRA_UI_VISIBLE) == true) uiVisible.value = intent.getBooleanExtra(EXTRA_UI_VISIBLE, false)
        sendBroadcast(Intent(ACTION_PROTECTION_STATE).setPackage(packageName)
            .putExtra("always_on", Build.VERSION.SDK_INT >= 29 && isAlwaysOn)
            .putExtra("lockdown", Build.VERSION.SDK_INT >= 29 && isLockdownEnabled))
        if (intent == null || intent.action == SERVICE_INTERFACE) {
            systemManaged=true
            val restored=LastVpnConnection.restore(this)
            if(restored!=null) return onStartCommand(restored,flags,startId)
            // Android's lockdown remains active. Ask for setup rather than connecting a guessed profile.
            val notice=createNotification("SecureVPN","","Open app and connect a profile")
            if(Build.VERSION.SDK_INT>=34) startForeground(NOTIFICATION_ID,notice,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIFICATION_ID,notice)
            stopForeground(STOP_FOREGROUND_REMOVE);stopSelf(startId)
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_CONNECT -> {
                // CRITICAL: Guard against double-tap at the EARLIEST point
                if (isConnecting.get() || _isRunning.value || isDisconnecting.get()) {
                    Log.w(TAG, "Connection already in progress or running. Ignoring duplicate ACTION_CONNECT.")
                    return START_NOT_STICKY
                }
                isConnecting.set(true)
                runCatching { LastVpnConnection.save(this,intent) }
                currentProfileId = intent.getStringExtra(EXTRA_PROFILE_ID)
                notificationSession = android.os.SystemClock.elapsedRealtimeNanos()
                
                val serverIp = intent.getStringExtra(EXTRA_SERVER_IP_INPUT) ?: run {
                    isConnecting.set(false)
                    return START_NOT_STICKY
                }
                val serverPort = intent.getIntExtra(EXTRA_SERVER_PORT, 443)
                val protocolName = intent.getStringExtra(EXTRA_PROTOCOL) ?: VpnProtocol.SSTP.name
                val username = intent.getStringExtra(EXTRA_USERNAME) ?: ""
                val password = intent.getStringExtra(EXTRA_PASSWORD) ?: ""
                val skipCertVerify = intent.getBooleanExtra(EXTRA_SKIP_CERT_VERIFY, true)
                
                currentProtocol = try {
                    VpnProtocol.valueOf(protocolName)
                } catch (e: Exception) {
                    VpnProtocol.SSTP
                }
                
                val prefs = applicationContext.getSharedPreferences("vpn_app_prefs", Context.MODE_PRIVATE)
                runtimeDns = TunnelDnsSettings.read(intent) ?: TunnelDnsSettings.fromPreferences(prefs)
                runtimeLan = LanShareSettings.fromIntent(intent)
                currentCoreMode = intent.getStringExtra(EXTRA_CORE_ENGINE)?.let(VpnCoreMode::parse)
                    ?: VpnCoreEngine.readMode(prefs)
                val bypassIran = intent.getBooleanExtra("bypass_iran", prefs.getBoolean(TunnelPreferences.BYPASS_IRAN_KEY, false))
                val bypassPrivateIps = intent.getBooleanExtra("bypass_private_ips", prefs.getBoolean("bypass_private_ips", true))
                val blockAds = intent.getBooleanExtra("block_ads", prefs.getBoolean(TunnelPreferences.BLOCK_ADS_KEY, false))
                val blockMalware = intent.getBooleanExtra("block_malware", prefs.getBoolean(TunnelPreferences.BLOCK_MALWARE_KEY, false))
                val autoFailover = intent.getBooleanExtra("auto_failover", prefs.getBoolean(TunnelPreferences.AUTO_FAILOVER_KEY, false))
                val tlsFragment = intent.getBooleanExtra("tls_fragment", prefs.getBoolean(TunnelPreferences.TLS_FRAGMENT_KEY, false))
                val tlsFragmentPackets = intent.getStringExtra("tls_fragment_packets")
                    ?: prefs.getString(TunnelPreferences.TLS_FRAGMENT_PACKETS_KEY, "tlshello") ?: "tlshello"
                val tlsFragmentLength = intent.getStringExtra("tls_fragment_length")
                    ?: prefs.getString(TunnelPreferences.TLS_FRAGMENT_LENGTH_KEY, "10-50") ?: "10-50"
                val tlsFragmentInterval = intent.getStringExtra("tls_fragment_interval")
                    ?: prefs.getString(TunnelPreferences.TLS_FRAGMENT_INTERVAL_KEY, "10-20") ?: "10-20"
                val tlsRecordFragment = intent.getBooleanExtra("tls_record_fragment", prefs.getBoolean(TunnelPreferences.TLS_RECORD_FRAGMENT_KEY, false))
                val chainProxyProfileId = intent.getStringExtra("chain_proxy_profile_id")
                    ?: prefs.getString(TunnelPreferences.CHAIN_PROXY_PROFILE_ID_KEY, "") ?: ""
                val customBypassDomainsRaw = intent.getStringExtra("custom_bypass_domains")
                    ?: prefs.getString(TunnelPreferences.CUSTOM_BYPASS_DOMAINS_KEY, "") ?: ""
                val customBypassIpsRaw = intent.getStringExtra("custom_bypass_ips")
                    ?: prefs.getString(TunnelPreferences.CUSTOM_BYPASS_IPS_KEY, "") ?: ""
                val customBypassDomains = TunnelPreferences.parseBypassDomains(customBypassDomainsRaw)
                val customBypassIps = TunnelPreferences.parseBypassIps(customBypassIpsRaw)
                val usesV2RaySettings = currentProtocol.usesV2RaySettings
                val savedMtu = TunnelPreferences.mtu(prefs, usesV2RaySettings)
                val mtu = intent.getIntExtra(EXTRA_MTU, savedMtu).takeIf { it in TunnelPreferences.mtuRange } ?: savedMtu
                currentBypassIran = bypassIran
                currentBypassPrivateIps = bypassPrivateIps
                currentBlockAds = blockAds
                currentBlockMalware = blockMalware
                currentAutoFailover = autoFailover
                currentTlsFragment = tlsFragment
                currentTlsFragmentPackets = tlsFragmentPackets
                currentTlsFragmentLength = tlsFragmentLength
                currentTlsFragmentInterval = tlsFragmentInterval
                currentTlsRecordFragment = tlsRecordFragment
                currentChainProxyProfileId = chainProxyProfileId
                currentCustomBypassDomains = customBypassDomains
                currentCustomBypassIps = customBypassIps

                // Extract V2Ray params if applicable
                if (usesV2RaySettings) {
                    val v2rayAlpn = intent.getStringExtra(EXTRA_V2RAY_ALPN) ?: ""
                    val v2rayFp = intent.getStringExtra(EXTRA_V2RAY_FP) ?: ""
                    val v2rayFlow = intent.getStringExtra(EXTRA_V2RAY_FLOW) ?: ""
                    val v2rayPbk = intent.getStringExtra(EXTRA_V2RAY_PBK) ?: ""
                    val v2raySid = intent.getStringExtra(EXTRA_V2RAY_SHORT_ID) ?: ""

                    v2rayProfile = VpnProfile(
                        id = currentProfileId ?: java.util.UUID.randomUUID().toString(),
                        name = intent.getStringExtra(EXTRA_PROFILE_NAME) ?: "V2Ray",
                        serverAddress = serverIp,
                        port = serverPort,
                        protocol = currentProtocol!!,
                        username = username,
                        password = password,
                        skipCertificateVerification = skipCertVerify,
                        v2rayUuid = intent.getStringExtra(EXTRA_V2RAY_UUID) ?: "",
                        v2rayAlterId = intent.getIntExtra(EXTRA_V2RAY_ALTERID, 0),
                        v2raySecurity = intent.getStringExtra(EXTRA_V2RAY_SECURITY) ?: "auto",
                        vlessEncryption = intent.getStringExtra(EXTRA_VLESS_ENCRYPTION) ?: "none",
                        v2rayNetwork = intent.getStringExtra(EXTRA_V2RAY_NETWORK) ?: "tcp",
                        v2rayType = intent.getStringExtra(EXTRA_V2RAY_TYPE) ?: "none",
                        v2rayXhttpExtra = intent.getStringExtra("v2ray_xhttp_extra") ?: "",
                        v2rayHost = intent.getStringExtra(EXTRA_V2RAY_HOST) ?: "",
                        v2rayPath = intent.getStringExtra(EXTRA_V2RAY_PATH) ?: "",
                        v2rayTls = intent.getStringExtra(EXTRA_V2RAY_TLS) ?: "none",
                        v2raySni = intent.getStringExtra(EXTRA_V2RAY_SNI) ?: "",
                        v2rayAlpn = v2rayAlpn,
                        v2rayFp = v2rayFp,
                        v2rayFlow = v2rayFlow,
                        v2rayPbk = v2rayPbk,
                        v2rayShortId = v2raySid,
                        v2rayEch = intent.getStringExtra("v2ray_ech") ?: "",
                        hysteriaObfsMinPacketSize = intent.getIntExtra("hysteria_obfs_min", 512),
                        hysteriaObfsMaxPacketSize = intent.getIntExtra("hysteria_obfs_max", 1200),
                        hysteriaObfs = intent.getStringExtra("hysteria_obfs") ?: "none",
                        hysteriaObfsPassword = intent.getStringExtra("hysteria_obfs_password") ?: "",
                        hysteriaMport = intent.getStringExtra("hysteria_mport") ?: "",
                        hysteriaPinSha256 = intent.getStringExtra("hysteria_pin_sha256") ?: "",
                        tuicCongestionControl = intent.getStringExtra("tuic_congestion") ?: "bbr",
                        tuicUdpRelayMode = intent.getStringExtra("tuic_udp_relay_mode") ?: "native",
                        tuicZeroRttHandshake = intent.getBooleanExtra("tuic_zero_rtt", false),
                        tuicHeartbeat = intent.getStringExtra("tuic_heartbeat") ?: "",
                        anytlsIdleCheckInterval = intent.getStringExtra("anytls_idle_check") ?: "",
                        anytlsIdleTimeout = intent.getStringExtra("anytls_idle_timeout") ?: "",
                        anytlsMinIdleSession = intent.getIntExtra("anytls_min_idle", 0),
                        wgPrivateKey = intent.getStringExtra("wg_private_key") ?: "",
                        wgPublicKey = intent.getStringExtra("wg_public_key") ?: "",
                        wgPresharedKey = intent.getStringExtra("wg_preshared_key") ?: "",
                        wgAddress = intent.getStringExtra("wg_address") ?: "",
                        wgReserved = intent.getStringExtra("wg_reserved") ?: "",
                        wgKeepalive = intent.getIntExtra("wg_keepalive", 0),
                        mtu = mtu,
                        bypassIranRoutes = bypassIran,
                        bypassPrivateIps = bypassPrivateIps,
                        blockAds = blockAds,
                        blockMalware = blockMalware,
                        tlsFragment = tlsFragment,
                        tlsFragmentPackets = tlsFragmentPackets,
                        tlsFragmentLength = tlsFragmentLength,
                        tlsFragmentInterval = tlsFragmentInterval,
                        tlsRecordFragment = tlsRecordFragment,
                        customBypassDomains = customBypassDomains,
                        customBypassIps = customBypassIps
                    )
                    Log.d(TAG, "V2Ray profile: Proto=$currentProtocol, BypassIran=$bypassIran, BypassPrivateIps=$bypassPrivateIps")
                }
                
                val bufferSize = intent.getIntExtra(EXTRA_BUFFER_SIZE, 2 * 1024 * 1024)
                val tcpNoDelay = intent.getBooleanExtra(EXTRA_TCP_NODELAY, true)
                val disableDtls = intent.getBooleanExtra(EXTRA_DISABLE_DTLS, false)
                val useNative = intent.getBooleanExtra(EXTRA_USE_NATIVE, true)
                val openConnectGroup = intent.getStringExtra(EXTRA_OPENCONNECT_GROUP) ?: ""
                val openConnectGroupLabel = intent.getStringExtra(EXTRA_OPENCONNECT_GROUP_LABEL) ?: ""
                
                currentExcludedApps = intent.getStringArrayListExtra(EXTRA_EXCLUDED_APPS) ?: emptyList()
                val profileName = intent.getStringExtra(EXTRA_PROFILE_NAME) ?: "SecureVPN"
                
                Log.d(TAG, "Split Tunneling: ${currentExcludedApps.size} apps excluded")
                FileLogger.write("ACTION_CONNECT received. Starting connection...")
                
                connect(profileName, serverIp, serverPort, username, password, skipCertVerify, bufferSize, tcpNoDelay, disableDtls, mtu, useNative, openConnectGroup, openConnectGroupLabel)
            }
            ACTION_LAN_SHARE_CONFIG -> {
                val nextLan = LanShareSettings.fromIntent(intent) ?: runtimeLan
                runtimeLan = nextLan
                serviceScope?.launch {
                    if (_isRunning.value && nextLan?.enabled == true && !tunExcludedLan &&
                        !isDisconnecting.get() && !isCancellationRequested.get()
                    ) {
                        synchronized(routingLock) {
                            val profile = v2rayProfile
                            if (profile != null && singBoxEngine?.isRunning() == true) {
                                runCatching {
                                    Log.i(TAG, "Rebuilding TUN routes to exclude LAN/Hotspot subnets for LAN sharing")
                                    singBoxEngine?.reloadRouting(profile)
                                }.onFailure { Log.w(TAG, "Could not rebuild TUN routes for LAN sharing", it) }
                            }
                        }
                    }
                    syncLanProxy()
                }
                if(!_isRunning.value && !isConnecting.get()) stopSelf(startId)
            }
            ACTION_UI_VISIBILITY -> {
                if (!_isRunning.value && !isConnecting.get()) stopSelf(startId)
            }
            ACTION_LAN_SHARE_STATUS_REQUEST -> {
                // Read-only status request must never reconnect or keep an idle worker alive.
                if(_isRunning.value) { syncLanProxy(); publishLanStatus(force = true) } else {
                    publishLanStatus(force = true)
                    if(!isConnecting.get()) stopSelf(startId)
                }
            }
            ACTION_DISCONNECT -> {
                disconnect()
            }
            ACTION_RESTORE_NOTIFICATION -> {
                // Android 14+ permits dismissing ongoing notifications on unlocked devices.
                // Restore only this live session; never connect or resurrect a stopped service.
                if (VpnNotificationPolicy.shouldRestore(intent.getLongExtra("notification_session", -1),
                    notificationSession, _isRunning.value, isConnecting.get(),
                    serviceDestroyed || isDisconnecting.get() || isCancellationRequested.get())) {
                    restoreMissingNotification(intent.getLongExtra("notification_session", -1))
                } else if (!_isRunning.value && !isConnecting.get() && !isDisconnecting.get()) {
                    stopSelf(startId)
                }
            }
            ACTION_UPDATE_FAILOVER -> {
                val enabled = intent.getBooleanExtra("auto_failover", currentAutoFailover)
                val changed = enabled != currentAutoFailover
                currentAutoFailover = enabled
                if (_isRunning.value && !isDisconnecting.get() && !isCancellationRequested.get()) {
                    if (enabled) {
                        startFailoverWatchdog(SmartFailoverPolicy.INITIAL_GRACE_MS)
                        if (changed) {
                            sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                                putExtra(EXTRA_STATUS, "LOG")
                                putExtra("message", "Smart Auto-Failover enabled: monitoring active server for timeouts (~10s)")
                            })
                        }
                    } else {
                        stopFailoverWatchdog()
                        if (changed) {
                            sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                                putExtra(EXTRA_STATUS, "LOG")
                                putExtra("message", "Smart Auto-Failover disabled")
                            })
                        }
                    }
                } else if (!_isRunning.value && !isConnecting.get()) {
                    stopSelf(startId)
                }
            }
            ACTION_SWITCH_PROFILE -> {
                val targetId = intent.getStringExtra(EXTRA_PROFILE_ID)
                if (!targetId.isNullOrBlank() && _isRunning.value && !isDisconnecting.get() && !isCancellationRequested.get()) {
                    serviceScope?.launch(Dispatchers.IO) {
                        val saved = com.vpnapp.data.ProfileRepository.getInstance(applicationContext).loadProfiles()
                        val target = saved.firstOrNull { it.id == targetId && it.protocol.usesV2RaySettings }
                        if (target != null) {
                            hotSwapProfile(
                                target = target,
                                failoverFrom = null,
                                failoverReason = null,
                                failoverLatencyMs = 0
                            )
                        }
                    }
                } else if (!_isRunning.value && !isConnecting.get()) {
                    stopSelf(startId)
                }
            }
            ACTION_UPDATE_ROUTING -> {
                val newDns = TunnelDnsSettings.read(intent)
                serviceScope?.launch {
                    // Reload operations run serially with engine start/stop.
                    synchronized(routingLock) {
                        if (isDisconnecting.get() || isCancellationRequested.get()) return@synchronized
                        if (newDns != null) {
                            // Changing the IP family takes effect on the next connection.
                            runtimeDns = newDns.copy(preferIpv6 = runtimeDns?.preferIpv6 == true)
                        }
                        currentBypassIran = intent.getBooleanExtra("bypass_iran", currentBypassIran)
                        currentBypassPrivateIps = intent.getBooleanExtra("bypass_private_ips", currentBypassPrivateIps)
                        currentBlockAds = intent.getBooleanExtra("block_ads", currentBlockAds)
                        currentBlockMalware = intent.getBooleanExtra("block_malware", currentBlockMalware)
                        currentAutoFailover = intent.getBooleanExtra("auto_failover", currentAutoFailover)
                        currentTlsFragment = intent.getBooleanExtra("tls_fragment", currentTlsFragment)
                        intent.getStringExtra("tls_fragment_packets")?.let { currentTlsFragmentPackets = it }
                        intent.getStringExtra("tls_fragment_length")?.let { currentTlsFragmentLength = it }
                        intent.getStringExtra("tls_fragment_interval")?.let { currentTlsFragmentInterval = it }
                        currentTlsRecordFragment = intent.getBooleanExtra("tls_record_fragment", currentTlsRecordFragment)
                        intent.getStringExtra("chain_proxy_profile_id")?.let { currentChainProxyProfileId = it }
                        intent.getStringExtra("custom_bypass_domains")?.let {
                            currentCustomBypassDomains = TunnelPreferences.parseBypassDomains(it)
                        }
                        intent.getStringExtra("custom_bypass_ips")?.let {
                            currentCustomBypassIps = TunnelPreferences.parseBypassIps(it)
                        }
                        val profile = v2rayProfile ?: return@synchronized
                        val updated = profile.copy(
                            bypassIranRoutes = currentBypassIran,
                            bypassPrivateIps = currentBypassPrivateIps,
                            blockAds = currentBlockAds,
                            blockMalware = currentBlockMalware,
                            tlsFragment = currentTlsFragment,
                            tlsFragmentPackets = currentTlsFragmentPackets,
                            tlsFragmentLength = currentTlsFragmentLength,
                            tlsFragmentInterval = currentTlsFragmentInterval,
                            tlsRecordFragment = currentTlsRecordFragment,
                            customBypassDomains = currentCustomBypassDomains,
                            customBypassIps = currentCustomBypassIps
                        )
                        v2rayProfile = updated
                        try {
                            if (singBoxEngine?.isRunning() == true) {
                                singBoxEngine?.runtimeDns=runtimeDns
                                val chainEntry = resolveChainEntryProfile(updated)
                                singBoxEngine?.reloadRouting(updated, emptyList(), chainEntry)
                            }
                        } catch (e: Exception) {
                            sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                                putExtra(EXTRA_STATUS, STATUS_ERROR)
                                putExtra("message", "Could not apply routing settings: ${e.message}")
                            })
                            disconnect()
                        }
                    }
                    if (currentAutoFailover) startFailoverWatchdog(SmartFailoverPolicy.INITIAL_GRACE_MS)
                    else stopFailoverWatchdog()
                }
            }
            ACTION_REQUEST_STATE -> {
                // Respond with current VPN state (for UI sync when app resumes)
                if (isDisconnecting.get()) {
                    sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                        putExtra(EXTRA_STATUS, "DISCONNECTING")
                    })
                } else if (isConnecting.get()) {
                    sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                        putExtra(EXTRA_STATUS, "CONNECTING")
                    })
                } else if (_isRunning.value) {
                    sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                        putExtra(EXTRA_STATUS, STATUS_CONNECTED)
                        putExtra(EXTRA_PROFILE_ID, currentProfileId)
                        putExtra(EXTRA_PROFILE_NAME, currentProfileName)
                        putExtra(EXTRA_PROTOCOL, currentProtocol.name)
                        putExtra(EXTRA_PRIVATE_IP, _privateIp.value)
                        putExtra(EXTRA_SERVER_IP, _serverIp.value)
                        putExtra(EXTRA_PROFILE_NAME, currentProfileName)
                        putExtra(EXTRA_MTU, currentMtu)
                        com.vpnapp.vpn.singbox.ProbeEndpoint.active?.writeTo(this)
                        // Send persisted GeoIP data
                        putExtra(EXTRA_PUBLIC_IP, currentPublicIp)
                        putExtra(EXTRA_COUNTRY_CODE, currentCountryCode)
                        putExtra(EXTRA_ACTIVE_CORE, currentActiveCore)
                        writeFailoverExtras(this)
                    })
                    // Also send current stats
                    val totals = counters()
                    sendBroadcast(Intent(ACTION_VPN_STATS).setPackage(packageName).apply {
                        putExtra(EXTRA_RX_BYTES, totals.first)
                        putExtra(EXTRA_TX_BYTES, totals.second)
                        putExtra(EXTRA_TRANSPORT, nativeOpenConnectEngine?.getActiveTransport() ?: "TCP")
                        putExtra(EXTRA_CONNECTION_TIME, sessionClock.durationSeconds())
                    })
                } else {
                    sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                        putExtra(EXTRA_STATUS, STATUS_DISCONNECTED)
                    })
                }
            }
            ACTION_UPDATE_GEO_INFO -> {
                if (isDisconnecting.get() || isCancellationRequested.get() || !_isRunning.value) return START_NOT_STICKY
                val ip = intent.getStringExtra(EXTRA_PUBLIC_IP)
                val country = intent.getStringExtra(EXTRA_COUNTRY_CODE)
                if (ip != null) currentPublicIp = ip
                if (country != null) currentCountryCode = country
                
                // Update Notification
                val notificationManager = getSystemService(NotificationManager::class.java)
                notificationManager.notify(NOTIFICATION_ID, createNotification(currentProfileName, currentPublicIp, "Connected", currentCountryCode))
                
                Log.d(TAG, "GeoInfo updated in Service: IP=$currentPublicIp, Country=$currentCountryCode")
            }
        }
        return if (systemManaged || (Build.VERSION.SDK_INT >= 29 && isAlwaysOn)) START_STICKY else START_NOT_STICKY
    }
    
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                "VPN Connection",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows when VPN is connected"
                setShowBadge(false)
            }
            
            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager.createNotificationChannel(channel)
        }
    }
    
    private fun createNotification(profileName: String, serverIp: String, status: String = "Connected", countryCode: String? = null): Notification =
        VpnNotificationFactory.create(this, NOTIFICATION_CHANNEL_ID, profileName, serverIp, status, countryCode, notificationSession)

    private var currentProfileName: String = "SecureVPN"
    private var currentProfileId: String? = null
    private var notificationSession = 0L

    // Some devices drop an ongoing notice without delivering its delete PendingIntent.
    // All protocols share this watchdog; only a live, permitted session may post again.
    private fun startNotificationMonitor() {
        notificationMonitor?.cancel()
        val session = notificationSession
        notificationMonitor = serviceScope?.launch {
            while (isActive) {
                delay(15_000)
                runCatching { restoreMissingNotification(session) }.onFailure { Log.w(TAG,"Notification watchdog retry",it) }
            }
        }
    }

    private fun restoreMissingNotification(session: Long) = synchronized(notificationLock) {
        if (!VpnNotificationPolicy.shouldRestore(session, notificationSession,
                _isRunning.value, isConnecting.get(),
                serviceDestroyed || isDisconnecting.get() || isCancellationRequested.get())) return@synchronized
        val manager = getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return@synchronized
        if (manager.getNotificationChannel(NOTIFICATION_CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE)
            return@synchronized
        if (manager.activeNotifications.any { it.id == NOTIFICATION_ID &&
                it.notification.flags and Notification.FLAG_FOREGROUND_SERVICE != 0 && it.isOngoing }) return@synchronized
        try {
            val notice=createNotification(currentProfileName,currentPublicIp,
                if (_isRunning.value) "Connected" else "Connecting",currentCountryCode)
            if(Build.VERSION.SDK_INT>=34) startForeground(NOTIFICATION_ID,notice,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIFICATION_ID,notice)
        } catch (error: RuntimeException) {
            Log.w(TAG, "Could not restore ongoing VPN notification", error)
        }
    }

    private var connectionTimeoutJob: Job? = null
    
    private fun connect(profileName: String, serverIp: String, serverPort: Int, username: String, password: String, skipCertVerify: Boolean, bufferSize: Int, tcpNoDelay: Boolean, disableDtls: Boolean = false, mtu: Int = 1200, useNative: Boolean = true, openConnectGroup: String = "", openConnectGroupLabel: String = "") {
        usageSession=java.util.UUID.randomUUID().toString()
        clearFailoverMeta()
        rxBytes.set(0);txBytes.set(0)
        currentMtu = mtu
        currentProfileName = profileName
        currentPublicIp = serverIp // Use server IP as public IP until we get actual gateway
        currentCountryCode = null
        
        // Reset cancellation flag at start of new connection attempt
        isCancellationRequested.set(false)
        
        // Start 60-second connection timeout (increased from 15s for debugging)
        connectionTimeoutJob?.cancel()
        connectionTimeoutJob = serviceScope?.launch {
            delay(60_000)
            if (isConnecting.get() && !_isRunning.value && !isCancellationRequested.get()) {
                Log.w(TAG, "Connection timeout (60s) - forcing disconnect")
                FileLogger.write("Connection timeout (60s) - forcing disconnect")
                sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                    putExtra(EXTRA_STATUS, STATUS_ERROR)
                    putExtra("message", "Connection timeout - server not responding")
                })
                disconnect()
            }
        }
        
        // Bound the setup lock; a successfully established session releases it immediately.
        try {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "SecureVPN::VpnWakeLock"
            )
            if (BuildConfig.CONNECTED_CPU_LOCK) wakeLock?.acquire()
            else wakeLock?.acquire(60_000L)
            val isIgnoring = powerManager.isIgnoringBatteryOptimizations(packageName)
            Log.d(TAG, "WakeLock acquired: ${wakeLock?.isHeld}, Battery Optimization Ignored: $isIgnoring")
            FileLogger.write("WakeLock acquired: ${wakeLock?.isHeld}, Battery Optimization Ignored: $isIgnoring")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to acquire WakeLock", e)
        }
        
        // Acquire WiFiLock for stable WiFi connection
        try {
            val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifiLock = wifiManager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "SecureVPN::VpnWifiLock")
            wifiLock?.acquire()
            Log.d(TAG, "WiFiLock acquired")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to acquire WiFiLock", e)
        }
        
        // Start foreground service first
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                 startForeground(NOTIFICATION_ID, createNotification(profileName, serverIp, "Connecting..."), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                 startForeground(NOTIFICATION_ID, createNotification(profileName, serverIp, "Connecting..."))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start foreground service", e)
            disconnect()
            return 
        }
        
        startNotificationMonitor()
        startSessionMonitor()
        registerPowerStateReceiver()

        // Initialize connection timer (will be set to current time when connected)
        connectionStartTime = 0L
        sessionClock.clear()
        
        serviceScope?.launch {
            try {
                when (currentProtocol) {
                    VpnProtocol.SSTP -> connectSstp(serverIp, serverPort, username, password, skipCertVerify, bufferSize, tcpNoDelay)
                    VpnProtocol.OPENCONNECT -> connectOpenConnect(serverIp, serverPort, username, password, skipCertVerify, bufferSize, tcpNoDelay, disableDtls, mtu, useNative, openConnectGroup, openConnectGroupLabel)
                    VpnProtocol.IKEV2 -> {
                        Log.i(TAG, "IKEv2 is managed via Android VpnManager, stopping VpnService worker")
                        disconnect()
                    }
                    VpnProtocol.VLESS, VpnProtocol.VMESS, VpnProtocol.TROJAN,
                    VpnProtocol.SHADOWSOCKS, VpnProtocol.HYSTERIA2,
                    VpnProtocol.TUIC, VpnProtocol.ANYTLS, VpnProtocol.WIREGUARD -> {
                        if (v2rayProfile != null) {
                            connectV2Ray(v2rayProfile!!)
                        } else {
                            Log.e(TAG, "V2Ray Profile missing")
                            disconnect()
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Connection failed", e)
                disconnect()
            }
        }
    }
    
    private fun connectSstp(serverIp: String, serverPort: Int, username: String, password: String, skipCertVerify: Boolean, bufferSize: Int, tcpNoDelay: Boolean) {
        Log.d(TAG, "Starting SSTP connection to $serverIp:$serverPort with buffer ${bufferSize/1024}KB, tcpNoDelay=$tcpNoDelay")
        
        // Broadcast Connecting
        sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
            putExtra(EXTRA_STATUS, STATUS_CONNECTING)
        })
        
        sstpEngine = SstpEngine(
            serverAddress = serverIp,
            serverPort = serverPort,
            username = username,
            password = password,
            skipCertificateVerification = skipCertVerify,
            bufferSize = bufferSize,
            tcpNoDelay = tcpNoDelay,
            requestedMtu = currentMtu
        )
        
        val callback = object : SstpEngine.SstpCallback {
            override fun onLog(message: String) {
                Log.d(TAG, "SSTP: $message")
                // Broadcast LOG to UI
                sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                    putExtra(EXTRA_STATUS, "LOG")
                    putExtra("message", message)
                })
            }
            
            override fun onError(message: String) {
                Log.e(TAG, "SSTP Error: $message")
                sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                    putExtra(EXTRA_STATUS, STATUS_ERROR)
                    putExtra("message", message)
                })
                disconnect()
            }
            
            override fun onConnected(privateIp: String, serverIpAddr: String, dnsServers: List<String>) {
                Log.d(TAG, "SSTP Connected! Private IP: $privateIp, Server: $serverIpAddr")
                val effectiveMtu = sstpEngine?.tunnelMtu ?: currentMtu
                currentMtu = effectiveMtu
                
                // CRITICAL: Cancel the connection timeout immediately
                connectionTimeoutJob?.cancel()
                connectionTimeoutJob = null
                isConnecting.set(false)
                
                _privateIp.value = privateIp
                _serverIp.value = serverIpAddr
                
                // Broadcast Connected
                sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                    putExtra(EXTRA_STATUS, STATUS_CONNECTED)
                        putExtra(EXTRA_PROFILE_ID, currentProfileId)
                        putExtra(EXTRA_PROFILE_NAME, currentProfileName)
                        putExtra(EXTRA_PROTOCOL, currentProtocol.name)
                    putExtra(EXTRA_PRIVATE_IP, privateIp)
                    putExtra(EXTRA_SERVER_IP, serverIpAddr)
                    putExtra(EXTRA_MTU, effectiveMtu)
                })
                
                // Establish VPN Interface
                sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                    putExtra(EXTRA_STATUS, "LOG")
                    putExtra("message", "TRACE: Launching establishVpnInterface coroutine...")
                })
                
                serviceScope?.launch {
                    sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                        putExtra(EXTRA_STATUS, "LOG")
                        putExtra("message", "TRACE: Coroutine started. Calling establishVpnInterface...")
                    })
                    establishVpnInterface(privateIp, serverIpAddr, dnsServers, effectiveMtu)
                }
            }
            
            override fun onDataPacket(data: ByteArray) {
                // Write received data to VPN interface
                try {
                    rxBytes.addAndGet(data.size.toLong())
                    val fd = vpnInterface?.fileDescriptor
                    if (fd != null && fd.valid()) {
                        FileOutputStream(fd).write(data)
                    }
                } catch (e: Exception) {
                    if (_isRunning.value) Log.e(TAG, "Error writing to VPN", e)
                }
            }
            
            override fun onDisconnected() {
                Log.d(TAG, "SSTP Disconnected")
                sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                    putExtra(EXTRA_STATUS, STATUS_DISCONNECTED)
                })
                sstpEngine = null // Prevent recursion
                disconnect()
            }
        }
        
        // Connect blocks, so launch it
        serviceScope?.launch {
            sstpEngine?.connect(callback) { socket ->
                 // Critical: Protect the socket from VPN routing to avoid loops
                 val protected = protectSocket(socket)
                 if (!protected) {
                     Log.w(TAG, "Failed to protect SSTP socket!")
                     FileLogger.write("CRITICAL: Failed to protect SSTP socket! Routing loop imminent.")
                 }
                 protected
            }
        }
    }
    private var currentExcludedApps: List<String> = emptyList()
    private var currentBypassIran: Boolean = false
    private var currentBypassPrivateIps: Boolean = true
    private var currentBlockAds: Boolean = false
    private var currentBlockMalware: Boolean = false
    private var currentAutoFailover: Boolean = false
    private var currentTlsFragment: Boolean = false
    private var currentTlsFragmentPackets: String = "tlshello"
    private var currentTlsFragmentLength: String = "10-50"
    private var currentTlsFragmentInterval: String = "10-20"
    private var currentTlsRecordFragment: Boolean = false
    private var currentChainProxyProfileId: String = ""
    private var currentCustomBypassDomains: List<String> = emptyList()
    private var currentCustomBypassIps: List<String> = emptyList()

    private fun resolveChainEntryProfile(active: VpnProfile): VpnProfile? {
        val id = currentChainProxyProfileId.trim()
        if (id.isEmpty() || id == active.id || !active.protocol.usesV2RaySettings) return null
        val saved = com.vpnapp.data.ProfileRepository.getInstance(applicationContext).loadProfiles()
        return saved.firstOrNull { cand ->
            cand.id == id && cand.protocol.usesV2RaySettings &&
                com.vpnapp.data.TunnelEncryptionPolicy.blockingReason(cand) == null
        }
    }

    private fun clearFailoverMeta() {
        failoverFromId = null
        failoverFromName = null
        failoverReason = null
        failoverLatencyMs = 0
        failoverTimestamp = 0L
    }

    private fun writeFailoverExtras(intent: Intent) {
        val fromId = failoverFromId
        val fromName = failoverFromName
        if (!fromId.isNullOrBlank() && !fromName.isNullOrBlank()) {
            intent.putExtra(EXTRA_FAILOVER_FROM_ID, fromId)
            intent.putExtra(EXTRA_FAILOVER_FROM_NAME, fromName)
            intent.putExtra(EXTRA_FAILOVER_REASON, failoverReason ?: "Timed out (~10s)")
            intent.putExtra(EXTRA_FAILOVER_LATENCY, failoverLatencyMs)
            intent.putExtra(EXTRA_FAILOVER_TIMESTAMP, failoverTimestamp)
        }
    }

    private fun stopFailoverWatchdog() {
        failoverWatchdogJob?.cancel()
        failoverWatchdogJob = null
    }

    private fun isScreenInteractive(): Boolean = runCatching {
        getSystemService(PowerManager::class.java)?.isInteractive != false
    }.getOrDefault(true)

    /**
     * Probes the active tunnel end-to-end by racing two independent HTTPS 204 endpoints
     * through the authenticated local `app-probe` proxy. Returns true if EITHER responds 200/204.
     */
    private suspend fun probeActiveTunnel(probe: com.vpnapp.vpn.singbox.ProbeEndpoint): Boolean = coroutineScope {
        val endpoints = listOf(
            "https://www.gstatic.com/generate_204",
            "https://cp.cloudflare.com/generate_204"
        )
        val channel = kotlinx.coroutines.channels.Channel<Boolean>(capacity = endpoints.size)
        val jobs = endpoints.map { endpoint ->
            launch(Dispatchers.IO) {
                val ok = withTimeoutOrNull(SmartFailoverPolicy.PROBE_TIMEOUT_MS.toLong() + 400L) {
                    runCatching {
                        com.vpnapp.util.cancellableProbe { resources ->
                            val reg: (java.net.Socket) -> Unit = { s -> resources.register { s.close() } }
                            com.vpnapp.util.ProbeHttp.open(java.net.URL(endpoint), registerSocket = reg) { host, port ->
                                probe.connect(host, port, reg).apply {
                                    soTimeout = SmartFailoverPolicy.PROBE_TIMEOUT_MS
                                }
                            }.use { http ->
                                http.get(keepAlive = false).status in listOf(200, 204)
                            }
                        }
                    }.getOrDefault(false)
                } == true
                channel.trySend(ok)
            }
        }
        try {
            var remaining = endpoints.size
            while (remaining > 0) {
                if (channel.receive()) return@coroutineScope true
                remaining--
            }
            false
        } finally {
            jobs.forEach { it.cancel() }
            channel.close()
        }
    }

    /**
     * Tests candidate backup servers directly over the physical network via `VpnService.protect(fd)`
     * while keeping `tun0` up (zero traffic leaks, compatible with Always-On VPN).
     */
    private suspend fun findBestBackupCandidate(candidates: List<VpnProfile>): Pair<VpnProfile, Int>? = coroutineScope {
        val sem = kotlinx.coroutines.sync.Semaphore(4)
        val deferred = candidates.map { cand ->
            async(Dispatchers.IO) {
                sem.acquire()
                try {
                    if (isDisconnecting.get() || isCancellationRequested.get() || serviceDestroyed) {
                        cand to -1
                    } else {
                        val ms = com.vpnapp.vpn.singbox.SingBoxDelayTester.testProfileDelay(
                            context = applicationContext,
                            profile = cand,
                            targetUrl = "https://www.gstatic.com/generate_204",
                            quickCheck = true,
                            protectFd = { fd -> protect(fd) },
                            skipLibboxSetup = true
                        )
                        cand to ms
                    }
                } finally {
                    sem.release()
                }
            }
        }
        deferred.awaitAll()
            .filter { it.second > 0 }
            .minByOrNull { it.second }
    }

    /**
     * Seamlessly switches the live sing-box / Xray connection to [target] without dropping `tun0`.
     */
    private suspend fun hotSwapProfile(
        target: VpnProfile,
        failoverFrom: VpnProfile?,
        failoverReason: String?,
        failoverLatencyMs: Int
    ): Boolean {
        if (!failoverSwitchInProgress.compareAndSet(false, true)) return false
        try {
            if (serviceDestroyed || isDisconnecting.get() || isCancellationRequested.get() || !_isRunning.value) {
                return false
            }
            val updatedTarget = target.copy(
                mtu = currentMtu,
                bypassIranRoutes = currentBypassIran,
                bypassPrivateIps = currentBypassPrivateIps,
                blockAds = currentBlockAds,
                blockMalware = currentBlockMalware,
                tlsFragment = currentTlsFragment,
                tlsFragmentPackets = currentTlsFragmentPackets,
                tlsFragmentLength = currentTlsFragmentLength,
                tlsFragmentInterval = currentTlsFragmentInterval,
                tlsRecordFragment = currentTlsRecordFragment,
                customBypassDomains = currentCustomBypassDomains,
                customBypassIps = currentCustomBypassIps
            )
            val chainEntry = resolveChainEntryProfile(updatedTarget)
            val chainForcesSingBox = chainEntry != null &&
                (!VpnCoreEngine.supportsXray(chainEntry.protocol) || updatedTarget.protocol == VpnProtocol.WIREGUARD)
            val desiredEngine = if (chainForcesSingBox) ActiveCoreEngine.SINGBOX
                else VpnCoreEngine.resolve(updatedTarget, currentCoreMode)

            var newXrayPort: Int? = null
            var startedXray: XrayEngine? = null
            if (desiredEngine == ActiveCoreEngine.XRAY && XrayEngine.isAvailable(applicationContext)) {
                val dns = runtimeDns ?: TunnelDnsSettings.fromPreferences(
                    applicationContext.getSharedPreferences("vpn_app_prefs", Context.MODE_PRIVATE)
                )
                val cleanAddr = updatedTarget.serverAddress.removeSurrounding("[", "]")
                val isIp = cleanAddr.matches(Regex("^\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}$")) || ':' in cleanAddr
                val resolvedAddr = if (isIp) cleanAddr else SingBoxConfigGenerator.resolveServerAddress(
                    cleanAddr, applicationContext, dns.preferIpv6
                )
                val resolvedChainAddr = chainEntry?.let { c ->
                    val cClean = c.serverAddress.removeSurrounding("[", "]")
                    val cIsIp = cClean.matches(Regex("^\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}$")) || ':' in cClean
                    if (cIsIp) cClean else SingBoxConfigGenerator.resolveServerAddress(cClean, applicationContext, dns.preferIpv6)
                }
                val xray = XrayEngine(
                    context = applicationContext,
                    protectFd = { fd -> protect(fd) },
                    onLog = { msg ->
                        sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                            putExtra(EXTRA_STATUS, "LOG")
                            putExtra("message", msg)
                        })
                    }
                )
                try {
                    newXrayPort = xray.start(
                        updatedTarget,
                        resolvedServerAddress = resolvedAddr,
                        chainEntryProfile = chainEntry,
                        resolvedChainAddress = resolvedChainAddr
                    )
                    startedXray = xray
                } catch (err: Exception) {
                    xray.stop()
                    Log.w(TAG, "Hot-swap Xray start failed; falling back to sing-box", err)
                }
            }

            synchronized(routingLock) {
                if (serviceDestroyed || isDisconnecting.get() || isCancellationRequested.get() || singBoxEngine?.isRunning() != true) {
                    startedXray?.stop()
                    return false
                }
                val oldXray = xrayEngine
                xrayEngine = startedXray
                currentActiveCore = VpnCoreEngine.displayLabel(
                    if (newXrayPort != null) ActiveCoreEngine.XRAY else ActiveCoreEngine.SINGBOX
                )
                singBoxEngine?.runtimeDns = runtimeDns
                singBoxEngine?.switchProfileAndReload(
                    profile = updatedTarget,
                    upstreamSocksPort = newXrayPort,
                    chainEntryProfile = if (newXrayPort == null) chainEntry else null
                )
                runCatching { oldXray?.stop() }

                v2rayProfile = updatedTarget
                currentProfileId = updatedTarget.id
                currentProfileName = updatedTarget.name
                currentProtocol = updatedTarget.protocol
                _serverIp.value = updatedTarget.serverAddress
                currentPublicIp = ""
                currentCountryCode = null

                if (failoverFrom != null) {
                    failoverFromId = failoverFrom.id
                    failoverFromName = failoverFrom.name
                    this.failoverReason = failoverReason ?: "Timed out (~10s)"
                    this.failoverLatencyMs = failoverLatencyMs
                    failoverTimestamp = System.currentTimeMillis()
                } else {
                    clearFailoverMeta()
                }
            }

            val statusSubtitle = if (failoverFrom != null) {
                "Failover from ${failoverFrom.name}"
            } else {
                "Connected"
            }
            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager.notify(
                NOTIFICATION_ID,
                createNotification(updatedTarget.name, updatedTarget.serverAddress, statusSubtitle)
            )

            sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                putExtra(EXTRA_STATUS, STATUS_CONNECTED)
                putExtra(EXTRA_PROFILE_ID, updatedTarget.id)
                putExtra(EXTRA_PROFILE_NAME, updatedTarget.name)
                putExtra(EXTRA_PROTOCOL, updatedTarget.protocol.name)
                putExtra(EXTRA_PRIVATE_IP, "172.19.0.1")
                putExtra(EXTRA_SERVER_IP, updatedTarget.serverAddress)
                putExtra(EXTRA_MTU, currentMtu)
                putExtra(EXTRA_ACTIVE_CORE, currentActiveCore)
                writeFailoverExtras(this)
                com.vpnapp.vpn.singbox.ProbeEndpoint.active?.writeTo(this)
            })

            val logMsg = if (failoverFrom != null) {
                "Smart Failover: Switched from \"${failoverFrom.name}\" to \"${updatedTarget.name}\" (${failoverLatencyMs}ms) after ~10s timeout"
            } else {
                "Switched back to \"${updatedTarget.name}\""
            }
            sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                putExtra(EXTRA_STATUS, "LOG")
                putExtra("message", logMsg)
            })
            Log.i(TAG, logMsg)
            FileLogger.write(logMsg)
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Profile hot-swap failed: ${e.message}", e)
            sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                putExtra(EXTRA_STATUS, "LOG")
                putExtra("message", "Smart Failover switch failed: ${e.message}")
            })
            return false
        } finally {
            failoverSwitchInProgress.set(false)
        }
    }

    private fun startFailoverWatchdog(initialGraceMs: Long = SmartFailoverPolicy.INITIAL_GRACE_MS) {
        stopFailoverWatchdog()
        if (!currentAutoFailover || !currentProtocol.usesV2RaySettings) return
        failoverWatchdogJob = serviceScope?.launch(Dispatchers.IO) {
            delay(initialGraceMs)
            var consecutiveFailures = 0
            while (isActive && _isRunning.value && !isDisconnecting.get() && !isCancellationRequested.get() && !serviceDestroyed) {
                if (!currentAutoFailover) {
                    consecutiveFailures = 0
                    break
                }
                val probe = com.vpnapp.vpn.singbox.ProbeEndpoint.active
                val active = v2rayProfile
                if (probe == null || active == null || !active.protocol.usesV2RaySettings || failoverSwitchInProgress.get()) {
                    consecutiveFailures = 0
                    delay(2_000L)
                    continue
                }
                val startedAt = android.os.SystemClock.elapsedRealtime()
                val healthy = probeActiveTunnel(probe)
                if (!isActive || !_isRunning.value || isDisconnecting.get() || isCancellationRequested.get() || !currentAutoFailover) {
                    break
                }
                if (healthy) {
                    consecutiveFailures = 0
                    val interval = if (isScreenInteractive()) {
                        SmartFailoverPolicy.HEALTHY_INTERVAL_INTERACTIVE_MS
                    } else {
                        SmartFailoverPolicy.HEALTHY_INTERVAL_IDLE_MS
                    }
                    delay(interval)
                } else {
                    consecutiveFailures++
                    if (consecutiveFailures == 2) {
                        sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                            putExtra(EXTRA_STATUS, "LOG")
                            putExtra("message", "Smart Failover: \"${active.name}\" not responding (2/3 checks)...")
                        })
                    }
                    if (consecutiveFailures >= SmartFailoverPolicy.FAILURE_THRESHOLD) {
                        consecutiveFailures = 0
                        val saved = com.vpnapp.data.ProfileRepository.getInstance(applicationContext).loadProfiles()
                        val candidates = SmartFailoverPolicy.selectBackupCandidates(
                            active = active,
                            savedProfiles = saved,
                            chainProxyProfileId = currentChainProxyProfileId
                        )
                        if (candidates.isEmpty()) {
                            sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                                putExtra(EXTRA_STATUS, "LOG")
                                putExtra("message", "Smart Failover: \"${active.name}\" timed out, but no backup servers are available.")
                            })
                            delay(SmartFailoverPolicy.NO_BACKUP_COOLDOWN_MS)
                            continue
                        }
                        sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                            putExtra(EXTRA_STATUS, "LOG")
                            putExtra("message", "Smart Failover: \"${active.name}\" timed out (~10s). Testing ${candidates.size} backup servers...")
                        })
                        val best = findBestBackupCandidate(candidates)
                        if (!isActive || !_isRunning.value || isDisconnecting.get() || isCancellationRequested.get()) {
                            break
                        }
                        if (best != null) {
                            val switched = hotSwapProfile(
                                target = best.first,
                                failoverFrom = active,
                                failoverReason = "Timed out (~10s)",
                                failoverLatencyMs = best.second
                            )
                            delay(if (switched) SmartFailoverPolicy.POST_SWITCH_GRACE_MS else SmartFailoverPolicy.NO_BACKUP_COOLDOWN_MS)
                        } else {
                            sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                                putExtra(EXTRA_STATUS, "LOG")
                                putExtra("message", "Smart Failover: No backup servers responded (internet may be offline). Staying on \"${active.name}\".")
                            })
                            delay(SmartFailoverPolicy.NO_BACKUP_COOLDOWN_MS)
                        }
                    } else {
                        val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
                        delay(SmartFailoverPolicy.retryDelayMs(elapsed))
                    }
                }
            }
        }
    }
    
    private suspend fun establishVpnInterface(privateIp: String, serverAddr: String, dnsServers: List<String>, mtu: Int = 1400) {
        // Broadcast that we are establishing interface
        sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
            putExtra(EXTRA_STATUS, "LOG")
            putExtra("message", "Establishing VPN Interface...")
        })
        try {
            val excludeLan = currentBypassPrivateIps || (runtimeLan?.enabled == true)
            tunExcludedLan = excludeLan
            val builder = Builder()
                .setSession("SecureVPN - $serverAddr")
                .addAddress(privateIp, 24)
                .setMtu(mtu) // Use server's MTU directly
                .setBlocking(true) // Blocking mode forces read() to wait for data (0 latnecy)

            if (excludeLan && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                VpnPrivateRouteExcluder.PUBLIC_IPV4_ROUTES.forEach { (addr, prefixLen) ->
                    builder.addRoute(addr, prefixLen)
                }
            } else {
                builder.addRoute("0.0.0.0", 0)
            }
            
            val useServerDns = runtimeDns?.useLegacyServerDns == true
            val serverDnsAdded = if (useServerDns) {
                dnsServers.distinct().filterNot { ':' in it }.count { dns ->
                    try {
                        builder.addDnsServer(dns)
                        true
                    } catch (e: IllegalArgumentException) {
                        Log.w(TAG, "VPN server supplied an invalid DNS address", e)
                        false
                    }
                } > 0
            } else false
            if (!serverDnsAdded) {
                TunnelDns.GOOGLE_IPS.forEach { builder.addDnsServer(it) }
            }
            
            // NOTE: We no longer exclude our own app from VPN.
            // VPN control sockets are protected via protectSocket() and protect(fd),
            // so routing loops are prevented. This allows GeoIP queries to go through
            // the VPN tunnel for accurate public IP detection.
            
            // Split Tunneling: Exclude user-selected apps
            currentExcludedApps.forEach { appPackage ->
                try {
                    builder.addDisallowedApplication(appPackage)
                    Log.d(TAG, "Excluded app from VPN: $appPackage")
                } catch (e: Exception) {
                    Log.w(TAG, "Could not exclude app: $appPackage")
                }
            }

            // Exclude private/LAN/hotspot IP ranges on Android 13+ when LAN bypass or LAN sharing is enabled
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && excludeLan) {
                VpnPrivateRouteExcluder.PRIVATE_EXCLUDES.forEach { (addr, prefixLen) ->
                    try {
                        val ipPrefix = android.net.IpPrefix(java.net.InetAddress.getByName(addr), prefixLen)
                        builder.excludeRoute(ipPrefix)
                        Log.d(TAG, "Excluded private route: $addr/$prefixLen")
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to exclude private route $addr/$prefixLen: ${e.message}")
                    }
                }
            }
            
            FileLogger.write("Builder configured. Calling establish()...")
            sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                putExtra(EXTRA_STATUS, "LOG")
                putExtra("message", "TRACE: Calling builder.establish()...")
            })
            
            vpnInterface = builder.establish()
            
            FileLogger.write("builder.establish() returned: $vpnInterface")
            sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                putExtra(EXTRA_STATUS, "LOG")
                putExtra("message", "TRACE: builder.establish() returned.")
            })
            
            if (vpnInterface != null) {
                _isRunning.value = true
                markConnectionStarted()
                recordSuccessfulSessionStart()
                
                // Initialize cached output stream for writing received packets to VPN
                vpnOutputStream = FileOutputStream(vpnInterface!!.fileDescriptor)
                
                val notificationManager = getSystemService(NotificationManager::class.java)
                notificationManager.notify(NOTIFICATION_ID, createNotification(currentProfileName, serverAddr, "Connected"))
                Log.i(TAG, "VPN interface established. Private IP: $privateIp, MTU: $mtu")
                FileLogger.write("VPN interface established successfully.") // ADDED
                
                // Start Stats Broadcaster for ALL protocols
                startStatsBroadcaster()
                
                
                // Start data receive loop (if using Java engine)
                openConnectEngine?.let { engine ->
                    // Only start packet forwarding (Java-side TUN read) if NOT using native engine
                    // Native engine reads from TUN directly via JNI
                    Log.d(TAG, "Starting Java-based packet forwarding...")
                    startPacketForwarding()
                    
                    serviceScope?.launch(Dispatchers.IO) {
                        Log.d(TAG, "Starting OpenConnect data receive loop...")
                        engine.startDataLoop()
                    }
                }
                
                // For Native engine, we pass the FD directly
                nativeOpenConnectEngine?.let { engine ->
                    Log.d(TAG, "Starting Native engine tunnel...")
                    val fd = vpnInterface?.fd ?: -1
                    FileLogger.write("Starting Native engine tunnel with FD: $fd")
                    if (fd != -1) {
                        engine.startTunnel(fd)
                    } else {
                        Log.e(TAG, "Invalid FD for native engine")
                        FileLogger.write("Invalid FD for native engine")
                    }
                }
                
                // CRITICAL: Start packet forwarding for SSTP (reads from TUN and sends to server)
                sstpEngine?.let { engine ->
                    Log.d(TAG, "Starting SSTP packet forwarding...")
                    FileLogger.write("Starting SSTP packet forwarding...")
                    startPacketForwarding()
                }
            } else {
                Log.e(TAG, "Failed to establish VPN interface (result was null)")
                FileLogger.write("Failed to establish VPN interface (result was null)")
                sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                    putExtra(EXTRA_STATUS, STATUS_ERROR)
                    putExtra("message", "Interface creation failed (null)")
                })
                disconnect()
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Error establishing VPN interface", t)
            FileLogger.write("Error establishing VPN interface: ${t.message}")
            FileLogger.logException(t)
            sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                putExtra(EXTRA_STATUS, STATUS_ERROR)
                putExtra("message", "Interface Error: ${t.message}")
            })
            disconnect()
        }
    }
    

    
    private suspend fun connectOpenConnect(serverIp: String, serverPort: Int, username: String, password: String, skipCertVerify: Boolean, bufferSize: Int, tcpNoDelay: Boolean, disableDtls: Boolean = false, mtu: Int = 1200, useNative: Boolean = true, openConnectGroup: String = "", openConnectGroupLabel: String = "") {
        // Guard is now in onStartCommand. Just log entry.
        Log.d(TAG, "Starting OpenConnect connection to $serverIp:$serverPort (Native: $useNative, Group: $openConnectGroup) with MTU $mtu")
        FileLogger.write("connectOpenConnect() entered")
        
        try {
            // Broadcast Connecting
            sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                putExtra(EXTRA_STATUS, STATUS_CONNECTING)
            })
            
            this.useNativeEngine = useNative

            // Check protocol and route accordingly

            if (useNative) {
                val profile = VpnProfile(id=currentProfileId ?: "openconnect", name=currentProfileName,
                    serverAddress=serverIp, port=serverPort, protocol=VpnProtocol.OPENCONNECT,
                    username=username, password=password, skipCertificateVerification=skipCertVerify,
                    openConnectGroup=openConnectGroup, openConnectGroupLabel=openConnectGroupLabel,
                    disableDtls=disableDtls, mtu=mtu, bypassIranRoutes=currentBypassIran,
                    bypassPrivateIps=currentBypassPrivateIps, blockAds=currentBlockAds,
                    blockMalware=currentBlockMalware)
                v2rayProfile=profile
                connectV2Ray(profile)

            } else {
                // Legacy Java Engine
                val engine = com.vpnapp.vpn.openconnect.OpenConnectEngine(
                    serverAddress = serverIp,
                    serverPort = serverPort,
                    username = username,
                    password = password,
                    skipCertificateVerification = skipCertVerify,
                    bufferSize = bufferSize,
                    tcpNoDelay = tcpNoDelay,
                    disableDtls = disableDtls,
                    requestedMtu = mtu,
                    authGroup = openConnectGroup.ifBlank { openConnectGroupLabel }
                )
                this.openConnectEngine = engine
                
                val callback = object : com.vpnapp.vpn.openconnect.OpenConnectEngine.OpenConnectCallback {
                    override fun onLog(message: String) {
                        Log.d(TAG, "OpenConnect: $message")
                        sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                            putExtra(EXTRA_STATUS, "LOG")
                            putExtra("message", message)
                        })
                    }
                    
                    override fun onError(message: String) {
                        Log.e(TAG, "OpenConnect Error: $message")
                        sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                            putExtra(EXTRA_STATUS, STATUS_ERROR)
                            putExtra("message", message)
                        })
                        disconnect()
                    }
                    
                    override fun onConnected(privateIp: String, serverIpAddr: String, dnsServers: List<String>, mtu: Int, splitExcludes: List<String>, splitIncludes: List<String>) {
                        Log.d(TAG, "OpenConnect Connected. IP: $privateIp, MTU: $mtu")
                        _privateIp.value = privateIp
                        _serverIp.value = serverIpAddr
                        
                        sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                            putExtra(EXTRA_STATUS, STATUS_CONNECTED)
                        putExtra(EXTRA_PROFILE_ID, currentProfileId)
                        putExtra(EXTRA_PROFILE_NAME, currentProfileName)
                        putExtra(EXTRA_PROTOCOL, currentProtocol.name)
                            putExtra(EXTRA_PRIVATE_IP, privateIp)
                            putExtra(EXTRA_SERVER_IP, serverIpAddr)
                            putExtra(EXTRA_MTU, mtu)
                        })
                        
                        // Note: This non-native OpenConnect engine doesn't support split routing yet
                        serviceScope?.launch {
                             establishVpnInterface(privateIp, serverIpAddr, dnsServers, mtu)
                        }
                    }
                    
                    override fun onDataPacket(data: ByteArray) {
                        try {
                            rxBytes.addAndGet(data.size.toLong())
                            vpnOutputStream?.write(data)
                        } catch (e: Exception) {
                            if (_isRunning.value) Log.e(TAG, "Error writing to VPN interface", e)
                        }
                    }
                    
                    override fun onDisconnected() {
                        Log.d(TAG, "OpenConnect Disconnected")
                        sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                            putExtra(EXTRA_STATUS, STATUS_DISCONNECTED)
                        })
                        openConnectEngine = null
                        disconnect()
                    }
                }
                
                engine.connect(callback)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in connection flow", e)
            disconnect()
        } finally {
            isConnecting.set(false)
        }
    }
    
    private suspend fun connectSoftEther(serverIp: String, serverPort: Int, username: String, password: String, bufferSize: Int = 2 * 1024 * 1024, tcpNoDelay: Boolean = true) {
        // SoftEther implementation
        // For now, fallback to SSTP (SoftEther server supports SSTP)
        Log.w(TAG, "SoftEther native not yet implemented, using SSTP")
        connectSstp(serverIp, serverPort, username, password, true, bufferSize, tcpNoDelay)
    }
    

    
    private fun protectSocket(socket: java.net.Socket): Boolean {
        // 1. Try standard VpnService.protect()
        if (protect(socket)) {
            Log.d(TAG, "Socket protected via VpnService.protect()")
            return true
        }
        
        // 2. Fallback: Bind to active network (Android M+)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            val cm = getSystemService(android.net.ConnectivityManager::class.java)
            val activeNetwork = cm.activeNetwork
            if (activeNetwork != null) {
                try {
                    activeNetwork.bindSocket(socket)
                    Log.d(TAG, "Socket protected via Network.bindSocket($activeNetwork)")
                    return true
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to bind socket to network", e)
                }
            } else {
                 Log.w(TAG, "No active network to bind socket to.")
            }
        }
        
        return false
    }

    override fun onDestroy() {
        serviceDestroyed = true
        isCancellationRequested.set(true)
        isDisconnecting.set(true)
        serviceScope?.cancel()
        // Never perform a potentially blocking native close on Android's main thread.
        beginShutdown()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        runCatching { restoreMissingNotification(notificationSession) }
        super.onTaskRemoved(rootIntent)
    }
    override fun onRevoke() { disconnect() }



    // Helper methods for V2Ray
    private fun updateState(state: ConnectionState, message: String? = null) {
        val statusString = when(state) {
            ConnectionState.CONNECTING -> "Connecting"
            ConnectionState.CONNECTED -> "Connected"
            ConnectionState.DISCONNECTED -> "Disconnected"
            ConnectionState.ERROR -> "Error"
            else -> state.name
        }
        val intent = Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
            putExtra(EXTRA_STATUS, statusString)
            if (message != null) putExtra("message", message)
        }
        sendBroadcast(intent)
    }

    private fun log(level: LogLevel, message: String) {
        when(level) {
            LogLevel.INFO -> Log.i(TAG, "V2Ray: $message")
            LogLevel.ERROR -> Log.e(TAG, "V2Ray: $message")
            else -> Log.d(TAG, "V2Ray: $message")
        }
        FileLogger.write("V2Ray: $message")
    }

    // ============================================================================================
    // Sing-box Integration for V2Ray Protocols (VLESS, VMess, Trojan, Shadowsocks)
    // ============================================================================================

    private fun connectV2Ray(profile: VpnProfile) {
        serviceScope?.launch(Dispatchers.IO) {
            if (serviceDestroyed || isCancellationRequested.get() || isDisconnecting.get()) return@launch
            try {
                updateState(ConnectionState.CONNECTING)
                val targetProfile = v2rayProfile ?: profile
                val chainEntry = resolveChainEntryProfile(targetProfile)
                val chainForcesSingBox = chainEntry != null &&
                    (!VpnCoreEngine.supportsXray(chainEntry.protocol) || targetProfile.protocol == VpnProtocol.WIREGUARD)
                val desiredEngine = if (chainForcesSingBox) ActiveCoreEngine.SINGBOX
                    else VpnCoreEngine.resolve(targetProfile, currentCoreMode)
                var xrayPort: Int? = null
                var startedXray: XrayEngine? = null

                if (desiredEngine == ActiveCoreEngine.XRAY) {
                    if (XrayEngine.isAvailable(applicationContext)) {
                        log(LogLevel.INFO, "Starting Xray-core ${VpnCoreEngine.XRAY_VERSION} for ${targetProfile.protocol.displayName}...")
                        val dns = runtimeDns ?: TunnelDnsSettings.fromPreferences(
                            applicationContext.getSharedPreferences("vpn_app_prefs", Context.MODE_PRIVATE)
                        )
                        val cleanAddr = targetProfile.serverAddress.removeSurrounding("[", "]")
                        val isIp = cleanAddr.matches(Regex("^\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}$")) || ':' in cleanAddr
                        val resolvedAddr = if (isIp) cleanAddr else SingBoxConfigGenerator.resolveServerAddress(
                            cleanAddr, applicationContext, dns.preferIpv6
                        )
                        val xray = XrayEngine(
                            context = applicationContext,
                            protectFd = { fd -> protect(fd) },
                            onLog = { msg ->
                                sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                                    putExtra(EXTRA_STATUS, "LOG")
                                    putExtra("message", msg)
                                })
                            }
                        )
                        val resolvedChainAddr = chainEntry?.let { c ->
                            val cClean = c.serverAddress.removeSurrounding("[", "]")
                            val cIsIp = cClean.matches(Regex("^\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}$")) || ':' in cClean
                            if (cIsIp) cClean else SingBoxConfigGenerator.resolveServerAddress(cClean, applicationContext, dns.preferIpv6)
                        }
                        try {
                            xrayPort = xray.start(
                                targetProfile,
                                resolvedServerAddress = resolvedAddr,
                                chainEntryProfile = chainEntry,
                                resolvedChainAddress = resolvedChainAddr
                            )
                            startedXray = xray
                        } catch (xrayErr: Exception) {
                            xray.stop()
                            if (currentCoreMode == VpnCoreMode.AUTO) {
                                Log.w(TAG, "Xray-core startup failed in Auto mode; falling back to sing-box", xrayErr)
                                log(LogLevel.WARNING, "Xray-core unavailable (${xrayErr.message}); falling back to sing-box ${VpnCoreEngine.SINGBOX_VERSION}")
                                sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                                    putExtra(EXTRA_STATUS, "LOG")
                                    putExtra("message", "Xray-core fallback -> sing-box: ${xrayErr.message}")
                                })
                            } else {
                                throw xrayErr
                            }
                        }
                    } else if (currentCoreMode == VpnCoreMode.XRAY) {
                        throw IllegalStateException("Bundled Xray-core binary is unavailable on this device")
                    }
                }

                currentActiveCore = VpnCoreEngine.displayLabel(
                    if (xrayPort != null) ActiveCoreEngine.XRAY else ActiveCoreEngine.SINGBOX
                )
                log(LogLevel.INFO, "Starting $currentActiveCore connection for ${targetProfile.protocol.displayName}...")

                val engine = SingBoxEngine(applicationContext, object : SingBoxEngine.SingBoxCallback {
                    override fun onStarted() {
                        if (isCancellationRequested.get() || isDisconnecting.get()) return
                        _privateIp.value = "172.19.0.1"
                        _serverIp.value = profile.serverAddress
                        Log.i(TAG, "Sing-box started successfully")
                        FileLogger.write("Sing-box started successfully")
                        
                        markConnectionStarted()
                        _isRunning.value = true
                        recordSuccessfulSessionStart()
                        
                        // Cancel connection timeout
                        connectionTimeoutJob?.cancel()
                        connectionTimeoutJob = null
                        isConnecting.set(false)
                        
                        // Broadcast connected state
                        sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                            putExtra(EXTRA_STATUS, STATUS_CONNECTED)
                        putExtra(EXTRA_PROFILE_ID, currentProfileId)
                        putExtra(EXTRA_PROFILE_NAME, currentProfileName)
                        putExtra(EXTRA_PROTOCOL, currentProtocol.name)
                            putExtra(EXTRA_PRIVATE_IP, "172.19.0.1")
                            putExtra(EXTRA_SERVER_IP, profile.serverAddress)
                            putExtra(EXTRA_PROFILE_NAME, profile.name)
                            putExtra(EXTRA_MTU, currentMtu)
                            putExtra(EXTRA_ACTIVE_CORE, currentActiveCore)
                            com.vpnapp.vpn.singbox.ProbeEndpoint.active?.writeTo(this)
                        })
                        
                        // Update notification
                        val notificationManager = getSystemService(NotificationManager::class.java)
                        notificationManager.notify(NOTIFICATION_ID, createNotification(
                            profile.name, 
                            profile.serverAddress, 
                            "Connected"
                        ))
                        
                        // Start stats broadcaster
                        startStatsBroadcaster()
                        if (currentAutoFailover && currentProtocol.usesV2RaySettings) {
                            sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                                putExtra(EXTRA_STATUS, "LOG")
                                putExtra("message", "Smart Auto-Failover armed: staying on selected server unless it times out (~10s)")
                            })
                            startFailoverWatchdog(SmartFailoverPolicy.INITIAL_GRACE_MS)
                        }
                    }

                    override fun onStopped() {
                        Log.d(TAG, "Sing-box stopped")
                        FileLogger.write("Sing-box stopped")
                        if (!isDisconnecting.get()) disconnect()
                    }

                    override fun onError(message: String) {
                        if (isCancellationRequested.get() || isDisconnecting.get()) return
                        Log.e(TAG, "Sing-box error: $message")
                        FileLogger.write("Sing-box error: $message")
                        
                        sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                            putExtra(EXTRA_STATUS, STATUS_ERROR)
                            putExtra("message", message)
                        })
                        
                        updateState(ConnectionState.ERROR, message)
                        disconnect()
                    }

                    override fun onLog(message: String) {
                        Log.d(TAG, "Sing-box: $message")
                        FileLogger.write("Sing-box: $message")
                        
                        sendBroadcast(Intent(ACTION_VPN_STATUS).setPackage(packageName).apply {
                            putExtra(EXTRA_STATUS, "LOG")
                            putExtra("message", message)
                        })
                    }

                    override fun requestVpnInterface(
                        address: String,
                        prefix: Int,
                        ipv6Address: Pair<String, Int>?,
                        dnsServers: List<String>,
                        mtu: Int
                    ): ParcelFileDescriptor? {
                        if (serviceDestroyed || isCancellationRequested.get() || isDisconnecting.get()) return null
                        if (isCancellationRequested.get() || isDisconnecting.get()) return null
                        currentMtu = mtu
                        Log.d(TAG, "Sing-box requesting VPN interface: $address/$prefix, MTU=$mtu")
                        FileLogger.write("Sing-box requesting VPN interface: $address/$prefix, MTU=$mtu")
                        
                        try {
                            val excludeLan = currentBypassPrivateIps || (runtimeLan?.enabled == true)
                            tunExcludedLan = excludeLan
                            val builder = Builder()
                                .setSession("RahaVPN - ${profile.serverAddress}")
                                .addAddress(address, prefix)
                                .setMtu(mtu)
                                .setBlocking(true)

                            if (excludeLan && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                VpnPrivateRouteExcluder.PUBLIC_IPV4_ROUTES.forEach { (routeAddr, routePrefix) ->
                                    builder.addRoute(routeAddr, routePrefix)
                                }
                            } else {
                                builder.addRoute("0.0.0.0", 0)
                            }

                            // VpnService blocks families that have no addresses, routes or DNS.
                            ipv6Address?.let { (ip, prefixLength) ->
                                builder.addAddress(ip, prefixLength).addRoute("::", 0)
                            }

                            // Add DNS servers
                            val effectiveDns = dnsServers.filter { ipv6Address != null || ':' !in it }
                                .ifEmpty { TunnelDns.GOOGLE_IPS }
                            effectiveDns.forEach { dns ->
                                try {
                                    builder.addDnsServer(dns)
                                } catch (e: Exception) {
                                    Log.w(TAG, "Failed to add DNS $dns: ${e.message}")
                                }
                            }

                            // Split Tunneling: Exclude user-selected apps
                            currentExcludedApps.forEach { appPackage ->
                                try {
                                    builder.addDisallowedApplication(appPackage)
                                } catch (e: Exception) {
                                    Log.w(TAG, "Could not exclude app: $appPackage")
                                }
                            }

                            // Exclude private/LAN/hotspot IP ranges on Android 13+ when LAN bypass or LAN sharing is enabled
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && excludeLan) {
                                VpnPrivateRouteExcluder.PRIVATE_EXCLUDES.forEach { (routeAddr, routePrefix) ->
                                    try {
                                        val ipPrefix = android.net.IpPrefix(java.net.InetAddress.getByName(routeAddr), routePrefix)
                                        builder.excludeRoute(ipPrefix)
                                        Log.d(TAG, "Excluded private route for sing-box: $routeAddr/$routePrefix")
                                    } catch (e: Exception) {
                                        Log.w(TAG, "Failed to exclude private route $routeAddr/$routePrefix: ${e.message}")
                                    }
                                }
                                if (ipv6Address != null) {
                                    VpnPrivateRouteExcluder.PRIVATE_IPV6_EXCLUDES.forEach { (routeAddr, routePrefix) ->
                                        try {
                                            val ipPrefix = android.net.IpPrefix(java.net.InetAddress.getByName(routeAddr), routePrefix)
                                            builder.excludeRoute(ipPrefix)
                                        } catch (e: Exception) {
                                            Log.w(TAG, "Failed to exclude IPv6 private route $routeAddr/$routePrefix: ${e.message}")
                                        }
                                    }
                                }
                            }

                            // Note: VPN app is NOT excluded so that GeoIP checks go through the tunnel.
                            // Sing-box uses protectSocket() to bypass the tunnel for its own outbound connections.

                            synchronized(tunnelLock) {
                                if (serviceDestroyed || isCancellationRequested.get() || isDisconnecting.get()) return null
                                val nextInterface = builder.establish()
                                if (serviceDestroyed || isCancellationRequested.get() || isDisconnecting.get()) {
                                    nextInterface?.close()
                                    return null
                                }
                                val previousInterface = vpnInterface
                                vpnInterface = nextInterface
                                previousInterface?.close()
                            }
                            
                            if (vpnInterface != null) {
                                Log.i(TAG, "VPN interface established for sing-box")
                                FileLogger.write("VPN interface established for sing-box")
                            }
                            
                            return vpnInterface
                            
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to create VPN interface", e)
                            FileLogger.logException(e)
                            return null
                        }
                    }

                    override fun protectSocket(fd: Int): Boolean {
                        val result = protect(fd)
                        Log.d(TAG, "protectSocket($fd) = $result")
                        return result
                    }
                })

                synchronized(routingLock) {
                    if (!serviceDestroyed && !isCancellationRequested.get() && !isDisconnecting.get()) {
                        xrayEngine = startedXray
                        singBoxEngine = engine
                        engine.runtimeDns = runtimeDns
                        engine.start(
                            v2rayProfile ?: profile,
                            upstreamSocksPort = xrayPort,
                            failoverCandidates = emptyList(),
                            chainEntryProfile = if (xrayPort == null) chainEntry else null
                        )
                    } else {
                        startedXray?.stop()
                    }
                }

            } catch (e: Exception) {
                Log.e(TAG, "Sing-box connection failed", e)
                FileLogger.logException(e)
                log(LogLevel.ERROR, "Sing-box connection failed: ${e.message}")
                updateState(ConnectionState.ERROR, e.message)
                disconnect()
            }
        }
    }
}

