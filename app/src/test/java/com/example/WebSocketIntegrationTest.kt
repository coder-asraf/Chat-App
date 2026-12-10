package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.config.ServerConfig
import com.example.core.config.ServerConfigDataStore
import com.example.core.security.AuthSessionCredentials
import com.example.core.security.SecureTokenStore
import com.example.core.security.SignalCompatibleCryptoEngine
import com.example.core.security.TokenCipher
import com.example.data.local.AppDatabase
import com.example.data.remote.AuthHeaderInterceptor
import com.example.data.remote.CipherLinkApiService
import com.example.data.remote.DynamicBaseUrlInterceptor
import com.example.data.remote.DynamicBaseUrlProvider
import com.example.data.remote.NetworkResult
import com.example.data.remote.SafeApiCaller
import com.example.data.remote.TokenRefreshCoordinator
import com.example.data.repository.AuthAndDeviceRepository
import com.example.data.websocket.ConnectionState
import com.example.data.websocket.OutgoingEventQueue
import com.example.data.websocket.WebSocketAuthenticator
import com.example.data.websocket.WebSocketClient
import com.example.data.websocket.WebSocketEventRouter
import com.example.data.websocket.WebSocketEventSerializer
import com.example.data.websocket.WebSocketManager
import com.example.data.websocket.WebSocketProbeResult
import com.example.data.websocket.WsAuthSuccessPayload
import com.example.data.websocket.WsCallOfferPayload
import com.example.data.websocket.WsFileOfferPayload
import com.example.data.websocket.WsIncomingEvent
import com.example.data.websocket.WsMessageAckPayload
import com.example.data.websocket.WsMessageSendPayload
import com.example.data.websocket.WsPresenceSubscribePayload
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.CopyOnWriteArrayList

private class WsTestCipher : TokenCipher {
    override fun encrypt(plaintext: String): String = plaintext
    override fun decrypt(ciphertextPayload: String): String = ciphertextPayload
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WebSocketIntegrationTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var server: MockWebServer
    private lateinit var moshi: Moshi
    private lateinit var serializer: WebSocketEventSerializer
    private lateinit var router: WebSocketEventRouter
    private lateinit var tokenStore: SecureTokenStore
    private lateinit var serverDataStore: ServerConfigDataStore
    private lateinit var api: CipherLinkApiService
    private lateinit var safeApiCaller: SafeApiCaller
    private lateinit var authenticator: WebSocketAuthenticator
    private lateinit var refreshCoordinator: TokenRefreshCoordinator
    private lateinit var wsManager: WebSocketManager
    private lateinit var authRepo: AuthAndDeviceRepository

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        serializer = WebSocketEventSerializer(moshi)
        router = WebSocketEventRouter()
        val cipher = WsTestCipher()
        tokenStore = SecureTokenStore(context, cipher, moshi)
        serverDataStore = ServerConfigDataStore(context, moshi)

        runBlocking {
            tokenStore.clear()
            serverDataStore.savedServers.first().forEach { serverDataStore.deleteServer(it.id) }
        }

        val baseUrlProvider = DynamicBaseUrlProvider().apply {
            setBaseUrl(server.url("/api/v1/").toString())
        }
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(DynamicBaseUrlInterceptor(baseUrlProvider))
            .addInterceptor(AuthHeaderInterceptor(tokenStore))
            .build()
        api = Retrofit.Builder()
            .baseUrl("https://placeholder.invalid/api/v1/")
            .client(okHttp)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(CipherLinkApiService::class.java)

        safeApiCaller = SafeApiCaller(moshi)
        authenticator = WebSocketAuthenticator(api, safeApiCaller, serializer)
        refreshCoordinator = TokenRefreshCoordinator(tokenStore, baseUrlProvider, moshi)
        val wsOkHttp = OkHttpClient.Builder().build()
        wsManager = WebSocketManager(
            context = context,
            client = WebSocketClient(wsOkHttp),
            authenticator = authenticator,
            serializer = serializer,
            router = router,
            outgoingQueue = OutgoingEventQueue(),
            tokenStore = tokenStore,
            tokenRefreshCoordinator = refreshCoordinator,
            serverConfigDataStore = serverDataStore,
            probeOkHttpClient = wsOkHttp
        )
        authRepo = AuthAndDeviceRepository(
            apiService = api,
            safeApiCaller = safeApiCaller,
            tokenStore = tokenStore,
            tokenRefreshCoordinator = refreshCoordinator,
            serverConfigDataStore = serverDataStore,
            cryptoEngine = SignalCompatibleCryptoEngine(context, cipher, moshi),
            webSocketManager = wsManager,
            userDao = db.userDao(),
            deviceDao = db.deviceDao(),
            conversationDao = db.conversationDao(),
            messageDao = db.messageDao(),
            contactDao = db.contactDao(),
            transferDao = db.transferDao(),
            callHistoryDao = db.callHistoryDao(),
            pendingOperationDao = db.pendingOperationDao()
        )
    }

    @After
    fun tearDown() {
        wsManager.disconnect(clearQueue = true)
        db.close()
        server.shutdown()
    }

    @Test
    fun `buildAuthenticatedWsUrl URL-encodes ticket per RFC 3986 and enforces ws path`() {
        val rawTicket = "tk+1/a=b&c d#e~*"
        val url1 = authenticator.buildAuthenticatedWsUrl("wss://chat.asrafmansuri.com.np/wss/v1", rawTicket)
        assertEquals(
            "wss://chat.asrafmansuri.com.np/ws?ticket=tk%2B1%2Fa%3Db%26c%20d%23e~%2A",
            url1
        )

        val url2 = authenticator.buildAuthenticatedWsUrl(
            "wss://chat.asrafmansuri.com.np/api/v1/ws?ticket=stale_ticket",
            rawTicket
        )
        assertEquals(
            "wss://chat.asrafmansuri.com.np/ws?ticket=tk%2B1%2Fa%3Db%26c%20d%23e~%2A",
            url2
        )
    }

    @Test
    fun `serializer validates envelope and handles unknown or malformed events safely`() {
        val unknownJson = """{"event":"future.feature.v9","event_id":"e1","timestamp":"2026-12-10T10:00:00Z","payload":{"x":1}}"""
        val parsedUnknown = serializer.deserialize(unknownJson)
        assertTrue(parsedUnknown.isSuccess)
        assertTrue(parsedUnknown.getOrThrow() is WsIncomingEvent.Unknown)

        val malformedJson = """{"not_an_envelope": true}"""
        val parsedMalformed = serializer.deserialize(malformedJson)
        assertTrue(parsedMalformed.isFailure)

        val authFrame = serializer.serialize(
            "message.send",
            WsMessageSendPayload("m1", "u2", "d1", contentType = "text", ciphertext = "ct"),
            WsMessageSendPayload::class.java
        )
        assertTrue(authFrame.contains("\"event\":\"message.send\""))
        assertTrue(authFrame.contains("\"ciphertext\":\"ct\""))
    }

    @Test
    fun `complete login to ws-ticket to URL-encoded handshake to auth success sequence works`() = runBlocking {
        val restUrl = server.url("/api/v1/").toString()
        val wsUrl = server.url("/ws").toString().replace("http://", "ws://")
        serverDataStore.saveServer(
            ServerConfig("srv-e2e", "AegisRelay Test", restUrl, wsUrl, allowInsecure = true),
            makeActive = true
        )

        val specialTicket = "tk+1/a=b&c d#e"
        lateinit var serverSocket: WebSocket

        // 1. POST /api/v1/auth/login
        server.enqueue(
            MockResponse().setBody(
                """{"access_token":"jwt-e2e","refresh_token":"rt-e2e","token_type":"Bearer","expires_in":900,"device_id":"dev-e2e","user":{"id":"u-e2e","username":"alice","display_name":"Alice","status":"active"}}"""
            )
        )
        // 2. POST /api/v1/devices/register
        server.enqueue(
            MockResponse().setBody(
                """{"id":"dev-e2e","device_name":"Pixel","platform":"android","app_version":"1.0.0","current":true}"""
            )
        )
        // 3. POST /api/v1/auth/ws-ticket
        server.enqueue(
            MockResponse().setBody("""{"ticket":"$specialTicket","expires_in":30}""")
        )
        // 4. GET /ws?ticket=... -> 101 Switching Protocols
        server.enqueue(
            MockResponse().withWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        serverSocket = webSocket
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }
                }
            )
        )

        val loginResult = authRepo.login("alice", "secret123")
        assertTrue("Expected login success, got $loginResult", loginResult is NetworkResult.Success)

        // Wait until WebSocket opens -> must be AUTHENTICATING (not ONLINE) before auth.success
        var waited = 0
        while (wsManager.connectionState.value != ConnectionState.AUTHENTICATING && waited < 40) {
            delay(50)
            waited++
        }
        assertEquals(ConnectionState.AUTHENTICATING, wsManager.connectionState.value)

        val loginReq = server.takeRequest()
        assertEquals("POST", loginReq.method)
        assertEquals("/api/v1/auth/login", loginReq.path)

        val deviceReq = server.takeRequest()
        assertEquals("POST", deviceReq.method)
        assertEquals("/api/v1/devices/register", deviceReq.path)
        assertEquals("Bearer jwt-e2e", deviceReq.getHeader("Authorization"))

        val ticketReq = server.takeRequest()
        assertEquals("POST", ticketReq.method)
        assertEquals("/api/v1/auth/ws-ticket", ticketReq.path)
        assertEquals("Bearer jwt-e2e", ticketReq.getHeader("Authorization"))

        val wsReq = server.takeRequest()
        assertEquals("GET", wsReq.method)
        assertEquals("/ws?ticket=tk%2B1%2Fa%3Db%26c%20d%23e", wsReq.path)
        assertEquals(specialTicket, wsReq.requestUrl?.queryParameter("ticket"))

        // Server sends Go backend auth.success -> client becomes AUTHENTICATED (ONLINE)
        serverSocket.send(
            """{"event":"auth.success","event_id":"ev-auth-1","timestamp":"2026-12-10T12:00:00Z","payload":{"user_id":"u-e2e","device_id":"dev-e2e","connection_id":"conn-e2e"}}"""
        )

        waited = 0
        while (wsManager.connectionState.value != ConnectionState.AUTHENTICATED && waited < 30) {
            delay(50)
            waited++
        }
        assertEquals(ConnectionState.AUTHENTICATED, wsManager.connectionState.value)
    }

    @Test
    fun `websocket ticket query auth waits for auth success then exchanges real events`() = runBlocking {
        // Deliberately save a legacy /wss/v1 URL to verify sanitizeWebSocketUrlString + /ws?ticket=... rewriting
        val legacyWsUrl = server.url("/wss/v1").toString().replace("http://", "ws://")
        val restUrl = server.url("/api/v1/").toString()

        serverDataStore.saveServer(
            ServerConfig("srv-1", "TestGo", restUrl, legacyWsUrl, allowInsecure = true),
            makeActive = true
        )
        tokenStore.saveCredentials(
            AuthSessionCredentials("srv-1", "u-1", "alice", "Alice", "dev-1", "tok-1", "ref-1", System.currentTimeMillis() + 300_000L)
        )

        val receivedByServer = CopyOnWriteArrayList<String>()
        lateinit var serverSocket: WebSocket

        // 1. Ticket response
        server.enqueue(MockResponse().setBody("""{"ticket":"single-use-ticket-1","expires_in":30}"""))
        // 2. WebSocket upgrade at /ws?ticket=single-use-ticket-1
        server.enqueue(
            MockResponse().withWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        serverSocket = webSocket
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        receivedByServer.add(text)
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }
                }
            )
        )

        val collectedEvents = CopyOnWriteArrayList<WsIncomingEvent>()
        val collectJob = async {
            router.events.collect { collectedEvents.add(it) }
        }

        wsManager.connect(forceReconnect = true)

        // Wait until socket opens and enters AUTHENTICATING (before auth.success is sent)
        var waited = 0
        while (wsManager.connectionState.value != ConnectionState.AUTHENTICATING && waited < 30) {
            delay(50)
            waited++
        }
        assertEquals(ConnectionState.AUTHENTICATING, wsManager.connectionState.value)

        // Verify exact HTTP requests: POST /api/v1/auth/ws-ticket, then GET /ws?ticket=single-use-ticket-1
        val ticketReq = server.takeRequest()
        assertEquals("POST", ticketReq.method)
        assertEquals("/api/v1/auth/ws-ticket", ticketReq.path)
        assertEquals("Bearer tok-1", ticketReq.getHeader("Authorization"))

        val wsReq = server.takeRequest()
        assertEquals("GET", wsReq.method)
        assertEquals("/ws?ticket=single-use-ticket-1", wsReq.path)
        assertFalse(wsReq.path!!.contains("/api/v1/ws"))
        assertFalse(wsReq.path!!.contains("/wss/v1"))

        // Server pushes auth.success -> client transitions to AUTHENTICATED (ONLINE)
        val okFrame = serializer.serialize(
            "auth.success",
            WsAuthSuccessPayload("u-1", "dev-1", "conn-1"),
            WsAuthSuccessPayload::class.java
        )
        serverSocket.send(okFrame)
        serverSocket.send("""{"event":"presence.update","event_id":"ev1","timestamp":"2026-12-10T10:00:00Z","payload":{"user_id":"u-2","status":"online"}}""")
        serverSocket.send("""{"event":"message.receive","event_id":"ev2","timestamp":"2026-12-10T10:00:01Z","payload":{"message_id":"msg-in-1","sender_id":"u-2","sender_device_id":"d-2","recipient_id":"u-1","content_type":"text","ciphertext":"ENC","encryption_version":1,"sent_at":"2026-12-10T10:00:01Z"}}""")
        serverSocket.send("""{"event":"message.delivered","event_id":"ev3","timestamp":"2026-12-10T10:00:02Z","payload":{"message_id":"msg-out-1","recipient_device_id":"d-2","status":"delivered"}}""")
        serverSocket.send("""{"event":"pong","event_id":"ev4","timestamp":"2026-12-10T10:00:02Z","payload":{}}""")
        serverSocket.send("""{"event":"call.incoming","event_id":"ev5","timestamp":"2026-12-10T10:00:03Z","payload":{"call_id":"c-1","caller_id":"u-2","call_type":"video","sdp":"v=0"}}""")
        serverSocket.send("""{"event":"file.incoming","event_id":"ev6","timestamp":"2026-12-10T10:00:04Z","payload":{"transfer_id":"t-1","sender_id":"u-2","file_name":"doc.pdf","mime_type":"application/pdf","file_size":1024,"checksum":"abc"}}""")

        waited = 0
        while (wsManager.connectionState.value != ConnectionState.AUTHENTICATED && waited < 30) {
            delay(50)
            waited++
        }
        assertEquals(ConnectionState.AUTHENTICATED, wsManager.connectionState.value)

        // Transmit outbound events across messaging, presence, call, and file domains
        assertTrue(wsManager.sendEvent("presence.subscribe", WsPresenceSubscribePayload(listOf("u-2")), WsPresenceSubscribePayload::class.java))
        assertTrue(wsManager.sendEvent("message.send", WsMessageSendPayload("msg-out-1", "u-2", "dev-1", ciphertext = "CT"), WsMessageSendPayload::class.java))
        assertTrue(wsManager.sendEvent("message.ack", WsMessageAckPayload("msg-in-1", "received"), WsMessageAckPayload::class.java))
        assertTrue(wsManager.sendEvent("call.offer", WsCallOfferPayload("c-2", "u-2", "audio", "v=0"), WsCallOfferPayload::class.java))
        assertTrue(wsManager.sendEvent("file.offer", WsFileOfferPayload("t-2", "u-2", "a.txt", "text/plain", 10L, "ff"), WsFileOfferPayload::class.java))

        delay(350)
        collectJob.cancel()

        assertTrue(receivedByServer.any { it.contains("\"event\":\"presence.subscribe\"") })
        assertTrue(receivedByServer.any { it.contains("\"event\":\"message.send\"") })
        assertTrue(receivedByServer.any { it.contains("\"event\":\"message.ack\"") })
        assertTrue(receivedByServer.any { it.contains("\"event\":\"call.offer\"") })
        assertTrue(receivedByServer.any { it.contains("\"event\":\"file.offer\"") })

        assertNotNull(collectedEvents.firstOrNull { it is WsIncomingEvent.AuthSuccess })
        assertNotNull(collectedEvents.firstOrNull { it is WsIncomingEvent.PresenceUpdate })
        assertNotNull(collectedEvents.firstOrNull { it is WsIncomingEvent.MessageReceive })
        assertNotNull(collectedEvents.firstOrNull { it is WsIncomingEvent.MessageDelivered })
        assertNotNull(collectedEvents.firstOrNull { it is WsIncomingEvent.Pong })
        assertNotNull(collectedEvents.firstOrNull { it is WsIncomingEvent.CallIncoming })
        assertNotNull(collectedEvents.firstOrNull { it is WsIncomingEvent.FileIncoming })
    }

    @Test
    fun `auth error parses both Go payload error field and DEVICE_REVOKED terminal code`() = runBlocking {
        val wsUrl = server.url("/ws").toString().replace("http://", "ws://")
        val restUrl = server.url("/api/v1/").toString()
        serverDataStore.saveServer(ServerConfig("srv-1", "TestGo", restUrl, wsUrl, allowInsecure = true), true)
        tokenStore.saveCredentials(
            AuthSessionCredentials("srv-1", "u-1", "alice", "Alice", "dev-1", "tok-1", "ref-1", System.currentTimeMillis() + 300_000L)
        )

        // 1. Live Go auth.error shape: {"event":"auth.error","event_id":"...","payload":{"error":"invalid or expired websocket ticket"},"timestamp":"..."}
        server.enqueue(MockResponse().setBody("""{"ticket":"ticket-bad","expires_in":30}"""))
        server.enqueue(
            MockResponse().withWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(
                            """{"event":"auth.error","event_id":"bf09f9ad-9e46-4aff-82a6-f6668dc74332","payload":{"error":"invalid or expired websocket ticket"},"timestamp":"2026-12-10T12:12:14Z"}"""
                        )
                        webSocket.close(1000, "Rejected")
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }
                }
            )
        )
        // Token refresh check fails cleanly
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"invalid refresh"}"""))

        wsManager.connect(forceReconnect = true)
        var waited = 0
        while (wsManager.lastError.value != "invalid or expired websocket ticket" && waited < 30) {
            delay(50)
            waited++
        }
        assertEquals("invalid or expired websocket ticket", wsManager.lastError.value)
        wsManager.disconnect(clearQueue = true)

        // Re-save valid credentials since the 401 refresh above cleared tokenStore as expected
        tokenStore.saveCredentials(
            AuthSessionCredentials("srv-1", "u-1", "alice", "Alice", "dev-1", "tok-2", "ref-2", System.currentTimeMillis() + 300_000L)
        )

        // 2. Terminal DEVICE_REVOKED code stops reconnect immediately and moves to FAILED
        server.enqueue(MockResponse().setBody("""{"ticket":"ticket-revoked","expires_in":30}"""))
        server.enqueue(
            MockResponse().withWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send("""{"event":"auth.error","event_id":"err1","timestamp":"2026-12-10T10:00:00Z","payload":{"code":"DEVICE_REVOKED","message":"Device was revoked"}}""")
                        webSocket.close(1000, "Device revoked")
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }
                }
            )
        )

        wsManager.connect(forceReconnect = true)
        waited = 0
        while (wsManager.connectionState.value != ConnectionState.FAILED && waited < 30) {
            delay(100)
            waited++
        }
        assertEquals(ConnectionState.FAILED, wsManager.connectionState.value)
        assertEquals("Device was revoked", wsManager.lastError.value)
    }

    @Test
    fun `websocket availability probe handles 200 HTML, 401, 403, 404, 500, and 101 explicitly`() = runBlocking {
        val wsUrl = server.url("/ws").toString().replace("http://", "ws://")

        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "text/html").setBody("<html>SPA</html>"))
        val res200 = wsManager.testWebSocketAvailability(wsUrl)
        assertTrue(res200 is WebSocketProbeResult.Failed)
        assertEquals(200, (res200 as WebSocketProbeResult.Failed).httpCode)
        assertTrue(res200.reason.contains("HTTP 200"))

        server.enqueue(MockResponse().setResponseCode(401).setBody("missing websocket ticket"))
        val res401 = wsManager.testWebSocketAvailability(wsUrl)
        assertTrue(res401 is WebSocketProbeResult.AuthRequired)
        assertEquals(401, (res401 as WebSocketProbeResult.AuthRequired).httpCode)

        server.enqueue(MockResponse().setResponseCode(403).setBody("forbidden"))
        val res403 = wsManager.testWebSocketAvailability(wsUrl)
        assertTrue(res403 is WebSocketProbeResult.AuthRequired)
        assertEquals(403, (res403 as WebSocketProbeResult.AuthRequired).httpCode)

        server.enqueue(MockResponse().setResponseCode(404).setBody("not found"))
        val res404 = wsManager.testWebSocketAvailability(wsUrl)
        assertTrue(res404 is WebSocketProbeResult.Failed)
        assertEquals(404, (res404 as WebSocketProbeResult.Failed).httpCode)

        server.enqueue(MockResponse().setResponseCode(500).setBody("gateway crash"))
        val res500 = wsManager.testWebSocketAvailability(wsUrl)
        assertTrue(res500 is WebSocketProbeResult.Failed)
        assertEquals(500, (res500 as WebSocketProbeResult.Failed).httpCode)

        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }
        }))
        val res101 = wsManager.testWebSocketAvailability(wsUrl)
        assertTrue(res101 is WebSocketProbeResult.HandshakeSucceeded)
    }

    @Test
    fun `live websocket handshake handles HTTP 200 HTML, 401, 403, 404, and 500 explicitly`() = runBlocking {
        val wsUrl = server.url("/ws").toString().replace("http://", "ws://")
        val restUrl = server.url("/api/v1/").toString()
        serverDataStore.saveServer(ServerConfig("srv-hf", "HandshakeTest", restUrl, wsUrl, allowInsecure = true), true)
        tokenStore.saveCredentials(
            AuthSessionCredentials("srv-hf", "u-1", "alice", "Alice", "dev-1", "tok-1", "ref-1", System.currentTimeMillis() + 300_000L)
        )

        // 1. Unexpected HTTP 200 HTML -> MUST stop reconnecting and enter FAILED
        server.enqueue(MockResponse().setBody("""{"ticket":"t-200","expires_in":30}"""))
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "text/html").setBody("<!doctype html>"))
        wsManager.connect(forceReconnect = true)
        var waited = 0
        while (wsManager.connectionState.value != ConnectionState.FAILED && waited < 30) {
            delay(50)
            waited++
        }
        assertEquals(ConnectionState.FAILED, wsManager.connectionState.value)
        assertTrue(wsManager.lastError.value?.contains("HTTP 200") == true)
        wsManager.disconnect(clearQueue = true)

        // 2. HTTP 404 -> MUST stop reconnecting and enter FAILED
        server.enqueue(MockResponse().setBody("""{"ticket":"t-404","expires_in":30}"""))
        server.enqueue(MockResponse().setResponseCode(404).setBody("not found"))
        wsManager.connect(forceReconnect = true)
        waited = 0
        while (wsManager.connectionState.value != ConnectionState.FAILED && waited < 30) {
            delay(50)
            waited++
        }
        assertEquals(ConnectionState.FAILED, wsManager.connectionState.value)
        assertTrue(wsManager.lastError.value?.contains("404") == true)
        wsManager.disconnect(clearQueue = true)

        // 3. HTTP 403 -> refresh check fails -> enters FAILED
        server.enqueue(MockResponse().setBody("""{"ticket":"t-403","expires_in":30}"""))
        server.enqueue(MockResponse().setResponseCode(403).setBody("forbidden"))
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":"forbidden"}"""))
        wsManager.connect(forceReconnect = true)
        waited = 0
        while (wsManager.connectionState.value != ConnectionState.FAILED && waited < 30) {
            delay(50)
            waited++
        }
        assertEquals(ConnectionState.FAILED, wsManager.connectionState.value)
        assertTrue(wsManager.lastError.value?.contains("403") == true)
        wsManager.disconnect(clearQueue = true)

        // Re-save valid credentials since 403 refresh cleared them
        tokenStore.saveCredentials(
            AuthSessionCredentials("srv-hf", "u-1", "alice", "Alice", "dev-1", "tok-2", "ref-2", System.currentTimeMillis() + 300_000L)
        )

        // 4. HTTP 401 -> refreshes token cleanly & schedules RECONNECTING with explicit 401 error
        server.enqueue(MockResponse().setBody("""{"ticket":"t-401","expires_in":30}"""))
        server.enqueue(MockResponse().setResponseCode(401).setBody("unauthorized"))
        server.enqueue(
            MockResponse().setBody(
                """{"access_token":"tok-refreshed","refresh_token":"ref-refreshed","token_type":"Bearer","expires_in":900,"user":{"id":"u-1","username":"alice","display_name":"Alice","status":"active"}}"""
            )
        )
        wsManager.connect(forceReconnect = true)
        waited = 0
        while (wsManager.connectionState.value != ConnectionState.RECONNECTING && waited < 30) {
            delay(50)
            waited++
        }
        assertEquals(ConnectionState.RECONNECTING, wsManager.connectionState.value)
        assertTrue(wsManager.lastError.value?.contains("401") == true)
        wsManager.disconnect(clearQueue = true)

        // 5. HTTP 500 -> schedules RECONNECTING with explicit HTTP 500 error
        server.enqueue(MockResponse().setBody("""{"ticket":"t-500","expires_in":30}"""))
        server.enqueue(MockResponse().setResponseCode(500).setBody("internal error"))
        wsManager.connect(forceReconnect = true)
        waited = 0
        while (wsManager.connectionState.value != ConnectionState.RECONNECTING && waited < 30) {
            delay(50)
            waited++
        }
        assertEquals(ConnectionState.RECONNECTING, wsManager.connectionState.value)
        assertTrue(wsManager.lastError.value?.contains("500") == true)
    }

    @Test
    fun `reconnection fetches a fresh single-use ticket for every new connection`() = runBlocking {
        val wsUrl = server.url("/ws").toString().replace("http://", "ws://")
        val restUrl = server.url("/api/v1/").toString()
        serverDataStore.saveServer(ServerConfig("srv-re", "ReconnectNode", restUrl, wsUrl, allowInsecure = true), true)
        tokenStore.saveCredentials(
            AuthSessionCredentials("srv-re", "u-1", "alice", "Alice", "dev-1", "tok-re", "ref-re", System.currentTimeMillis() + 300_000L)
        )

        lateinit var firstSocket: WebSocket
        lateinit var secondSocket: WebSocket

        // Connection 1: ticket-fresh-1 -> /ws?ticket=ticket-fresh-1 -> auth.success -> unexpected close
        server.enqueue(MockResponse().setBody("""{"ticket":"ticket-fresh-1","expires_in":30}"""))
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    firstSocket = webSocket
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, reason)
                }
            })
        )

        // Connection 2 (triggered automatically on drop): ticket-fresh-2 -> /ws?ticket=ticket-fresh-2 -> auth.success
        server.enqueue(MockResponse().setBody("""{"ticket":"ticket-fresh-2","expires_in":30}"""))
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    secondSocket = webSocket
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, reason)
                }
            })
        )

        wsManager.connect(forceReconnect = true)

        var waited = 0
        while (wsManager.connectionState.value != ConnectionState.AUTHENTICATING && waited < 40) {
            delay(50)
            waited++
        }
        assertEquals(ConnectionState.AUTHENTICATING, wsManager.connectionState.value)

        val ticketReq1 = server.takeRequest()
        assertEquals("POST", ticketReq1.method)
        assertEquals("/api/v1/auth/ws-ticket", ticketReq1.path)

        val wsReq1 = server.takeRequest()
        assertEquals("/ws?ticket=ticket-fresh-1", wsReq1.path)

        firstSocket.send(
            """{"event":"auth.success","event_id":"ev-re-1","timestamp":"2026-12-10T10:00:00Z","payload":{"user_id":"u-1","device_id":"dev-1","connection_id":"conn-1"}}"""
        )

        waited = 0
        while (wsManager.connectionState.value != ConnectionState.AUTHENTICATED && waited < 30) {
            delay(50)
            waited++
        }
        assertEquals(ConnectionState.AUTHENTICATED, wsManager.connectionState.value)

        // Simulate unexpected server drop -> triggers backoff reconnect + fresh ticket fetch
        firstSocket.close(1012, "Server restart")

        waited = 0
        while (wsManager.connectionState.value != ConnectionState.AUTHENTICATING && waited < 140) {
            delay(50)
            waited++
        }
        assertEquals(ConnectionState.AUTHENTICATING, wsManager.connectionState.value)

        val ticketReq2 = server.takeRequest()
        assertEquals("POST", ticketReq2.method)
        assertEquals("/api/v1/auth/ws-ticket", ticketReq2.path)

        val wsReq2 = server.takeRequest()
        assertEquals("/ws?ticket=ticket-fresh-2", wsReq2.path)
        assertFalse(wsReq2.path!!.contains("ticket-fresh-1"))

        secondSocket.send(
            """{"event":"auth.success","event_id":"ev-re-2","timestamp":"2026-12-10T10:00:05Z","payload":{"user_id":"u-1","device_id":"dev-1","connection_id":"conn-2"}}"""
        )

        waited = 0
        while (wsManager.connectionState.value != ConnectionState.AUTHENTICATED && waited < 30) {
            delay(50)
            waited++
        }
        assertEquals(ConnectionState.AUTHENTICATED, wsManager.connectionState.value)
    }

    @Test
    fun `exponential backoff delay stays bounded with jitter`() {
        val d1 = WebSocketManager.computeBackoffDelayMs(1)
        val d5 = WebSocketManager.computeBackoffDelayMs(5)
        val d10 = WebSocketManager.computeBackoffDelayMs(10)
        assertTrue(d1 in 2000L..3500L)
        assertTrue(d5 in 32000L..34000L)
        assertTrue(d10 <= 60_000L)
    }
}
