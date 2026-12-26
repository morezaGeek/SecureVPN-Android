package com.vpnapp.ui.screens

import androidx.activity.compose.BackHandler

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import com.vpnapp.ui.components.appClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.text.style.TextOverflow
import com.vpnapp.BuildConfig
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.vpnapp.data.*
import com.vpnapp.ui.components.*
import com.vpnapp.ui.theme.*
import com.vpnapp.ui.tv.rememberHasCamera
import com.vpnapp.ui.tv.rememberIsTv
import com.vpnapp.ui.tv.rememberTvTextFieldEditState
import com.vpnapp.ui.tv.tvFocusHighlight
import com.vpnapp.ui.tv.tvTextFieldNavigation
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    connectionInfo: VpnConnectionInfo,
    profiles: List<VpnProfile>,
    selectedProfile: VpnProfile?,
    logs: List<ConnectionLog>,
    subscriptions: List<VpnSubscription>,
    onToggleConnection: () -> Unit,
    onSelectProfile: (VpnProfile) -> Unit,
    onEditProfile: (VpnProfile) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onAddProfile: () -> Unit,
    onMeasureLatency: () -> Unit,
    onTestCurrentLatency: () -> Unit,
    onNavigateToLogs: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onAddSubscription: (String, String?) -> Unit,
    onRefreshSubscription: (String) -> Unit,
    onRefreshAllSubscriptions: () -> Unit,
    onDeleteSubscription: (String) -> Unit,
    onUpdateSubscription: (VpnSubscription) -> Unit,
    localAddresses: String = "",
    selectedSubscriptionId: String? = null,
    onSelectSubscription: (String?) -> Unit = {},
    refreshingSubscriptions: Set<String> = emptySet(),
    onShareProfile: (VpnProfile) -> Unit = {},
    onShareSubscription: (VpnSubscription) -> Unit = {},
    onScanQr: () -> Unit = {},
    latencyTestState: LatencyTestState = LatencyTestState(),
    profileSort: ProfileSort = ProfileSort.DEFAULT,
    onProfileSort: (ProfileSort) -> Unit = {},
    onStopLatency: () -> Unit = {},
    onUsageHistory: () -> Unit = {},
    smartPreparing: Boolean = false,
    onCancelSmartConnection: () -> Unit = {},
    fetchingOpenConnectGroups: Boolean = false,
    onCancelOpenConnectGroup: () -> Unit = {},
    updateVersion: String? = null,
    onOpenUpdate: () -> Unit = {},
    onPlayUpdate: (() -> Unit)? = null,
    failoverNotice: FailoverNotice? = null,
    onSwitchBackFromFailover: () -> Unit = {},
    onDismissFailoverNotice: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var showDeleteDialog by remember { mutableStateOf<VpnProfile?>(null) }
    var showAddSubDialog by remember { mutableStateOf(false) }
    var subUrlInput by remember { mutableStateOf("") }
    var subNameInput by remember { mutableStateOf("") }
    var showDeleteSubDialog by remember { mutableStateOf<VpnSubscription?>(null) }
    var showEditSubDialog by remember { mutableStateOf<VpnSubscription?>(null) }
    val selectedSubscriptionFilter = selectedSubscriptionId
    // The action target is separate from the profile selected for connection.
    var actionProfileId by remember(selectedSubscriptionId) { mutableStateOf<String?>(null) }
    val actionProfile = actionProfileId?.let { id ->
        profiles.find { it.id == id && (selectedSubscriptionFilter == null || it.subscriptionId == selectedSubscriptionFilter) }
    }
    BackHandler(enabled = actionProfile != null) { actionProfileId = null }
    var expandedLogs by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    val subscriptionListState = rememberLazyListState()
    LaunchedEffect(selectedSubscriptionId, subscriptions.map { it.id }) {
        val index = subscriptions.indexOfFirst { it.id == selectedSubscriptionId }
        subscriptionListState.scrollToItem(if (index < 0) 0 else index + 1)
    }
    
    // Extract connection state ONCE to prevent full object comparison triggering recomposition
    val connectionState = connectionInfo.state
    val context = LocalContext.current
    val isTv = rememberIsTv()
    val hasCamera = rememberHasCamera()
    val connectFocusRequester = remember { FocusRequester() }
    val addProfileFocusRequester = remember { FocusRequester() }
    LaunchedEffect(isTv, profiles.isEmpty()) {
        if (isTv) {
            runCatching {
                if (profiles.isEmpty() && connectionState != ConnectionState.CONNECTED) {
                    addProfileFocusRequester.requestFocus()
                } else {
                    connectFocusRequester.requestFocus()
                }
            }
        }
    }
    
    // Show logs when connecting or connected
    val showInlineLogs = connectionState == ConnectionState.CONNECTING ||
                         connectionState == ConnectionState.CONNECTED ||
                         connectionState == ConnectionState.DISCONNECTING
    val connected = connectionState == ConnectionState.CONNECTED
    val activeProfile = connectionInfo.profile.takeIf {
        connectionState in listOf(ConnectionState.CONNECTED, ConnectionState.CONNECTING, ConnectionState.DISCONNECTING)
    }
    val displayProfile = activeProfile ?: selectedProfile
    val filteredProfiles = remember(profiles, selectedSubscriptionFilter, profileSort) {
        profileSort.apply(
            if (selectedSubscriptionFilter == null) profiles
            else profiles.filter { it.subscriptionId == selectedSubscriptionFilter }
        )
    }
    
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(CurrentBackground)
    ) {
        if (isTv) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                // Left TV Control Pane: Brand, Connect button, Status, IP, Quick Nav
                Column(
                    modifier = Modifier
                        .weight(0.39f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "SecureVPN",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                                color = CurrentTextPrimary
                            )
                            Text(
                                "v${BuildConfig.VERSION_NAME}",
                                style = MaterialTheme.typography.labelSmall,
                                color = CurrentTextSecondary
                            )
                        }
                        if (updateVersion != null) {
                            OutlinedButton(
                                onClick = onOpenUpdate,
                                modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp)),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("v$updateVersion", style = MaterialTheme.typography.labelSmall)
                            }
                        } else if (onPlayUpdate != null) {
                            OutlinedButton(
                                onClick = onPlayUpdate,
                                modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp)),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Update", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }

                    ConnectionButton(
                        connectionState = connectionState,
                        onClick = onToggleConnection,
                        enabled = selectedProfile != null || connected,
                        width = 164.dp,
                        height = 82.dp,
                        modifier = Modifier
                            .focusRequester(connectFocusRequester)
                    )

                    ConnectionStatusIndicator(connectionState = connectionState, compact = true)

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        val tvProfileCode = displayProfile?.let {
                            CountryFlagParser.detectCountryCode(it.name, serverAddress = it.serverAddress)
                        }.orEmpty()
                        val tvProfileName = displayProfile?.let {
                            if (tvProfileCode.isNotEmpty()) CountryFlagParser.stripFlagEmojis(it.name) else it.name
                        } ?: "Select a profile"
                        Text(
                            if (connected) "Connected to" else "Selected profile",
                            style = MaterialTheme.typography.labelSmall,
                            color = CurrentTextSecondary
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (tvProfileCode.isNotEmpty()) {
                                CircularCountryFlag(countryCode = tvProfileCode, size = 24.dp)
                            }
                            Text(
                                tvProfileName,
                                style = MaterialTheme.typography.titleMedium,
                                color = CurrentTextPrimary,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (displayProfile?.protocol == VpnProtocol.OPENCONNECT) {
                            val groupText = displayProfile.openConnectGroupLabel.ifBlank { displayProfile.openConnectGroup }
                            if (groupText.isNotBlank()) {
                                Text(groupText, style = MaterialTheme.typography.labelSmall, color = CurrentAccent,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        val activeSubId = profiles.find { it.id == displayProfile?.id }?.subscriptionId
                            ?: displayProfile?.subscriptionId
                        subscriptions.find { it.id == activeSubId }?.let {
                            Text(it.name, style = MaterialTheme.typography.labelSmall, color = CurrentAccent,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (connected) ConnectionTimer(connectedTime = connectionInfo.stats.connectedTime)
                    }

                    if (connected && failoverNotice != null) {
                        SmartFailoverNoticeBanner(
                            notice = failoverNotice,
                            isTv = true,
                            onSwitchBack = onSwitchBackFromFailover,
                            onDismiss = onDismissFailoverNotice
                        )
                    }

                    if (smartPreparing) {
                        Text("Checking XHTTP modes...", color = CurrentTextSecondary, style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = onCancelSmartConnection, modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))) { Text("Cancel Smart check") }
                    }
                    if (fetchingOpenConnectGroups) {
                        Text("Loading OpenConnect groups...", color = CurrentTextSecondary, style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = onCancelOpenConnectGroup, modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))) { Text("Cancel") }
                    }
                    connectionInfo.errorMessage?.takeIf { connectionState == ConnectionState.ERROR }?.let {
                        Text(it, color = DisconnectedRed, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                    }

                    IpAddressDisplay(
                        publicIp = if (connected) connectionInfo.stats.publicIp else "",
                        originalIp = connectionInfo.stats.originalIp,
                        localAddresses = localAddresses,
                        countryCode = if (connected) connectionInfo.stats.countryCode else "",
                        mtu = if (connected) connectionInfo.stats.mtu else 0,
                        ping = if (connected) connectionInfo.stats.ping else 0,
                        activeCore = if (connected) connectionInfo.stats.activeCore else "",
                        connected = connected,
                        onPingClick = onTestCurrentLatency
                    )
                    if (connected) {
                        CompactTrafficRow(stats = connectionInfo.stats)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onNavigateToSettings,
                            modifier = Modifier
                                .weight(1f)
                                .tvFocusHighlight(RoundedCornerShape(24.dp)),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Settings", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = onNavigateToLogs,
                            modifier = Modifier
                                .weight(1f)
                                .tvFocusHighlight(RoundedCornerShape(24.dp)),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Default.Article, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Logs", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = onUsageHistory,
                            modifier = Modifier
                                .weight(1f)
                                .tvFocusHighlight(RoundedCornerShape(24.dp)),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Usage", maxLines = 1)
                        }
                    }
                }

                // Right TV Content Pane: Subscriptions + Profiles List + Profile Actions
                Column(
                    modifier = Modifier
                        .weight(0.61f)
                        .fillMaxHeight()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Subscriptions",
                            style = MaterialTheme.typography.titleMedium,
                            color = CurrentTextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = onRefreshAllSubscriptions,
                                enabled = refreshingSubscriptions.isEmpty(),
                                modifier = Modifier.tvFocusHighlight(CircleShape)
                            ) {
                                if (refreshingSubscriptions.isNotEmpty()) {
                                    CircularProgressIndicator(Modifier.size(18.dp), color = CurrentAccent, strokeWidth = 2.dp)
                                } else Icon(Icons.Default.Refresh, contentDescription = "Refresh subscriptions", tint = CurrentAccent)
                            }
                            TextButton(
                                onClick = {
                                    subUrlInput = ""
                                    subNameInput = ""
                                    showAddSubDialog = true
                                },
                                modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, tint = CurrentAccent, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Add Sub", color = CurrentAccent, fontWeight = FontWeight.Medium)
                            }
                        }
                    }

                    androidx.compose.foundation.lazy.LazyRow(
                        state = subscriptionListState,
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(vertical = 4.dp, horizontal = 2.dp)
                    ) {
                        item {
                            FilterChip(
                                selected = selectedSubscriptionFilter == null,
                                onClick = { onSelectSubscription(null) },
                                label = { Text("All") },
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.tvFocusHighlight(RoundedCornerShape(16.dp)),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = CurrentAccent,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                                )
                            )
                        }
                        items(subscriptions, key = { it.id }) { sub ->
                            FilterChip(
                                selected = selectedSubscriptionFilter == sub.id,
                                onClick = { onSelectSubscription(sub.id) },
                                label = { Text(sub.name) },
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.tvFocusHighlight(RoundedCornerShape(16.dp)),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = CurrentAccent,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                                    selectedTrailingIconColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                trailingIcon = {
                                    IconButton(
                                        onClick = {
                                            subUrlInput = sub.url
                                            subNameInput = sub.name
                                            showEditSubDialog = sub
                                        },
                                        modifier = Modifier
                                            .size(22.dp)
                                            .tvFocusHighlight(CircleShape, borderWidth = 2.dp)
                                    ) {
                                        Icon(Icons.Default.Edit, contentDescription = "Edit", modifier = Modifier.size(14.dp))
                                    }
                                }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "VPN Profiles (${filteredProfiles.size})",
                            style = MaterialTheme.typography.titleMedium,
                            color = CurrentTextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box {
                                IconButton(
                                    onClick = { showSortMenu = true },
                                    modifier = Modifier.tvFocusHighlight(CircleShape)
                                ) {
                                    Icon(Icons.Default.Sort, contentDescription = "Sort profiles", tint = CurrentAccent)
                                }
                                DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                                    ProfileSort.entries.forEach { sort ->
                                        DropdownMenuItem(
                                            text = { Text(sort.label) },
                                            onClick = { onProfileSort(sort); showSortMenu = false },
                                            trailingIcon = { if (sort == profileSort) Icon(Icons.Default.Check, "Selected") },
                                            modifier = Modifier.tvFocusHighlight(RoundedCornerShape(8.dp), focusedScale = 1.01f)
                                        )
                                    }
                                }
                            }
                            TextButton(
                                onClick = if (latencyTestState.isRunning) onStopLatency else onMeasureLatency,
                                modifier = Modifier
                                    .tvFocusHighlight(RoundedCornerShape(20.dp))
                                    .semantics {
                                        contentDescription = if (latencyTestState.isRunning) "Stop ping tests" else "Start ping tests"
                                    },
                                enabled = latencyTestState.isRunning || connectionState !in listOf(ConnectionState.CONNECTING, ConnectionState.DISCONNECTING)
                            ) {
                                if (latencyTestState.isRunning) CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp), color = ConnectedGreen, strokeWidth = 2.dp)
                                else Icon(Icons.Default.NetworkCheck, contentDescription = null, tint = ConnectedGreen, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = if (latencyTestState.isRunning) "${latencyTestState.completed}/${latencyTestState.total}" else "Ping",
                                    color = ConnectedGreen,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                            TextButton(
                                onClick = onAddProfile,
                                modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, tint = CurrentAccent, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Add", color = CurrentAccent, fontWeight = FontWeight.Medium)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    if (profiles.isEmpty()) {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(24.dp),
                            colors = CardDefaults.cardColors(containerColor = CurrentCard)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(Icons.Default.AddCircleOutline, contentDescription = null, tint = CurrentTextMuted, modifier = Modifier.size(44.dp))
                                Text("No profiles yet", style = MaterialTheme.typography.titleMedium, color = CurrentTextSecondary)
                                Text("Add a VPN profile or subscription to get started", style = MaterialTheme.typography.bodyMedium, color = CurrentTextMuted)
                                Button(
                                    onClick = onAddProfile,
                                    modifier = Modifier
                                        .focusRequester(addProfileFocusRequester)
                                        .tvFocusHighlight(RoundedCornerShape(20.dp)),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = CurrentAccent,
                                        contentColor = MaterialTheme.colorScheme.onPrimary
                                    ),
                                    shape = RoundedCornerShape(20.dp)
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = null)
                                    Spacer(Modifier.width(8.dp))
                                    Text("Add Profile")
                                }
                            }
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 12.dp)
                        ) {
                            items(filteredProfiles, key = { it.id }) { profile ->
                                ProfileCard(
                                    profile = profile,
                                    isTestingLatency = profile.id in latencyTestState.activeIds,
                                    isLatencyQueued = profile.id in latencyTestState.pendingIds,
                                    isSelected = profile.id == selectedProfile?.id,
                                    isActionTarget = profile.id == actionProfile?.id,
                                    connectionState = connectionState,
                                    showActionsButton = true,
                                    onSelect = {
                                        actionProfileId = null
                                        onSelectProfile(profile)
                                    },
                                    onShowActions = { actionProfileId = profile.id }
                                )
                            }
                        }
                    }

                    actionProfile?.let { profile ->
                        ProfileActionsBar(
                            profileName = profile.name,
                            onDismiss = { actionProfileId = null },
                            onEdit = { actionProfileId = null; onEditProfile(profile) },
                            onShare = { actionProfileId = null; onShareProfile(profile) },
                            onDelete = { actionProfileId = null; showDeleteDialog = profile }
                        )
                    }
                }
            }
        } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            // Top bar
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("SecureVPN", style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                            fontWeight = FontWeight.Bold, color = CurrentTextPrimary, maxLines = 1, softWrap = false)
                        Text("v${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                            color = CurrentTextSecondary, maxLines = 1, softWrap = false)
                    }
                },
                actions = {
                    IconButton(onClick = onUsageHistory) {
                        Icon(Icons.Default.History, contentDescription = "History of usage", tint = CurrentTextSecondary)
                    }
                    IconButton(onClick = onNavigateToLogs) {
                        Icon(
                            imageVector = Icons.Default.Article,
                            contentDescription = "Logs",
                            tint = CurrentTextSecondary
                        )
                    }
                    IconButton(onClick = onNavigateToSettings) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Settings",
                            tint = CurrentTextSecondary
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent
                )
            )

            if (updateVersion != null) {
                Surface(
                    onClick = onOpenUpdate,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                    shape = RoundedCornerShape(8.dp),
                    color = CurrentAccent.copy(alpha = 0.09f),
                    contentColor = CurrentAccent,
                    border = BorderStroke(1.dp, CurrentAccent.copy(alpha = 0.35f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(14.dp))
                        Text("Update $updateVersion", style = MaterialTheme.typography.labelSmall)
                    }
                }
            } else if (onPlayUpdate != null) {
                Surface(
                    onClick = onPlayUpdate,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = CurrentAccent.copy(alpha = 0.09f),
                    contentColor = CurrentAccent,
                    border = BorderStroke(1.dp, CurrentAccent.copy(alpha = 0.35f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(14.dp))
                        Text("Update via Google Play", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium)
                    }
                }
            }

            // Main content
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val connected = connectionState == ConnectionState.CONNECTED
                val activeProfile = connectionInfo.profile.takeIf {
                    connectionState in listOf(ConnectionState.CONNECTED, ConnectionState.CONNECTING, ConnectionState.DISCONNECTING)
                }
                val displayProfile = activeProfile ?: selectedProfile
                val phoneProfileCode = displayProfile?.let {
                    CountryFlagParser.detectCountryCode(it.name, serverAddress = it.serverAddress)
                }.orEmpty()
                val phoneProfileName = displayProfile?.let {
                    if (phoneProfileCode.isNotEmpty()) CountryFlagParser.stripFlagEmojis(it.name) else it.name
                } ?: "Select a profile"
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ConnectionButton(
                        connectionState = connectionState,
                        onClick = onToggleConnection,
                        enabled = selectedProfile != null || connected,
                        width = 130.dp,
                        height = 66.dp
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        ConnectionStatusIndicator(connectionState = connectionState, compact = true)
                        Text(if (connected) "Connected to" else "Selected profile",
                            style = MaterialTheme.typography.labelSmall, color = CurrentTextSecondary)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (phoneProfileCode.isNotEmpty()) {
                                CircularCountryFlag(countryCode = phoneProfileCode, size = 22.dp)
                            }
                            Text(phoneProfileName, style = MaterialTheme.typography.titleSmall,
                                color = CurrentTextPrimary, fontWeight = FontWeight.SemiBold,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (displayProfile?.protocol == VpnProtocol.OPENCONNECT) {
                            val groupText = displayProfile.openConnectGroupLabel.ifBlank { displayProfile.openConnectGroup }
                            if (groupText.isNotBlank()) {
                                Text(groupText, style = MaterialTheme.typography.labelSmall, color = CurrentAccent,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        val activeSubId = profiles.find { it.id == displayProfile?.id }?.subscriptionId
                            ?: displayProfile?.subscriptionId
                        subscriptions.find { it.id == activeSubId }?.let {
                            Text(it.name, style = MaterialTheme.typography.labelSmall, color = CurrentAccent,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (connected) ConnectionTimer(connectedTime = connectionInfo.stats.connectedTime)
                    }
                }
                if (smartPreparing) {
                    Text("Checking XHTTP modes...", color = CurrentTextSecondary,
                        style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onCancelSmartConnection) { Text("Cancel Smart check") }
                }
                if (fetchingOpenConnectGroups) {
                    Text("Loading OpenConnect groups...", color = CurrentTextSecondary,
                        style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onCancelOpenConnectGroup) { Text("Cancel") }
                }
                connectionInfo.errorMessage?.takeIf { connectionState == ConnectionState.ERROR }?.let {
                    Text(it, color = DisconnectedRed, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                }
                if (connected && failoverNotice != null) {
                    Spacer(Modifier.height(4.dp))
                    SmartFailoverNoticeBanner(
                        notice = failoverNotice,
                        isTv = false,
                        onSwitchBack = onSwitchBackFromFailover,
                        onDismiss = onDismissFailoverNotice
                    )
                }
                Spacer(Modifier.height(6.dp))
                IpAddressDisplay(
                    publicIp = if (connected) connectionInfo.stats.publicIp else "",
                    originalIp = connectionInfo.stats.originalIp,
                    localAddresses = localAddresses,
                    countryCode = if (connected) connectionInfo.stats.countryCode else "",
                    mtu = if (connected) connectionInfo.stats.mtu else 0,
                    ping = if (connected) connectionInfo.stats.ping else 0,
                    activeCore = if (connected) connectionInfo.stats.activeCore else "",
                    connected = connected,
                    onPingClick = onTestCurrentLatency
                )
                if (connected) {
                    Spacer(Modifier.height(6.dp))
                    CompactTrafficRow(stats = connectionInfo.stats)
                }
                if (showInlineLogs && logs.isNotEmpty()) {
                    TextButton(onClick = { expandedLogs = !expandedLogs }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (expandedLogs) "Hide connection log" else "Connection log",
                            style = MaterialTheme.typography.labelMedium)
                        Icon(if (expandedLogs) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    AnimatedVisibility(expandedLogs, enter = fadeIn(tween(180)), exit = fadeOut(tween(120))) {
                        InlineLogViewer(logs = logs.take(3), modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp))
                    }
                }
                Spacer(Modifier.height(8.dp))

                // Subscriptions section header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Subscriptions",
                        style = MaterialTheme.typography.titleMedium,
                        color = CurrentTextPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                    
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onRefreshAllSubscriptions, enabled = refreshingSubscriptions.isEmpty()) {
                            if (refreshingSubscriptions.isNotEmpty()) {
                                CircularProgressIndicator(Modifier.size(18.dp), color = CurrentAccent, strokeWidth = 2.dp)
                            } else Icon(Icons.Default.Refresh, contentDescription = "Refresh subscriptions", tint = CurrentAccent)
                        }
                        TextButton(onClick = { 
                            subUrlInput = ""
                            subNameInput = ""
                            showAddSubDialog = true 
                        }) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = null,
                                tint = CurrentAccent,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Add Sub",
                                color = CurrentAccent,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
                
                Spacer(modifier = Modifier.height(8.dp))
                
                androidx.compose.foundation.lazy.LazyRow(
                    state = subscriptionListState,
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        FilterChip(
                            selected = selectedSubscriptionFilter == null,
                            onClick = { onSelectSubscription(null) },
                            label = { Text("All") },
                            shape = RoundedCornerShape(16.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CurrentAccent,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                            )
                        )
                    }
                    items(subscriptions, key = { it.id }) { sub ->
                        FilterChip(
                            selected = selectedSubscriptionFilter == sub.id,
                            onClick = { onSelectSubscription(sub.id) },
                            label = { Text(sub.name) },
                            shape = RoundedCornerShape(16.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CurrentAccent,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                                selectedTrailingIconColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            trailingIcon = {
                                IconButton(
                                    onClick = { 
                                        subUrlInput = sub.url
                                        subNameInput = sub.name
                                        showEditSubDialog = sub
                                    },
                                    modifier = Modifier.size(20.dp)
                                ) {
                                    Icon(Icons.Default.Edit, contentDescription = "Edit", modifier = Modifier.size(14.dp))
                                }
                            }
                        )
                    }
                }
                
                Spacer(modifier = Modifier.height(16.dp))

                // Profiles section header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "VPN Profiles",
                        style = MaterialTheme.typography.titleMedium,
                        color = CurrentTextPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                    
                    Row {
                        Box {
                            IconButton(onClick = { showSortMenu = true }) {
                                Icon(Icons.Default.Sort, contentDescription = "Sort profiles", tint = CurrentAccent)
                            }
                            DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                                ProfileSort.entries.forEach { sort ->
                                    DropdownMenuItem(text = { Text(sort.label) },
                                        onClick = { onProfileSort(sort); showSortMenu = false },
                                        trailingIcon = { if (sort == profileSort) Icon(Icons.Default.Check, "Selected") })
                                }
                            }
                        }
                        // Ping Button
                        TextButton(
                            onClick = if (latencyTestState.isRunning) onStopLatency else onMeasureLatency,
                            modifier = Modifier.semantics { contentDescription = if (latencyTestState.isRunning) "Stop ping tests" else "Start ping tests" },
                            enabled = latencyTestState.isRunning || connectionState !in listOf(ConnectionState.CONNECTING, ConnectionState.DISCONNECTING)) {
                            if (latencyTestState.isRunning) CircularProgressIndicator(
                                modifier = Modifier.size(18.dp), color = ConnectedGreen, strokeWidth = 2.dp)
                            else Icon(
                                imageVector = Icons.Default.NetworkCheck,
                                contentDescription = null,
                                tint = ConnectedGreen,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (latencyTestState.isRunning) "${latencyTestState.completed}/${latencyTestState.total}" else "Ping",
                                color = ConnectedGreen,
                                fontWeight = FontWeight.Medium
                            )
                            if (latencyTestState.isRunning) {
                                Spacer(Modifier.width(3.dp))
                                Icon(Icons.Default.Stop, "Stop", tint = ConnectedGreen, modifier = Modifier.size(16.dp))
                            }
                        }
                        
                        TextButton(onClick = onAddProfile) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = null,
                                tint = CurrentAccent,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Add",
                                color = CurrentAccent,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                if (latencyTestState.isRunning) {
                    Text("${latencyTestState.activeIds.size} testing in parallel · Tap counter to stop",
                        style = MaterialTheme.typography.labelSmall, color = CurrentTextSecondary,
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                }
                
                Spacer(modifier = Modifier.height(8.dp))
                
                // Profiles list
                if (profiles.isEmpty()) {
                    // Empty state
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(28.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = CurrentCard
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.AddCircleOutline,
                                contentDescription = null,
                                tint = CurrentTextMuted,
                                modifier = Modifier.size(48.dp)
                            )
                            Text(
                                text = "No profiles yet",
                                style = MaterialTheme.typography.titleMedium,
                                color = CurrentTextSecondary
                            )
                            Text(
                                text = "Add a VPN profile to get started",
                                style = MaterialTheme.typography.bodyMedium,
                                color = CurrentTextMuted
                            )
                            Button(
                                onClick = onAddProfile,
                                modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp)),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = CurrentAccent,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                shape = RoundedCornerShape(20.dp)
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("Add Profile")
                            }
                        }
                    }
                } else {
                    val filteredProfiles = profileSort.apply(if (selectedSubscriptionFilter == null) profiles else profiles.filter { it.subscriptionId == selectedSubscriptionFilter })
                    filteredProfiles.forEach { profile ->
                        key(profile.id) {
                            ProfileCard(
                                profile = profile,
                                isTestingLatency = profile.id in latencyTestState.activeIds,
                                isLatencyQueued = profile.id in latencyTestState.pendingIds,
                                isSelected = profile.id == selectedProfile?.id,
                                isActionTarget = profile.id == actionProfile?.id,
                                connectionState = connectionState,
                                onSelect = {
                                    actionProfileId = null
                                    onSelectProfile(profile)
                                },
                                onShowActions = { actionProfileId = profile.id }
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                        }
                    }
                }
                
                Spacer(modifier = Modifier.height(24.dp))
            }
            }
            actionProfile?.let { profile ->
                ProfileActionsBar(
                    profileName = profile.name,
                    onDismiss = { actionProfileId = null },
                    onEdit = { actionProfileId = null; onEditProfile(profile) },
                    onShare = { actionProfileId = null; onShareProfile(profile) },
                    onDelete = { actionProfileId = null; showDeleteDialog = profile }
                )
            }
        }
        }
    }

    // Delete confirmation dialog
    showDeleteDialog?.let { profile ->
        AlertDialog(
            onDismissRequest = { showDeleteDialog = null },
            title = { Text("Delete Profile?", color = CurrentTextPrimary) },
            text = { 
                Text(
                    "Are you sure you want to delete '${profile.name}'?",
                    color = CurrentTextSecondary
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteProfile(profile.id)
                        showDeleteDialog = null
                    },
                    modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))
                ) {
                    Text("Delete", color = StatusError)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDeleteDialog = null },
                    modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))
                ) {
                    Text("Cancel", color = CurrentTextSecondary)
                }
            },
            containerColor = CurrentCard,
            shape = RoundedCornerShape(28.dp)
        )
    }
    
    // Add Subscription Dialog
    if (showAddSubDialog) {
        val urlFocus = remember { FocusRequester() }
        val nameFocus = remember { FocusRequester() }
        val pasteFocus = remember { FocusRequester() }
        val addBtnFocus = remember { FocusRequester() }
        var focusAddPending by remember { mutableStateOf(false) }
        fun submitSub() {
            if (subUrlInput.isNotBlank()) {
                val name = subNameInput.trim().ifEmpty { null }
                onAddSubscription(subUrlInput.trim(), name)
                subUrlInput = ""
                subNameInput = ""
                showAddSubDialog = false
            }
        }
        AlertDialog(
            onDismissRequest = { showAddSubDialog = false },
            title = { Text("Add Subscription", color = CurrentTextPrimary) },
            text = {
                val keyboardController = LocalSoftwareKeyboardController.current
                val urlEditState = rememberTvTextFieldEditState(urlFocus)
                val nameEditState = rememberTvTextFieldEditState(nameFocus)
                LaunchedEffect(isTv) {
                    if (isTv) {
                        kotlinx.coroutines.delay(100)
                        keyboardController?.hide()
                        runCatching { pasteFocus.requestFocus() }
                    }
                }
                LaunchedEffect(focusAddPending, subUrlInput.isNotBlank()) {
                    if (focusAddPending && subUrlInput.isNotBlank()) {
                        kotlinx.coroutines.delay(50)
                        keyboardController?.hide()
                        runCatching { addBtnFocus.requestFocus() }
                        focusAddPending = false
                    }
                }
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("URL:", color = CurrentTextSecondary, style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(
                        value = subUrlInput,
                        onValueChange = { subUrlInput = it.replace("\n", "").replace("\r", "") },
                        placeholder = { Text("https://example.com/sub/...") },
                        readOnly = urlEditState.readOnly,
                        interactionSource = urlEditState.interactionSource,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(urlFocus)
                            .focusProperties {
                                down = nameFocus
                                next = nameFocus
                            }
                            .tvTextFieldNavigation(
                                editState = urlEditState,
                                onMoveDown = { runCatching { nameFocus.requestFocus() } },
                                onSubmit = {
                                    if (subUrlInput.isNotBlank()) runCatching { addBtnFocus.requestFocus() }
                                    else runCatching { nameFocus.requestFocus() }
                                }
                            ),
                        colors = textFieldColors(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(
                            onNext = {
                                urlEditState.endEdit()
                                keyboardController?.hide()
                                runCatching { nameFocus.requestFocus() }
                            },
                            onDone = {
                                urlEditState.endEdit()
                                keyboardController?.hide()
                                if (subUrlInput.isNotBlank()) runCatching { addBtnFocus.requestFocus() }
                                else runCatching { nameFocus.requestFocus() }
                            }
                        ),
                        singleLine = true
                    )
                    Spacer(Modifier.height(4.dp))
                    Text("Name (Optional):", color = CurrentTextSecondary, style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(
                        value = subNameInput,
                        onValueChange = { subNameInput = it.replace("\n", "").replace("\r", "") },
                        placeholder = { Text("My Subscription") },
                        readOnly = nameEditState.readOnly,
                        interactionSource = nameEditState.interactionSource,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(nameFocus)
                            .focusProperties {
                                up = urlFocus
                                down = pasteFocus
                                next = pasteFocus
                            }
                            .tvTextFieldNavigation(
                                editState = nameEditState,
                                onMoveUp = { runCatching { urlFocus.requestFocus() } },
                                onMoveDown = { runCatching { pasteFocus.requestFocus() } },
                                onSubmit = {
                                    if (subUrlInput.isNotBlank()) runCatching { addBtnFocus.requestFocus() }
                                    else runCatching { pasteFocus.requestFocus() }
                                }
                            ),
                        colors = textFieldColors(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                nameEditState.endEdit()
                                keyboardController?.hide()
                                if (subUrlInput.isNotBlank()) runCatching { addBtnFocus.requestFocus() }
                                else runCatching { pasteFocus.requestFocus() }
                            }
                        ),
                        singleLine = true
                    )
                    OutlinedButton(
                        onClick = {
                            val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                            val clip = clipboard?.primaryClip
                            val clipText = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(context)?.toString()?.trim() else null
                            if (clipText.isNullOrBlank()) {
                                android.widget.Toast.makeText(context, "Clipboard is empty", android.widget.Toast.LENGTH_SHORT).show()
                            } else {
                                subUrlInput = clipText.replace("\n", "").replace("\r", "")
                                keyboardController?.hide()
                                focusAddPending = true
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(pasteFocus)
                            .focusProperties {
                                up = nameFocus
                                if (subUrlInput.isNotBlank()) down = addBtnFocus
                            }
                            .tvFocusHighlight(RoundedCornerShape(24.dp))
                    ) {
                        Icon(Icons.Default.ContentPaste, contentDescription = null)
                        Spacer(Modifier.width(8.dp)); Text("Paste URL from Clipboard")
                    }
                    if (hasCamera) {
                        OutlinedButton(
                            onClick = { showAddSubDialog = false; onScanQr() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .tvFocusHighlight(RoundedCornerShape(24.dp))
                        ) {
                            Icon(Icons.Default.QrCodeScanner, contentDescription = null)
                            Spacer(Modifier.width(8.dp)); Text("Scan QR")
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = ::submitSub,
                    enabled = subUrlInput.isNotBlank(),
                    modifier = Modifier
                        .focusRequester(addBtnFocus)
                        .tvFocusHighlight(RoundedCornerShape(20.dp))
                ) {
                    Text("Add")
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showAddSubDialog = false; subUrlInput = ""; subNameInput = "" },
                    modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))
                ) {
                    Text("Cancel", color = CurrentTextSecondary)
                }
            },
            containerColor = CurrentCard,
            shape = RoundedCornerShape(28.dp)
        )
    }

    // Edit Subscription Dialog
    showEditSubDialog?.let { sub ->
        val editNameFocus = remember { FocusRequester() }
        val editUrlFocus = remember { FocusRequester() }
        val shareBtnFocus = remember { FocusRequester() }
        val saveBtnFocus = remember { FocusRequester() }
        AlertDialog(
            onDismissRequest = { showEditSubDialog = null },
            title = { Text("Edit Subscription", color = CurrentTextPrimary) },
            text = {
                val keyboardController = LocalSoftwareKeyboardController.current
                val editNameState = rememberTvTextFieldEditState(editNameFocus)
                val editUrlState = rememberTvTextFieldEditState(editUrlFocus)
                LaunchedEffect(isTv, sub.id) {
                    if (isTv) {
                        kotlinx.coroutines.delay(100)
                        keyboardController?.hide()
                        runCatching {
                            if (subUrlInput.isNotBlank()) saveBtnFocus.requestFocus()
                            else shareBtnFocus.requestFocus()
                        }
                    }
                }
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Name:", color = CurrentTextSecondary, style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(
                        value = subNameInput,
                        onValueChange = { subNameInput = it.replace("\n", "").replace("\r", "") },
                        placeholder = { Text("My Subscription") },
                        readOnly = editNameState.readOnly,
                        interactionSource = editNameState.interactionSource,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(editNameFocus)
                            .focusProperties {
                                down = editUrlFocus
                                next = editUrlFocus
                            }
                            .tvTextFieldNavigation(
                                editState = editNameState,
                                onMoveDown = { runCatching { editUrlFocus.requestFocus() } },
                                onSubmit = { runCatching { editUrlFocus.requestFocus() } }
                            ),
                        colors = textFieldColors(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = {
                            editNameState.endEdit()
                            keyboardController?.hide()
                            runCatching { editUrlFocus.requestFocus() }
                        }),
                        singleLine = true
                    )
                    Spacer(Modifier.height(4.dp))
                    Text("URL:", color = CurrentTextSecondary, style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(
                        value = subUrlInput,
                        onValueChange = { subUrlInput = it.replace("\n", "").replace("\r", "") },
                        placeholder = { Text("https://example.com/sub/...") },
                        readOnly = editUrlState.readOnly,
                        interactionSource = editUrlState.interactionSource,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(editUrlFocus)
                            .focusProperties {
                                up = editNameFocus
                                down = shareBtnFocus
                                next = shareBtnFocus
                            }
                            .tvTextFieldNavigation(
                                editState = editUrlState,
                                onMoveUp = { runCatching { editNameFocus.requestFocus() } },
                                onMoveDown = { runCatching { shareBtnFocus.requestFocus() } },
                                onSubmit = {
                                    if (subUrlInput.isNotBlank()) runCatching { saveBtnFocus.requestFocus() }
                                    else runCatching { shareBtnFocus.requestFocus() }
                                }
                            ),
                        colors = textFieldColors(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = {
                            editUrlState.endEdit()
                            keyboardController?.hide()
                            if (subUrlInput.isNotBlank()) runCatching { saveBtnFocus.requestFocus() }
                            else runCatching { shareBtnFocus.requestFocus() }
                        }),
                        singleLine = true
                    )
                    OutlinedButton(
                        onClick = {
                            showEditSubDialog = null
                            onShareSubscription(sub)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(shareBtnFocus)
                            .focusProperties { up = editUrlFocus }
                            .tvFocusHighlight(RoundedCornerShape(24.dp))
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null)
                        Spacer(Modifier.width(8.dp)); Text("Share subscription")
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (subUrlInput.isNotBlank()) {
                            onUpdateSubscription(
                                sub.copy(
                                    name = subNameInput.trim().ifEmpty { sub.name },
                                    url = subUrlInput.trim()
                                )
                            )
                            subUrlInput = ""
                            subNameInput = ""
                            showEditSubDialog = null
                        }
                    },
                    enabled = subUrlInput.isNotBlank(),
                    modifier = Modifier
                        .focusRequester(saveBtnFocus)
                        .tvFocusHighlight(RoundedCornerShape(20.dp))
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { 
                            showEditSubDialog = null
                            showDeleteSubDialog = sub
                        },
                        modifier = Modifier.tvFocusHighlight(CircleShape)
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete", tint = DisconnectedRed)
                    }
                    Row {
                        OutlinedButton(
                            onClick = { showEditSubDialog = null; subUrlInput = ""; subNameInput = "" },
                            modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))
                        ) {
                            Text("Cancel", color = CurrentTextSecondary)
                        }
                    }
                }
            },
            containerColor = CurrentCard,
            shape = RoundedCornerShape(28.dp)
        )
    }

    // Delete Subscription Dialog
    showDeleteSubDialog?.let { sub ->
        AlertDialog(
            onDismissRequest = { showDeleteSubDialog = null },
            title = { Text("Delete Subscription?", color = CurrentTextPrimary) },
            text = {
                Text(
                    "Are you sure you want to delete '${sub.name}'? This will also delete all associated profiles.",
                    color = CurrentTextSecondary
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteSubscription(sub.id)
                        showDeleteSubDialog = null
                    },
                    modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))
                ) {
                    Text("Delete", color = StatusError)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDeleteSubDialog = null },
                    modifier = Modifier.tvFocusHighlight(RoundedCornerShape(20.dp))
                ) {
                    Text("Cancel", color = CurrentTextSecondary)
                }
            },
            containerColor = CurrentCard,
            shape = RoundedCornerShape(28.dp)
        )
    }
}

@Composable
private fun ProfileActionsBar(
    profileName: String,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    val dark = isAppInDarkTheme()
    val isTv = rememberIsTv()
    val editFocus = remember { FocusRequester() }
    LaunchedEffect(isTv, profileName) {
        if (isTv) {
            kotlinx.coroutines.delay(80)
            runCatching { editFocus.requestFocus() }
        }
    }
    val ink = if (dark) Color.White else Color.Black
    Surface(color = if (dark) Color.Black else Color.White, contentColor = ink) {
        Column(Modifier.fillMaxWidth()) {
            Divider(color = if (dark) Color(0xFF414141) else Color(0xFFBDBDBD))
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = profileName,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.tvFocusHighlight(CircleShape)
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Close profile actions")
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                ProfileAction("Edit", Icons.Default.Edit, ink, onEdit, Modifier.weight(1f).focusRequester(editFocus))
                ProfileAction("Share", Icons.Default.Share, ink, onShare, Modifier.weight(1f))
                ProfileAction("Delete", Icons.Default.Delete, MaterialTheme.colorScheme.error, onDelete, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ProfileAction(label: String, icon: ImageVector, color: Color, onClick: () -> Unit, modifier: Modifier) {
    TextButton(
        onClick = onClick,
        modifier = modifier.tvFocusHighlight(RoundedCornerShape(12.dp)),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = color)
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(label, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun InlineLogViewer(
    logs: List<ConnectionLog>,
    modifier: Modifier = Modifier
) {
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = CurrentCard.copy(alpha = 0.9f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Terminal,
                    contentDescription = null,
                    tint = CurrentAccent,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = "Connection Log",
                    style = MaterialTheme.typography.labelSmall,
                    color = CurrentAccent,
                    fontWeight = FontWeight.Medium
                )
            }
            
            Spacer(modifier = Modifier.height(4.dp))
            
            logs.forEach { log ->
                val color = when (log.level) {
                    LogLevel.INFO -> CurrentAccent
                    LogLevel.WARNING -> ConnectingAmber
                    LogLevel.ERROR -> DisconnectedRed
                    LogLevel.DEBUG -> CurrentTextMuted
                    LogLevel.SUCCESS -> ConnectedGreen
                }
                
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = timeFormat.format(Date(log.timestamp)),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp
                        ),
                        color = CurrentTextMuted
                    )
                    Text(
                        text = log.message,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp
                        ),
                        color = color,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun IpAddressDisplay(
    publicIp: String,
    originalIp: String,
    localAddresses: String = "",
    countryCode: String? = null,
    mtu: Int = 0,
    ping: Long = -1L,
    activeCore: String = "",
    connected: Boolean,
    onPingClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    Card(modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = CurrentCard)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (connected) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Public IP", style = MaterialTheme.typography.labelSmall, color = CurrentTextSecondary)
                        Text(publicIp.ifEmpty { "Checking..." }, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = CurrentTextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    countryCode?.takeIf { it.length == 2 }?.let {
                        CircularCountryFlag(countryCode = it.uppercase(Locale.ROOT), size = 30.dp)
                    }
                    Column(Modifier.widthIn(min = 68.dp).heightIn(min = 48.dp).appClickable(onClick = onPingClick),
                        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Live Ping", style = MaterialTheme.typography.labelSmall, color = CurrentTextSecondary)
                        Text(if (ping > 0) "${ping}ms" else if (ping == -1L) "Checking..." else "Fail",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (ping in 1..200) ConnectedGreen else if (ping > 200) ConnectingAmber else DisconnectedRed)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Icon(Icons.Default.Shield, contentDescription = null, tint = CurrentAccent, modifier = Modifier.size(13.dp))
                Text("Origin IP:", style = MaterialTheme.typography.labelSmall, color = CurrentTextSecondary)
                Text(originalIp.ifEmpty { "—" }, modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = CurrentTextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (connected && mtu > 0) Text("MTU $mtu", style = MaterialTheme.typography.labelSmall, color = CurrentTextSecondary)
            }
            if (connected && activeCore.isNotBlank()) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(Icons.Default.Memory, contentDescription = null, tint = CurrentAccent, modifier = Modifier.size(13.dp))
                    Text("Core:", style = MaterialTheme.typography.labelSmall, color = CurrentTextSecondary)
                    Text(
                        activeCore,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        fontWeight = FontWeight.SemiBold,
                        color = CurrentAccent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                Text("Local IP (before VPN):",style=MaterialTheme.typography.labelSmall,color=CurrentTextSecondary)
                Text(localAddresses.ifEmpty { "No physical IPv4 address" },style=MaterialTheme.typography.labelSmall,
                    color=CurrentTextPrimary, maxLines=2)
            }
        }
    }
}

fun getFlagEmoji(countryCode: String): String {
    if (countryCode.length != 2) return ""
    val firstLetter = Character.codePointAt(countryCode, 0) - 0x41 + 0x1F1E6
    val secondLetter = Character.codePointAt(countryCode, 1) - 0x41 + 0x1F1E6
    return String(Character.toChars(firstLetter)) + String(Character.toChars(secondLetter))
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0.00B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt()
    return String.format(Locale.US, "%.2f%s", bytes / Math.pow(1024.0, digitGroups.toDouble()), units[digitGroups])
}

fun formatExpire(expireSeconds: Long): String {
    if (expireSeconds <= 0L) return "infinity Days left"
    val nowSeconds = System.currentTimeMillis() / 1000L
    val diffSeconds = expireSeconds - nowSeconds
    if (diffSeconds <= 0) return "Expired"
    val days = diffSeconds / (24 * 3600)
    return if (days > 0) "$days Days left" else "Expires today"
}

@Composable
private fun SmartFailoverNoticeBanner(
    notice: FailoverNotice,
    isTv: Boolean,
    onSwitchBack: () -> Unit,
    onDismiss: () -> Unit
) {
    val fromLabel = CountryFlagParser.stripFlagEmojis(notice.fromProfileName).ifBlank { notice.fromProfileName }
    val toLabel = CountryFlagParser.stripFlagEmojis(notice.toProfileName).ifBlank { notice.toProfileName }
    val latencySuffix = if (notice.latencyMs > 0) " (${notice.latencyMs}ms)" else ""
    val amber = Color(0xFFF59E0B)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = amber.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, amber.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = amber,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Smart Failover: $fromLabel → $toLabel$latencySuffix",
                        style = MaterialTheme.typography.labelMedium,
                        color = CurrentTextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(26.dp)
                        .let { if (isTv) it.tvFocusHighlight(CircleShape) else it }
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Dismiss failover notice",
                        tint = CurrentTextSecondary,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = notice.reason,
                    style = MaterialTheme.typography.labelSmall,
                    color = CurrentTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = onSwitchBack,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    modifier = Modifier
                        .height(30.dp)
                        .let { if (isTv) it.tvFocusHighlight(RoundedCornerShape(16.dp)) else it }
                ) {
                    Icon(
                        imageVector = Icons.Default.Undo,
                        contentDescription = null,
                        tint = amber,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "Switch back",
                        style = MaterialTheme.typography.labelSmall,
                        color = amber,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun textFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = CurrentCard,
    unfocusedContainerColor = CurrentCard,
    focusedBorderColor = CurrentAccent,
    unfocusedBorderColor = CurrentTextMuted,
    focusedTextColor = CurrentTextPrimary,
    unfocusedTextColor = CurrentTextPrimary,
    focusedLabelColor = CurrentAccent,
    unfocusedLabelColor = CurrentTextSecondary,
    focusedPlaceholderColor = CurrentTextMuted,
    unfocusedPlaceholderColor = CurrentTextMuted,
    cursorColor = CurrentAccent
)




