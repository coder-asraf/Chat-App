package com.example.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.ui.components.MainNavTab
import com.example.ui.screens.AboutScreen
import com.example.ui.screens.ActiveAudioCallScreen
import com.example.ui.screens.ActiveSessionsScreen
import com.example.ui.screens.ActiveVideoCallScreen
import com.example.ui.screens.ChatsScreen
import com.example.ui.screens.ContactRequestsScreen
import com.example.ui.screens.ContactsScreen
import com.example.ui.screens.ConversationScreen
import com.example.ui.screens.IncomingCallScreen
import com.example.ui.screens.IncomingFileRequestScreen
import com.example.ui.screens.LoginScreen
import com.example.ui.screens.RegisterScreen
import com.example.ui.screens.RegisteredDevicesScreen
import com.example.ui.screens.ServerConfigScreen
import com.example.ui.screens.ServerConnectionTestScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SplashScreen
import com.example.ui.screens.StorageManagementScreen
import com.example.ui.screens.TransferManagerScreen
import com.example.ui.screens.UserProfileScreen
import com.example.ui.viewmodel.AccountAndSettingsViewModel
import com.example.ui.viewmodel.CallAndTransferViewModel
import com.example.ui.viewmodel.MessagingAndContactsViewModel
import com.example.ui.viewmodel.ServerAndAuthViewModel
import com.example.webrtc.CallPhase

@Composable
fun CipherLinkNavHost(
    navController: NavHostController = rememberNavController(),
    serverAndAuthViewModel: ServerAndAuthViewModel = hiltViewModel(),
    messagingViewModel: MessagingAndContactsViewModel = hiltViewModel(),
    callAndTransferViewModel: CallAndTransferViewModel = hiltViewModel(),
    accountViewModel: AccountAndSettingsViewModel = hiltViewModel()
) {
    val callState by callAndTransferViewModel.callState.collectAsStateWithLifecycle()
    val pendingTransfer by callAndTransferViewModel.pendingIncomingTransfer.collectAsStateWithLifecycle()

    // Automatically surface incoming call screen when signaling arrives
    LaunchedEffect(callState.phase) {
        if (callState.phase == CallPhase.INCOMING_RINGING) {
            navController.navigate(Route.IncomingCall) {
                launchSingleTop = true
            }
        }
    }

    // Surface incoming file transfer approval screen when offered
    LaunchedEffect(pendingTransfer?.transferId) {
        val transfer = pendingTransfer
        if (transfer != null) {
            navController.navigate(Route.IncomingFileRequest(transfer.transferId)) {
                launchSingleTop = true
            }
        }
    }

    val navigateTab: (MainNavTab) -> Unit = { tab ->
        val dest: Route = when (tab) {
            MainNavTab.CHATS -> Route.Chats
            MainNavTab.CONTACTS -> Route.Contacts
            MainNavTab.TRANSFERS -> Route.TransferManager
            MainNavTab.SETTINGS -> Route.Settings
        }
        navController.navigate(dest) {
            popUpTo(Route.Chats) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    NavHost(
        navController = navController,
        startDestination = Route.Splash
    ) {
        composable<Route.Splash> {
            SplashScreen(
                viewModel = serverAndAuthViewModel,
                onNavigateToServerConfig = {
                    navController.navigate(Route.ServerConfig(null)) {
                        popUpTo(Route.Splash) { inclusive = true }
                    }
                },
                onNavigateToLogin = {
                    navController.navigate(Route.Login) {
                        popUpTo(Route.Splash) { inclusive = true }
                    }
                },
                onNavigateToChats = {
                    navController.navigate(Route.Chats) {
                        popUpTo(Route.Splash) { inclusive = true }
                    }
                }
            )
        }

        composable<Route.ServerConfig> { backStackEntry ->
            val args = backStackEntry.toRoute<Route.ServerConfig>()
            ServerConfigScreen(
                viewModel = serverAndAuthViewModel,
                editingServerId = args.serverId,
                canNavigateBack = navController.previousBackStackEntry != null,
                onBack = { navController.popBackStack() },
                onRunConnectionTest = { id, name, rest, ws, desc, insecure ->
                    navController.navigate(
                        Route.ServerConnectionTest(
                            serverId = id,
                            name = name,
                            restUrl = rest,
                            wsUrl = ws,
                            description = desc,
                            allowInsecure = insecure
                        )
                    )
                },
                onActivatedExistingServer = {
                    navController.navigate(Route.Login) {
                        popUpTo(0) { inclusive = true }
                    }
                }
            )
        }

        composable<Route.ServerConnectionTest> { backStackEntry ->
            val args = backStackEntry.toRoute<Route.ServerConnectionTest>()
            ServerConnectionTestScreen(
                viewModel = serverAndAuthViewModel,
                serverId = args.serverId,
                name = args.name,
                restUrl = args.restUrl,
                wsUrl = args.wsUrl,
                description = args.description,
                allowInsecure = args.allowInsecure,
                onBack = { navController.popBackStack() },
                onProceedToLogin = {
                    navController.navigate(Route.Login) {
                        popUpTo(0) { inclusive = true }
                    }
                }
            )
        }

        composable<Route.Login> {
            LoginScreen(
                viewModel = serverAndAuthViewModel,
                onLoginSuccess = {
                    navController.navigate(Route.Chats) {
                        popUpTo(0) { inclusive = true }
                    }
                },
                onNavigateToRegister = {
                    navController.navigate(Route.Register)
                },
                onChangeServer = {
                    navController.navigate(Route.ServerConfig(null))
                }
            )
        }

        composable<Route.Register> {
            RegisterScreen(
                viewModel = serverAndAuthViewModel,
                onRegisterSuccess = {
                    navController.navigate(Route.Chats) {
                        popUpTo(0) { inclusive = true }
                    }
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable<Route.Chats> {
            ChatsScreen(
                viewModel = messagingViewModel,
                onSelectTab = navigateTab,
                onOpenConversation = { peerId ->
                    navController.navigate(Route.Conversation(peerId))
                },
                onOpenContacts = { navigateTab(MainNavTab.CONTACTS) }
            )
        }

        composable<Route.Conversation> { backStackEntry ->
            val args = backStackEntry.toRoute<Route.Conversation>()
            ConversationScreen(
                peerUserId = args.peerUserId,
                viewModel = messagingViewModel,
                onBack = { navController.popBackStack() },
                onStartAudioCall = { peerId ->
                    callAndTransferViewModel.startCall(peerId, "audio") {
                        navController.navigate(Route.ActiveAudioCall)
                    }
                },
                onStartVideoCall = { peerId ->
                    callAndTransferViewModel.startCall(peerId, "video") {
                        navController.navigate(Route.ActiveVideoCall)
                    }
                },
                onOpenPeerProfile = { peerId ->
                    navController.navigate(Route.UserProfile(peerId))
                }
            )
        }

        composable<Route.Contacts> {
            ContactsScreen(
                viewModel = messagingViewModel,
                onSelectTab = navigateTab,
                onOpenConversation = { peerId ->
                    navController.navigate(Route.Conversation(peerId))
                },
                onOpenContactRequests = {
                    navController.navigate(Route.ContactRequests)
                },
                onOpenProfile = { peerId ->
                    navController.navigate(Route.UserProfile(peerId))
                }
            )
        }

        composable<Route.ContactRequests> {
            ContactRequestsScreen(
                viewModel = messagingViewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable<Route.UserProfile> { backStackEntry ->
            val args = backStackEntry.toRoute<Route.UserProfile>()
            UserProfileScreen(
                peerUserId = args.peerUserId,
                viewModel = messagingViewModel,
                onBack = { navController.popBackStack() },
                onStartChat = { peerId ->
                    navController.navigate(Route.Conversation(peerId)) {
                        popUpTo(Route.Chats)
                    }
                }
            )
        }

        composable<Route.IncomingCall> {
            IncomingCallScreen(
                viewModel = callAndTransferViewModel,
                onCallAccepted = { isVideo ->
                    navController.navigate(
                        if (isVideo) Route.ActiveVideoCall else Route.ActiveAudioCall
                    ) {
                        popUpTo(Route.IncomingCall) { inclusive = true }
                    }
                },
                onCallDismissed = { navController.popBackStack() }
            )
        }

        composable<Route.ActiveAudioCall> {
            ActiveAudioCallScreen(
                viewModel = callAndTransferViewModel,
                onCallFinished = { navController.popBackStack() }
            )
        }

        composable<Route.ActiveVideoCall> {
            ActiveVideoCallScreen(
                viewModel = callAndTransferViewModel,
                onCallFinished = { navController.popBackStack() }
            )
        }

        composable<Route.TransferManager> {
            TransferManagerScreen(
                viewModel = callAndTransferViewModel,
                onSelectTab = navigateTab,
                onReviewIncomingTransfer = { transferId ->
                    navController.navigate(Route.IncomingFileRequest(transferId))
                }
            )
        }

        composable<Route.IncomingFileRequest> { backStackEntry ->
            val args = backStackEntry.toRoute<Route.IncomingFileRequest>()
            IncomingFileRequestScreen(
                transferId = args.transferId,
                viewModel = callAndTransferViewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable<Route.RegisteredDevices> {
            RegisteredDevicesScreen(
                viewModel = accountViewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable<Route.ActiveSessions> {
            ActiveSessionsScreen(
                viewModel = accountViewModel,
                onBack = { navController.popBackStack() },
                onLoggedOutAll = {
                    navController.navigate(Route.Login) {
                        popUpTo(0) { inclusive = true }
                    }
                }
            )
        }

        composable<Route.Settings> {
            SettingsScreen(
                viewModel = accountViewModel,
                onSelectTab = navigateTab,
                onOpenProfile = { navController.navigate(Route.UserProfile(null)) },
                onOpenServerConfig = { navController.navigate(Route.ServerConfig(null)) },
                onOpenDevices = { navController.navigate(Route.RegisteredDevices) },
                onOpenSessions = { navController.navigate(Route.ActiveSessions) },
                onOpenStorage = { navController.navigate(Route.StorageManagement) },
                onOpenAbout = { navController.navigate(Route.About) },
                onLoggedOut = {
                    navController.navigate(Route.Login) {
                        popUpTo(0) { inclusive = true }
                    }
                }
            )
        }

        composable<Route.StorageManagement> {
            StorageManagementScreen(
                viewModel = accountViewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable<Route.About> {
            AboutScreen(
                viewModel = accountViewModel,
                onBack = { navController.popBackStack() }
            )
        }
    }
}
