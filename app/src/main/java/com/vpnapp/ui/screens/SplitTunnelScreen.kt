package com.vpnapp.ui.screens

import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import com.vpnapp.ui.components.appClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.vpnapp.ui.theme.*
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import com.vpnapp.ui.tv.rememberTvTextFieldEditState
import com.vpnapp.ui.tv.tvFocusHighlight
import com.vpnapp.ui.tv.tvTextFieldNavigation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class AppInfo(
    val packageName: String,
    val name: String,
    val icon: Drawable?
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SplitTunnelScreen(
    excludedApps: List<String>,
    onExcludedAppsChange: (List<String>) -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var installedApps by remember { mutableStateOf<List<AppInfo>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }
    
    // Load apps that expose a launcher entry; this keeps package visibility scoped.
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val pm = context.packageManager

            // Get all apps that have a mobile or TV launcher activity (visible in app drawer)

            val apps = com.vpnapp.ui.tv.TvSupport.launcherCategories()
                .flatMap { category ->
                    val launchIntent = android.content.Intent(android.content.Intent.ACTION_MAIN, null)
                    launchIntent.addCategory(category)
                    pm.queryIntentActivities(launchIntent, 0)
                }
                .mapNotNull { it.activityInfo?.applicationInfo }
                .distinctBy { it.packageName }
                .filter { appInfo -> appInfo.packageName != context.packageName }
                .map { appInfo ->
                    AppInfo(
                        packageName = appInfo.packageName,
                        name = pm.getApplicationLabel(appInfo).toString(),
                        icon = try { pm.getApplicationIcon(appInfo) } catch (e: Exception) { null }
                    )
                }
                .sortedBy { it.name.lowercase() }
            
            installedApps = apps
            isLoading = false
        }
    }
    
    val excludedPackages = remember(excludedApps) { excludedApps.toSet() }
    val filteredApps = remember(installedApps, searchQuery, excludedPackages) {
        val matchingApps = installedApps.filter { it.name.contains(searchQuery, ignoreCase = true) }
        val (bypassed, otherApps) = matchingApps.partition { it.packageName in excludedPackages }
        bypassed + otherApps
    }
    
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
                    text = "Split Tunneling",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = CurrentTextPrimary
                )
            },
            navigationIcon = {
                IconButton(onClick = onNavigateBack, modifier = Modifier.tvFocusHighlight(androidx.compose.foundation.shape.CircleShape)) {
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
        
        // Info text
        Text(
            text = "Selected apps will bypass the VPN and use your regular internet connection.",
            style = MaterialTheme.typography.bodySmall,
            color = CurrentTextMuted,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
        
        // Search bar
        val searchEditState = rememberTvTextFieldEditState()
        val searchKeyboard = LocalSoftwareKeyboardController.current
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it.replace("\n", "").replace("\r", "") },
            readOnly = searchEditState.readOnly,
            interactionSource = searchEditState.interactionSource,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                imeAction = androidx.compose.ui.text.input.ImeAction.Done
            ),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                onDone = {
                    searchEditState.endEdit()
                    searchKeyboard?.hide()
                }
            ),
            placeholder = { Text("Search apps...", color = CurrentTextMuted) },
            leadingIcon = { Icon(Icons.Default.Search, null, tint = CurrentTextMuted) },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp).focusRequester(searchEditState.focusRequester).tvTextFieldNavigation(editState = searchEditState),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = CurrentTextPrimary,
                unfocusedTextColor = CurrentTextPrimary,
                focusedBorderColor = CurrentAccent,
                unfocusedBorderColor = CurrentTextMuted
            ),
            shape = RoundedCornerShape(20.dp),
            singleLine = true
        )
        
        Spacer(modifier = Modifier.height(8.dp))
        
        // Excluded count
        Text(
            text = "${excludedApps.size} apps excluded from VPN",
            style = MaterialTheme.typography.labelMedium,
            color = CurrentAccent,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )
        
        if (isLoading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = CurrentAccent)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Keep the viewport at the same position when an app changes groups.
                items(filteredApps) { app ->
                    AppItem(
                        app = app,
                        isExcluded = app.packageName in excludedPackages,
                        onToggle = { isExcluded ->
                            val newList = if (isExcluded) {
                                excludedApps + app.packageName
                            } else {
                                excludedApps - app.packageName
                            }
                            onExcludedAppsChange(newList)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun AppItem(
    app: AppInfo,
    isExcluded: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isExcluded) CurrentCard.copy(alpha = 0.9f) else CurrentCard.copy(alpha = 0.5f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .appClickable { onToggle(!isExcluded) }
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // App icon
            app.icon?.let { drawable ->
                Image(
                    bitmap = drawable.toBitmap(48, 48).asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(16.dp))
                )
            } ?: Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(CurrentSurfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Android, null, tint = CurrentTextMuted)
            }
            
            Spacer(modifier = Modifier.width(12.dp))
            
            // App name and package
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = CurrentTextPrimary,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = app.packageName,
                    style = MaterialTheme.typography.bodySmall,
                    color = CurrentTextMuted,
                    maxLines = 1
                )
            }
            
            // Checkbox
            Checkbox(
                checked = isExcluded,
                onCheckedChange = { onToggle(it) },
                colors = CheckboxDefaults.colors(
                    checkedColor = CurrentAccent,
                    uncheckedColor = CurrentTextMuted
                )
            )
        }
    }
}
