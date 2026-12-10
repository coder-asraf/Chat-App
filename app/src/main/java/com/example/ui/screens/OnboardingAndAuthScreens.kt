package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.core.config.ServerConfig
import com.example.core.config.UrlValidationResult
import com.example.data.repository.DiscoveryWebSocketStatus
import com.example.ui.components.CipherLinkEmblem
import com.example.ui.theme.CipherMonoFamily
import com.example.ui.theme.LocalSemanticColors
import com.example.ui.viewmodel.ServerAndAuthViewModel
import com.example.ui.viewmodel.SplashDestination

// Screen 1: Splash Screen
@Composable
fun SplashScreen(
    viewModel: ServerAndAuthViewModel,
    onNavigateToServerConfig: () -> Unit,
    onNavigateToLogin: () -> Unit,
    onNavigateToChats: () -> Unit
) {
    val destination by viewModel.splashDestination.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.evaluateStartupDestination()
    }

    LaunchedEffect(destination) {
        when (destination) {
            SplashDestination.NeedsServer -> onNavigateToServerConfig()
            SplashDestination.NeedsLogin -> onNavigateToLogin()
            SplashDestination.Ready -> onNavigateToChats()
            SplashDestination.Loading -> Unit
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        MaterialTheme.colorScheme.background,
                        MaterialTheme.colorScheme.surface
                    )
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CipherLinkEmblem(size = 84.dp)
            Spacer(modifier = Modifier.height(20.dp))
            Text(
                text = "CipherLink",
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Initializing Keystore & Encrypted Transport...",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(24.dp))
            CircularProgressIndicator(
                modifier = Modifier.size(28.dp),
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 2.5.dp
            )
        }
    }
}

// Screen 2: Server Configuration Screen
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerConfigScreen(
    viewModel: ServerAndAuthViewModel,
    editingServerId: String?,
    canNavigateBack: Boolean,
    onBack: () -> Unit,
    onRunConnectionTest: (
        serverId: String?,
        name: String,
        restUrl: String,
        wsUrl: String,
        description: String,
        allowInsecure: Boolean
    ) -> Unit,
    onActivatedExistingServer: () -> Unit
) {
    val savedServers by viewModel.savedServers.collectAsStateWithLifecycle()
    val editing = remember(editingServerId, savedServers) {
        savedServers.firstOrNull { it.id == editingServerId }
    }

    var name by remember(editing) { mutableStateOf(editing?.name ?: "") }
    var restUrl by remember(editing, savedServers.isEmpty()) {
        mutableStateOf(
            editing?.restBaseUrl ?: if (savedServers.isEmpty()) BuildConfig.DEFAULT_REST_BASE_URL else ""
        )
    }
    var wsUrl by remember(editing, savedServers.isEmpty()) {
        mutableStateOf(
            editing?.webSocketUrl ?: if (savedServers.isEmpty()) BuildConfig.DEFAULT_WS_URL else ""
        )
    }
    var description by remember(editing) { mutableStateOf(editing?.description ?: "") }
    var allowInsecure by remember(editing) { mutableStateOf(editing?.allowInsecure ?: false) }

    val validation = remember(restUrl, wsUrl, allowInsecure) {
        viewModel.validateUrlPreview(restUrl, wsUrl, allowInsecure)
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Server Configuration") },
                navigationIcon = {
                    if (canNavigateBack) {
                        IconButton(onClick = onBack, modifier = Modifier.testTag("server_back_button")) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Connect to your Go Private Communication Server",
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    text = "Configure HTTPS/WSS for public servers, or enable Trusted LAN / Dev Mode for local HTTP/WS development instances.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Server Name") },
                    placeholder = { Text("e.g. Home Lab Node") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("server_name_input")
                )

                OutlinedTextField(
                    value = restUrl,
                    onValueChange = { restUrl = it },
                    label = { Text("REST API Base URL") },
                    placeholder = { Text(BuildConfig.DEFAULT_REST_BASE_URL) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("server_rest_url_input")
                )

                OutlinedTextField(
                    value = wsUrl,
                    onValueChange = { wsUrl = it },
                    label = { Text("WebSocket URL") },
                    placeholder = { Text(BuildConfig.DEFAULT_WS_URL) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("server_ws_url_input")
                )

                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description (Optional)") },
                    placeholder = { Text("Production relay or LAN server") },
                    maxLines = 2,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("server_description_input")
                )

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Trusted LAN / Dev Mode (HTTP & WS)",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Allow plaintext HTTP/WS for 10.0.2.2, localhost, or private LAN IP addresses.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = allowInsecure,
                            onCheckedChange = { allowInsecure = it },
                            modifier = Modifier.testTag("allow_insecure_switch")
                        )
                    }
                }

                if (allowInsecure) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Filled.Warning,
                                contentDescription = "Security Warning",
                                tint = MaterialTheme.colorScheme.error
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Plaintext HTTP/WS exposes metadata and auth tickets on untrusted networks. Use only on localhost or trusted LANs.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }

                if (validation is UrlValidationResult.Invalid && (restUrl.isNotBlank() || wsUrl.isNotBlank())) {
                    Text(
                        text = validation.reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                Button(
                    onClick = {
                        onRunConnectionTest(
                            editingServerId,
                            name,
                            restUrl,
                            wsUrl,
                            description,
                            allowInsecure
                        )
                    },
                    enabled = restUrl.isNotBlank() && wsUrl.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("test_and_save_server_button")
                ) {
                    Icon(Icons.Filled.Dns, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Test Connection & Save")
                }

                if (savedServers.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Saved Servers",
                        style = MaterialTheme.typography.titleMedium
                    )
                    savedServers.forEach { srv ->
                        SavedServerCard(
                            server = srv,
                            onSelect = {
                                viewModel.activateExistingServer(srv.id, onActivatedExistingServer)
                            },
                            onEdit = {
                                name = srv.name
                                restUrl = srv.restBaseUrl
                                wsUrl = srv.webSocketUrl
                                description = srv.description
                                allowInsecure = srv.allowInsecure
                            },
                            onDelete = { viewModel.deleteServer(srv.id) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SavedServerCard(
    server: ServerConfig,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(server.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    server.restBaseUrl,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    server.webSocketUrl,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onEdit) {
                Text("Edit")
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Filled.DeleteOutline, contentDescription = "Delete Server")
            }
        }
    }
}

// Screen 3: Server Connection Test Screen
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerConnectionTestScreen(
    viewModel: ServerAndAuthViewModel,
    serverId: String?,
    name: String,
    restUrl: String,
    wsUrl: String,
    description: String,
    allowInsecure: Boolean,
    onBack: () -> Unit,
    onProceedToLogin: () -> Unit
) {
    val isTesting by viewModel.isTestingServer.collectAsStateWithLifecycle()
    val report by viewModel.testReport.collectAsStateWithLifecycle()
    val semantics = LocalSemanticColors.current

    LaunchedEffect(restUrl, wsUrl, allowInsecure) {
        viewModel.runServerConnectionTest(serverId, name, restUrl, wsUrl, description, allowInsecure)
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Server Discovery & Test") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("connection_test_back_button")) {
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(name.ifBlank { "Private Go Server" }, style = MaterialTheme.typography.titleLarge)
                    Text(restUrl, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    Text(wsUrl, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            if (isTesting) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    Spacer(modifier = Modifier.width(12.dp))
                    Text("Running REST, Feature, WebSocket, and ICE checks...")
                }
            }

            report?.let { r ->
                r.warningMessage?.let { warn ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = warn,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                r.wsStatus?.let { status ->
                    val (bgColor, iconColor, iconVector) = when (status) {
                        DiscoveryWebSocketStatus.AUTHENTICATED_AUTH_SUCCESS,
                        DiscoveryWebSocketStatus.HANDSHAKE_101_OK -> Triple(
                            MaterialTheme.colorScheme.primaryContainer,
                            semantics.online,
                            Icons.Filled.CheckCircle
                        )
                        DiscoveryWebSocketStatus.GATEWAY_AUTH_REQUIRED_401 -> Triple(
                            MaterialTheme.colorScheme.secondaryContainer,
                            semantics.connecting,
                            Icons.Filled.Lock
                        )
                        DiscoveryWebSocketStatus.AUTH_FAILED,
                        DiscoveryWebSocketStatus.NETWORK_OR_UPGRADE_FAILED -> Triple(
                            MaterialTheme.colorScheme.errorContainer,
                            MaterialTheme.colorScheme.error,
                            Icons.Filled.Error
                        )
                    }
                    Card(
                        colors = CardDefaults.cardColors(containerColor = bgColor),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("discovery_ws_status_card")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = iconVector,
                                contentDescription = status.title,
                                tint = iconColor
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = status.title,
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = status.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(r.steps) { step ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (step.passed) Icons.Filled.CheckCircle else Icons.Filled.Error,
                                    contentDescription = if (step.passed) "Passed" else "Failed",
                                    tint = if (step.passed) semantics.online else MaterialTheme.colorScheme.error
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(step.label, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        step.detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                r.errorMessage?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            viewModel.runServerConnectionTest(serverId, name, restUrl, wsUrl, description, allowInsecure)
                        },
                        modifier = Modifier.weight(1f).height(50.dp).testTag("retry_server_test_button")
                    ) {
                        Text("Retry Test")
                    }

                    Button(
                        onClick = {
                            r.candidateConfig?.let { cfg ->
                                viewModel.saveTestedServer(cfg, onProceedToLogin)
                            }
                        },
                        enabled = r.overallSuccess && r.candidateConfig != null,
                        modifier = Modifier.weight(1f).height(50.dp).testTag("save_verified_server_button")
                    ) {
                        Text("Save & Continue")
                    }
                }
            }
        }
    }
}

// Screen 4: Login Screen
@Composable
fun LoginScreen(
    viewModel: ServerAndAuthViewModel,
    onLoginSuccess: () -> Unit,
    onNavigateToRegister: () -> Unit,
    onChangeServer: () -> Unit
) {
    val activeServer by viewModel.activeServer.collectAsStateWithLifecycle()
    val authState by viewModel.authUiState.collectAsStateWithLifecycle()

    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }

    LaunchedEffect(authState.isSuccess) {
        if (authState.isSuccess) {
            viewModel.resetAuthUiState()
            onLoginSuccess()
        }
    }

    Scaffold(contentWindowInsets = WindowInsets.safeDrawing) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 460.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CipherLinkEmblem(size = 52.dp)
                    Spacer(modifier = Modifier.width(14.dp))
                    Column {
                        Text("Sign in to CipherLink", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            text = activeServer?.name ?: "No server selected",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                activeServer?.let { srv ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Filled.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = srv.restBaseUrl,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = CipherMonoFamily),
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = onChangeServer,
                                modifier = Modifier.testTag("switch_server_button")
                            ) {
                                Text("Change")
                            }
                        }
                    }
                    if (srv.maintenanceMode) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "Server is currently in maintenance mode.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                    if (srv.setupRequired) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "Initial server setup is required on this node.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("Username") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("login_username_input")
                )

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                imageVector = if (passwordVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = "Toggle password visibility"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("login_password_input")
                )

                authState.errorMessage?.let { err ->
                    Text(
                        text = err,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                Button(
                    onClick = { viewModel.login(username, password) },
                    enabled = !authState.isLoading && activeServer != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("login_submit_button")
                ) {
                    if (authState.isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("Sign In")
                    }
                }

                val regEnabled = activeServer?.features?.registration == true
                if (regEnabled) {
                    OutlinedButton(
                        onClick = {
                            viewModel.resetAuthUiState()
                            onNavigateToRegister()
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("go_to_register_button")
                    ) {
                        Text("Create New Account")
                    }
                } else {
                    Text(
                        text = "Account registration is disabled on this server.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

// Screen 5: Registration Screen (gated by server feature flag)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RegisterScreen(
    viewModel: ServerAndAuthViewModel,
    onRegisterSuccess: () -> Unit,
    onBack: () -> Unit
) {
    val activeServer by viewModel.activeServer.collectAsStateWithLifecycle()
    val authState by viewModel.authUiState.collectAsStateWithLifecycle()

    var displayName by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }

    LaunchedEffect(authState.isSuccess) {
        if (authState.isSuccess) {
            viewModel.resetAuthUiState()
            onRegisterSuccess()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Create Account") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("register_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 460.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Register on ${activeServer?.name ?: "Server"}",
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    text = "Your X25519/Ed25519 identity keys are generated on-device and never leave your Android Keystore.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text("Display Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("register_display_name_input")
                )

                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("Username") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("register_username_input")
                )

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password (min 6 characters)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().testTag("register_password_input")
                )

                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it },
                    label = { Text("Confirm Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().testTag("register_confirm_password_input")
                )

                authState.errorMessage?.let { err ->
                    Text(
                        text = err,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                Button(
                    onClick = { viewModel.register(username, displayName, password, confirmPassword) },
                    enabled = !authState.isLoading && activeServer?.features?.registration == true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("register_submit_button")
                ) {
                    if (authState.isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("Create Account & Register Device")
                    }
                }
            }
        }
    }
}
