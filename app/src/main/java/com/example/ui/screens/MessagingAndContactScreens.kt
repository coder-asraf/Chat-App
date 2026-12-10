package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.ContactEntity
import com.example.data.local.ContactRelationshipState
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageDeliveryStatus
import com.example.data.local.MessageEntity
import com.example.ui.components.AdaptiveMainNavigationScaffold
import com.example.ui.components.ConnectionStatusPill
import com.example.ui.components.Formatters
import com.example.ui.components.MainNavTab
import com.example.ui.components.UserAvatarBadge
import com.example.ui.theme.CipherMonoFamily
import com.example.ui.theme.LocalSemanticColors
import com.example.ui.viewmodel.MessagingAndContactsViewModel

// Screen 6: Chats Screen
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatsScreen(
    viewModel: MessagingAndContactsViewModel,
    onSelectTab: (MainNavTab) -> Unit,
    onOpenConversation: (String) -> Unit,
    onOpenContacts: () -> Unit
) {
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
    val wsError by viewModel.wsLastError.collectAsStateWithLifecycle()
    var searchQuery by remember { mutableStateOf("") }

    val filtered = remember(conversations, searchQuery) {
        if (searchQuery.isBlank()) conversations
        else conversations.filter {
            it.peerDisplayName.contains(searchQuery, ignoreCase = true) ||
                it.peerUsername.contains(searchQuery, ignoreCase = true) ||
                it.lastMessagePreview.contains(searchQuery, ignoreCase = true)
        }
    }

    AdaptiveMainNavigationScaffold(
        selectedTab = MainNavTab.CHATS,
        onSelectTab = onSelectTab
    ) { containerModifier ->
        Scaffold(
            modifier = containerModifier,
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                TopAppBar(
                    title = { Text("CipherLink") },
                    actions = {
                        ConnectionStatusPill(
                            state = connectionState,
                            onClick = { viewModel.reconnectWebSocket() },
                            modifier = Modifier.padding(end = 8.dp)
                        )
                    }
                )
            },
            floatingActionButton = {
                FloatingActionButton(
                    onClick = onOpenContacts,
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.testTag("new_chat_fab")
                ) {
                    Icon(Icons.Filled.PersonAdd, contentDescription = "Start New Chat")
                }
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 16.dp)
            ) {
                wsError?.let { err ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                    ) {
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search encrypted chats...") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    singleLine = true,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp)
                        .testTag("chats_search_input")
                )

                if (filtered.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                Icons.Filled.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(48.dp)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text("No Conversations Yet", style = MaterialTheme.typography.titleMedium)
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                "Add a contact to start an end-to-end encrypted chat.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Button(onClick = onOpenContacts) {
                                Text("Browse Contacts")
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().testTag("chats_list"),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 88.dp)
                    ) {
                        items(filtered, key = { it.conversationId }) { conv ->
                            ConversationRowCard(
                                conversation = conv,
                                onClick = { onOpenConversation(conv.peerUserId) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationRowCard(
    conversation: ConversationEntity,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("chat_item_${conversation.peerUserId}"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            UserAvatarBadge(
                displayName = conversation.peerDisplayName,
                isOnline = conversation.presenceStatus == "online"
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = conversation.peerDisplayName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = Formatters.formatTimestamp(conversation.lastMessageAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (conversation.isPeerTyping) {
                            "Typing..."
                        } else {
                            conversation.lastMessagePreview.ifBlank { "Encrypted channel ready" }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (conversation.isPeerTyping) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (conversation.unreadCount > 0) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Badge(containerColor = MaterialTheme.colorScheme.primary) {
                            Text(conversation.unreadCount.toString())
                        }
                    }
                }
            }
        }
    }
}

// Screen 7: Conversation Screen
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationScreen(
    peerUserId: String,
    viewModel: MessagingAndContactsViewModel,
    onBack: () -> Unit,
    onStartAudioCall: (String) -> Unit,
    onStartVideoCall: (String) -> Unit,
    onOpenPeerProfile: (String) -> Unit
) {
    val context = LocalContext.current
    val conversation by viewModel.observeConversation(peerUserId).collectAsStateWithLifecycle(initialValue = null)
    val messages by viewModel.observeMessages(peerUserId).collectAsStateWithLifecycle(initialValue = emptyList())
    val activeServer by viewModel.activeServer.collectAsStateWithLifecycle()
    val banner by viewModel.statusBanner.collectAsStateWithLifecycle()

    var draftText by remember { mutableStateOf("") }
    var showAttachMenu by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()

    val audioPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            onStartAudioCall(peerUserId)
        }
    }

    val videoPermsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        if (perms[Manifest.permission.RECORD_AUDIO] == true && perms[Manifest.permission.CAMERA] == true) {
            onStartVideoCall(peerUserId)
        }
    }

    // Play Policy compliant zero-permission media & document pickers
    val photoPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        uri?.let { viewModel.sendFileAttachment(peerUserId, it) }
    }

    val documentPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.sendFileAttachment(peerUserId, it) }
    }

    DisposableEffect(peerUserId) {
        viewModel.onEnterConversation(peerUserId)
        onDispose { viewModel.onLeaveConversation(peerUserId) }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    LaunchedEffect(banner) {
        banner?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearBanner()
        }
    }

    val features = activeServer?.features

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("conversation_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column(
                        modifier = Modifier
                            .clickable { onOpenPeerProfile(peerUserId) }
                            .testTag("conversation_peer_header")
                    ) {
                        Text(
                            text = conversation?.peerDisplayName ?: peerUserId,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val subtitle = when {
                            conversation?.isPeerTyping == true -> "Typing..."
                            conversation?.presenceStatus == "online" -> "Online • E2EE"
                            !conversation?.lastSeenIso.isNullOrBlank() -> "Last seen ${conversation?.lastSeenIso}"
                            else -> "Offline • E2EE"
                        }
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (conversation?.presenceStatus == "online") {
                                LocalSemanticColors.current.online
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                },
                actions = {
                    if (features?.voiceCalls != false) {
                        IconButton(
                            onClick = {
                                val granted = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.RECORD_AUDIO
                                ) == PackageManager.PERMISSION_GRANTED
                                if (granted) onStartAudioCall(peerUserId)
                                else audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            },
                            modifier = Modifier.testTag("conversation_audio_call_button")
                        ) {
                            Icon(Icons.Filled.Call, contentDescription = "Start Audio Call")
                        }
                    }
                    if (features?.videoCalls != false) {
                        IconButton(
                            onClick = {
                                val hasMic = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.RECORD_AUDIO
                                ) == PackageManager.PERMISSION_GRANTED
                                val hasCam = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.CAMERA
                                ) == PackageManager.PERMISSION_GRANTED
                                if (hasMic && hasCam) {
                                    onStartVideoCall(peerUserId)
                                } else {
                                    videoPermsLauncher.launch(
                                        arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
                                    )
                                }
                            },
                            modifier = Modifier.testTag("conversation_video_call_button")
                        ) {
                            Icon(Icons.Filled.Videocam, contentDescription = "Start Video Call")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 12.dp)
            ) {
                items(messages, key = { it.messageId }) { msg ->
                    MessageBubbleRow(
                        message = msg,
                        onRetry = { viewModel.retryMessage(msg.messageId) }
                    )
                }
            }

            Surface(
                tonalElevation = 3.dp,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (features?.fileTransfer != false) {
                        Box {
                            IconButton(
                                onClick = { showAttachMenu = true },
                                modifier = Modifier.testTag("attach_file_button")
                            ) {
                                Icon(Icons.Filled.AttachFile, contentDescription = "Attach File")
                            }
                            DropdownMenu(
                                expanded = showAttachMenu,
                                onDismissRequest = { showAttachMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Photo or Video (Photo Picker)") },
                                    leadingIcon = { Icon(Icons.Filled.PhotoLibrary, contentDescription = null) },
                                    onClick = {
                                        showAttachMenu = false
                                        photoPickerLauncher.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                                        )
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Document or Any File") },
                                    leadingIcon = { Icon(Icons.Filled.AttachFile, contentDescription = null) },
                                    onClick = {
                                        showAttachMenu = false
                                        documentPickerLauncher.launch(arrayOf("*/*"))
                                    }
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = draftText,
                        onValueChange = {
                            draftText = it
                            viewModel.onComposerTextChanged(peerUserId, it)
                        },
                        placeholder = { Text("Encrypted message...") },
                        maxLines = 4,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("message_composer_input")
                    )

                    Spacer(modifier = Modifier.width(6.dp))

                    IconButton(
                        onClick = {
                            val text = draftText
                            if (text.isNotBlank()) {
                                draftText = ""
                                viewModel.sendMessage(peerUserId, text)
                            }
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(MaterialTheme.colorScheme.primary)
                            .testTag("send_message_button")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Send Encrypted Message",
                            tint = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageBubbleRow(
    message: MessageEntity,
    onRetry: () -> Unit
) {
    val alignment = if (message.isOutgoing) Alignment.CenterEnd else Alignment.CenterStart
    val bubbleColor = if (message.isOutgoing) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val textColor = if (message.isOutgoing) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = alignment) {
        Surface(
            color = bubbleColor,
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (message.isOutgoing) 18.dp else 4.dp,
                bottomEnd = if (message.isOutgoing) 4.dp else 18.dp
            ),
            modifier = Modifier.widthIn(max = 310.dp)
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(
                    text = message.decryptedText ?: "[Encrypted Payload]",
                    style = MaterialTheme.typography.bodyLarge,
                    color = textColor
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End
                ) {
                    Text(
                        text = Formatters.formatTimestamp(message.timestamp),
                        style = MaterialTheme.typography.labelSmall,
                        color = textColor.copy(alpha = 0.7f)
                    )
                    if (message.isOutgoing) {
                        Spacer(modifier = Modifier.width(6.dp))
                        val status = runCatching {
                            MessageDeliveryStatus.valueOf(message.deliveryStatus)
                        }.getOrDefault(MessageDeliveryStatus.PENDING)
                        when (status) {
                            MessageDeliveryStatus.PENDING -> Icon(
                                Icons.Filled.Schedule,
                                contentDescription = "Pending",
                                modifier = Modifier.size(14.dp),
                                tint = textColor.copy(alpha = 0.7f)
                            )
                            MessageDeliveryStatus.SENT -> Icon(
                                Icons.Filled.Check,
                                contentDescription = "Sent",
                                modifier = Modifier.size(14.dp),
                                tint = textColor.copy(alpha = 0.8f)
                            )
                            MessageDeliveryStatus.DELIVERED -> Icon(
                                Icons.Filled.DoneAll,
                                contentDescription = "Delivered",
                                modifier = Modifier.size(14.dp),
                                tint = textColor
                            )
                            MessageDeliveryStatus.READ -> Icon(
                                Icons.Filled.DoneAll,
                                contentDescription = "Read",
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            MessageDeliveryStatus.UNCONFIRMED_OFFLINE, MessageDeliveryStatus.FAILED -> {
                                Row(
                                    modifier = Modifier
                                        .clickable(onClick = onRetry)
                                        .padding(horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Filled.ErrorOutline,
                                        contentDescription = "Delivery unconfirmed, tap to retry",
                                        modifier = Modifier.size(14.dp),
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = if (status == MessageDeliveryStatus.UNCONFIRMED_OFFLINE) {
                                            "Offline • Retry"
                                        } else {
                                            "Failed • Retry"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// Screen 8: Contacts Screen
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactsScreen(
    viewModel: MessagingAndContactsViewModel,
    onSelectTab: (MainNavTab) -> Unit,
    onOpenConversation: (String) -> Unit,
    onOpenContactRequests: () -> Unit,
    onOpenProfile: (String) -> Unit
) {
    val contacts by viewModel.contacts.collectAsStateWithLifecycle()
    val blocked by viewModel.blockedContacts.collectAsStateWithLifecycle()
    val requests by viewModel.contactRequests.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.refreshContactsAndRequests()
    }

    AdaptiveMainNavigationScaffold(
        selectedTab = MainNavTab.CONTACTS,
        onSelectTab = onSelectTab
    ) { containerModifier ->
        Scaffold(
            modifier = containerModifier,
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                TopAppBar(
                    title = { Text("Contacts") },
                    actions = {
                        IconButton(
                            onClick = onOpenContactRequests,
                            modifier = Modifier.testTag("open_contact_requests_button")
                        ) {
                            Box {
                                Icon(Icons.Filled.PersonAdd, contentDescription = "Contact Requests")
                                if (requests.isNotEmpty()) {
                                    Badge(modifier = Modifier.align(Alignment.TopEnd)) {
                                        Text(requests.size.toString())
                                    }
                                }
                            }
                        }
                        IconButton(onClick = { viewModel.refreshContactsAndRequests() }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Sync Contacts")
                        }
                    }
                )
            }
        ) { padding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 12.dp)
            ) {
                if (contacts.isEmpty() && blocked.isEmpty()) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(24.dp).fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text("No Contacts Yet", style = MaterialTheme.typography.titleMedium)
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    "Send a contact request by username to verify keys and start chatting.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(14.dp))
                                Button(onClick = onOpenContactRequests) {
                                    Text("Add Contact")
                                }
                            }
                        }
                    }
                } else {
                    items(contacts, key = { it.userId }) { contact ->
                        ContactItemCard(
                            contact = contact,
                            onChat = {
                                viewModel.openOrStartConversation(
                                    contact.userId,
                                    contact.username,
                                    contact.displayName
                                ) { onOpenConversation(contact.userId) }
                            },
                            onProfile = { onOpenProfile(contact.userId) },
                            onBlock = { viewModel.blockUser(contact.userId) },
                            onRemove = { viewModel.removeContact(contact.userId) }
                        )
                    }
                }

                if (blocked.isNotEmpty()) {
                    item {
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            "Blocked Users",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    items(blocked, key = { "blocked_${it.userId}" }) { b ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                UserAvatarBadge(displayName = b.displayName)
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(b.displayName, style = MaterialTheme.typography.titleMedium)
                                    Text("@${b.username}", style = MaterialTheme.typography.bodySmall)
                                }
                                OutlinedButton(onClick = { viewModel.unblockUser(b.userId) }) {
                                    Text("Unblock")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ContactItemCard(
    contact: ContactEntity,
    onChat: () -> Unit,
    onProfile: () -> Unit,
    onBlock: () -> Unit,
    onRemove: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onChat),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            UserAvatarBadge(displayName = contact.displayName)
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(contact.displayName, style = MaterialTheme.typography.titleMedium)
                Text(
                    "@${contact.username}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onProfile) {
                Icon(Icons.Filled.Security, contentDescription = "Verify Keys & Profile")
            }
            IconButton(onClick = onBlock) {
                Icon(Icons.Filled.Block, contentDescription = "Block User")
            }
            IconButton(onClick = onRemove) {
                Icon(Icons.Filled.DeleteOutline, contentDescription = "Remove Contact")
            }
        }
    }
}

// Screen 9: Contact Requests Screen
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactRequestsScreen(
    viewModel: MessagingAndContactsViewModel,
    onBack: () -> Unit
) {
    val requests by viewModel.contactRequests.collectAsStateWithLifecycle()
    val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
    val banner by viewModel.statusBanner.collectAsStateWithLifecycle()

    var usernameInput by remember { mutableStateOf("") }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.refreshContactsAndRequests()
    }
    LaunchedEffect(banner) {
        banner?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearBanner()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Contact Requests") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("requests_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text("Find User or Send Request", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = usernameInput,
                        onValueChange = {
                            usernameInput = it
                            viewModel.searchUsers(it)
                        },
                        label = { Text("Username") },
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("contact_request_username_input")
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (usernameInput.isNotBlank()) {
                                viewModel.sendContactRequest(usernameInput)
                                usernameInput = ""
                            }
                        },
                        modifier = Modifier.height(54.dp).testTag("send_contact_request_button")
                    ) {
                        Text("Send")
                    }
                }
            }

            if (searchResults.isNotEmpty()) {
                item {
                    Text("Directory Matches", style = MaterialTheme.typography.labelLarge)
                }
                items(searchResults, key = { it.id }) { user ->
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            UserAvatarBadge(displayName = user.displayName)
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(user.displayName, style = MaterialTheme.typography.titleMedium)
                                Text("@${user.username}", style = MaterialTheme.typography.bodySmall)
                            }
                            Button(onClick = { viewModel.sendContactRequest(user.id, isUserId = true) }) {
                                Text("Add")
                            }
                        }
                    }
                }
            }

            item {
                Text("Pending Requests", style = MaterialTheme.typography.titleMedium)
            }

            if (requests.isEmpty()) {
                item {
                    Text(
                        "No pending incoming or outgoing requests.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                items(requests, key = { it.userId }) { req ->
                    val incoming = req.relationshipState == ContactRelationshipState.PENDING_INCOMING.name
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            UserAvatarBadge(displayName = req.displayName)
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(req.displayName, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "@${req.username} • ${if (incoming) "Incoming" else "Outgoing"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (incoming && req.requestId != null) {
                                IconButton(
                                    onClick = { viewModel.acceptRequest(req.requestId) },
                                    modifier = Modifier.testTag("accept_request_${req.requestId}")
                                ) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = "Accept Request",
                                        tint = LocalSemanticColors.current.online
                                    )
                                }
                                IconButton(
                                    onClick = { viewModel.rejectRequest(req.requestId, req.userId) },
                                    modifier = Modifier.testTag("reject_request_${req.requestId}")
                                ) {
                                    Icon(
                                        Icons.Filled.Close,
                                        contentDescription = "Reject Request",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// Screen 10: User Profile & Key Verification Screen
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserProfileScreen(
    peerUserId: String?,
    viewModel: MessagingAndContactsViewModel,
    onBack: () -> Unit,
    onStartChat: (String) -> Unit
) {
    val profileUser by viewModel.observeProfileUser(peerUserId).collectAsStateWithLifecycle(initialValue = null)
    val safetyNumber by viewModel.safetyNumber.collectAsStateWithLifecycle()
    val banner by viewModel.statusBanner.collectAsStateWithLifecycle()

    var displayNameEdit by remember(profileUser) { mutableStateOf(profileUser?.displayName ?: "") }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(peerUserId) {
        viewModel.loadProfileAndSafetyNumber(peerUserId)
    }
    LaunchedEffect(banner) {
        banner?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearBanner()
        }
    }

    val isSelf = peerUserId == null

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(if (isSelf) "My Profile & Keys" else "Contact Profile") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("profile_back_button")) {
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
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                UserAvatarBadge(
                    displayName = profileUser?.displayName ?: peerUserId ?: "Me",
                    size = 64.dp
                )
                Spacer(modifier = Modifier.width(16.dp))
                Column {
                    Text(
                        profileUser?.displayName ?: peerUserId ?: "Loading...",
                        style = MaterialTheme.typography.headlineSmall
                    )
                    Text(
                        "@${profileUser?.username ?: "..."}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            if (isSelf) {
                OutlinedTextField(
                    value = displayNameEdit,
                    onValueChange = { displayNameEdit = it },
                    label = { Text("Display Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("profile_display_name_input")
                )
                Button(
                    onClick = { viewModel.updateDisplayName(displayNameEdit) },
                    modifier = Modifier.fillMaxWidth().testTag("save_profile_button")
                ) {
                    Text("Save Display Name")
                }
            } else {
                Button(
                    onClick = {
                        viewModel.openOrStartConversation(
                            peerUserId,
                            profileUser?.username ?: peerUserId,
                            profileUser?.displayName ?: peerUserId
                        ) { onStartChat(peerUserId) }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Open Encrypted Conversation")
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.VerifiedUser,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            if (isSelf) "Device Public Identity Bundle" else "E2EE Safety Number",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    Text(
                        text = safetyNumber ?: "Computing cryptographic fingerprint...",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = CipherMonoFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (peerUserId != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Verified in person", modifier = Modifier.weight(1f))
                            Switch(
                                checked = profileUser?.isVerified == true,
                                onCheckedChange = { viewModel.togglePeerVerified(peerUserId, it) }
                            )
                        }
                    } else {
                        OutlinedButton(
                            onClick = { viewModel.rotateKeys() },
                            modifier = Modifier.fillMaxWidth().testTag("rotate_keys_button")
                        ) {
                            Text("Rotate Signed PreKey & Identity Bundle")
                        }
                    }
                }
            }
        }
    }
}
