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

sealed class WebSocketProbeResult {
    data class HandshakeSucceeded(val latencyMs: Long) : WebSocketProbeResult()
    data class AuthRequired(val httpCode: Int, val latencyMs: Long, val detail: String) : WebSocketProbeResult()
    data class Failed(val reason: String, val httpCode: Int? = null) : WebSocketProbeResult()
}

sealed class AuthenticatedWebSocketProbeResult {
    data class Authenticated(
        val latencyMs: Long,
        val payload: WsAuthSuccessPayload
    ) : AuthenticatedWebSocketProbeResult()

    data class AuthFailed(
        val reason: String,
        val httpCode: Int? = null,
        val errorCode: String? = null
    ) : AuthenticatedWebSocketProbeResult()

    data class UpgradeOrNetworkFailed(
        val reason: String,
        val httpCode: Int? = null
    ) : AuthenticatedWebSocketProbeResult()
}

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
    private var authTimeoutJob: Job? = null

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
        authTimeoutJob?.cancel()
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

    /**
     * Probes the WebSocket endpoint using OkHttp newWebSocket.
     * Strictly requires HTTP 101 Switching Protocols for HandshakeSucceeded;
     * HTTP 200 (e.g. HTML/REST response) is always treated as Failed.
     * HTTP 401/403 from a ticket-gated /ws endpoint is surfaced explicitly as AuthRequired.
     */
    suspend fun testWebSocketAvailability(
        wsUrl: String,
        timeoutMs: Long = 5_000L
    ): WebSocketProbeResult {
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
                                if (response.code == 101) {
                                    cont.resume(WebSocketProbeResult.HandshakeSucceeded(latency))
                                } else {
                                    cont.resume(
                                        WebSocketProbeResult.Failed(
                                            "Expected HTTP 101 WebSocket upgrade, got HTTP ${response.code}",
                                            response.code
                                        )
                                    )
                                }
                            }
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            if (!completed) {
                                completed = true
                                val latency = System.currentTimeMillis() - startedAt
                                val code = response?.code
                                val result = when (code) {
                                    200 -> WebSocketProbeResult.Failed(
                                        "Endpoint returned HTTP 200 (${response.header("Content-Type") ?: "HTTP"}), not a WebSocket 101 handshake. Verify /ws path.",
                                        200
                                    )
                                    404 -> WebSocketProbeResult.Failed(
                                        "WebSocket endpoint not found (HTTP 404). Confirm path is /ws.",
                                        404
                                    )
                                    401 -> WebSocketProbeResult.AuthRequired(
                                        httpCode = 401,
                                        latencyMs = latency,
                                        detail = "WebSocket handshake unauthorized (HTTP 401): ticket required after login"
                                    )
                                    403 -> WebSocketProbeResult.AuthRequired(
                                        httpCode = 403,
                                        latencyMs = latency,
                                        detail = "WebSocket handshake forbidden (HTTP 403): ticket or origin rejected"
                                    )
                                    in 500..599 -> WebSocketProbeResult.Failed(
                                        "WebSocket gateway server error (HTTP $code).",
                                        code
                                    )
                                    else -> WebSocketProbeResult.Failed(
                                        reason = t.message?.take(140) ?: "WebSocket probe failed",
                                        httpCode = code
                                    )
                                }
                                cont.resume(result)
                            }
                        }
                    }
                )
                cont.invokeOnCancellation { ws.cancel() }
            }
        } ?: WebSocketProbeResult.Failed("WebSocket probe timed out after ${timeoutMs}ms")
    }

    /**
     * Probes the authenticated /ws?ticket=... flow end-to-end:
     * requires HTTP 101 Switching Protocols followed by an "auth.success" envelope,
     * and distinguishes auth rejections ("auth.error" / 401 / 403) from upgrade/network failures.
     */
    suspend fun probeAuthenticatedWebSocket(
        wsUrl: String,
        ticket: String,
        timeoutMs: Long = 5_000L
    ): AuthenticatedWebSocketProbeResult {
        val startedAt = System.currentTimeMillis()
        val authenticatedUrl = authenticator.buildAuthenticatedWsUrl(wsUrl, ticket)
        val completed = AtomicBoolean(false)
        val handshake101Confirmed = AtomicBoolean(false)

        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val req = Request.Builder().url(authenticatedUrl).build()
                val ws = probeOkHttpClient.newWebSocket(
                    req,
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            if (response.code == 101) {
                                handshake101Confirmed.set(true)
                            } else if (completed.compareAndSet(false, true)) {
                                webSocket.close(1000, "Unexpected status")
                                cont.resume(
                                    AuthenticatedWebSocketProbeResult.UpgradeOrNetworkFailed(
                                        reason = "Expected HTTP 101 WebSocket upgrade, got HTTP ${response.code}",
                                        httpCode = response.code
                                    )
                                )
                            }
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            val parsed = serializer.deserialize(text)
                            if (parsed.isFailure) return
                            when (val typed = parsed.getOrNull()) {
                                is WsIncomingEvent.AuthSuccess -> {
                                    if (completed.compareAndSet(false, true)) {
                                        val latency = System.currentTimeMillis() - startedAt
                                        webSocket.close(1000, "Authenticated discovery probe")
                                        cont.resume(
                                            AuthenticatedWebSocketProbeResult.Authenticated(
                                                latencyMs = latency,
                                                payload = typed.payload
                                            )
                                        )
                                    }
                                }
                                is WsIncomingEvent.AuthError -> {
                                    if (completed.compareAndSet(false, true)) {
                                        webSocket.close(1000, "Auth probe rejected")
                                        cont.resume(
                                            AuthenticatedWebSocketProbeResult.AuthFailed(
                                                reason = typed.payload.resolvedMessage,
                                                errorCode = typed.payload.code
                                            )
                                        )
                                    }
                                }
                                else -> Unit
                            }
                        }

                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                            webSocket.close(code, reason)
                        }

                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                            if (completed.compareAndSet(false, true)) {
                                val normalizedReason = reason.ifBlank { "code $code" }
                                val looksLikeAuthClose = code == 1008 || code == 4001 || code == 4003 ||
                                    normalizedReason.contains("auth", ignoreCase = true) ||
                                    normalizedReason.contains("ticket", ignoreCase = true)
                                val result = if (handshake101Confirmed.get() && looksLikeAuthClose) {
                                    AuthenticatedWebSocketProbeResult.AuthFailed(
                                        reason = "WebSocket authentication rejected ($normalizedReason)"
                                    )
                                } else {
                                    AuthenticatedWebSocketProbeResult.UpgradeOrNetworkFailed(
                                        reason = "WebSocket closed before auth.success ($normalizedReason)"
                                    )
                                }
                                cont.resume(result)
                            }
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            if (completed.compareAndSet(false, true)) {
                                val code = response?.code
                                val result = when (code) {
                                    401 -> AuthenticatedWebSocketProbeResult.AuthFailed(
                                        reason = "WebSocket handshake unauthorized (HTTP 401)",
                                        httpCode = 401
                                    )
                                    403 -> AuthenticatedWebSocketProbeResult.AuthFailed(
                                        reason = "WebSocket handshake forbidden (HTTP 403)",
                                        httpCode = 403
                                    )
                                    200 -> AuthenticatedWebSocketProbeResult.UpgradeOrNetworkFailed(
                                        reason = "Endpoint returned HTTP 200 (${response.header("Content-Type") ?: "HTTP"}), not a WebSocket 101 handshake.",
                                        httpCode = 200
                                    )
                                    404 -> AuthenticatedWebSocketProbeResult.UpgradeOrNetworkFailed(
                                        reason = "WebSocket endpoint not found (HTTP 404). Confirm path is /ws.",
                                        httpCode = 404
                                    )
                                    in 500..599 -> AuthenticatedWebSocketProbeResult.UpgradeOrNetworkFailed(
                                        reason = "WebSocket gateway server error (HTTP $code).",
                                        httpCode = code
                                    )
                                    else -> AuthenticatedWebSocketProbeResult.UpgradeOrNetworkFailed(
                                        reason = t.message?.take(140) ?: "WebSocket probe failed",
                                        httpCode = code
                                    )
                                }
                                cont.resume(result)
                            }
                        }
                    }
                )
                cont.invokeOnCancellation {
                    completed.set(true)
                    ws.cancel()
                }
            }
        } ?: AuthenticatedWebSocketProbeResult.UpgradeOrNetworkFailed(
            reason = if (handshake101Confirmed.get()) {
                "Timed out after ${timeoutMs}ms waiting for auth.success after 101 handshake."
            } else {
                "WebSocket probe timed out after ${timeoutMs}ms"
            }
        )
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

        val ticket = when (val ticketResult = authenticator.requestSingleUseTicket()) {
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
                ticketResult.ticket
            }
        }

        val authenticatedWsUrl = authenticator.buildAuthenticatedWsUrl(server.webSocketUrl, ticket)
        val heartbeatSec = serverConfigDataStore.heartbeatIntervalSeconds.first()
        client.connect(authenticatedWsUrl, heartbeatSec) { rawEvent ->
            scope.launch {
                handleRawSocketEvent(rawEvent, heartbeatSec)
            }
        }
    }

    private suspend fun handleRawSocketEvent(event: SocketRawEvent, heartbeatSec: Long) {
        when (event) {
            is SocketRawEvent.Opened -> {
                // Single-use ticket was delivered on /ws?ticket=... upgrade; discard immediately
                // and wait for explicit "auth.success" before displaying ONLINE (AUTHENTICATED).
                activeTicket = null
                authenticator.consumeAndDiscardTicket()
                _connectionState.value = ConnectionState.AUTHENTICATING
                startAuthSuccessWatchdog()
            }

            is SocketRawEvent.TextMessage -> {
                val parsed = serializer.deserialize(event.json)
                if (parsed.isFailure) {
                    Log.w("WebSocketManager", "Dropped malformed WebSocket envelope")
                    return
                }
                when (val typed = parsed.getOrThrow()) {
                    is WsIncomingEvent.AuthSuccess -> {
                        authTimeoutJob?.cancel()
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
                        authTimeoutJob?.cancel()
                        val code = typed.payload.code
                        val errMsg = typed.payload.resolvedMessage
                        _lastError.value = errMsg
                        activeTicket = null
                        authenticator.consumeAndDiscardTicket()
                        client.disconnect(4003, "Auth rejected")
                        heartbeatJob?.cancel()
                        if (code in terminalAuthCodes) {
                            isManuallyStopped.set(true)
                            _connectionState.value = ConnectionState.FAILED
                            tokenRefreshCoordinator.emitDeviceRevoked(errMsg)
                        } else {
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
                authTimeoutJob?.cancel()
                heartbeatJob?.cancel()
            }

            is SocketRawEvent.Closed -> {
                authTimeoutJob?.cancel()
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
                authTimeoutJob?.cancel()
                heartbeatJob?.cancel()
                activeTicket = null
                authenticator.consumeAndDiscardTicket()
                _lastError.value = event.errorMessage
                if (!isManuallyStopped.get()) {
                    when (event.httpCode) {
                        200, 404 -> {
                            // Misconfigured or non-WebSocket endpoint (e.g. HTML 200 SPA fallback or 404)
                            isManuallyStopped.set(true)
                            _connectionState.value = ConnectionState.FAILED
                        }
                        401 -> {
                            tokenRefreshCoordinator.refreshIfNeeded(null)
                            scheduleReconnect()
                        }
                        403 -> {
                            val refreshed = tokenRefreshCoordinator.refreshIfNeeded(null)
                            if (refreshed == null) {
                                isManuallyStopped.set(true)
                                _connectionState.value = ConnectionState.FAILED
                            } else {
                                scheduleReconnect()
                            }
                        }
                        else -> scheduleReconnect()
                    }
                } else if (_connectionState.value != ConnectionState.FAILED) {
                    _connectionState.value = ConnectionState.DISCONNECTED
                }
            }
        }
    }

    private fun startAuthSuccessWatchdog(timeoutMs: Long = 10_000L) {
        authTimeoutJob?.cancel()
        authTimeoutJob = scope.launch {
            delay(timeoutMs)
            if (_connectionState.value == ConnectionState.AUTHENTICATING && !isManuallyStopped.get()) {
                _lastError.value = "Timed out waiting for WebSocket auth.success confirmation."
                client.disconnect(4004, "Auth timeout")
                scheduleReconnect()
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
        authTimeoutJob?.cancel()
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
