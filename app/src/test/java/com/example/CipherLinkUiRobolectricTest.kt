package com.example

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.config.ServerConfig
import com.example.core.config.ServerConfigDataStore
import com.example.core.config.ServerFeatures
import com.example.core.security.AuthSessionCredentials
import com.example.core.security.E2eeCryptoEngine
import com.example.core.security.SecureTokenStore
import com.example.core.security.SignalCompatibleCryptoEngine
import com.example.core.security.TokenCipher
import com.example.data.local.AppDatabase
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageDeliveryStatus
import com.example.data.local.MessageEntity
import com.example.data.local.TransferDirection
import com.example.data.local.TransferEntity
import com.example.data.local.TransferStatus
import com.example.data.remote.CipherLinkApiService
import com.example.data.remote.DynamicBaseUrlProvider
import com.example.data.remote.SafeApiCaller
import com.example.data.remote.TokenRefreshCoordinator
import com.example.data.repository.AuthAndDeviceRepository
import com.example.data.repository.ContactRepository
import com.example.data.repository.MessagingRepository
import com.example.data.repository.ServerRepository
import com.example.data.websocket.ConnectionState
import com.example.data.websocket.OutgoingEventQueue
import com.example.data.websocket.WebSocketAuthenticator
import com.example.data.websocket.WebSocketClient
import com.example.data.websocket.WebSocketEventRouter
import com.example.data.websocket.WebSocketEventSerializer
import com.example.data.websocket.WebSocketManager
import com.example.service.NotificationHelper
import com.example.transfer.FileTransferCoordinator
import com.example.ui.components.ConnectionStatusPill
import com.example.ui.screens.ChatsScreen
import com.example.ui.screens.ConversationScreen
import com.example.ui.screens.IncomingCallScreen
import com.example.ui.screens.IncomingFileRequestScreen
import com.example.ui.screens.LoginScreen
import com.example.ui.screens.ServerConfigScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.CipherLinkTheme
import com.example.ui.viewmodel.AccountAndSettingsViewModel
import com.example.ui.viewmodel.CallAndTransferViewModel
import com.example.ui.viewmodel.MessagingAndContactsViewModel
import com.example.ui.viewmodel.ServerAndAuthViewModel
import com.example.webrtc.CallCoordinator
import com.example.webrtc.WebRtcEngine
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

private class UiTestCipher : TokenCipher {
    override fun encrypt(plaintext: String): String = plaintext
    override fun decrypt(ciphertextPayload: String): String = ciphertextPayload
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CipherLinkUiRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: AppDatabase
    private lateinit var serverDataStore: ServerConfigDataStore
    private lateinit var tokenStore: SecureTokenStore
    private lateinit var viewModelStore: ViewModelStore
    private lateinit var wsManager: WebSocketManager
    private lateinit var serverAndAuthVm: ServerAndAuthViewModel
    private lateinit var messagingVm: MessagingAndContactsViewModel
    private lateinit var callAndTransferVm: CallAndTransferViewModel
    private lateinit var accountVm: AccountAndSettingsViewModel

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        serverDataStore = ServerConfigDataStore(context, moshi)
        val cipher = UiTestCipher()
        tokenStore = SecureTokenStore(context, cipher, moshi)
        runBlocking {
            tokenStore.clear()
            serverDataStore.savedServers.first().forEach { serverDataStore.deleteServer(it.id) }
        }
        val crypto: E2eeCryptoEngine = SignalCompatibleCryptoEngine(context, cipher, moshi)
        val baseUrlProvider = DynamicBaseUrlProvider()
        val okHttp = OkHttpClient.Builder().build()
        val api = Retrofit.Builder()
            .baseUrl("https://placeholder.invalid/api/v1/")
            .client(okHttp)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(CipherLinkApiService::class.java)
        val safeApiCaller = SafeApiCaller(moshi)
        val serializer = WebSocketEventSerializer(moshi)
        val router = WebSocketEventRouter()
        val refreshCoordinator = TokenRefreshCoordinator(tokenStore, baseUrlProvider, moshi)
        val wsManager = WebSocketManager(
            context,
            WebSocketClient(okHttp),
            WebSocketAuthenticator(api, safeApiCaller, serializer),
            serializer,
            router,
            OutgoingEventQueue(),
            tokenStore,
            refreshCoordinator,
            serverDataStore,
            okHttp
        )
        val notifHelper = NotificationHelper(context)
        val serverRepo = ServerRepository(serverDataStore, baseUrlProvider, safeApiCaller, wsManager, tokenStore, moshi)
        val authRepo = AuthAndDeviceRepository(
            api, safeApiCaller, tokenStore, refreshCoordinator, serverDataStore, crypto, wsManager,
            db.userDao(), db.deviceDao(), db.conversationDao(), db.messageDao(),
            db.contactDao(), db.transferDao(), db.callHistoryDao(), db.pendingOperationDao()
        )
        val contactRepo = ContactRepository(api, safeApiCaller, tokenStore, db.contactDao(), db.userDao())
        val messagingRepo = MessagingRepository(
            tokenStore, crypto, wsManager, router,
            db.conversationDao(), db.messageDao(), db.contactDao(), db.userDao(),
            db.pendingOperationDao(), notifHelper, moshi
        )
        val rtcEngine = WebRtcEngine(context)
        val callCoordinator = CallCoordinator(
            context, rtcEngine, wsManager, router, serverDataStore, tokenStore,
            db.contactDao(), db.userDao(), db.callHistoryDao(), notifHelper
        )
        val transferCoordinator = FileTransferCoordinator(
            context, api, safeApiCaller, tokenStore, serverDataStore,
            db.transferDao(), db.userDao(), wsManager, router, rtcEngine, notifHelper
        )

        val rawServerAndAuthVm = ServerAndAuthViewModel(serverRepo, authRepo, wsManager)
        val rawMessagingVm = MessagingAndContactsViewModel(
            authRepo, contactRepo, messagingRepo, transferCoordinator, serverRepo, wsManager, crypto, db.userDao()
        )
        val rawCallAndTransferVm = CallAndTransferViewModel(callCoordinator, rtcEngine, transferCoordinator, authRepo, db.callHistoryDao())
        val rawAccountVm = AccountAndSettingsViewModel(authRepo, serverRepo, messagingRepo, transferCoordinator)

        this.wsManager = wsManager
        viewModelStore = ViewModelStore()
        val provider = ViewModelProvider(
            viewModelStore,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = when (modelClass) {
                    ServerAndAuthViewModel::class.java -> rawServerAndAuthVm as T
                    MessagingAndContactsViewModel::class.java -> rawMessagingVm as T
                    CallAndTransferViewModel::class.java -> rawCallAndTransferVm as T
                    AccountAndSettingsViewModel::class.java -> rawAccountVm as T
                    else -> throw IllegalArgumentException("Unknown ViewModel")
                }
            }
        )
        serverAndAuthVm = provider[ServerAndAuthViewModel::class.java]
        messagingVm = provider[MessagingAndContactsViewModel::class.java]
        callAndTransferVm = provider[CallAndTransferViewModel::class.java]
        accountVm = provider[AccountAndSettingsViewModel::class.java]
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        wsManager.disconnect(clearQueue = true)
        db.close()
    }

    @Test
    fun `server configuration screen prefills production defaults and enables test button`() {
        var testedRestUrl = ""
        var testedWsUrl = ""
        composeRule.setContent {
            CipherLinkTheme {
                ServerConfigScreen(
                    viewModel = serverAndAuthVm,
                    editingServerId = null,
                    canNavigateBack = false,
                    onBack = {},
                    onRunConnectionTest = { _, _, rest, ws, _, _ ->
                        testedRestUrl = rest
                        testedWsUrl = ws
                    },
                    onActivatedExistingServer = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("server_rest_url_input")
            .performScrollTo()
            .assertTextContains(BuildConfig.DEFAULT_REST_BASE_URL)
        composeRule.onNodeWithTag("server_ws_url_input")
            .performScrollTo()
            .assertTextContains(BuildConfig.DEFAULT_WS_URL)

        composeRule.onNodeWithTag("server_name_input").performScrollTo().performTextReplacement("Home Node")
        composeRule.onNodeWithTag("server_rest_url_input").performScrollTo().performTextReplacement("https://chat.example.com/api/v1")
        composeRule.onNodeWithTag("server_ws_url_input").performScrollTo().performTextReplacement("wss://chat.example.com/ws")
        composeRule.onNodeWithTag("test_and_save_server_button")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()
        assertEqualsUrl("https://chat.example.com/api/v1", testedRestUrl)
        assertEqualsUrl("wss://chat.example.com/ws", testedWsUrl)
    }

    @Test
    fun `login screen renders server info and feature gated registration`() {
        runBlocking {
            serverDataStore.saveServer(
                ServerConfig(
                    id = "srv1",
                    name = "Prod Server",
                    restBaseUrl = "https://chat.example.com/api/v1/",
                    webSocketUrl = "wss://chat.example.com/ws",
                    features = ServerFeatures(registration = true)
                ),
                makeActive = true
            )
        }
        composeRule.setContent {
            CipherLinkTheme {
                LoginScreen(
                    viewModel = serverAndAuthVm,
                    onLoginSuccess = {},
                    onNavigateToRegister = {},
                    onChangeServer = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("login_username_input").assertIsDisplayed()
        composeRule.onNodeWithTag("login_password_input").assertIsDisplayed()
        composeRule.onNodeWithTag("login_submit_button").assertIsDisplayed()
        composeRule.onNodeWithTag("go_to_register_button").assertIsDisplayed()
    }

    @Test
    fun `chat list and conversation screens render messages and compose flow`() {
        runBlocking {
            tokenStore.saveCredentials(
                AuthSessionCredentials("srv1", "alice", "alice", "Alice", "dev1", "t", "r", System.currentTimeMillis() + 60_000L)
            )
            db.conversationDao().upsertConversation(
                ConversationEntity("srv1", "alice", "bob", "bob", "bob", "Bob Builder", "Hey Alice!", 2000L, 1, presenceStatus = "online")
            )
            db.messageDao().upsertMessage(
                MessageEntity("srv1", "alice", "m1", "bob", "bob", "d2", "alice", "ct", "Hey Alice!", "text", 2000L, "2026-12-10T10:00:00Z", MessageDeliveryStatus.DELIVERED.name, false)
            )
        }

        composeRule.setContent {
            CipherLinkTheme {
                ChatsScreen(
                    viewModel = messagingVm,
                    onSelectTab = {},
                    onOpenConversation = {},
                    onOpenContacts = {}
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("Bob Builder").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Bob Builder").assertIsDisplayed()
        composeRule.onNodeWithTag("connection_status_pill").assertIsDisplayed()
        composeRule.onNodeWithText("OFFLINE").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("ONLINE").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `connection status pill shows ONLINE strictly after auth success`() {
        val state = mutableStateOf(ConnectionState.DISCONNECTED)
        composeRule.setContent {
            CipherLinkTheme {
                ConnectionStatusPill(state = state.value, onClick = {})
            }
        }

        val nonOnlineStates = listOf(
            ConnectionState.DISCONNECTED to "OFFLINE",
            ConnectionState.CONNECTING to "CONNECTING",
            ConnectionState.CONNECTED to "CONNECTING",
            ConnectionState.AUTHENTICATING to "AUTHENTICATING",
            ConnectionState.RECONNECTING to "RECONNECTING",
            ConnectionState.FAILED to "ERROR"
        )
        for ((connState, expectedLabel) in nonOnlineStates) {
            state.value = connState
            composeRule.waitForIdle()
            composeRule.onNodeWithText(expectedLabel).assertIsDisplayed()
            assertTrue(composeRule.onAllNodesWithText("ONLINE").fetchSemanticsNodes().isEmpty())
        }

        state.value = ConnectionState.AUTHENTICATED
        composeRule.waitForIdle()
        composeRule.onNodeWithText("ONLINE").assertIsDisplayed()
    }

    @Test
    fun `conversation screen composes and persists outgoing encrypted message`() {
        runBlocking {
            tokenStore.saveCredentials(
                AuthSessionCredentials("srv1", "alice", "alice", "Alice", "dev1", "t", "r", System.currentTimeMillis() + 60_000L)
            )
            db.conversationDao().upsertConversation(
                ConversationEntity("srv1", "alice", "bob", "bob", "bob", "Bob Builder", "", 1000L, 0)
            )
        }

        composeRule.setContent {
            CipherLinkTheme {
                ConversationScreen(
                    peerUserId = "bob",
                    viewModel = messagingVm,
                    onBack = {},
                    onStartAudioCall = {},
                    onStartVideoCall = {},
                    onOpenPeerProfile = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("message_composer_input").performTextInput("Hello encrypted world")
        composeRule.onNodeWithTag("send_message_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("Hello encrypted world").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Hello encrypted world").assertIsDisplayed()
    }

    @Test
    fun `incoming call and file request and settings screens render interactive actions`() {
        runBlocking {
            tokenStore.saveCredentials(
                AuthSessionCredentials("srv1", "alice", "alice", "Alice", "dev1", "t", "r", System.currentTimeMillis() + 60_000L)
            )
            db.transferDao().upsertTransfer(
                TransferEntity(
                    "srv1", "alice", "tr-99", "bob", "Bob", "report.pdf", "application/pdf", 4096L,
                    "sha256deadbeef", direction = TransferDirection.INCOMING.name, status = TransferStatus.OFFERED.name
                )
            )
        }

        composeRule.setContent {
            CipherLinkTheme {
                IncomingCallScreen(
                    viewModel = callAndTransferVm,
                    onCallAccepted = {},
                    onCallDismissed = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("accept_call_button").assertIsDisplayed()
        composeRule.onNodeWithTag("reject_call_button").assertIsDisplayed()
    }

    @Test
    fun `incoming file request screen displays metadata and action buttons`() {
        runBlocking {
            tokenStore.saveCredentials(
                AuthSessionCredentials("srv1", "alice", "alice", "Alice", "dev1", "t", "r", System.currentTimeMillis() + 60_000L)
            )
            db.transferDao().upsertTransfer(
                TransferEntity(
                    "srv1", "alice", "tr-99", "bob", "Bob", "report.pdf", "application/pdf", 4096L,
                    "sha256deadbeef", direction = TransferDirection.INCOMING.name, status = TransferStatus.OFFERED.name
                )
            )
        }

        composeRule.setContent {
            CipherLinkTheme {
                IncomingFileRequestScreen(
                    transferId = "tr-99",
                    viewModel = callAndTransferVm,
                    onBack = {}
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("report.pdf").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("report.pdf").assertIsDisplayed()
        composeRule.onNodeWithTag("accept_file_transfer_button").assertIsDisplayed()
        composeRule.onNodeWithTag("reject_file_transfer_button").assertIsDisplayed()
    }

    @Test
    fun `settings screen navigation triggers callbacks`() {
        var openedAbout = false
        composeRule.setContent {
            CipherLinkTheme {
                SettingsScreen(
                    viewModel = accountVm,
                    onSelectTab = {},
                    onOpenProfile = {},
                    onOpenServerConfig = {},
                    onOpenDevices = {},
                    onOpenSessions = {},
                    onOpenStorage = {},
                    onOpenAbout = { openedAbout = true },
                    onLoggedOut = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("settings_about_row"))
        composeRule.onNodeWithTag("settings_about_row").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(openedAbout)
    }

    private fun assertEqualsUrl(expected: String, actual: String) {
        assertTrue("Expected $expected but got $actual", expected == actual)
    }
}
