package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.core.config.ThemeMode
import com.example.ui.components.AdaptiveMainNavigationScaffold
import com.example.ui.components.CipherLinkEmblem
import com.example.ui.components.Formatters
import com.example.ui.components.MainNavTab
import com.example.ui.theme.CipherMonoFamily
import com.example.ui.viewmodel.AccountAndSettingsViewModel

// Screen 16: Registered Devices Screen
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RegisteredDevicesScreen(
    viewModel: AccountAndSettingsViewModel,
    onBack: () -> Unit
) {
    val devices by viewModel.devices.collectAsStateWithLifecycle()
    val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
    val feedback by viewModel.feedbackMessage.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.loadDevices()
    }
    LaunchedEffect(feedback) {
        feedback?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearFeedback()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Registered Devices") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("devices_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(devices, key = { it.deviceId }) { dev ->
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Filled.Devices, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = dev.deviceName + if (dev.isCurrentDevice) " (This Device)" else "",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = "${dev.platform} • v${dev.appVersion}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                dev.publicIdentityKey?.let { key ->
                                    Text(
                                        text = "Key: ${key.take(22)}...",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = CipherMonoFamily),
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            if (!dev.isCurrentDevice) {
                                OutlinedButton(
                                    onClick = { viewModel.revokeDevice(dev.deviceId) },
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                                ) {
                                    Text("Revoke")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// Screen 17: Active Sessions Screen
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActiveSessionsScreen(
    viewModel: AccountAndSettingsViewModel,
    onBack: () -> Unit,
    onLoggedOutAll: () -> Unit
) {
    val sessions by viewModel.sessionsList.collectAsStateWithLifecycle()
    val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
    val feedback by viewModel.feedbackMessage.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.loadSessions()
    }
    LaunchedEffect(feedback) {
        feedback?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearFeedback()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Active Sessions") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("sessions_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
            if (isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(modifier = Modifier.height(8.dp))
            }
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(sessions, key = { it.id }) { s ->
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Filled.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = (s.deviceName ?: "Session") + if (s.current) " (Current)" else "",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = "IP: ${s.ipAddress ?: "unknown"} • ${s.lastActiveAt ?: ""}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (!s.current) {
                                TextButton(onClick = { viewModel.revokeSession(s.id) }) {
                                    Text("Revoke", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Button(
                onClick = { viewModel.logout(logoutAll = true, onLoggedOut = onLoggedOutAll) },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth().height(50.dp).testTag("logout_all_sessions_button")
            ) {
                Text("Log Out All Sessions")
            }
        }
    }
}

// Screen 18: Settings Screen
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: AccountAndSettingsViewModel,
    onSelectTab: (MainNavTab) -> Unit,
    onOpenProfile: () -> Unit,
    onOpenServerConfig: () -> Unit,
    onOpenDevices: () -> Unit,
    onOpenSessions: () -> Unit,
    onOpenStorage: () -> Unit,
    onOpenAbout: () -> Unit,
    onLoggedOut: () -> Unit
) {
    val context = LocalContext.current
    val session by viewModel.session.collectAsStateWithLifecycle()
    val activeServer by viewModel.activeServer.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val heartbeatSeconds by viewModel.heartbeatSeconds.collectAsStateWithLifecycle()
    val notificationsEnabled by viewModel.notificationsEnabled.collectAsStateWithLifecycle()
    val feedback by viewModel.feedbackMessage.collectAsStateWithLifecycle()

    var showChangePasswordDialog by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.setNotificationsEnabled(granted)
    }

    LaunchedEffect(feedback) {
        feedback?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearFeedback()
        }
    }

    AdaptiveMainNavigationScaffold(
        selectedTab = MainNavTab.SETTINGS,
        onSelectTab = onSelectTab
    ) { containerModifier ->
        Scaffold(
            modifier = containerModifier,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = { TopAppBar(title = { Text("Settings") }) }
        ) { padding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 12.dp)
            ) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                session?.displayName ?: "Not Signed In",
                                style = MaterialTheme.typography.titleLarge
                            )
                            Text(
                                "@${session?.username ?: "-"} • ${activeServer?.name ?: "No Server"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                item {
                    Text("Appearance", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ThemeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = themeMode == mode,
                                onClick = { viewModel.setThemeMode(mode) },
                                label = { Text(mode.name.lowercase().replaceFirstChar { it.uppercase() }) }
                            )
                        }
                    }
                }

                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Notifications", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                Switch(
                                    checked = notificationsEnabled,
                                    onCheckedChange = { wantEnable ->
                                        if (wantEnable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                            val granted = ContextCompat.checkSelfPermission(
                                                context,
                                                Manifest.permission.POST_NOTIFICATIONS
                                            ) == PackageManager.PERMISSION_GRANTED
                                            if (granted) viewModel.setNotificationsEnabled(true)
                                            else notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        } else {
                                            viewModel.setNotificationsEnabled(wantEnable)
                                        }
                                    }
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                "WebSocket Heartbeat Interval: ${heartbeatSeconds}s",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Slider(
                                value = heartbeatSeconds.toFloat(),
                                onValueChange = { viewModel.setHeartbeatInterval(it.toLong()) },
                                valueRange = 10f..90f
                            )
                        }
                    }
                }

                item {
                    SettingsNavRow(Icons.Filled.Person, "My Profile & E2EE Keys", "settings_profile_row", onOpenProfile)
                }
                item {
                    SettingsNavRow(Icons.Filled.Dns, "Backend Server Configuration", "settings_server_row", onOpenServerConfig)
                }
                item {
                    SettingsNavRow(Icons.Filled.Devices, "Registered Devices", "settings_devices_row", onOpenDevices)
                }
                item {
                    SettingsNavRow(Icons.Filled.Security, "Active Sessions", "settings_sessions_row", onOpenSessions)
                }
                item {
                    SettingsNavRow(Icons.Filled.Key, "Change Password", "settings_password_row") {
                        showChangePasswordDialog = true
                    }
                }
                item {
                    SettingsNavRow(Icons.Filled.Storage, "Storage Management", "settings_storage_row", onOpenStorage)
                }
                item {
                    SettingsNavRow(Icons.Filled.Info, "About CipherLink", "settings_about_row", onOpenAbout)
                }
                item {
                    OutlinedButton(
                        onClick = { viewModel.logout(logoutAll = false, onLoggedOut = onLoggedOut) },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth().height(50.dp).testTag("settings_logout_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Sign Out")
                    }
                }
            }
        }
    }

    if (showChangePasswordDialog) {
        ChangePasswordDialog(
            onDismiss = { showChangePasswordDialog = false },
            onSubmit = { current, next ->
                viewModel.changePassword(current, next)
                showChangePasswordDialog = false
            }
        )
    }
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    title: String,
    tag: String,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().testTag(tag),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(modifier = Modifier.width(14.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Icon(Icons.Filled.ChevronRight, contentDescription = null)
        }
    }
}

@Composable
private fun ChangePasswordDialog(
    onDismiss: () -> Unit,
    onSubmit: (String, String) -> Unit
) {
    var current by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Change Password") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = current,
                    onValueChange = { current = it },
                    label = { Text("Current Password") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = next,
                    onValueChange = { next = it },
                    label = { Text("New Password") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSubmit(current, next) }) { Text("Update") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

// Screen 19: Storage Management Screen
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageManagementScreen(
    viewModel: AccountAndSettingsViewModel,
    onBack: () -> Unit
) {
    val storageBytes by viewModel.storageBytes.collectAsStateWithLifecycle()
    val totalMessages by viewModel.totalMessagesCount.collectAsStateWithLifecycle()
    val feedback by viewModel.feedbackMessage.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.refreshStorageMetrics()
    }
    LaunchedEffect(feedback) {
        feedback?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearFeedback()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Storage Management") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("storage_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Local Encrypted Store", style = MaterialTheme.typography.titleLarge)
                    Text("Persisted Messages (Room): $totalMessages", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Downloaded Transfer Files: ${Formatters.formatBytes(storageBytes)}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

            OutlinedButton(
                onClick = { viewModel.clearTransferCache() },
                modifier = Modifier.fillMaxWidth().height(50.dp).testTag("clear_transfers_cache_button")
            ) {
                Text("Clear Downloaded Transfer Files")
            }

            OutlinedButton(
                onClick = { viewModel.purgeOldMessages(30) },
                modifier = Modifier.fillMaxWidth().height(50.dp).testTag("purge_old_messages_button")
            ) {
                Text("Purge Messages Older Than 30 Days")
            }

            Button(
                onClick = { viewModel.purgeAllLocalAccountData() },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth().height(50.dp).testTag("purge_all_local_data_button")
            ) {
                Icon(Icons.Filled.DeleteForever, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Clear All Local Account Data")
            }
        }
    }
}

// Screen 20: About Screen
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    viewModel: AccountAndSettingsViewModel,
    onBack: () -> Unit
) {
    val activeServer by viewModel.activeServer.collectAsStateWithLifecycle()

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("About CipherLink") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("about_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CipherLinkEmblem(size = 64.dp)
                Spacer(modifier = Modifier.width(16.dp))
                Column {
                    Text("CipherLink", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        "Version ${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Security & Transport Architecture", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        "• Messaging E2EE: X25519 ECDH + Ed25519 Signed PreKeys + HKDF-SHA256 + AES-256-GCM AEAD",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "• Token Vault: Android Keystore Hardware-Backed AES-256-GCM",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "• Real-Time Signaling: Ticket-Authenticated WebSocket Relay (/api/v1/auth/ws-ticket -> /ws?ticket=...)",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "• Voice, Video & Files: WebRTC DTLS-SRTP & Ordered DataChannels",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            activeServer?.let { srv ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Connected Server Matrix", style = MaterialTheme.typography.titleMedium)
                        Text("Name: ${srv.name}", style = MaterialTheme.typography.bodySmall)
                        Text("API Version: ${srv.apiVersion ?: srv.serverVersion ?: "Unknown"}", style = MaterialTheme.typography.bodySmall)
                        Text("Max Transfer Size: ${Formatters.formatBytes(srv.features.maxTransferSizeBytes)}", style = MaterialTheme.typography.bodySmall)
                        Text(
                            text = "Features: WSGateway=${srv.features.websocketGateway}, WebRTCFiles=${srv.features.fileTransfer}, Registration=${srv.features.registration}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = CipherMonoFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
