package com.vpnapp.ui.screens

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.vpnapp.ui.theme.*
import com.vpnapp.ui.tv.tvFocusHighlight
import com.vpnapp.ui.tv.tvTextFieldNavigation
import com.vpnapp.util.LocalNetworkInfo
import com.vpnapp.vpn.LanProxyProtocol
import com.vpnapp.vpn.LanProxyStatus
import com.vpnapp.vpn.LanShareSettings
import com.vpnapp.vpn.VpnConnectionService

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NetworkToolsScreen(alwaysOn: Boolean, lockdown: Boolean, connected: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var share by remember { mutableStateOf(LanShareSettings.read(context)) }
    var port by remember { mutableStateOf(share.port.toString()) }
    var protocol by remember { mutableStateOf(share.protocol) }
    var socksAuthentication by remember { mutableStateOf(share.socksAuthentication) }
    var username by remember { mutableStateOf(share.username) }
    var password by remember { mutableStateOf(share.password) }
    var error by remember { mutableStateOf<String?>(null) }
    var showPassword by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(false) }
    var showProtection by remember { mutableStateOf(false) }
    var runtimeStatus by remember { mutableStateOf<LanProxyStatus?>(null) }
    var addresses by remember { mutableStateOf(LocalNetworkInfo.addresses(context, true)) }
    val owner = LocalLifecycleOwner.current

    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                addresses = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    LocalNetworkInfo.addresses(context, true)
                }
                kotlinx.coroutines.delay(5000)
            }
        }
    }

    fun requestStatus() {
        runCatching {
            context.startService(
                Intent(context, VpnConnectionService::class.java)
                    .setAction(VpnConnectionService.ACTION_LAN_SHARE_STATUS_REQUEST)
            )
        }.onFailure {
            error = "Could not read proxy status. Reopen Network tools while the app is visible."
        }
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                intent?.let(LanProxyStatus::read)?.let { runtimeStatus = it }
            }
        }
        androidx.core.content.ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(VpnConnectionService.ACTION_LAN_SHARE_STATUS),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
        )
        requestStatus()
        onDispose { context.unregisterReceiver(receiver) }
    }

    LaunchedEffect(owner, connected, share.enabled) {
        if (!connected || !share.enabled) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                kotlinx.coroutines.delay(2500)
                requestStatus()
            }
        }
    }

    fun save(enabled: Boolean, applyEdits: Boolean = true) {
        runCatching {
            val settings = if (applyEdits) {
                LanShareSettings(
                    enabled = enabled,
                    port = port.toIntOrNull() ?: throw IllegalArgumentException("Choose a port from 1024 to 65535"),
                    username = username,
                    password = password,
                    protocol = protocol,
                    socksAuthentication = socksAuthentication
                )
            } else {
                share.copy(enabled = enabled)
            }
            LanShareSettings.save(context, settings)
            share = LanShareSettings.read(context)
            port = share.port.toString()
            protocol = share.protocol
            socksAuthentication = share.socksAuthentication
            username = share.username
            password = share.password
            // The VPN runs in a separate process; always send the snapshot even when UI connection state is stale.
            context.startService(
                Intent(context, VpnConnectionService::class.java)
                    .setAction(VpnConnectionService.ACTION_LAN_SHARE_CONFIG)
                    .also { share.writeTo(it) }
            )
        }.onSuccess { error = null }.onFailure { error = it.message ?: "Enter a valid port" }
    }

    fun copyValue(label: String, value: String) {
        clipboard.setText(AnnotatedString(value))
        Toast.makeText(context, "$label copied", Toast.LENGTH_SHORT).show()
    }

    val statusDotColor = when (runtimeStatus?.state) {
        "LISTENING" -> ConnectedGreen
        "ERROR" -> DisconnectedRed
        "WAITING" -> ConnectingAmber
        else -> if (share.enabled) ConnectingAmber else CurrentTextMuted
    }

    val protocolDisplay = when (runtimeStatus?.protocol) {
        "MIXED" -> "HTTP & SOCKS5"
        "HTTP" -> "HTTP"
        "SOCKS5" -> "SOCKS5"
        else -> share.protocol.label
    }

    val statusText = when (runtimeStatus?.state) {
        "LISTENING" -> "Listening · $protocolDisplay · port ${runtimeStatus!!.port}"
        "ERROR" -> "Proxy could not start"
        "WAITING" -> if (connected) "Starting proxy…" else "Connect VPN first to start sharing"
        "OFF" -> "Sharing is off"
        else -> if (share.enabled) "Checking proxy status…" else "Sharing is off"
    }

    Scaffold(
        containerColor = CurrentBackground,
        topBar = {
            TopAppBar(
                title = { Text("Network tools") },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.tvFocusHighlight(CircleShape)
                    ) {
                        Icon(Icons.Default.ArrowBack, "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = CurrentBackground)
            )
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .padding(horizontal = 16.dp)
                .imePadding()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Simplified LAN / Hotspot VPN Sharing Card
            Card(colors = CardDefaults.cardColors(containerColor = CurrentCard)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Share VPN over LAN", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Share over Wi-Fi or Hotspot · HTTP & SOCKS5",
                                style = MaterialTheme.typography.bodySmall,
                                color = CurrentTextSecondary
                            )
                        }
                        Switch(
                            checked = share.enabled,
                            onCheckedChange = { save(it, applyEdits = false) },
                            modifier = Modifier.testTag("lan_enabled")
                        )
                    }

                    // Live status pill + refresh icon
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(CurrentSurfaceVariant)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(statusDotColor)
                            )
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.testTag("lan_runtime_status")
                            )
                        }
                        IconButton(
                            onClick = { requestStatus() },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Default.Refresh,
                                contentDescription = "Refresh proxy status",
                                modifier = Modifier.size(18.dp),
                                tint = CurrentTextSecondary
                            )
                        }
                    }

                    // Connection details box (IP + Port + quick copy)
                    Surface(
                        color = CurrentSurfaceVariant,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (addresses.isEmpty()) {
                                Text(
                                    "Connect to Wi-Fi or enable your phone's Hotspot to get a LAN address.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CurrentTextSecondary
                                )
                            } else {
                                addresses.forEachIndexed { idx, ip ->
                                    if (idx > 0) Divider(color = CurrentCard)
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                if (idx == 0) "Proxy address" else "Alternate address",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = CurrentTextSecondary
                                            )
                                            Text(
                                                text = "$ip:${share.port}",
                                                style = MaterialTheme.typography.titleMedium.copy(
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.SemiBold
                                                ),
                                                color = CurrentTextPrimary
                                            )
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            OutlinedButton(
                                                onClick = { copyValue("IP", ip) },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                modifier = Modifier.height(34.dp)
                                            ) {
                                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("IP", style = MaterialTheme.typography.labelSmall)
                                            }
                                            FilledTonalButton(
                                                onClick = { copyValue("IP:Port", "$ip:${share.port}") },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                modifier = Modifier.height(34.dp)
                                            ) {
                                                Text("Copy", style = MaterialTheme.typography.labelSmall)
                                            }
                                        }
                                    }
                                }
                            }

                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "Port: ${share.port}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = CurrentTextSecondary
                                )
                                Text(
                                    "Mode: ${share.protocol.label}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = CurrentTextSecondary
                                )
                            }

                            Text(
                                when {
                                    share.protocol == LanProxyProtocol.HTTP ->
                                        "On the other device, set Manual / HTTP proxy to the IP and port above."
                                    share.protocol == LanProxyProtocol.SOCKS5 && share.socksAuthentication ->
                                        "Enter the IP, port, username and password in a SOCKS5 client on the other device."
                                    share.protocol == LanProxyProtocol.SOCKS5 ->
                                        "Enter the IP and port in a SOCKS5 client on the other device (no password needed)."
                                    share.socksAuthentication ->
                                        "Works with both HTTP and SOCKS5 on the same port. SOCKS5 requires username & password."
                                    else ->
                                        "Works with both HTTP and SOCKS5 on the same port — enter IP and port on the other device (no password needed)."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = CurrentTextSecondary
                            )
                        }
                    }

                    // Live counters & actionable errors
                    runtimeStatus?.takeIf { it.state == "LISTENING" }?.let { status ->
                        Text(
                            "Incoming connections: ${status.accepted} · Forwarded: ${status.forwarded}",
                            style = MaterialTheme.typography.bodySmall,
                            color = CurrentTextSecondary,
                            modifier = Modifier.testTag("lan_runtime_counts")
                        )
                        if (status.accepted == 0) {
                            Text(
                                "Waiting for another device. If it cannot reach this phone on Wi-Fi, disable router AP/client isolation or reconnect VPN once.",
                                style = MaterialTheme.typography.bodySmall,
                                color = CurrentTextMuted
                            )
                        }
                    }

                    runtimeStatus?.lastError?.let {
                        Text(
                            it,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("lan_runtime_error")
                        )
                    }

                    error?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }

                    // Collapsible Advanced Settings (Port, Protocol Mode, Optional Password)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { showAdvanced = !showAdvanced }
                            .padding(vertical = 6.dp)
                            .testTag("lan_advanced_toggle"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "Advanced settings (port, mode, password)",
                            style = MaterialTheme.typography.labelLarge,
                            color = CurrentAccent
                        )
                        Icon(
                            if (showAdvanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (showAdvanced) "Hide advanced settings" else "Show advanced settings",
                            tint = CurrentAccent
                        )
                    }

                    AnimatedVisibility(visible = showAdvanced) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Proxy mode", style = MaterialTheme.typography.labelLarge)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                LanProxyProtocol.entries.forEach { choice ->
                                    val chipLabel = when (choice) {
                                        LanProxyProtocol.MIXED -> "Auto (All)"
                                        LanProxyProtocol.HTTP -> "HTTP"
                                        LanProxyProtocol.SOCKS5 -> "SOCKS5"
                                    }
                                    FilterChip(
                                        selected = protocol == choice,
                                        onClick = { protocol = choice; error = null },
                                        label = { Text(chipLabel) },
                                        modifier = Modifier.testTag("lan_protocol_${choice.name}")
                                    )
                                }
                            }

                            if (protocol != LanProxyProtocol.HTTP) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "Require SOCKS5 username & password",
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Switch(
                                        checked = socksAuthentication,
                                        onCheckedChange = { socksAuthentication = it; error = null },
                                        modifier = Modifier.testTag("lan_socks_auth")
                                    )
                                }
                                if (socksAuthentication) {
                                    OutlinedTextField(
                                        value = username,
                                        onValueChange = { username = it; error = null },
                                        label = { Text("SOCKS5 username") },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                                        modifier = Modifier.fillMaxWidth().testTag("lan_username").tvTextFieldNavigation()
                                    )
                                    OutlinedTextField(
                                        value = password,
                                        onValueChange = { password = it; error = null },
                                        label = { Text("SOCKS5 password") },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(
                                            keyboardType = KeyboardType.Password,
                                            autoCorrectEnabled = false
                                        ),
                                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                        trailingIcon = {
                                            IconButton(onClick = { showPassword = !showPassword }) {
                                                Icon(
                                                    if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                                    if (showPassword) "Hide password" else "Show password"
                                                )
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth().testTag("lan_password").tvTextFieldNavigation()
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = port,
                                onValueChange = { port = it.filter(Char::isDigit).take(5) },
                                label = { Text("Proxy port · 1024–65535") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth().testTag("lan_port").tvTextFieldNavigation()
                            )

                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = { save(share.enabled, applyEdits = true) },
                                    modifier = Modifier.testTag("lan_save")
                                ) {
                                    Text("Save LAN settings")
                                }
                                TextButton(onClick = { requestStatus() }) {
                                    Text("Refresh status")
                                }
                            }

                            Text(
                                "Use only on a trusted Wi-Fi or Hotspot. TCP proxy only; sharing stops automatically when VPN disconnects.",
                                style = MaterialTheme.typography.bodySmall,
                                color = CurrentTextSecondary
                            )
                        }
                    }
                }
            }

            Card(colors = CardDefaults.cardColors(containerColor = CurrentCard)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Kill Switch", style = MaterialTheme.typography.titleMedium)
                    Text(if (lockdown) "ON · Android blocks connections outside VPN" else "Not enabled in Android settings")
                    Text(
                        if (alwaysOn) "Always-on VPN is enabled" else "Always-on VPN is not enabled",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "Android can block Internet traffic if the VPN drops, the app stops or the phone restarts. Enable both Always-on VPN and Block connections without VPN for SecureVPN. Save a profile by connecting it once first.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "While blocking is enabled, disconnecting the VPN blocks Internet access. Apps excluded from VPN may also lose access. Turn this off in Android VPN settings when you want to use the Internet directly.",
                        style = MaterialTheme.typography.bodySmall,
                        color = CurrentTextSecondary
                    )
                    Button(onClick = { showProtection = true }) { Text("Configure Android Kill Switch") }
                }
            }

            Card(colors = CardDefaults.cardColors(containerColor = CurrentCard)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("VPN notification", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Keep SecureVPN notifications allowed. Some phones also require allowing background activity in battery settings.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    TextButton(
                        onClick = {
                            context.startActivity(
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                            )
                        }
                    ) { Text("Notification settings") }
                    TextButton(
                        onClick = {
                            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        }
                    ) { Text("Battery settings") }
                }
            }

            Spacer(Modifier.height(12.dp))
        }
    }

    if (showProtection) {
        AlertDialog(
            onDismissRequest = { showProtection = false },
            title = { Text("Enable system protection") },
            text = {
                Text("Select the gear next to SecureVPN, then enable Always-on VPN and Block connections without VPN. Android requires you to change these settings yourself.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showProtection = false
                        context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS))
                    }
                ) { Text("Open VPN settings") }
            },
            dismissButton = {
                TextButton(onClick = { showProtection = false }) { Text("Cancel") }
            }
        )
    }
}
