package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.rememberNavController
import com.example.core.config.ThemeMode
import com.example.data.remote.SessionEvent
import com.example.data.remote.TokenRefreshCoordinator
import com.example.data.repository.ServerRepository
import com.example.data.websocket.WebSocketManager
import com.example.ui.navigation.CipherLinkNavHost
import com.example.ui.navigation.Route
import com.example.ui.theme.CipherLinkTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var serverRepository: ServerRepository
    @Inject lateinit var tokenRefreshCoordinator: TokenRefreshCoordinator
    @Inject lateinit var webSocketManager: WebSocketManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val themeMode by serverRepository.themeMode
                .collectAsStateWithLifecycle(initialValue = ThemeMode.SYSTEM)
            val navController = rememberNavController()

            LaunchedEffect(Unit) {
                tokenRefreshCoordinator.sessionEvents.collect { event ->
                    when (event) {
                        is SessionEvent.Expired, is SessionEvent.DeviceRevoked -> {
                            webSocketManager.disconnect(clearQueue = true, reason = "Session terminated")
                            navController.navigate(Route.Login) {
                                popUpTo(0) { inclusive = true }
                            }
                        }
                    }
                }
            }

            CipherLinkTheme(themeMode = themeMode) {
                CipherLinkNavHost(navController = navController)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        webSocketManager.connect()
    }

    override fun onStop() {
        super.onStop()
        // Respect Android background execution limits: cleanly disconnect WebSocket when backgrounded
        if (!isChangingConfigurations) {
            webSocketManager.disconnect(clearQueue = false, reason = "App backgrounded")
        }
    }
}
