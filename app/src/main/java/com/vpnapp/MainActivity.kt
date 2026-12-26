package com.vpnapp

import android.Manifest
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.vpnapp.data.LinkImport
import com.vpnapp.data.ShareLinkCodec
import com.vpnapp.data.TunnelEncryptionPolicy
import com.vpnapp.sharing.QrScannerActivity
import com.vpnapp.ui.components.LinkShareDialog
import com.vpnapp.ui.components.LinkSharePayload
import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.vpnapp.data.ConnectionState
import com.vpnapp.data.VpnProfile
import com.vpnapp.data.VpnProtocol
import com.vpnapp.ui.screens.*
import com.vpnapp.ui.theme.VPNAppTheme
import com.vpnapp.ui.tv.rememberTvTextFieldEditState
import com.vpnapp.ui.tv.tvFocusHighlight
import com.vpnapp.ui.tv.tvOverscanPadding
import com.vpnapp.ui.tv.tvTextFieldNavigation
import com.vpnapp.update.DailyUpdateCheck
import com.vpnapp.viewmodel.VpnViewModel
import com.vpnapp.vpn.VpnConnectionService
import com.vpnapp.vpn.usesV2RaySettings
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vpnViewModel by lazy { ViewModelProvider(this)[VpnViewModel::class.java] }
    private var updateRequest by androidx.compose.runtime.mutableStateOf(0)

    private fun handleUpdateIntent(intent: Intent) {
        if (BuildConfig.GITHUB_UPDATES && intent.getBooleanExtra(com.vpnapp.update.DailyUpdateCheck.OPEN_UPDATES, false)) {
            intent.removeExtra(com.vpnapp.update.DailyUpdateCheck.OPEN_UPDATES)
            updateRequest++
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleUpdateIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        vpnViewModel.onAppForeground()
    }

    override fun onStop() {
        if (!isChangingConfigurations) vpnViewModel.onAppBackground()
        super.onStop()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.GITHUB_UPDATES) {
            DailyUpdateCheck.schedule(this)
            handleUpdateIntent(intent)
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    DailyUpdateCheck.refreshIfDue(applicationContext)
                }
            }
        }
        enableEdgeToEdge()
        
        // Request notification permission for Android 13+ on non-TV devices if not yet granted
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            !com.vpnapp.ui.tv.TvSupport.isTelevisionDevice(this) &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 100)
        }
        
        setContent {
            val appLanguage by vpnViewModel.appLanguage.collectAsStateWithLifecycle()
            VPNAppTheme {
                com.vpnapp.ui.i18n.ProvideAppLanguage(appLanguage) {
                    VpnApp(vpnViewModel, updateRequest)
                }
            }
        }
    }
}

@Composable
fun VpnApp(viewModel: VpnViewModel = viewModel(), updateRequest: Int = 0) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val isTv = com.vpnapp.ui.tv.rememberIsTv()
    val hasCamera = com.vpnapp.ui.tv.rememberHasCamera()
    var updateVersion by remember { mutableStateOf(if (BuildConfig.GITHUB_UPDATES) DailyUpdateCheck.availableVersion(context) else null) }
    if (BuildConfig.GITHUB_UPDATES) {
        DisposableEffect(context) {
            val prefs = DailyUpdateCheck.preferences(context)
            val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == DailyUpdateCheck.LATEST_VERSION || key == null) updateVersion = DailyUpdateCheck.availableVersion(context)
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            updateVersion = DailyUpdateCheck.availableVersion(context)
            onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }
    }
    LaunchedEffect(updateRequest) {
        if (BuildConfig.GITHUB_UPDATES && updateRequest != 0) navController.navigate("app_updates") { launchSingleTop = true }
    }
    
    // Load saved theme on app start
    LaunchedEffect(Unit) {
        com.vpnapp.ui.theme.ThemeState.loadTheme(context)
    }
    
    val localAddresses by viewModel.localAddresses.collectAsStateWithLifecycle()
    val alwaysOn by viewModel.alwaysOn.collectAsStateWithLifecycle()
    val killSwitch by viewModel.killSwitch.collectAsStateWithLifecycle()
    val failoverNotice by viewModel.failoverNotice.collectAsStateWithLifecycle()
    val connectionInfo by viewModel.connectionInfo.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val selectedProfile by viewModel.selectedProfile.collectAsStateWithLifecycle()
    val smartPreparing by viewModel.smartPreparing.collectAsStateWithLifecycle()
    val fetchingOpenConnectGroups by viewModel.fetchingOpenConnectGroups.collectAsStateWithLifecycle()
    val openConnectGroupPrompt by viewModel.openConnectGroupPrompt.collectAsStateWithLifecycle()
    val logs by viewModel.logs.collectAsStateWithLifecycle()
    val subscriptions by viewModel.subscriptions.collectAsStateWithLifecycle()
    val subscriptionImport by viewModel.subscriptionImport.collectAsStateWithLifecycle()
    val profileSort by viewModel.profileSort.collectAsStateWithLifecycle()
    val selectedSubscriptionId by viewModel.selectedSubscriptionId.collectAsStateWithLifecycle()
    val refreshingSubscriptions by viewModel.refreshingSubscriptions.collectAsStateWithLifecycle()
    val latencyTestState by viewModel.latencyTestState.collectAsStateWithLifecycle()
    
    // State for editing profile
    var profileToEdit by remember { mutableStateOf<VpnProfile?>(null) }
    
    // State for Add Profile dialog
    var showAddProfileDialog by remember { mutableStateOf(false) }
    var showV2rayOptionsDialog by remember { mutableStateOf(false) }
    val disclosurePreferences = remember(context) {
        context.getSharedPreferences("privacy_disclosures", android.content.Context.MODE_PRIVATE)
    }
    var vpnDisclosureAccepted by rememberSaveable {
        mutableStateOf(disclosurePreferences.getBoolean("vpn_traffic_v1", false))
    }
    var showVpnDisclosure by rememberSaveable { mutableStateOf(false) }
    var selectedProtocolForNew by remember { mutableStateOf<VpnProtocol?>(null) }
    var importFromClipboard by remember { mutableStateOf(false) }
    
    var pendingImport by rememberSaveable { mutableStateOf<String?>(null) }
    var showManualLinkImportDialog by rememberSaveable { mutableStateOf(false) }
    var manualLinkInput by rememberSaveable { mutableStateOf("") }
    var sharePayload by remember { mutableStateOf<LinkSharePayload?>(null) }
    var showCameraPermissionHelp by remember { mutableStateOf(false) }
    fun previewImport(text: String) {
        if (ShareLinkCodec.parseImport(text) != null) {
            pendingImport = if (com.vpnapp.data.V2RayLinkParser.parseWireGuardConf(text) != null) text.trim()
                else com.vpnapp.data.LinkImportInput.normalize(text)
        }
        else Toast.makeText(context, "QR or clipboard does not contain a supported VPN link, WireGuard .conf, or subscription URL", Toast.LENGTH_LONG).show()
    }
    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let { previewImport(it) }
    }
    fun launchScanner() {
        scanLauncher.launch(ScanOptions().setCaptureActivity(QrScannerActivity::class.java)
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE).setOrientationLocked(false)
            .setBeepEnabled(false).setBarcodeImageEnabled(false)
            .setPrompt("Scan a VPN configuration or subscription QR code"))
    }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchScanner() else showCameraPermissionHelp = true
    }
    fun scanQr() {
        showAddProfileDialog = false; showV2rayOptionsDialog = false
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            Toast.makeText(context, "This device has no camera", Toast.LENGTH_SHORT).show()
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            launchScanner()
        } else cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
    }
    fun readClipboardText(): String? {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val clip = clipboard?.primaryClip
        return if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(context)?.toString() else null
    }
    fun importClipboard() {
        showAddProfileDialog = false; showV2rayOptionsDialog = false
        val text = readClipboardText()
        if (text.isNullOrBlank()) Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
        else previewImport(text)
    }

    val openPlayInternalUpdate: (() -> Unit)? = remember(context) {
        val internalUrl = BuildConfig.PLAY_INTERNAL_TEST_URL
        if (!BuildConfig.GITHUB_UPDATES && internalUrl.isNotBlank()) {
            {
                val openedWeb = runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(internalUrl)))
                }.isSuccess
                if (!openedWeb) {
                    val openedMarket = runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${context.packageName}")))
                    }.isSuccess
                    if (!openedMarket) {
                        Toast.makeText(context, "Could not open Google Play", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } else null
    }

    // Function to start VPN service
    fun startVpnService(profile: VpnProfile) {
        viewModel.refreshLocalAddresses()
        val intent = Intent(context, VpnConnectionService::class.java).apply {
            action = VpnConnectionService.ACTION_CONNECT
            putExtra(VpnConnectionService.EXTRA_UI_VISIBLE, true)
            viewModel.tunnelDnsSettings().writeTo(this)
            com.vpnapp.vpn.LanShareSettings.read(context).writeTo(this)
            com.vpnapp.vpn.ProfileConnectionExtras.write(this, profile)

            // Pass global performance settings
            putExtra(VpnConnectionService.EXTRA_BUFFER_SIZE, viewModel.bufferSize.value)
            putExtra(VpnConnectionService.EXTRA_TCP_NODELAY, viewModel.tcpNoDelay.value)
            val mtu = if (profile.protocol.usesV2RaySettings) viewModel.v2rayMtuSize.value else viewModel.mtuSize.value
            putExtra(VpnConnectionService.EXTRA_MTU, mtu)
            // Pass split tunneling apps
            putStringArrayListExtra(VpnConnectionService.EXTRA_EXCLUDED_APPS, ArrayList(viewModel.excludedApps.value))
            // Pass bypass Iran setting
            putExtra("bypass_iran", viewModel.bypassIran.value)
            // Pass bypass Private IPs setting
            putExtra("bypass_private_ips", viewModel.bypassPrivateIps.value)
            // Pass content filtering & failover settings
            putExtra("block_ads", viewModel.blockAds.value)
            putExtra("block_malware", viewModel.blockMalware.value)
            putExtra("auto_failover", viewModel.autoFailover.value)
            putExtra("tls_fragment", viewModel.tlsFragment.value)
            putExtra("tls_fragment_packets", viewModel.tlsFragmentPackets.value)
            putExtra("tls_fragment_length", viewModel.tlsFragmentLength.value)
            putExtra("tls_fragment_interval", viewModel.tlsFragmentInterval.value)
            putExtra("tls_record_fragment", viewModel.tlsRecordFragment.value)
            putExtra("chain_proxy_profile_id", viewModel.chainProxyProfileId.value)
            putExtra("custom_bypass_domains", viewModel.customBypassDomains.value)
            putExtra("custom_bypass_ips", viewModel.customBypassIps.value)
            // Pass selected VPN core engine mode (Auto / sing-box / Xray-core)
            putExtra(VpnConnectionService.EXTRA_CORE_ENGINE, viewModel.coreEngineMode.value.key)
        }
        context.startService(intent)
    }

    // ... (rest of code) ...

    // Function to stop VPN service
    fun stopVpnService() {
        val intent = Intent(context, VpnConnectionService::class.java).apply {
            action = VpnConnectionService.ACTION_DISCONNECT
        }
        context.startService(intent)
    }

    // Broadcast Receiver to update ViewModel from Service
    DisposableEffect(Unit) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: Intent) {
                if (intent.action == VpnConnectionService.ACTION_PROTECTION_STATE) {
                    viewModel.alwaysOn.value=intent.getBooleanExtra("always_on",false)
                    viewModel.killSwitch.value=intent.getBooleanExtra("lockdown",false)
                }
                if (intent.action == VpnConnectionService.ACTION_VPN_STATUS) {
                    val status = intent.getStringExtra(VpnConnectionService.EXTRA_STATUS)
                    if (status == "CONNECTED") {
                        com.vpnapp.vpn.singbox.ProbeEndpoint.active = com.vpnapp.vpn.singbox.ProbeEndpoint.readFrom(intent)
                    } else if (status == "DISCONNECTING" || status == "DISCONNECTED" || status == "ERROR") {
                        com.vpnapp.vpn.singbox.ProbeEndpoint.active = null
                    }
                    val privateIp = intent.getStringExtra(VpnConnectionService.EXTRA_PRIVATE_IP)
                    val serverIp = intent.getStringExtra(VpnConnectionService.EXTRA_SERVER_IP)
                    val mtu = intent.getIntExtra(VpnConnectionService.EXTRA_MTU, 1400)
                    val message = intent.getStringExtra("message")
                    val profileName = intent.getStringExtra(VpnConnectionService.EXTRA_PROFILE_NAME)
                    val profileId = intent.getStringExtra(VpnConnectionService.EXTRA_PROFILE_ID)
                    val activeCore = intent.getStringExtra(VpnConnectionService.EXTRA_ACTIVE_CORE) ?: ""
                    val failoverFromId = intent.getStringExtra(VpnConnectionService.EXTRA_FAILOVER_FROM_ID)
                    val failoverFromName = intent.getStringExtra(VpnConnectionService.EXTRA_FAILOVER_FROM_NAME)
                    val failoverReason = intent.getStringExtra(VpnConnectionService.EXTRA_FAILOVER_REASON)
                    val failoverLatency = intent.getIntExtra(VpnConnectionService.EXTRA_FAILOVER_LATENCY, 0)
                    val failoverTimestamp = intent.getLongExtra(VpnConnectionService.EXTRA_FAILOVER_TIMESTAMP, 0L)
                    
                    // Check previous active profile BEFORE restoreActiveProfile overwrites it
                    val prevActiveId = viewModel.connectionInfo.value.profile?.id
                    // If connected and profile name is provided, restore the correct profile selection
                    if (status == "CONNECTED" && profileName != null) {
                        viewModel.restoreActiveProfile(profileName,
                            profileId,
                            intent.getStringExtra(VpnConnectionService.EXTRA_PROTOCOL))
                    }
                    
                    viewModel.updateConnectionStatus(
                        status = status,
                        privateIp = privateIp,
                        serverIp = serverIp,
                        mtu = mtu,
                        message = message,
                        closedWorkerPid = intent.getIntExtra("closed_worker_pid", 0),
                        activeCore = activeCore,
                        failoverFromId = failoverFromId,
                        failoverFromName = failoverFromName,
                        failoverReason = failoverReason,
                        failoverLatencyMs = failoverLatency,
                        failoverTimestamp = failoverTimestamp,
                        activeProfileId = profileId,
                        activeProfileName = profileName,
                        previousActiveProfileId = prevActiveId
                    )
                } else if (intent.action == VpnConnectionService.ACTION_VPN_STATS) {
                    val rx = intent.getLongExtra(VpnConnectionService.EXTRA_RX_BYTES, 0L)
                    val tx = intent.getLongExtra(VpnConnectionService.EXTRA_TX_BYTES, 0L)
                    val transport = intent.getStringExtra(VpnConnectionService.EXTRA_TRANSPORT) ?: "TCP"
                    val connectionTime = intent.getLongExtra(VpnConnectionService.EXTRA_CONNECTION_TIME, 0L)
                    
                    // Log stats receipt for debugging
                    android.util.Log.d("MainActivity", "Stats received: Time=$connectionTime RX=$rx TX=$tx Type=$transport")
                    
                    viewModel.updateTrafficStats(rx, tx, transport, connectionTime)
                }
            }
        }
        val filter = android.content.IntentFilter().apply {
            addAction(VpnConnectionService.ACTION_PROTECTION_STATE)
            addAction(VpnConnectionService.ACTION_VPN_STATUS)
            addAction(VpnConnectionService.ACTION_VPN_STATS)
        }
        // For SDK 34, usually requires flag. Using ContextCompat or just 0/EXPORTED for global broadcast from service?
        // Service uses sendBroadcast(), which is global. RECEIVER_EXPORTED allows receiving from other apps.
        // But intent is implicit? No, explicit action.
        // We'll use 4 (RECEIVER_NOT_EXPORTED) if possible, but simpler:
        androidx.core.content.ContextCompat.registerReceiver(context, receiver, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)

        onDispose {
            context.unregisterReceiver(receiver)
        }
    }
    
    // Request current state from service when app resumes (fixes UI sync issue)
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        fun requestState() {
            try {
                context.startService(Intent(context, VpnConnectionService::class.java).apply {
                    action = VpnConnectionService.ACTION_REQUEST_STATE
                    putExtra(VpnConnectionService.EXTRA_UI_VISIBLE, true)
                })
            } catch (e: Exception) {
                android.util.Log.d("MainActivity", "Service state request unavailable")
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) requestState()
            if (event == Lifecycle.Event.ON_STOP) runCatching {
                context.startService(Intent(context, VpnConnectionService::class.java)
                    .setAction(VpnConnectionService.ACTION_UI_VISIBILITY)
                    .putExtra(VpnConnectionService.EXTRA_UI_VISIBLE, false))
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) requestState()
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    
    // VPN Permission launcher
    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            // Permission granted, start VPN service and update UI
            selectedProfile?.let { profile ->
                viewModel.prepareConnection(::startVpnService)
            }
        } else {
            Toast.makeText(context, "VPN permission denied", Toast.LENGTH_SHORT).show()
        }
    }

    val coroutineScope = rememberCoroutineScope()
    var pendingSvpnExportPassword by remember { mutableStateOf<String?>(null) }
    var pendingSvpnImportPassword by remember { mutableStateOf<String?>(null) }

    val exportSvpnLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val password = pendingSvpnExportPassword
        pendingSvpnExportPassword = null
        if (uri != null && !password.isNullOrEmpty()) {
            coroutineScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val encrypted = com.vpnapp.data.SvpnBackupCodec.encrypt(
                        profiles = viewModel.profiles.value,
                        subscriptions = viewModel.subscriptions.value,
                        password = password
                    )
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(encrypted.toByteArray(Charsets.UTF_8))
                    } ?: error("Could not open output file")
                }.onSuccess {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        Toast.makeText(context, "Encrypted .svpn backup exported", Toast.LENGTH_LONG).show()
                    }
                }.onFailure { err ->
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        Toast.makeText(context, "Export failed: ${err.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    val importSvpnLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        val password = pendingSvpnImportPassword
        pendingSvpnImportPassword = null
        if (uri != null && !password.isNullOrEmpty()) {
            coroutineScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val raw = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: error("Could not read backup file")
                    com.vpnapp.data.SvpnBackupCodec.decrypt(raw, password)
                }.onSuccess { restored ->
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        viewModel.restoreEncryptedBackup(restored)
                        Toast.makeText(
                            context,
                            "Restored ${restored.profiles.size} profile(s) & ${restored.subscriptions.size} subscription(s)",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }.onFailure { err ->
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        Toast.makeText(context, err.message ?: "Restore failed", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    // Native Android 11+ IKEv2 platform VPN consent launcher
    val ikev2ConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.completeIkev2Start()
        } else {
            viewModel.cancelIkev2Consent()
            Toast.makeText(context, "IKEv2 VPN permission denied", Toast.LENGTH_SHORT).show()
        }
    }

    val connectWithSystemPermission: () -> Unit = {
        val currentTarget = selectedProfile
        if (currentTarget?.protocol == VpnProtocol.IKEV2) {
            viewModel.connectIkev2(currentTarget) { consentIntent ->
                ikev2ConsentLauncher.launch(consentIntent)
            }
        } else {
            val prepareIntent = VpnService.prepare(context)
            if (prepareIntent != null) {
                vpnPermissionLauncher.launch(prepareIntent)
            } else {
                viewModel.prepareConnection(::startVpnService)
            }
        }
    }

    val autoConnectOnLaunch by viewModel.autoConnectOnLaunch.collectAsStateWithLifecycle()
    var autoConnectAttempted by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(autoConnectOnLaunch, vpnDisclosureAccepted, selectedProfile?.id) {
        if (!autoConnectAttempted && autoConnectOnLaunch && vpnDisclosureAccepted &&
            selectedProfile != null && connectionInfo.state == ConnectionState.DISCONNECTED &&
            VpnService.prepare(context) == null
        ) {
            val profile = selectedProfile!!
            if (TunnelEncryptionPolicy.blockingReason(profile) == null) {
                autoConnectAttempted = true
                viewModel.prepareConnection(::startVpnService)
            }
        }
    }
    
    // Function to request VPN permission and connect
    val requestVpnPermissionAndConnect: () -> Unit = {
        val profile = selectedProfile
        if (connectionInfo.state == ConnectionState.CONNECTED) {
            if (connectionInfo.profile?.protocol == VpnProtocol.IKEV2) {
                viewModel.disconnectIkev2()
            } else {
                stopVpnService()
                viewModel.toggleConnection()
            }
        } else if (profile == null) {
            Toast.makeText(context, "Select a profile first", Toast.LENGTH_SHORT).show()
        } else if (connectionInfo.state == ConnectionState.CONNECTING || connectionInfo.state == ConnectionState.DISCONNECTING) {
            // Ignore taps until the service has completed its transition.
        } else if (!vpnDisclosureAccepted) {
            showVpnDisclosure = true
        } else {
            val encryptionIssue = TunnelEncryptionPolicy.blockingReason(profile)
            if (encryptionIssue != null) {
                viewModel.rejectInsecureProfile(profile, encryptionIssue)
            } else {
                connectWithSystemPermission()
            }
        }
    }
    
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(com.vpnapp.ui.theme.CurrentBackground)
    ) {
    NavHost(
        navController = navController,
        startDestination = "home",
        modifier = Modifier
            .fillMaxSize()
            .tvOverscanPadding(isTv),
        enterTransition = { fadeIn(tween(180)) },
        exitTransition = { fadeOut(tween(120)) },
        popEnterTransition = { fadeIn(tween(180)) },
        popExitTransition = { fadeOut(tween(120)) }
    ) {
        composable("home") {
            HomeScreen(
                smartPreparing = smartPreparing,
                onCancelSmartConnection = viewModel::cancelSmartConnection,
                fetchingOpenConnectGroups = fetchingOpenConnectGroups,
                onCancelOpenConnectGroup = viewModel::cancelOpenConnectGroup,
                localAddresses = localAddresses,
                connectionInfo = connectionInfo,
                profiles = profiles,
                selectedProfile = selectedProfile,
                logs = logs,
                subscriptions = subscriptions,
                selectedSubscriptionId = selectedSubscriptionId,
                onSelectSubscription = viewModel::selectSubscription,
                refreshingSubscriptions = refreshingSubscriptions,
                latencyTestState = latencyTestState,
                profileSort = profileSort,
                onProfileSort = viewModel::setProfileSort,
                onScanQr = ::scanQr,
                onShareProfile = { profile ->
                    try { sharePayload = LinkSharePayload(profile.name, ShareLinkCodec.export(profile)) }
                    catch (_: Exception) { Toast.makeText(context, "This configuration cannot be exported", Toast.LENGTH_SHORT).show() }
                },
                onShareSubscription = { sub -> sharePayload = LinkSharePayload(sub.name, sub.url) },
                onToggleConnection = requestVpnPermissionAndConnect,
                onSelectProfile = { viewModel.selectProfile(it) },
                onEditProfile = { profile ->
                    profileToEdit = profile
                    navController.navigate("add_edit_profile")
                },
                onDeleteProfile = { viewModel.deleteProfile(it) },
                onAddProfile = { 
                    showAddProfileDialog = true
                },
                onMeasureLatency = { viewModel.measureAllLatencies() },
                onStopLatency = viewModel::stopLatencyTests,
                onUsageHistory = { navController.navigate("usage_history") },
                onTestCurrentLatency = { viewModel.testCurrentLatency() },
                onNavigateToLogs = { navController.navigate("logs") },
                onNavigateToSettings = { navController.navigate("settings") },
                updateVersion = updateVersion,
                onOpenUpdate = { navController.navigate("app_updates") { launchSingleTop = true } },
                onPlayUpdate = openPlayInternalUpdate,
                failoverNotice = failoverNotice,
                onSwitchBackFromFailover = viewModel::switchBackFromFailover,
                onDismissFailoverNotice = viewModel::dismissFailoverNotice,
                onAddSubscription = { url, name -> viewModel.addSubscription(url, name) },
                onRefreshSubscription = { viewModel.refreshSubscription(it) },
                onRefreshAllSubscriptions = { viewModel.refreshAllSubscriptions() },
                onDeleteSubscription = { viewModel.deleteSubscription(it) },
                onUpdateSubscription = { viewModel.updateSubscription(it) }
            )
        }
        
        composable("add_edit_profile") {
            AddEditProfileScreen(
                existingProfile = profileToEdit,
                initialProtocol = selectedProtocolForNew ?: VpnProtocol.OPENCONNECT,
                onSave = { profile ->
                    if (profileToEdit != null) {
                        viewModel.updateProfile(profile)
                    } else {
                        viewModel.addProfile(profile)
                    }
                    navController.popBackStack()
                },
                onNavigateBack = { navController.popBackStack() }
            )
        }
        
        composable("logs") {
            LogsScreen(
                logs = logs,
                onClearLogs = { viewModel.clearLogs() },
                onNavigateBack = { navController.popBackStack() }
            )
        }
        
        composable("settings") {
            val bufferSize by viewModel.bufferSize.collectAsStateWithLifecycle()
            val tcpNoDelay by viewModel.tcpNoDelay.collectAsStateWithLifecycle()
            val mtuSize by viewModel.mtuSize.collectAsStateWithLifecycle()
            val v2rayMtuSize by viewModel.v2rayMtuSize.collectAsStateWithLifecycle()
            val tunnelDnsUrl by viewModel.tunnelDnsUrl.collectAsStateWithLifecycle()
            val useFakeIp by viewModel.useFakeIp.collectAsStateWithLifecycle()
            val useLegacyServerDns by viewModel.useLegacyServerDns.collectAsStateWithLifecycle()
            val preferIpv6 by viewModel.preferIpv6.collectAsStateWithLifecycle()
            val excludedApps by viewModel.excludedApps.collectAsStateWithLifecycle()
            val bypassIran by viewModel.bypassIran.collectAsStateWithLifecycle()
            val bypassPrivateIps by viewModel.bypassPrivateIps.collectAsStateWithLifecycle()
            val blockAds by viewModel.blockAds.collectAsStateWithLifecycle()
            val blockMalware by viewModel.blockMalware.collectAsStateWithLifecycle()
            val autoFailover by viewModel.autoFailover.collectAsStateWithLifecycle()
            val autoConnectOnBoot by viewModel.autoConnectOnBoot.collectAsStateWithLifecycle()
            val tlsFragment by viewModel.tlsFragment.collectAsStateWithLifecycle()
            val tlsRecordFragment by viewModel.tlsRecordFragment.collectAsStateWithLifecycle()
            val chainProxyProfileId by viewModel.chainProxyProfileId.collectAsStateWithLifecycle()
            val customBypassDomains by viewModel.customBypassDomains.collectAsStateWithLifecycle()
            val customBypassIps by viewModel.customBypassIps.collectAsStateWithLifecycle()
            val appLanguage by viewModel.appLanguage.collectAsStateWithLifecycle()
            val forceXhttpStreamUp by viewModel.forceXhttpStreamUp.collectAsStateWithLifecycle()
            val coreEngineMode by viewModel.coreEngineMode.collectAsStateWithLifecycle()
            
            SettingsScreen(
                bufferSize = bufferSize,
                tcpNoDelay = tcpNoDelay,
                mtuSize = mtuSize,
                onMtuSizeChange = viewModel::setMtuSize,
                v2rayMtuSize = v2rayMtuSize,
                onV2RayMtuSizeChange = viewModel::setV2RayMtuSize,
                coreEngineMode = coreEngineMode,
                onCoreEngineModeChange = viewModel::setCoreEngineMode,
                tunnelDnsUrl = tunnelDnsUrl,
                useFakeIp = useFakeIp,
                useLegacyServerDns = useLegacyServerDns,
                onTunnelDnsUrlChange = viewModel::setTunnelDnsUrl,
                onUseFakeIpChange = viewModel::setUseFakeIp,
                onUseLegacyServerDnsChange = viewModel::setUseLegacyServerDns,
                preferIpv6 = preferIpv6,
                onPreferIpv6Change = viewModel::setPreferIpv6,
                bypassIran = bypassIran,
                bypassPrivateIps = bypassPrivateIps,
                blockAds = blockAds,
                blockMalware = blockMalware,
                autoFailover = autoFailover,
                autoConnectOnLaunch = autoConnectOnLaunch,
                autoConnectOnBoot = autoConnectOnBoot,
                tlsFragment = tlsFragment,
                tlsRecordFragment = tlsRecordFragment,
                chainProxyProfileId = chainProxyProfileId,
                availableProfiles = profiles,
                selectedProfileId = selectedProfile?.id,
                forceXhttpStreamUp = forceXhttpStreamUp,
                onForceXhttpStreamUpChange = viewModel::setForceXhttpStreamUp,
                excludedApps = excludedApps,
                onBufferSizeChange = { viewModel.setBufferSize(it) },
                onTcpNoDelayChange = { viewModel.setTcpNoDelay(it) },
                onBypassIranChange = { viewModel.setBypassIran(it) },
                onBypassPrivateIpsChange = { viewModel.setBypassPrivateIps(it) },
                onBlockAdsChange = { viewModel.setBlockAds(it) },
                onBlockMalwareChange = { viewModel.setBlockMalware(it) },
                onAutoFailoverChange = { viewModel.setAutoFailover(it) },
                onAutoConnectOnLaunchChange = { viewModel.setAutoConnectOnLaunch(it) },
                onAutoConnectOnBootChange = { viewModel.setAutoConnectOnBoot(it) },
                onTlsFragmentChange = { viewModel.setTlsFragment(it) },
                onTlsRecordFragmentChange = { rec ->
                    viewModel.setTlsFragmentConfig(
                        viewModel.tlsFragmentPackets.value,
                        viewModel.tlsFragmentLength.value,
                        viewModel.tlsFragmentInterval.value,
                        rec
                    )
                },
                onChainProxyProfileIdChange = { viewModel.setChainProxyProfileId(it) },
                customBypassDomains = customBypassDomains,
                customBypassIps = customBypassIps,
                onCustomBypassSave = { domains, ips -> viewModel.setCustomBypassRules(domains, ips) },
                appLanguage = appLanguage,
                onAppLanguageChange = viewModel::setAppLanguage,
                onExportSvpnBackup = { password ->
                    pendingSvpnExportPassword = password
                    exportSvpnLauncher.launch("securevpn-backup.svpn")
                },
                onImportSvpnBackup = { password ->
                    pendingSvpnImportPassword = password
                    importSvpnLauncher.launch(arrayOf("*/*"))
                },
                onIranRulesUpdated = { viewModel.reloadRoutingForUpdatedIranRules() },
                onNavigateToSplitTunnel = { navController.navigate("split_tunnel") },
                onOpenPrivacyPolicy = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://securevpn.rahanetmci.com/privacy/")))
                    }.onFailure {
                        Toast.makeText(context, "Could not open the privacy policy", Toast.LENGTH_SHORT).show()
                    }
                },
                onNetworkTools = { navController.navigate("network_tools") },
                onUsageHistory = { navController.navigate("usage_history") },
                onCheckForUpdates = if (BuildConfig.GITHUB_UPDATES) {
                    { navController.navigate("app_updates") }
                } else openPlayInternalUpdate,
                onNavigateBack = { navController.popBackStack() }
            )
        }
        composable("network_tools") {
            com.vpnapp.ui.screens.NetworkToolsScreen(alwaysOn,killSwitch,
                connectionInfo.state == ConnectionState.CONNECTED) { navController.popBackStack() }
        }
        if (BuildConfig.GITHUB_UPDATES) {
            composable("app_updates") {
                com.vpnapp.update.UpdateScreen { navController.popBackStack() }
            }
        }
        composable("usage_history") {
            com.vpnapp.ui.screens.UsageHistoryScreen { navController.popBackStack() }
        }

        composable("split_tunnel") {
            val excludedApps by viewModel.excludedApps.collectAsStateWithLifecycle()
            
            SplitTunnelScreen(
                excludedApps = excludedApps,
                onExcludedAppsChange = { viewModel.setExcludedApps(it) },
                onNavigateBack = { navController.popBackStack() }
            )
        }
    }
    }
    
    LaunchedEffect(subscriptionImport.imported) {
        subscriptionImport.imported?.let {
            Toast.makeText(context, "$it configurations imported", Toast.LENGTH_LONG).show()
            viewModel.clearSubscriptionImportResult()
        }
    }
    if (subscriptionImport.loading || subscriptionImport.error != null) AlertDialog(
        onDismissRequest = { if (!subscriptionImport.loading) viewModel.clearSubscriptionImportResult() },
        containerColor = com.vpnapp.ui.theme.CurrentCard,
        title = {
            Text(
                if (subscriptionImport.loading) "Importing subscription" else "Import failed",
                color = com.vpnapp.ui.theme.CurrentTextPrimary
            )
        },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (subscriptionImport.loading) CircularProgressIndicator()
            Text(
                subscriptionImport.error ?: "Downloading and reading VPN configurations…",
                color = com.vpnapp.ui.theme.CurrentTextSecondary
            )
        } },
        confirmButton = { TextButton(onClick = {
            if (subscriptionImport.loading) viewModel.cancelSubscriptionImport() else viewModel.clearSubscriptionImportResult()
        }, modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))) { Text(if (subscriptionImport.loading) "Cancel" else "OK") } })

    sharePayload?.let { LinkShareDialog(it) { sharePayload = null } }
    openConnectGroupPrompt?.let { prompt ->
        var selectedValue by remember(prompt) { mutableStateOf(prompt.initialGroupValue) }
        var searchQuery by remember(prompt) { mutableStateOf("") }
        val filtered = remember(prompt.groups, searchQuery) {
            val q = searchQuery.trim()
            if (q.isEmpty()) prompt.groups
            else prompt.groups.filter { it.label.contains(q, ignoreCase = true) || it.value.contains(q, ignoreCase = true) }
        }
        val activeGroup = remember(prompt.groups, filtered, selectedValue) {
            prompt.groups.firstOrNull { it.value == selectedValue } ?: filtered.firstOrNull()
        }
        val connectButtonFocus = remember { FocusRequester() }
        AlertDialog(
            onDismissRequest = viewModel::cancelOpenConnectGroup,
            containerColor = com.vpnapp.ui.theme.CurrentCard,
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Select Server Group", color = com.vpnapp.ui.theme.CurrentTextPrimary)
                    Text(
                        text = "${prompt.profile.name} · ${prompt.profile.serverAddress}",
                        style = MaterialTheme.typography.bodySmall,
                        color = com.vpnapp.ui.theme.CurrentTextSecondary
                    )
                }
            },
            text = {
                val keyboardController = LocalSoftwareKeyboardController.current
                LaunchedEffect(isTv, prompt) {
                    if (isTv && activeGroup != null) {
                        kotlinx.coroutines.delay(100)
                        keyboardController?.hide()
                        runCatching { connectButtonFocus.requestFocus() }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (prompt.groups.size > 6) {
                        val searchEditState = rememberTvTextFieldEditState()
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it.replace("\n", "").replace("\r", "") },
                            placeholder = { Text("Search ${prompt.groups.size} groups...") },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            singleLine = true,
                            readOnly = searchEditState.readOnly,
                            interactionSource = searchEditState.interactionSource,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = {
                                searchEditState.endEdit()
                                keyboardController?.hide()
                            }),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = com.vpnapp.ui.theme.CurrentTextPrimary,
                                unfocusedTextColor = com.vpnapp.ui.theme.CurrentTextPrimary,
                                focusedBorderColor = com.vpnapp.ui.theme.CurrentAccent,
                                unfocusedBorderColor = com.vpnapp.ui.theme.CurrentTextMuted
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(searchEditState.focusRequester)
                                .tvTextFieldNavigation(editState = searchEditState)
                        )
                    }
                    androidx.compose.foundation.lazy.LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        if (filtered.isEmpty()) {
                            item {
                                Text(
                                    "No matching groups found",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = com.vpnapp.ui.theme.CurrentTextSecondary
                                )
                            }
                        } else {
                            items(filtered.size) { index ->
                                val group = filtered[index]
                                val isSelected = activeGroup?.value == group.value
                                Surface(
                                    onClick = { selectedValue = group.value },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .tvFocusHighlight(RoundedCornerShape(10.dp), focusedScale = 1.02f)
                                ) {
                                    androidx.compose.foundation.layout.Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                                    ) {
                                        RadioButton(
                                            selected = isSelected,
                                            onClick = null
                                        )
                                        Text(
                                            text = group.label,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = com.vpnapp.ui.theme.CurrentTextPrimary,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = activeGroup != null,
                    onClick = { activeGroup?.let(viewModel::confirmOpenConnectGroup) },
                    modifier = Modifier
                        .focusRequester(connectButtonFocus)
                        .tvFocusHighlight(RoundedCornerShape(20.dp))
                ) { Text("Connect") }
            },
            dismissButton = {
                TextButton(
                    onClick = viewModel::cancelOpenConnectGroup,
                    modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))
                ) { Text("Cancel") }
            }
        )
    }
    pendingImport?.let { text ->
        val parsed = remember(text) { ShareLinkCodec.parseImport(text) }
        var subscriptionName by rememberSaveable(text) { mutableStateOf("") }
        val importButtonFocus = remember { FocusRequester() }
        val cancelButtonFocus = remember { FocusRequester() }
        fun confirmImport() {
            when (parsed) {
                is LinkImport.Profile -> {
                    viewModel.addProfile(parsed.profile)
                    Toast.makeText(context, "Configuration imported", Toast.LENGTH_SHORT).show()
                }
                is LinkImport.Subscription -> viewModel.addSubscription(parsed.url, subscriptionName.trim().ifEmpty { null })
                null -> Unit
            }
            pendingImport = null
        }
        AlertDialog(
            onDismissRequest = { pendingImport = null },
            containerColor = com.vpnapp.ui.theme.CurrentCard,
            title = {
                Text(
                    if (parsed is LinkImport.Subscription) "Add subscription" else "Import configuration",
                    color = com.vpnapp.ui.theme.CurrentTextPrimary
                )
            },
            text = {
                val keyboardController = LocalSoftwareKeyboardController.current
                LaunchedEffect(isTv, text) {
                    if (isTv) {
                        kotlinx.coroutines.delay(100)
                        keyboardController?.hide()
                        runCatching {
                            if (parsed != null) importButtonFocus.requestFocus()
                            else cancelButtonFocus.requestFocus()
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    when (parsed) {
                        is LinkImport.Profile -> {
                            Text(parsed.profile.name, color = com.vpnapp.ui.theme.CurrentTextPrimary)
                            Text(
                                "${parsed.profile.protocol.displayName} · ${parsed.profile.serverAddress}:${parsed.profile.port}",
                                color = com.vpnapp.ui.theme.CurrentTextSecondary
                            )
                        }
                        is LinkImport.Subscription -> {
                            val subNameEditState = rememberTvTextFieldEditState()
                            Text(
                                parsed.url,
                                maxLines = 4,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                color = com.vpnapp.ui.theme.CurrentTextSecondary
                            )
                            OutlinedTextField(
                                value = subscriptionName,
                                onValueChange = { subscriptionName = it.replace("\n", "").replace("\r", "") },
                                label = { Text("Subscription name (optional)") },
                                singleLine = true,
                                readOnly = subNameEditState.readOnly,
                                interactionSource = subNameEditState.interactionSource,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(
                                    onDone = {
                                        subNameEditState.endEdit()
                                        keyboardController?.hide()
                                        runCatching { importButtonFocus.requestFocus() }
                                    }
                                ),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = com.vpnapp.ui.theme.CurrentTextPrimary,
                                    unfocusedTextColor = com.vpnapp.ui.theme.CurrentTextPrimary,
                                    focusedBorderColor = com.vpnapp.ui.theme.CurrentAccent,
                                    unfocusedBorderColor = com.vpnapp.ui.theme.CurrentTextMuted,
                                    focusedLabelColor = com.vpnapp.ui.theme.CurrentAccent,
                                    unfocusedLabelColor = com.vpnapp.ui.theme.CurrentTextSecondary
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(subNameEditState.focusRequester)
                                    .focusProperties {
                                        down = importButtonFocus
                                        next = importButtonFocus
                                    }
                                    .tvTextFieldNavigation(
                                        editState = subNameEditState,
                                        onMoveDown = { runCatching { importButtonFocus.requestFocus() } },
                                        onSubmit = { runCatching { importButtonFocus.requestFocus() } }
                                    )
                            )
                        }
                        null -> Text("Unsupported link", color = com.vpnapp.ui.theme.CurrentTextPrimary)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = parsed != null,
                    onClick = ::confirmImport,
                    modifier = Modifier
                        .focusRequester(importButtonFocus)
                        .tvFocusHighlight(RoundedCornerShape(20.dp))
                ) { Text("Import") }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { pendingImport = null },
                    modifier = Modifier
                        .focusRequester(cancelButtonFocus)
                        .tvFocusHighlight(RoundedCornerShape(20.dp))
                ) { Text("Cancel") }
            }
        )
    }
    if (showCameraPermissionHelp) AlertDialog(onDismissRequest = { showCameraPermissionHelp = false },
        containerColor = com.vpnapp.ui.theme.CurrentCard,
        title = { Text("Camera permission", color = com.vpnapp.ui.theme.CurrentTextPrimary) },
        text = { Text("Allow camera access in app settings to scan QR codes. You can also import a link from the clipboard.", color = com.vpnapp.ui.theme.CurrentTextSecondary) },
        confirmButton = {
            TextButton(onClick = {
                showCameraPermissionHelp = false
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            }, modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))) { Text("Open settings") }
        }, dismissButton = { TextButton(onClick = { showCameraPermissionHelp = false }, modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))) { Text("Cancel") } })

    if (showVpnDisclosure) {
        val agreeFocus = remember { FocusRequester() }
        AlertDialog(
            onDismissRequest = { showVpnDisclosure = false },
            containerColor = com.vpnapp.ui.theme.CurrentCard,
            title = { Text("Before you connect", color = com.vpnapp.ui.theme.CurrentTextPrimary) },
            text = {
                LaunchedEffect(isTv) {
                    if (isTv) {
                        kotlinx.coroutines.delay(100)
                        runCatching { agreeFocus.requestFocus() }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "SecureVPN requires an encrypted connection from your device to the selected VPN server. Profiles without TLS, REALITY, or protocol encryption cannot connect. Android sends routed traffic through that server, whose operator may process or log it under their own terms. SecureVPN does not operate those servers.",
                        color = com.vpnapp.ui.theme.CurrentTextPrimary
                    )
                    Text(
                        "IP and latency checks contact external providers, which can receive your public IP and technical request data. Apps you exclude in Split Tunneling use your regular network.",
                        color = com.vpnapp.ui.theme.CurrentTextSecondary
                    )
                    TextButton(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://securevpn.rahanetmci.com/privacy/")))
                            }.onFailure {
                                Toast.makeText(context, "Could not open the privacy policy", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))
                    ) { Text("Read Privacy Policy") }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        disclosurePreferences.edit().putBoolean("vpn_traffic_v1", true).apply()
                        vpnDisclosureAccepted = true
                        showVpnDisclosure = false
                        connectWithSystemPermission()
                    },
                    modifier = Modifier
                        .focusRequester(agreeFocus)
                        .tvFocusHighlight(RoundedCornerShape(20.dp))
                ) { Text("Agree and continue") }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showVpnDisclosure = false },
                    modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))
                ) { Text("Cancel") }
            }
        )
    }

    // Protocol Selection Dialog
    if (showAddProfileDialog) {
        val firstActionFocus = remember { FocusRequester() }
        AlertDialog(
            onDismissRequest = { showAddProfileDialog = false },
            title = { 
                Text(
                    "Select Protocol",
                    color = com.vpnapp.ui.theme.CurrentTextPrimary
                )
            },
            text = {
                LaunchedEffect(isTv) {
                    if (isTv) {
                        kotlinx.coroutines.delay(100)
                        runCatching { firstActionFocus.requestFocus() }
                    }
                }
                Column(
                    modifier = Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (hasCamera) {
                        Button(
                            onClick = ::scanQr,
                            modifier = Modifier
                                .fillMaxWidth()
                                .tvFocusHighlight(RoundedCornerShape(24.dp))
                        ) {
                            Icon(Icons.Default.QrCodeScanner, contentDescription = null)
                            Spacer(Modifier.width(8.dp)); Text("Scan QR")
                        }
                    }
                    Button(
                        onClick = ::importClipboard,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(firstActionFocus)
                            .tvFocusHighlight(RoundedCornerShape(24.dp)),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = com.vpnapp.ui.theme.CurrentAccent
                        )
                    ) {
                        Icon(Icons.Default.ContentPaste, contentDescription = null)
                        Spacer(Modifier.width(8.dp)); Text("Import from Clipboard")
                    }
                    OutlinedButton(
                        onClick = {
                            showAddProfileDialog = false
                            manualLinkInput = ""
                            showManualLinkImportDialog = true
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .tvFocusHighlight(RoundedCornerShape(24.dp))
                    ) {
                        Icon(Icons.Default.Link, contentDescription = null)
                        Spacer(Modifier.width(8.dp)); Text("Paste / Enter Link")
                    }
                    // OpenConnect
                    OutlinedButton(
                        onClick = {
                            showAddProfileDialog = false
                            selectedProtocolForNew = VpnProtocol.OPENCONNECT
                            importFromClipboard = false
                            profileToEdit = null
                            navController.navigate("add_edit_profile")
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .tvFocusHighlight(RoundedCornerShape(24.dp)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = com.vpnapp.ui.theme.CurrentAccent
                        )
                    ) {
                        Icon(Icons.Default.VpnLock, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("OpenConnect")
                    }
                    
                    // V2ray
                    Button(
                        onClick = {
                            showAddProfileDialog = false
                            showV2rayOptionsDialog = true
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .tvFocusHighlight(RoundedCornerShape(24.dp)),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFFF9800),
                            contentColor = Color(0xFF111111)
                        )
                    ) {
                        Icon(Icons.Default.Bolt, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("V2ray (VLESS/VMess/Trojan)")
                    }
                    
                    // SSTP
                    OutlinedButton(
                        onClick = {
                            showAddProfileDialog = false
                            selectedProtocolForNew = VpnProtocol.SSTP
                            importFromClipboard = false
                            profileToEdit = null
                            navController.navigate("add_edit_profile")
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .tvFocusHighlight(RoundedCornerShape(24.dp)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = com.vpnapp.ui.theme.SstpColor
                        )
                    ) {
                        Icon(Icons.Default.Security, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("SSTP")
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(
                    onClick = { showAddProfileDialog = false },
                    modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))
                ) {
                    Text("Cancel", color = com.vpnapp.ui.theme.CurrentTextSecondary)
                }
            },
            containerColor = com.vpnapp.ui.theme.CurrentCard,
            shape = RoundedCornerShape(16.dp)
        )
    }
    
    // V2ray Options Dialog
    if (showV2rayOptionsDialog) {
        val firstV2rayFocus = remember { FocusRequester() }
        AlertDialog(
            onDismissRequest = { showV2rayOptionsDialog = false },
            title = { 
                Text(
                    "Add V2ray Config",
                    color = com.vpnapp.ui.theme.CurrentTextPrimary
                )
            },
            text = {
                LaunchedEffect(isTv) {
                    if (isTv) {
                        kotlinx.coroutines.delay(100)
                        runCatching { firstV2rayFocus.requestFocus() }
                    }
                }
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Import from Clipboard
                    Button(
                        onClick = ::importClipboard,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(firstV2rayFocus)
                            .tvFocusHighlight(RoundedCornerShape(24.dp)),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = com.vpnapp.ui.theme.CurrentAccent
                        )
                    ) {
                        Icon(Icons.Default.ContentPaste, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Import from Clipboard")
                    }
                    
                    if (hasCamera) {
                        OutlinedButton(
                            onClick = ::scanQr,
                            modifier = Modifier
                                .fillMaxWidth()
                                .tvFocusHighlight(RoundedCornerShape(24.dp))
                        ) {
                            Icon(Icons.Default.QrCodeScanner, contentDescription = null)
                            Spacer(Modifier.width(8.dp)); Text("Scan QR")
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            showV2rayOptionsDialog = false
                            manualLinkInput = ""
                            showManualLinkImportDialog = true
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .tvFocusHighlight(RoundedCornerShape(24.dp))
                    ) {
                        Icon(Icons.Default.Link, contentDescription = null)
                        Spacer(Modifier.width(8.dp)); Text("Paste / Enter Link")
                    }
                    // Add Manually
                    OutlinedButton(
                        onClick = {
                            showV2rayOptionsDialog = false
                            selectedProtocolForNew = VpnProtocol.VLESS
                            importFromClipboard = false
                            profileToEdit = null
                            navController.navigate("add_edit_profile")
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .tvFocusHighlight(RoundedCornerShape(24.dp)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = com.vpnapp.ui.theme.CurrentAccent
                        )
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Add Config Manually")
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(
                    onClick = { showV2rayOptionsDialog = false },
                    modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))
                ) {
                    Text("Cancel", color = com.vpnapp.ui.theme.CurrentTextSecondary)
                }
            },
            containerColor = com.vpnapp.ui.theme.CurrentCard,
            shape = RoundedCornerShape(16.dp)
        )
    }

    if (showManualLinkImportDialog) {
        val linkFieldFocus = remember { FocusRequester() }
        val pasteBtnFocus = remember { FocusRequester() }
        val continueBtnFocus = remember { FocusRequester() }
        var focusContinuePending by remember { mutableStateOf(false) }
        fun submitManualLink() {
            val candidate = manualLinkInput.trim()
            if (candidate.isBlank()) {
                Toast.makeText(context, "Enter or paste a link first", Toast.LENGTH_SHORT).show()
                return
            }
            showManualLinkImportDialog = false
            manualLinkInput = ""
            previewImport(candidate)
        }
        AlertDialog(
            onDismissRequest = { showManualLinkImportDialog = false },
            title = {
                Text(
                    "Import VPN Link or Subscription",
                    color = com.vpnapp.ui.theme.CurrentTextPrimary
                )
            },
            text = {
                val keyboardController = LocalSoftwareKeyboardController.current
                val linkEditState = rememberTvTextFieldEditState(linkFieldFocus)
                LaunchedEffect(isTv) {
                    if (isTv) {
                        kotlinx.coroutines.delay(100)
                        keyboardController?.hide()
                        runCatching { pasteBtnFocus.requestFocus() }
                    }
                }
                LaunchedEffect(focusContinuePending, manualLinkInput.isNotBlank()) {
                    if (focusContinuePending && manualLinkInput.isNotBlank()) {
                        kotlinx.coroutines.delay(50)
                        keyboardController?.hide()
                        runCatching { continueBtnFocus.requestFocus() }
                        focusContinuePending = false
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Enter or paste a vless://, vmess://, trojan://, ss://, hy2://, tuic://, anytls://, wireguard:// link, WireGuard .conf, or https:// subscription URL.",
                        style = MaterialTheme.typography.bodySmall,
                        color = com.vpnapp.ui.theme.CurrentTextSecondary
                    )
                    OutlinedTextField(
                        value = manualLinkInput,
                        onValueChange = { manualLinkInput = it },
                        placeholder = { Text("vless://, hy2://, tuic://, wg:// or https://...") },
                        singleLine = false,
                        maxLines = 5,
                        readOnly = linkEditState.readOnly,
                        interactionSource = linkEditState.interactionSource,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                linkEditState.endEdit()
                                keyboardController?.hide()
                                if (manualLinkInput.isNotBlank()) runCatching { continueBtnFocus.requestFocus() }
                                else runCatching { pasteBtnFocus.requestFocus() }
                            }
                        ),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = com.vpnapp.ui.theme.CurrentTextPrimary,
                            unfocusedTextColor = com.vpnapp.ui.theme.CurrentTextPrimary,
                            focusedBorderColor = com.vpnapp.ui.theme.CurrentAccent,
                            unfocusedBorderColor = com.vpnapp.ui.theme.CurrentTextMuted,
                            focusedPlaceholderColor = com.vpnapp.ui.theme.CurrentTextMuted,
                            unfocusedPlaceholderColor = com.vpnapp.ui.theme.CurrentTextMuted,
                            cursorColor = com.vpnapp.ui.theme.CurrentAccent
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(linkFieldFocus)
                            .focusProperties {
                                down = pasteBtnFocus
                                next = pasteBtnFocus
                            }
                            .tvTextFieldNavigation(
                                editState = linkEditState,
                                onMoveDown = { runCatching { pasteBtnFocus.requestFocus() } },
                                onSubmit = {
                                    if (manualLinkInput.isNotBlank()) runCatching { continueBtnFocus.requestFocus() }
                                    else runCatching { pasteBtnFocus.requestFocus() }
                                }
                            )
                    )
                    OutlinedButton(
                        onClick = {
                            val clipText = readClipboardText()?.trim()
                            if (clipText.isNullOrBlank()) {
                                Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                            } else {
                                manualLinkInput = if (com.vpnapp.data.V2RayLinkParser.parseWireGuardConf(clipText) != null) clipText
                                    else clipText.replace("\n", "").replace("\r", "")
                                keyboardController?.hide()
                                focusContinuePending = true
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(pasteBtnFocus)
                            .focusProperties {
                                up = linkFieldFocus
                                if (manualLinkInput.isNotBlank()) down = continueBtnFocus
                            }
                            .tvFocusHighlight(RoundedCornerShape(24.dp))
                    ) {
                        Icon(Icons.Default.ContentPaste, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Paste from Clipboard")
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = manualLinkInput.isNotBlank(),
                    onClick = ::submitManualLink,
                    modifier = Modifier
                        .focusRequester(continueBtnFocus)
                        .tvFocusHighlight(RoundedCornerShape(20.dp))
                ) {
                    Text("Continue")
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showManualLinkImportDialog = false },
                    modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))
                ) {
                    Text("Cancel", color = com.vpnapp.ui.theme.CurrentTextSecondary)
                }
            },
            containerColor = com.vpnapp.ui.theme.CurrentCard,
            shape = RoundedCornerShape(16.dp)
        )
    }
}


