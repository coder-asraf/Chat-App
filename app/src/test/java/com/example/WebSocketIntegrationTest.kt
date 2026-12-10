package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.core.config.ServerConfig
import com.example.core.config.ServerConfigDataStore
import com.example.core.security.AuthSessionCredentials
import com.example.core.security.SecureTokenStore
import com.example.core.security.TokenCipher
import com.example.data.remote.AuthHeaderInterceptor
import com.example.data.remote.CipherLinkApiService
import com.example.data.remote.DynamicBaseUrlInterceptor
import com.example.data.remote.DynamicBaseUrlProvider
import com.example.data.remote.SafeApiCaller
import com.example.data.remote.TokenRefreshCoordinator
import com.example.data.websocket.ConnectionState
import com.example.data.websocket.OutgoingEventQueue
import com.example.data.websocket.WebSocketAuthenticator
import com.example.data.websocket.WebSocketClient
import com.example.data.websocket.WebSocketEventRouter
import com.example.data.websocket.WebSocketEventSerializer
import com.example.data.websocket.WebSocketManager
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
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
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

    private lateinit var server: MockWebServer
    private lateinit var moshi: Moshi
    private lateinit var serializer: WebSocketEventSerializer
    private lateinit var router: WebSocketEventRouter
    private lateinit var tokenStore: SecureTokenStore
    private lateinit var serverDataStore: ServerConfigDataStore
    private lateinit var wsManager: WebSocketManager

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val context = ApplicationProvider.getApplicationContext<Context>()
        moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        serializer = WebSocketEventSerializer(moshi)
        router = WebSocketEventRouter()
        tokenStore = SecureTokenStore(context, WsTestCipher(), moshi)
        serverDataStore = ServerConfigDataStore(context, moshi)

        val baseUrlProvider = DynamicBaseUrlProvider().apply {
            setBaseUrl(server.url("/api/v1/").toString())
        }
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(DynamicBaseUrlInterceptor(baseUrlProvider))
            .addInterceptor(AuthHeaderInterceptor(tokenStore))
            .build()
        val api = Retrofit.Builder()
            .baseUrl("https://placeholder.invalid/api/v1/")
            .client(okHttp)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(CipherLinkApiService::class.java)

        val safeApiCaller = SafeApiCaller(moshi)
        val authenticator = WebSocketAuthenticator(api, safeApiCaller, serializer)
        val refreshCoordinator = TokenRefreshCoordinator(tokenStore, baseUrlProvider, moshi)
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
    }

    @After
    fun tearDown() {
        wsManager.disconnect(clearQueue = true)
        server.shutdown()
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
    fun `websocket ticket auth messaging presence call and file events end to end`() = runBlocking {
        val wsUrl = server.url("/api/v1/ws").toString().replace("http://", "ws://")
        val restUrl = server.url("/api/v1/").toString()

        serverDataStore.saveServer(
            ServerConfig("srv-1", "TestGo", restUrl, wsUrl, allowInsecure = true),
            makeActive = true
        )
        tokenStore.saveCredentials(
            AuthSessionCredentials("srv-1", "u-1", "alice", "Alice", "dev-1", "tok-1", "ref-1", System.currentTimeMillis() + 300_000L)
        )

        val receivedByServer = CopyOnWriteArrayList<String>()

        // 1. Ticket response
        server.enqueue(MockResponse().setBody("""{"ticket":"single-use-ticket-1","expires_in":30}"""))
        // 2. WebSocket upgrade
        server.enqueue(
            MockResponse().withWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        receivedByServer.add(text)
                        if (text.contains("\"event\":\"auth\"")) {
                            val ok = serializer.serialize(
                                "auth.success",
                                WsAuthSuccessPayload("u-1", "dev-1", "conn-1"),
                                WsAuthSuccessPayload::class.java
                            )
                            webSocket.send(ok)
                            // Send presence, incoming message, delivered, pong, call.incoming, file.incoming
                            webSocket.send("""{"event":"presence.update","event_id":"ev1","timestamp":"2026-12-10T10:00:00Z","payload":{"user_id":"u-2","status":"online"}}""")
                            webSocket.send("""{"event":"message.receive","event_id":"ev2","timestamp":"2026-12-10T10:00:01Z","payload":{"message_id":"msg-in-1","sender_id":"u-2","sender_device_id":"d-2","recipient_id":"u-1","content_type":"text","ciphertext":"ENC","encryption_version":1,"sent_at":"2026-12-10T10:00:01Z"}}""")
                            webSocket.send("""{"event":"message.delivered","event_id":"ev3","timestamp":"2026-12-10T10:00:02Z","payload":{"message_id":"msg-out-1","recipient_device_id":"d-2","status":"delivered"}}""")
                            webSocket.send("""{"event":"pong","event_id":"ev4","timestamp":"2026-12-10T10:00:02Z","payload":{}}""")
                            webSocket.send("""{"event":"call.incoming","event_id":"ev5","timestamp":"2026-12-10T10:00:03Z","payload":{"call_id":"c-1","caller_id":"u-2","call_type":"video","sdp":"v=0"}}""")
                            webSocket.send("""{"event":"file.incoming","event_id":"ev6","timestamp":"2026-12-10T10:00:04Z","payload":{"transfer_id":"t-1","sender_id":"u-2","file_name":"doc.pdf","mime_type":"application/pdf","file_size":1024,"checksum":"abc"}}""")
                        }
                    }
                }
            )
        )

        val collectedEvents = CopyOnWriteArrayList<WsIncomingEvent>()
        val collectJob = async {
            router.events.collect { collectedEvents.add(it) }
        }

        wsManager.connect(forceReconnect = true)

        // Wait up to 3s for AUTHENTICATED
        var waited = 0
        while (wsManager.connectionState.value != ConnectionState.AUTHENTICATED && waited < 30) {
            delay(100)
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

        assertTrue(receivedByServer.any { it.contains("\"ticket\":\"single-use-ticket-1\"") })
        assertTrue(receivedByServer.any { it.contains("\"event\":\"message.send\"") })
        assertTrue(receivedByServer.any { it.contains("\"event\":\"message.ack\"") })
        assertTrue(receivedByServer.any { it.contains("\"event\":\"call.offer\"") })
        assertTrue(receivedByServer.any { it.contains("\"event\":\"file.offer\"") })

        assertNotNull(collectedEvents.firstOrNull { it is WsIncomingEvent.PresenceUpdate })
        assertNotNull(collectedEvents.firstOrNull { it is WsIncomingEvent.MessageReceive })
        assertNotNull(collectedEvents.firstOrNull { it is WsIncomingEvent.MessageDelivered })
        assertNotNull(collectedEvents.firstOrNull { it is WsIncomingEvent.Pong })
        assertNotNull(collectedEvents.firstOrNull { it is WsIncomingEvent.CallIncoming })
        assertNotNull(collectedEvents.firstOrNull { it is WsIncomingEvent.FileIncoming })
    }

    @Test
    fun `auth error with DEVICE_REVOKED stops reconnect and moves to FAILED`() = runBlocking {
        val wsUrl = server.url("/api/v1/ws").toString().replace("http://", "ws://")
        val restUrl = server.url("/api/v1/").toString()
        serverDataStore.saveServer(ServerConfig("srv-1", "TestGo", restUrl, wsUrl, allowInsecure = true), true)
        tokenStore.saveCredentials(
            AuthSessionCredentials("srv-1", "u-1", "alice", "Alice", "dev-1", "tok-1", "ref-1", System.currentTimeMillis() + 300_000L)
        )

        server.enqueue(MockResponse().setBody("""{"ticket":"ticket-revoked","expires_in":30}"""))
        server.enqueue(
            MockResponse().withWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (text.contains("\"event\":\"auth\"")) {
                            webSocket.send("""{"event":"auth.error","event_id":"err1","timestamp":"2026-12-10T10:00:00Z","payload":{"code":"DEVICE_REVOKED","message":"Device was revoked"}}""")
                            webSocket.close(1000, "Device revoked")
                        }
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }
                }
            )
        )

        wsManager.connect(forceReconnect = true)
        var waited = 0
        while (wsManager.connectionState.value != ConnectionState.FAILED && waited < 30) {
            delay(100)
            waited++
        }
        assertEquals(ConnectionState.FAILED, wsManager.connectionState.value)
        assertEquals("Device was revoked", wsManager.lastError.value)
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
