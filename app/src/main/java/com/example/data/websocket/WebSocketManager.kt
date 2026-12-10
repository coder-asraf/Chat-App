package com.example.data.websocket

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import com.example.core.config.ServerConfigDataStore
import com.example.core.security.SecureTokenStore
import com.example.data.remote.TokenRefreshCoordinator
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.math.min
import kotlin.random.Random

@Singleton
class WebSocketManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val client: WebSocketClient,
    private val authenticator: WebSocketAuthenticator,
    private val serializer: WebSocketEventSerializer,
    private val router: WebSocketEventRouter,
    private val outgoingQueue: OutgoingEventQueue,
    private val tokenStore: SecureTokenStore,
    private val tokenRefreshCoordinator: TokenRefreshCoordinator,
    private val serverConfigDataStore: ServerConfigDataStore,
    @Named("wsOkHttp") private val probeOkHttpClient: OkHttpClient
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _authenticatedEvents = MutableSharedFlow<WsAuthSuccessPayload>(extraBufferCapacity = 8)
    val authenticatedEvents: SharedFlow<WsAuthSuccessPayload> = _authenticatedEvents.asSharedFlow()

    private var connectJob: Job? = null
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null

    private val isManuallyStopped = AtomicBoolean(false)
    private val reconnectAttempt = AtomicInteger(0)

    @Volatile
    private var activeTicket: String? = null

    @Volatile
    private var lastPongReceivedAtMs: Long = 0L

    @Volatile
    private var isNetworkAvailable: Boolean = true

    private var networkCallbackRegistered = AtomicBoolean(false)

    private val terminalAuthCodes = setOf(
        "DEVICE_REVOKED",
        "ACCOUNT_SUSPENDED",
        "SESSION_REVOKED",
        "INVALID_CREDENTIALS",
        "TOKEN_REVOKED"
    )

    fun startNetworkMonitoring() {
        if (!networkCallbackRegistered.compareAndSet(false, true)) return
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return
            val activeCaps = cm.getNetworkCapabilities(cm.activeNetwork)
            isNetworkAvailable = activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(
                request,
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        val wasOffline = !isNetworkAvailable
                        isNetworkAvailable = true
                        if (wasOffline && !isManuallyStopped.get() &&
                            _connectionState.value in setOf(
                                ConnectionState.DISCONNECTED,
                                ConnectionState.RECONNECTING,
                                ConnectionState.FAILED
                            )
                        ) {
                            reconnectAttempt.set(0)
                            connect()
                        }
                    }

                    override fun onLost(network: Network) {
                        isNetworkAvailable = false
                    }
                }
            )
        }
    }

    fun connect(forceReconnect: Boolean = false) {
        startNetworkMonitoring()
        if (forceReconnect) {
            isManuallyStopped.set(false)
            closeCurrentInternal()
        }

        val currentState = _connectionState.value
        if (!forceReconnect && currentState in setOf(
                ConnectionState.CONNECTING,
                ConnectionState.CONNECTED,
                ConnectionState.AUTHENTICATING,
                ConnectionState.AUTHENTICATED
            )
        ) {
            // Prevent duplicate concurrent connections
            return
        }

        isManuallyStopped.set(false)
        reconnectJob?.cancel()
        connectJob?.cancel()
        connectJob = scope.launch {
            performConnectFlow()
        }
    }

    fun disconnect(clearQueue: Boolean = false, reason: String = "User disconnected") {
        isManuallyStopped.set(true)
        reconnectJob?.cancel()
        connectJob?.cancel()
        heartbeatJob?.cancel()
        activeTicket = null
        authenticator.consumeAndDiscardTicket()
        client.disconnect(1000, reason)
        if (clearQueue) {
            outgoingQueue.clear()
        }
        _connectionState.value = ConnectionState.DISCONNECTED
    }

    fun <T : Any> sendEvent(
        eventName: String,
        payload: T,
        payloadClass: Class<T>
    ): Boolean {
        val frame = serializer.serialize(eventName, payload, payloadClass)
        return sendRawFrame(frame)
    }

    fun sendRawFrame(frameJson: String): Boolean {
        if (_connectionState.value == ConnectionState.AUTHENTICATED) {
            val sent = client.send(frameJson)
            if (sent) return true
        }
        outgoingQueue.enqueue(frameJson)
        return false
    }

    suspend fun testWebSocketAvailability(wsUrl: String, timeoutMs: Long = 5_000L): Result<Long> {
        val startedAt = System.currentTimeMillis()
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                var completed = false
                val req = Request.Builder().url(wsUrl).build()
                val ws = probeOkHttpClient.newWebSocket(
                    req,
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            if (!completed) {
                                completed = true
                                val latency = System.currentTimeMillis() - startedAt
                                webSocket.close(1000, "Connection probe")
                                cont.resume(Result.success(latency))
                            }
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            if (!completed) {
                                completed = true
                                cont.resume(
                                    Result.failure(
                                        IllegalStateException(t.message ?: "WebSocket probe failed")
                                    )
                                )
                            }
                        }
                    }
                )
                cont.invokeOnCancellation { ws.cancel() }
            }
        } ?: Result.failure(IllegalStateException("WebSocket probe timed out after ${timeoutMs}ms"))
    }

    private suspend fun performConnectFlow() {
        val server = serverConfigDataStore.getActiveServerSnapshot()
        if (server == null) {
            _lastError.value = "No server configured."
            _connectionState.value = ConnectionState.FAILED
            return
        }

        var creds = tokenStore.getCredentials()
        if (creds == null) {
            _connectionState.value = ConnectionState.DISCONNECTED
            return
        }

        // Refresh access token proactively if expired before requesting WS ticket
        if (creds.isAccessTokenExpired()) {
            creds = tokenRefreshCoordinator.refreshIfNeeded(creds.accessToken)
            if (creds == null) {
                _lastError.value = "Authentication expired. Please sign in again."
                _connectionState.value = ConnectionState.FAILED
                return
            }
        }

        _connectionState.value = ConnectionState.CONNECTING
        _lastError.value = null

        when (val ticketResult = authenticator.requestSingleUseTicket()) {
            is TicketResult.Failure -> {
                val err = ticketResult.error
                _lastError.value = err.userMessage
                if (err.isAuthTerminal) {
                    isManuallyStopped.set(true)
                    _connectionState.value = ConnectionState.FAILED
                    tokenRefreshCoordinator.emitDeviceRevoked(err.userMessage)
                    return
                }
                scheduleReconnect()
                return
            }
            is TicketResult.Success -> {
                activeTicket = ticketResult.ticket
            }
        }

        val heartbeatSec = serverConfigDataStore.heartbeatIntervalSeconds.first()
        client.connect(server.webSocketUrl, heartbeatSec) { rawEvent ->
            scope.launch {
                handleRawSocketEvent(rawEvent, heartbeatSec)
            }
        }
    }

    private suspend fun handleRawSocketEvent(event: SocketRawEvent, heartbeatSec: Long) {
        when (event) {
            is SocketRawEvent.Opened -> {
                _connectionState.value = ConnectionState.CONNECTED
                val ticket = activeTicket
                if (ticket.isNullOrBlank()) {
                    client.disconnect(4001, "Missing ticket")
                    scheduleReconnect()
                    return
                }
                _connectionState.value = ConnectionState.AUTHENTICATING
                val authFrame = authenticator.buildAuthFrame(ticket)
                // Ticket is single-use: discard immediately after sending auth frame
                activeTicket = null
                authenticator.consumeAndDiscardTicket()
                if (!client.send(authFrame)) {
                    _lastError.value = "Failed to transmit WebSocket authentication frame."
                    client.disconnect(4002, "Auth send failed")
                    scheduleReconnect()
                }
            }

            is SocketRawEvent.TextMessage -> {
                val parsed = serializer.deserialize(event.json)
                if (parsed.isFailure) {
                    Log.w("WebSocketManager", "Dropped malformed WebSocket envelope")
                    return
                }
                when (val typed = parsed.getOrThrow()) {
                    is WsIncomingEvent.AuthSuccess -> {
                        reconnectAttempt.set(0)
                        lastPongReceivedAtMs = System.currentTimeMillis()
                        _lastError.value = null
                        _connectionState.value = ConnectionState.AUTHENTICATED
                        flushOutgoingQueue()
                        startHeartbeatWatchdog(heartbeatSec)
                        _authenticatedEvents.tryEmit(typed.payload)
                        router.route(typed)
                    }

                    is WsIncomingEvent.AuthError -> {
                        val code = typed.payload.code
                        _lastError.value = typed.payload.message
                        activeTicket = null
                        authenticator.consumeAndDiscardTicket()
                        client.disconnect(4003, "Auth rejected")
                        heartbeatJob?.cancel()
                        if (code in terminalAuthCodes) {
                            isManuallyStopped.set(true)
                            _connectionState.value = ConnectionState.FAILED
                            tokenRefreshCoordinator.emitDeviceRevoked(typed.payload.message)
                        } else {
                            // Refresh token in case access token was revoked/expired, then reconnect
                            tokenRefreshCoordinator.refreshIfNeeded(null)
                            scheduleReconnect()
                        }
                    }

                    is WsIncomingEvent.Pong -> {
                        lastPongReceivedAtMs = System.currentTimeMillis()
                        router.route(typed)
                    }

                    else -> {
                        if (_connectionState.value != ConnectionState.AUTHENTICATED) {
                            Log.w("WebSocketManager", "Ignored unauthenticated event: ${typed.eventName}")
                            return
                        }
                        router.route(typed)
                    }
                }
            }

            is SocketRawEvent.Closing -> {
                heartbeatJob?.cancel()
            }

            is SocketRawEvent.Closed -> {
                heartbeatJob?.cancel()
                activeTicket = null
                authenticator.consumeAndDiscardTicket()
                if (!isManuallyStopped.get()) {
                    scheduleReconnect()
                } else if (_connectionState.value != ConnectionState.FAILED) {
                    _connectionState.value = ConnectionState.DISCONNECTED
                }
            }

            is SocketRawEvent.Failed -> {
                heartbeatJob?.cancel()
                activeTicket = null
                authenticator.consumeAndDiscardTicket()
                _lastError.value = event.errorMessage
                if (!isManuallyStopped.get()) {
                    scheduleReconnect()
                } else if (_connectionState.value != ConnectionState.FAILED) {
                    _connectionState.value = ConnectionState.DISCONNECTED
                }
            }
        }
    }

    private fun startHeartbeatWatchdog(intervalSeconds: Long) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            val intervalMs = intervalSeconds * 1000L
            val timeoutMs = intervalMs * 2L + 5_000L
            while (isActive && _connectionState.value == ConnectionState.AUTHENTICATED) {
                delay(intervalMs)
                if (_connectionState.value != ConnectionState.AUTHENTICATED) break

                val pingFrame = serializer.serializeEmpty("ping")
                val sent = client.send(pingFrame)
                val sinceLastPong = System.currentTimeMillis() - lastPongReceivedAtMs
                if (!sent || sinceLastPong > timeoutMs) {
                    _lastError.value = "Heartbeat timeout detected. Reconnecting..."
                    client.disconnect(4008, "Heartbeat timeout")
                    scheduleReconnect()
                    break
                }
            }
        }
    }

    private fun flushOutgoingQueue() {
        val pending = outgoingQueue.drainAll()
        for (frame in pending) {
            if (!client.send(frame)) {
                outgoingQueue.enqueue(frame)
                break
            }
        }
    }

    private fun scheduleReconnect() {
        if (isManuallyStopped.get()) return
        if (reconnectJob?.isActive == true) return
        _connectionState.value = ConnectionState.RECONNECTING

        reconnectJob = scope.launch {
            val creds = tokenStore.getCredentials()
            if (creds == null) {
                _connectionState.value = ConnectionState.DISCONNECTED
                return@launch
            }
            val attempt = reconnectAttempt.incrementAndGet()
            val delayMs = computeBackoffDelayMs(attempt)
            delay(delayMs)
            if (!isManuallyStopped.get()) {
                performConnectFlow()
            }
        }
    }

    private fun closeCurrentInternal() {
        heartbeatJob?.cancel()
        reconnectJob?.cancel()
        connectJob?.cancel()
        activeTicket = null
        authenticator.consumeAndDiscardTicket()
        client.disconnect(1000, "Reconnect")
    }

    companion object {
        fun computeBackoffDelayMs(attempt: Int, maxDelayMs: Long = 60_000L): Long {
            val cappedExp = min(attempt, 6)
            val base = 1_000L * (1L shl cappedExp)
            val jitter = Random.nextLong(250L, 1_250L)
            return min(base + jitter, maxDelayMs)
        }
    }
}
