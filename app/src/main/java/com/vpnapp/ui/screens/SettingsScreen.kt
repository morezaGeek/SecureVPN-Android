package com.vpnapp.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.foundation.background
import com.vpnapp.ui.components.appClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vpnapp.BuildConfig
import com.vpnapp.data.VpnProtocol
import com.vpnapp.ui.components.ProtocolSelectorCard
import com.vpnapp.ui.theme.*
import com.vpnapp.ui.tv.rememberTvTextFieldEditState
import com.vpnapp.ui.tv.tvFocusHighlight
import com.vpnapp.ui.tv.tvTextFieldNavigation
import com.vpnapp.update.CoreReleaseStatus
import com.vpnapp.update.CoreUpdateChecker
import com.vpnapp.update.CoreUpdateReport
import com.vpnapp.vpn.TunnelPreferences
import com.vpnapp.vpn.singbox.IranRulesManager
import com.vpnapp.vpn.singbox.IranRulesProgress
import com.vpnapp.vpn.singbox.IranRulesStatus
import com.vpnapp.vpn.singbox.TunnelDns
import com.vpnapp.vpn.xray.VpnCoreEngine
import com.vpnapp.vpn.xray.VpnCoreMode
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    bufferSize: Int,
    tcpNoDelay: Boolean,
    mtuSize: Int,
    onMtuSizeChange: (Int) -> Unit,
    v2rayMtuSize: Int,
    onV2RayMtuSizeChange: (Int) -> Unit,
    coreEngineMode: VpnCoreMode = VpnCoreMode.AUTO,
    onCoreEngineModeChange: (VpnCoreMode) -> Unit = {},
    bypassIran: Boolean,
    bypassPrivateIps: Boolean,
    blockAds: Boolean = false,
    blockMalware: Boolean = false,
    autoFailover: Boolean = false,
    autoConnectOnLaunch: Boolean = false,
    autoConnectOnBoot: Boolean = false,
    tlsFragment: Boolean = false,
    tlsRecordFragment: Boolean = false,
    chainProxyProfileId: String = "",
    availableProfiles: List<com.vpnapp.data.VpnProfile> = emptyList(),
    selectedProfileId: String? = null,
    forceXhttpStreamUp: Boolean,
    onForceXhttpStreamUpChange: (Boolean) -> Unit,
    excludedApps: List<String>,
    onBufferSizeChange: (Int) -> Unit,
    onTcpNoDelayChange: (Boolean) -> Unit,
    onBypassIranChange: (Boolean) -> Unit,
    onBypassPrivateIpsChange: (Boolean) -> Unit,
    onBlockAdsChange: (Boolean) -> Unit = {},
    onBlockMalwareChange: (Boolean) -> Unit = {},
    onAutoFailoverChange: (Boolean) -> Unit = {},
    onAutoConnectOnLaunchChange: (Boolean) -> Unit = {},
    onAutoConnectOnBootChange: (Boolean) -> Unit = {},
    onTlsFragmentChange: (Boolean) -> Unit = {},
    onTlsRecordFragmentChange: (Boolean) -> Unit = {},
    onChainProxyProfileIdChange: (String) -> Unit = {},
    customBypassDomains: String = "",
    customBypassIps: String = "",
    onCustomBypassSave: (String, String) -> Unit = { _, _ -> },
    appLanguage: com.vpnapp.ui.i18n.AppLanguage = com.vpnapp.ui.i18n.AppLanguage.SYSTEM,
    onAppLanguageChange: (com.vpnapp.ui.i18n.AppLanguage) -> Unit = {},
    onExportSvpnBackup: (String) -> Unit = {},
    onImportSvpnBackup: (String) -> Unit = {},
    onIranRulesUpdated: () -> Unit = {},
    onNavigateToSplitTunnel: () -> Unit,
    onOpenPrivacyPolicy: () -> Unit = {},
    onNavigateBack: () -> Unit,
    tunnelDnsUrl: String = TunnelDns.DEFAULT_URL,
    useFakeIp: Boolean = TunnelDns.DEFAULT_FAKE_IP,
    useLegacyServerDns: Boolean = false,
    onTunnelDnsUrlChange: (String) -> Unit = {},
    onUseFakeIpChange: (Boolean) -> Unit = {},
    onUseLegacyServerDnsChange: (Boolean) -> Unit = {},
    preferIpv6: Boolean = false,
    onPreferIpv6Change: (Boolean) -> Unit = {},
    onNetworkTools: () -> Unit = {},
    onUsageHistory: () -> Unit = {},
    onCheckForUpdates: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val strings = com.vpnapp.ui.i18n.LocalAppStrings.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var batteryUnrestricted by remember {
        mutableStateOf(
            runCatching {
                context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
            }.getOrDefault(false)
        )
    }
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                batteryUnrestricted = runCatching {
                    context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
                }.getOrDefault(false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var notifications by remember { mutableStateOf(true) }
    var dnsDraft by remember(tunnelDnsUrl) { mutableStateOf(tunnelDnsUrl) }
    var dnsError by remember { mutableStateOf<String?>(null) }
    
    CompactSettingsTypography {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(CurrentBackground)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Top bar
        TopAppBar(
            title = {
                Text(
                    text = strings.settingsTitle,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = CurrentTextPrimary
                )
            },
            navigationIcon = {
                IconButton(
                    onClick = onNavigateBack,
                    modifier = Modifier.tvFocusHighlight(androidx.compose.foundation.shape.CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.Default.ArrowBack,
                        contentDescription = "Back",
                        tint = CurrentTextPrimary
                    )
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = androidx.compose.ui.graphics.Color.Transparent
            )
        )
        
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            SettingsSection(title = strings.languageTitle) {
                var langExpanded by remember { mutableStateOf(false) }
                Box {
                    SettingsItem(
                        title = strings.languageTitle,
                        subtitle = "${appLanguage.displayName} · ${strings.languageSubtitle}",
                        icon = Icons.Default.Translate,
                        onClick = { langExpanded = true }
                    )
                    DropdownMenu(
                        expanded = langExpanded,
                        onDismissRequest = { langExpanded = false },
                        modifier = Modifier.background(CurrentSurface)
                    ) {
                        com.vpnapp.ui.i18n.AppLanguage.entries.forEach { lang ->
                            DropdownMenuItem(
                                text = { Text(lang.displayName, color = CurrentTextPrimary) },
                                onClick = {
                                    onAppLanguageChange(lang)
                                    langExpanded = false
                                }
                            )
                        }
                    }
                }
            }

            SettingsSection(title = strings.networkAndUsage) {
                SettingsItem(title="Share VPN over LAN & Kill Switch", subtitle="Proxy port, local sharing and Android protection",
                    icon=Icons.Default.Router, onClick=onNetworkTools)
                SettingsItem(title="History of Usage", subtitle="Daily, weekly and custom date ranges",
                    icon=Icons.Default.History, onClick=onUsageHistory)
            }
            // Connection settings
            SettingsSection(title = strings.connectionSection) {
                // Bypass Iran Routes (top priority routing switch)
                SettingsToggle(
                    title = "Bypass Iran Routes",
                    subtitle = if (bypassIran) "Gov, bank, payment & Iran-hosted IPs go direct · Foreign .ir stays on VPN" else "Iranian sites go through VPN · LAN is separate",
                    icon = Icons.Default.Public,
                    checked = bypassIran,
                    onCheckedChange = onBypassIranChange
                )

                Divider(color = CurrentSurfaceVariant)

                SettingsToggle(
                    title = "Block Ads & Trackers",
                    subtitle = if (blockAds) "Blocking global & Iranian ad domains and ad-server IPs" else "Reject ad & tracker domains at DNS and routing layers",
                    icon = Icons.Default.Block,
                    checked = blockAds,
                    onCheckedChange = onBlockAdsChange
                )

                Divider(color = CurrentSurfaceVariant)

                SettingsToggle(
                    title = "Block Malware & Phishing",
                    subtitle = if (blockMalware) "Blocking known phishing, malware & cryptominer domains/IPs" else "Protect against malware, phishing & cryptominers",
                    icon = Icons.Default.GppGood,
                    checked = blockMalware,
                    onCheckedChange = onBlockMalwareChange
                )

                Divider(color = CurrentSurfaceVariant)

                IranRoutingRulesInlineCard(onRulesUpdated = onIranRulesUpdated)

                Divider(color = CurrentSurfaceVariant)

                SettingsToggle(
                    title = "Bypass LAN",
                    subtitle = if (bypassPrivateIps) "Local network devices (e.g. 192.168.x.x) are reachable" else "Local network traffic is routed through VPN",
                    icon = Icons.Default.Router,
                    checked = bypassPrivateIps,
                    onCheckedChange = onBypassPrivateIpsChange
                )

                Divider(color = CurrentSurfaceVariant)

                SettingsToggle(
                    title = "Smart Auto-Failover",
                    subtitle = if (autoFailover) "Stays on your selected server while healthy; switches to a working backup only after ~10s timeout and notifies you" else "Stay on your selected server while healthy; auto-switch only if it times out for ~10 seconds",
                    icon = Icons.Default.AutoAwesome,
                    checked = autoFailover,
                    onCheckedChange = onAutoFailoverChange
                )

                Divider(color = CurrentSurfaceVariant)

                SettingsToggle(
                    title = "Auto-Connect on Launch",
                    subtitle = if (autoConnectOnLaunch) "Automatically connects last selected profile when opening SecureVPN" else "Stay disconnected when opening the app",
                    icon = Icons.Default.PowerSettingsNew,
                    checked = autoConnectOnLaunch,
                    onCheckedChange = onAutoConnectOnLaunchChange
                )

                Divider(color = CurrentSurfaceVariant)

                SettingsToggle(
                    title = "Auto-Connect on Device Boot",
                    subtitle = if (autoConnectOnBoot) "Automatically reconnects after phone/TV restart (requires granted VPN permission)" else "Do not start VPN automatically on reboot",
                    icon = Icons.Default.RestartAlt,
                    checked = autoConnectOnBoot,
                    onCheckedChange = onAutoConnectOnBootChange
                )

                Divider(color = CurrentSurfaceVariant)

                // Split Tunneling
                SettingsItem(
                    title = "Split Tunneling",
                    subtitle = if (excludedApps.isEmpty()) 
                        "Select apps to bypass VPN" 
                    else 
                        "${excludedApps.size} apps bypassing VPN",
                    icon = Icons.Default.CallSplit,
                    onClick = onNavigateToSplitTunnel
                )

                Divider(color = CurrentSurfaceVariant)

                // Always-on VPN & Kill Switch - Opens Android VPN Settings
                SettingsItem(
                    title = "Always-on VPN & Kill Switch",
                    subtitle = "Enable in system settings for best protection",
                    icon = Icons.Default.Shield,
                    onClick = onNetworkTools
                )

                Divider(color = CurrentSurfaceVariant)

                // Background Battery Usage - Play-safe system settings shortcut
                SettingsItem(
                    title = "Background Battery Usage",
                    subtitle = if (batteryUnrestricted)
                        "Unrestricted · Recommended for stable screen-off VPN"
                    else
                        "Optimized · Tap to set Unrestricted so VPN stays stable when screen is off",
                    icon = Icons.Default.BatteryChargingFull,
                    onClick = {
                        val opened = runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                            )
                        }.isSuccess
                        if (!opened) {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                            }
                        }
                    }
                )

                Text(
                    text = "V2Ray route changes apply to the active connection; existing connections may briefly restart. Other protocols apply changes on reconnect.",
                    color = CurrentTextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(16.dp)
                )
            }

            SettingsSection(title = strings.customBypassSection) {
                var domainsDraft by remember(customBypassDomains) { mutableStateOf(customBypassDomains) }
                var ipsDraft by remember(customBypassIps) { mutableStateOf(customBypassIps) }
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Enter one domain or IP/CIDR per line to route directly outside the VPN tunnel (applies live on V2Ray/sing-box).",
                        style = MaterialTheme.typography.bodySmall,
                        color = CurrentTextSecondary
                    )
                    OutlinedTextField(
                        value = domainsDraft,
                        onValueChange = { domainsDraft = it },
                        label = { Text("Custom Bypass Domains") },
                        placeholder = { Text("example.com\nmycompany.local") },
                        minLines = 2,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = ipsDraft,
                        onValueChange = { ipsDraft = it },
                        label = { Text("Custom Bypass IPs & Subnets") },
                        placeholder = { Text("1.1.1.1\n10.50.0.0/16") },
                        minLines = 2,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            onCustomBypassSave(domainsDraft, ipsDraft)
                            android.widget.Toast.makeText(context, "Custom bypass rules saved", android.widget.Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))
                    ) {
                        Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Save Custom Bypass Rules")
                    }
                }
            }

            SettingsSection(title = "VPN Core Engine (Dual-Core)") {
                VpnCoreMode.entries.forEachIndexed { index, mode ->
                    if (index > 0) Divider(color = CurrentSurfaceVariant)
                    val selected = coreEngineMode == mode
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .appClickable { onCoreEngineModeChange(mode) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        RadioButton(
                            selected = selected,
                            onClick = null,
                            colors = RadioButtonDefaults.colors(
                                selectedColor = CurrentAccent,
                                unselectedColor = CurrentTextMuted
                            )
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (selected) CurrentAccent else CurrentTextPrimary,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                            )
                            Text(
                                text = mode.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = CurrentTextMuted
                            )
                        }
                    }
                }
                Text(
                    text = "Bundled cores: sing-box ${VpnCoreEngine.SINGBOX_VERSION} · Xray-core ${VpnCoreEngine.XRAY_VERSION}. Applies on next connection.",
                    color = CurrentTextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(16.dp)
                )
            }

            CoreUpdatesSection(onOpenAppUpdate = onCheckForUpdates)

            SettingsSection(title = strings.antiCensorshipSection) {
                SettingsToggle(
                    title = "TLS Fragment (Anti-DPI)",
                    subtitle = if (tlsFragment) "Splitting TLS ClientHello packets (sing-box TLS fragment + Xray finalmask)" else "Enable if ISP DPI blocks TLS handshakes",
                    icon = Icons.Default.AutoFixHigh,
                    checked = tlsFragment,
                    onCheckedChange = onTlsFragmentChange
                )
                if (tlsFragment) {
                    Divider(color = CurrentSurfaceVariant)
                    SettingsToggle(
                        title = "TLS Record Fragment (sing-box)",
                        subtitle = "Additionally fragment TLS records at record layer on strict DPI networks",
                        icon = Icons.Default.Layers,
                        checked = tlsRecordFragment,
                        onCheckedChange = onTlsRecordFragmentChange
                    )
                }
                Divider(color = CurrentSurfaceVariant)
                var chainMenuExpanded by remember { mutableStateOf(false) }
                val chainCandidates = remember(availableProfiles, selectedProfileId) {
                    availableProfiles.filter {
                        it.id != selectedProfileId &&
                            it.protocol != VpnProtocol.OPENCONNECT &&
                            it.protocol != VpnProtocol.IKEV2 &&
                            it.protocol != VpnProtocol.SSTP
                    }
                }
                val currentChainName = chainCandidates.firstOrNull { it.id == chainProxyProfileId }
                    ?.let { "${it.name} (${it.protocol.displayName})" } ?: "Off (Direct)"
                Box {
                    SettingsItem(
                        title = "Proxy Chaining / WARP Relay",
                        subtitle = "Entry relay: $currentChainName",
                        icon = Icons.Default.Link,
                        onClick = { chainMenuExpanded = true }
                    )
                    DropdownMenu(
                        expanded = chainMenuExpanded,
                        onDismissRequest = { chainMenuExpanded = false },
                        modifier = Modifier.background(CurrentSurface)
                    ) {
                        DropdownMenuItem(
                            text = { Text("Off (Direct)", color = CurrentTextPrimary) },
                            onClick = {
                                onChainProxyProfileIdChange("")
                                chainMenuExpanded = false
                            }
                        )
                        chainCandidates.forEach { cand ->
                            DropdownMenuItem(
                                text = { Text("${cand.name} (${cand.protocol.displayName})", color = CurrentTextPrimary) },
                                onClick = {
                                    onChainProxyProfileIdChange(cand.id)
                                    chainMenuExpanded = false
                                }
                            )
                        }
                    }
                }
            }
            
            SettingsSection(title = strings.backupSection) {
                var backupPassword by remember { mutableStateOf("") }
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = strings.backupSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = CurrentTextSecondary
                    )
                    OutlinedTextField(
                        value = backupPassword,
                        onValueChange = { backupPassword = it },
                        label = { Text(strings.backupPasswordHint) },
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                if (backupPassword.length < 4) {
                                    android.widget.Toast.makeText(context, "Password must be at least 4 characters", android.widget.Toast.LENGTH_SHORT).show()
                                } else {
                                    onExportSvpnBackup(backupPassword)
                                }
                            },
                            modifier = Modifier.weight(1f).tvFocusHighlight(RoundedCornerShape(20.dp))
                        ) {
                            Icon(Icons.Default.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(strings.exportBackup)
                        }
                        OutlinedButton(
                            onClick = {
                                if (backupPassword.length < 4) {
                                    android.widget.Toast.makeText(context, "Enter backup password first", android.widget.Toast.LENGTH_SHORT).show()
                                } else {
                                    onImportSvpnBackup(backupPassword)
                                }
                            },
                            modifier = Modifier.weight(1f).tvFocusHighlight(RoundedCornerShape(20.dp))
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(strings.importBackup)
                        }
                    }
                }
            }

            SettingsSection(title = "IP Routing") {
                SettingsToggle(
                    title = "Prefer IPv6",
                    subtitle = "Prefer IPv6 when available. Off blocks IPv6 for apps using the VPN. Reconnect to apply. SSTP and Java OpenConnect use IPv4.",
                    icon = Icons.Default.Router,
                    checked = preferIpv6,
                    onCheckedChange = onPreferIpv6Change
                )
            }

            SettingsSection(title = "Tunnel DNS") {
                val dnsEditState = rememberTvTextFieldEditState()
                val dnsKeyboard = LocalSoftwareKeyboardController.current
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("V2Ray, Hysteria2, TUIC, AnyTLS, WireGuard and native OpenConnect use this DoH resolver through the tunnel. Saving turns FakeIP off.",
                        style = MaterialTheme.typography.bodySmall, color = CurrentTextSecondary)
                    OutlinedTextField(
                        value = dnsDraft,
                        onValueChange = { dnsDraft = it.replace("\n", "").replace("\r", ""); dnsError = null },
                        label = { Text("DNS-over-HTTPS URL") },
                        singleLine = true,
                        readOnly = dnsEditState.readOnly,
                        interactionSource = dnsEditState.interactionSource,
                        isError = dnsError != null,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            imeAction = androidx.compose.ui.text.input.ImeAction.Done
                        ),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                            onDone = {
                                dnsEditState.endEdit()
                                dnsKeyboard?.hide()
                            }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(dnsEditState.focusRequester)
                            .tvTextFieldNavigation(editState = dnsEditState)
                    )
                    dnsError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                runCatching { onTunnelDnsUrlChange(dnsDraft) }
                                    .onSuccess { android.widget.Toast.makeText(context, "DNS saved", android.widget.Toast.LENGTH_SHORT).show() }
                                    .onFailure { dnsError = "Enter a valid HTTPS DNS-over-HTTPS URL" }
                            },
                            modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))
                        ) { Text("Save DNS") }
                        TextButton(
                            onClick = {
                                onTunnelDnsUrlChange(TunnelDns.DEFAULT_URL)
                                dnsDraft = TunnelDns.DEFAULT_URL
                                dnsError = null
                            },
                            modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))
                        ) { Text("Use Google DNS") }
                    }
                }
                SettingsToggle(title = "FakeIP", subtitle = if (useFakeIp) "ON · Use synthetic IPv4 addresses"
                    else "OFF · Use real answers from tunnel DNS", icon = Icons.Default.Dns,
                    checked = useFakeIp, onCheckedChange = onUseFakeIpChange)
                SettingsToggle(
                    title = "Use VPN server DNS",
                    subtitle = "SSTP and Java OpenConnect only. Defaults to 8.8.8.8 and 8.8.4.4. Applies on the next connection.",
                    icon = Icons.Default.Dns,
                    checked = useLegacyServerDns,
                    onCheckedChange = onUseLegacyServerDnsChange
                )
            }

            SettingsSection(title = "XHTTP") {
                SettingsToggle(
                    title = "Force XHTTP stream-up",
                    subtitle = if (forceXhttpStreamUp) "ON · Prefer stream-up; explicit packet-up and custom modes are preserved"
                        else "OFF · Use original modes unless a profile has a custom mode",
                    icon = Icons.Default.Bolt,
                    checked = forceXhttpStreamUp,
                    onCheckedChange = onForceXhttpStreamUpChange
                )
                Text(
                    text = "Includes clipboard imports and subscription updates. Original modes are preserved. Reconnect to apply a change to an active VPN.",
                    color = CurrentTextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(16.dp)
                )
            }

            // Appearance settings (Theme)
            SettingsSection(title = "Appearance") {
                val themeOptions = listOf(
                    "System" to ThemeMode.SYSTEM,
                    "Light" to ThemeMode.LIGHT,
                    "Dark" to ThemeMode.DARK
                )
                
                var expanded by remember { mutableStateOf(false) }
                val currentTheme = ThemeState.themeMode
                val currentLabel = when (currentTheme) {
                    ThemeMode.SYSTEM -> "System"
                    ThemeMode.LIGHT -> "Light"
                    ThemeMode.DARK -> "Dark"
                }
                
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .appClickable {expanded = !expanded }
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(CurrentSurfaceVariant),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Palette,
                                contentDescription = null,
                                tint = CurrentAccent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "Theme",
                                style = MaterialTheme.typography.bodyLarge,
                                color = CurrentTextPrimary,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = currentLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = CurrentAccent
                            )
                        }
                    }
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = CurrentTextMuted
                    )
                }
                
                if (expanded) {
                    Divider(color = CurrentSurfaceVariant)
                    Column(modifier = Modifier.padding(start = 52.dp, end = 12.dp, bottom = 8.dp)) {
                        val context = LocalContext.current
                        themeOptions.forEach { (label, mode) ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .appClickable {
                                        ThemeState.themeMode = mode
                                        ThemeState.saveTheme(context)  // Save theme permanently
                                        expanded = false
                                    }
                                    .padding(vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = label, 
                                    color = if (currentTheme == mode) CurrentAccent else CurrentTextSecondary,
                                    fontWeight = if (currentTheme == mode) FontWeight.Medium else FontWeight.Normal
                                )
                                if (currentTheme == mode) {
                                    Icon(Icons.Default.Check, contentDescription = null, tint = CurrentAccent, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
            
            SettingsSection(title = "Tunnel MTU") {
                MtuSetting("V2Ray / Hysteria2", v2rayMtuSize, onV2RayMtuSizeChange)
                MtuSetting("OpenConnect / SSTP", mtuSize, onMtuSizeChange)
                Text("1200–1500 bytes. Applies on the next connection.",
                    style = MaterialTheme.typography.bodySmall, color = CurrentTextSecondary,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp))
            }

            // Performance Settings - Buffer Size Selector
            SettingsSection(title = "Performance") {
                Text(
                    text = "TCP Buffer and No Delay affect OpenConnect (Native and Java) and SSTP. Android may limit socket buffers. V2Ray manages its own buffers. Applies on next connection.",
                    style = MaterialTheme.typography.bodySmall,
                    color = CurrentTextSecondary,
                    modifier = Modifier.padding(16.dp)
                )
                val bufferOptions = listOf(
                    "64 KB (Standard)" to 65535,
                    "1 MB (High Speed)" to 1 * 1024 * 1024,
                    "2 MB (Very High)" to 2 * 1024 * 1024,
                    "4 MB (Extreme)" to 4 * 1024 * 1024,
                    "8 MB (Maximum)" to 8 * 1024 * 1024
                )
                
                var expanded by remember { mutableStateOf(false) }
                
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .appClickable {expanded = !expanded }
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(CurrentSurfaceVariant),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Speed,
                                contentDescription = null,
                                tint = CurrentAccent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "TCP Buffer Size",
                                style = MaterialTheme.typography.bodyLarge,
                                color = CurrentTextPrimary,
                                fontWeight = FontWeight.Medium
                            )
                            val currentLabel = bufferOptions.find { it.second == bufferSize }?.first ?: "Custom"
                            Text(
                                text = currentLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = CurrentAccent
                            )
                        }
                    }
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = CurrentTextMuted
                    )
                }
                
                if (expanded) {
                    Divider(color = CurrentSurfaceVariant)
                    Column(modifier = Modifier.padding(start = 52.dp, end = 12.dp, bottom = 8.dp)) {
                        bufferOptions.forEach { (label, size) ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .appClickable {
                                        onBufferSizeChange(size)
                                        expanded = false
                                    }
                                    .padding(vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = label, 
                                    color = if (bufferSize == size) CurrentAccent else CurrentTextSecondary,
                                    fontWeight = if (bufferSize == size) FontWeight.Medium else FontWeight.Normal
                                )
                                if (bufferSize == size) {
                                    Icon(Icons.Default.Check, contentDescription = null, tint = CurrentAccent, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
                
                Divider(color = CurrentSurfaceVariant)
                
                // TCP_NODELAY Toggle
                SettingsToggle(
                    title = "TCP No Delay",
                    subtitle = if (tcpNoDelay) "Enabled (lower latency)" else "Disabled (better throughput)",
                    icon = Icons.Default.FlashOn,
                    checked = tcpNoDelay,
                    onCheckedChange = onTcpNoDelayChange
                )
            }
            
            // Notifications
            SettingsSection(title = "Notifications") {
                SettingsToggle(
                    title = "Connection Alerts",
                    subtitle = "Show notifications for connection events",
                    icon = Icons.Default.Notifications,
                    checked = notifications,
                    onCheckedChange = { notifications = it }
                )
            }

            SettingsSection(title = "Privacy") {
                SettingsItem(
                    title = "Privacy Policy",
                    subtitle = "How SecureVPN handles local data and encrypted tunnels",
                    icon = Icons.Default.PrivacyTip,
                    onClick = onOpenPrivacyPolicy
                )
            }
            
            // About section
            SettingsSection(title = "About") {
                SettingsItem(
                    title = "App Version",
                    subtitle = com.vpnapp.BuildConfig.VERSION_NAME,
                    icon = Icons.Default.Info
                )
                Divider(color = CurrentSurfaceVariant)
                SettingsItem(
                    title = "VPN Cores",
                    subtitle = "sing-box ${VpnCoreEngine.SINGBOX_VERSION} · Xray-core ${VpnCoreEngine.XRAY_VERSION}",
                    icon = Icons.Default.Memory
                )
                if (onCheckForUpdates != null) {
                    val subtitle = if (com.vpnapp.BuildConfig.GITHUB_UPDATES) {
                        val available = com.vpnapp.update.DailyUpdateCheck.preferences(context)
                            .getString("latest", null)?.takeUnless { it == com.vpnapp.BuildConfig.VERSION_NAME }
                        available?.let { "Version $it is available" } ?: "GitHub releases · Checked daily"
                    } else {
                        "Open Google Play Internal Test"
                    }
                    Divider(color = CurrentSurfaceVariant)
                    SettingsItem(
                        title = if (com.vpnapp.BuildConfig.GITHUB_UPDATES) "Check for updates" else "Update via Google Play",
                        subtitle = subtitle,
                        icon = Icons.Default.SystemUpdate,
                        onClick = onCheckForUpdates
                    )
                }
            }
            
            Spacer(modifier = Modifier.height(32.dp))
        }
    }
    }
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = CurrentTextSecondary,
            fontWeight = FontWeight.Medium
        )
        
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(
                containerColor = CurrentCard
            )
        ) {
            Column(
                modifier = Modifier.padding(4.dp)
            ) {
                content()
            }
        }
    }
}

@Composable
private fun SettingsToggle(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val iconBackground by animateColorAsState(
        if (checked) CurrentAccent.copy(alpha = 0.16f) else CurrentSurfaceVariant,
        tween(180), label = "settingIcon"
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .appClickable { onCheckedChange(!checked) }
            .padding(12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(iconBackground),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = CurrentAccent,
                    modifier = Modifier.size(20.dp)
                )
            }
            
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = CurrentTextPrimary,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = CurrentTextMuted
                )
            }
        }
        
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = CurrentAccent,
                checkedTrackColor = CurrentAccent.copy(alpha = 0.3f),
                uncheckedThumbColor = CurrentTextMuted,
                uncheckedTrackColor = CurrentSurfaceVariant
            )
        )
    }
}

@Composable
private fun SettingsItem(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (onClick != null) 
                    Modifier.appClickable(onClick = onClick)
                else 
                    Modifier
            )
            .padding(12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(CurrentSurfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = CurrentTextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
            
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = CurrentTextPrimary,
                    fontWeight = FontWeight.Medium
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = CurrentTextMuted
                    )
                }
            }
        }
        
        if (onClick != null) {
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = CurrentTextMuted
            )
        }
    }
}

@Composable
private fun MtuSetting(label: String, savedMtu: Int, onApply: (Int) -> Unit) {
    var input by remember(savedMtu) { mutableStateOf(savedMtu.toString()) }
    val mtu = input.toIntOrNull()
    val valid = mtu != null && mtu in TunnelPreferences.mtuRange
    val editState = rememberTvTextFieldEditState()
    val keyboard = LocalSoftwareKeyboardController.current
    Row(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        OutlinedTextField(
            value = input,
            onValueChange = { value -> if (value.length <= 4 && value.all(Char::isDigit)) input = value },
            label = { Text(label) },
            singleLine = true,
            readOnly = editState.readOnly,
            interactionSource = editState.interactionSource,
            isError = !valid,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                imeAction = androidx.compose.ui.text.input.ImeAction.Done
            ),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                onDone = {
                    editState.endEdit()
                    keyboard?.hide()
                }
            ),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier
                .weight(1f)
                .focusRequester(editState.focusRequester)
                .tvTextFieldNavigation(editState = editState)
        )
        Button(
            onClick = { mtu?.let(onApply) },
            enabled = valid && mtu != savedMtu,
            modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))
        ) { Text("Apply") }
    }
}

@Composable
private fun IranRoutingRulesInlineCard(onRulesUpdated: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<IranRulesStatus?>(IranRulesManager.cachedStatus) }
    var checking by remember { mutableStateOf(false) }
    var updating by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<IranRulesProgress?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        if (status == null) {
            checking = true
            try {
                status = IranRulesManager.checkForUpdates(context, forceRefresh = false)
            } finally {
                checking = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(CurrentSurfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Rule,
                        contentDescription = null,
                        tint = CurrentAccent,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column {
                    Text(
                        text = "Routing & Security Rules",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = CurrentTextPrimary
                    )
                    val verLabel = status?.currentVersion?.let { "v$it" } ?: "Bundled"
                    val countLabel = "${status?.rulesCount ?: IranRulesManager.RULE_SETS.size} binary sets"
                    Text(
                        text = "$verLabel · $countLabel · ${IranRulesManager.RULES_REPO}",
                        style = MaterialTheme.typography.labelSmall,
                        color = CurrentTextMuted
                    )
                }
            }

            OutlinedButton(
                onClick = {
                    if (!checking && !updating) {
                        notice = null
                        errorMsg = null
                        scope.launch {
                            checking = true
                            try {
                                status = IranRulesManager.checkForUpdates(context, forceRefresh = true)
                            } finally {
                                checking = false
                            }
                        }
                    }
                },
                enabled = !checking && !updating,
                modifier = Modifier.tvFocusHighlight(RoundedCornerShape(14.dp)),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                if (checking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        strokeWidth = 2.dp,
                        color = CurrentAccent
                    )
                } else {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                }
                Spacer(Modifier.width(5.dp))
                Text(
                    text = if (checking) "Checking…" else "Check Rules",
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }

        val currentStatus = status
        when {
            updating -> {
                val p = progress
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = CurrentAccent
                    )
                    Text(
                        text = when (p?.phase) {
                            "downloading" -> "Downloading ${p.completed + 1}/${p.total} (${p.currentFile})…"
                            "installing" -> "Verifying & installing rules…"
                            else -> "Checking latest Iran rules…"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = CurrentAccent
                    )
                }
            }
            currentStatus?.updateAvailable == true && !currentStatus.latestVersion.isNullOrBlank() -> {
                Button(
                    onClick = {
                        if (!updating) {
                            notice = null
                            errorMsg = null
                            scope.launch {
                                updating = true
                                try {
                                    val installed = IranRulesManager.installUpdate(context) { prog ->
                                        progress = prog
                                    }
                                    status = IranRulesManager.cachedStatus
                                    notice = "Updated to ${installed.version} (${installed.fileCount} rule-sets)"
                                    onRulesUpdated()
                                } catch (e: Exception) {
                                    errorMsg = e.message ?: "Failed to update Iran rules"
                                } finally {
                                    updating = false
                                    progress = null
                                }
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .tvFocusHighlight(RoundedCornerShape(14.dp)),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CurrentAccent,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Update Rules to ${currentStatus.latestVersion}",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
            currentStatus != null && currentStatus.error == null && !checking -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = ConnectedGreen,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Iran IP, CDN & government/banking rules are up to date",
                        style = MaterialTheme.typography.labelSmall,
                        color = ConnectedGreen
                    )
                }
            }
            currentStatus?.error != null && !checking -> {
                Text(
                    text = "Check failed: ${currentStatus.error}",
                    style = MaterialTheme.typography.labelSmall,
                    color = DisconnectedRed
                )
            }
        }

        notice?.let {
            Text(text = it, style = MaterialTheme.typography.labelSmall, color = ConnectedGreen)
        }
        errorMsg?.let {
            Text(text = it, style = MaterialTheme.typography.labelSmall, color = DisconnectedRed)
        }
    }
}

@Composable
private fun CoreUpdatesSection(onOpenAppUpdate: (() -> Unit)?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<CoreUpdateReport?>(CoreUpdateChecker.cachedReport) }

    LaunchedEffect(Unit) {
        if (report == null) {
            checking = true
            try {
                report = CoreUpdateChecker.checkAll(forceRefresh = false)
            } finally {
                checking = false
            }
        }
    }

    SettingsSection(title = "Core Updates") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "sing-box & Xray-core",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = CurrentTextPrimary
                    )
                    Text(
                        text = "Check latest official upstream releases",
                        style = MaterialTheme.typography.bodySmall,
                        color = CurrentTextMuted
                    )
                }
                OutlinedButton(
                    onClick = {
                        if (!checking) {
                            scope.launch {
                                checking = true
                                try {
                                    report = CoreUpdateChecker.checkAll(forceRefresh = true)
                                } finally {
                                    checking = false
                                }
                            }
                        }
                    },
                    enabled = !checking,
                    modifier = Modifier.tvFocusHighlight(RoundedCornerShape(16.dp)),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    if (checking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = CurrentAccent
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (checking) "Checking…" else "Check Core Updates",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }

            CoreStatusRow(
                name = "sing-box",
                currentVersion = VpnCoreEngine.SINGBOX_VERSION,
                status = report?.singbox,
                checking = checking
            )
            Divider(color = CurrentSurfaceVariant)
            CoreStatusRow(
                name = "Xray-core",
                currentVersion = VpnCoreEngine.XRAY_VERSION,
                status = report?.xray,
                checking = checking
            )

            val appUpdateVer = report?.appUpdateVersion
            if (appUpdateVer != null && onOpenAppUpdate != null) {
                Button(
                    onClick = onOpenAppUpdate,
                    modifier = Modifier
                        .fillMaxWidth()
                        .tvFocusHighlight(RoundedCornerShape(14.dp)),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CurrentAccent,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Download & Install SecureVPN v$appUpdateVer")
                }
            } else if (report?.anyCoreUpdateAvailable == true && onOpenAppUpdate != null) {
                OutlinedButton(
                    onClick = onOpenAppUpdate,
                    modifier = Modifier
                        .fillMaxWidth()
                        .tvFocusHighlight(RoundedCornerShape(14.dp)),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (BuildConfig.GITHUB_UPDATES) "Check GitHub App Release for Core Package"
                        else "Open Google Play Updates"
                    )
                }
            }

            Text(
                text = "Android 10+ security (W^X) requires native VPN cores to be signed inside the APK. New core versions are delivered automatically via signed SecureVPN releases.",
                color = CurrentTextMuted,
                style = MaterialTheme.typography.labelSmall
            )
        }
    }
}

@Composable
private fun CoreStatusRow(
    name: String,
    currentVersion: String,
    status: CoreReleaseStatus?,
    checking: Boolean
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = CurrentTextPrimary
            )
            Text(
                text = "Installed: $currentVersion",
                style = MaterialTheme.typography.labelSmall,
                color = CurrentTextSecondary
            )
        }
        when {
            checking && status == null -> {
                Text(
                    text = "Checking…",
                    style = MaterialTheme.typography.labelMedium,
                    color = CurrentTextMuted
                )
            }
            status?.error != null -> {
                Text(
                    text = "Check failed",
                    style = MaterialTheme.typography.labelMedium,
                    color = DisconnectedRed
                )
            }
            status?.updateAvailable == true -> {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = CurrentAccent.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = "Latest: ${status.latestVersion}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = CurrentAccent,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
            status != null -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = ConnectedGreen,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "Up to date",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = ConnectedGreen
                    )
                }
            }
            else -> {
                Text(
                    text = "Not checked",
                    style = MaterialTheme.typography.labelSmall,
                    color = CurrentTextMuted
                )
            }
        }
    }
}

@Composable
private fun clickable(onClick: () -> Unit): Modifier {
    return Modifier.appClickable(onClick = onClick)
}


