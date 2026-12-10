package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.core.config.ServerConfigDataStore
import com.example.core.security.AuthSessionCredentials
import com.example.core.security.SecureTokenStore
import com.example.core.security.TokenCipher
import com.example.data.remote.AuthHeaderInterceptor
import com.example.data.remote.ChangePasswordRequest
import com.example.data.remote.CipherLinkApiService
import com.example.data.remote.CreateTransferRequest
import com.example.data.remote.DeviceInfoDto
import com.example.data.remote.DynamicBaseUrlInterceptor
import com.example.data.remote.DynamicBaseUrlProvider
import com.example.data.remote.LoginRequest
import com.example.data.remote.NetworkResult
import com.example.data.remote.RegisterDeviceRequest
import com.example.data.remote.RegisterRequest
import com.example.data.remote.SafeApiCaller
import com.example.data.remote.SendContactRequest
import com.example.data.remote.SynchronizedTokenAuthenticator
import com.example.data.remote.TokenRefreshCoordinator
import com.example.data.repository.ServerRepository
import com.example.data.websocket.OutgoingEventQueue
import com.example.data.websocket.WebSocketAuthenticator
import com.example.data.websocket.WebSocketClient
import com.example.data.websocket.WebSocketEventRouter
import com.example.data.websocket.WebSocketEventSerializer
import com.example.data.websocket.WebSocketManager
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

private class InMemoryTestCipher : TokenCipher {
    override fun encrypt(plaintext: String): String = plaintext
    override fun decrypt(ciphertextPayload: String): String = ciphertextPayload
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RestApiIntegrationTest {

    private lateinit var server: MockWebServer
    private lateinit var moshi: Moshi
    private lateinit var tokenStore: SecureTokenStore
    private lateinit var baseUrlProvider: DynamicBaseUrlProvider
    private lateinit var api: CipherLinkApiService
    private lateinit var safeApiCaller: SafeApiCaller
    private lateinit var serverRepository: ServerRepository
    private lateinit var wsManager: WebSocketManager

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val context = ApplicationProvider.getApplicationContext<Context>()
        moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        tokenStore = SecureTokenStore(context, InMemoryTestCipher(), moshi)
        baseUrlProvider = DynamicBaseUrlProvider().apply {
            setBaseUrl(server.url("/api/v1/").toString())
        }
        val refreshCoordinator = TokenRefreshCoordinator(tokenStore, baseUrlProvider, moshi)
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(DynamicBaseUrlInterceptor(baseUrlProvider))
            .addInterceptor(AuthHeaderInterceptor(tokenStore))
            .authenticator(SynchronizedTokenAuthenticator(refreshCoordinator))
            .build()
        api = Retrofit.Builder()
            .baseUrl("https://placeholder.invalid/api/v1/")
            .client(okHttp)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(CipherLinkApiService::class.java)
        safeApiCaller = SafeApiCaller(moshi)
        runBlocking { tokenStore.clear() }

        val serverDataStore = ServerConfigDataStore(context, moshi)
        val serializer = WebSocketEventSerializer(moshi)
        val wsOkHttp = OkHttpClient.Builder().build()
        wsManager = WebSocketManager(
            context = context,
            client = WebSocketClient(wsOkHttp),
            authenticator = WebSocketAuthenticator(api, safeApiCaller, serializer),
            serializer = serializer,
            router = WebSocketEventRouter(),
            outgoingQueue = OutgoingEventQueue(),
            tokenStore = tokenStore,
            tokenRefreshCoordinator = refreshCoordinator,
            serverConfigDataStore = serverDataStore,
            probeOkHttpClient = wsOkHttp
        )
        serverRepository = ServerRepository(serverDataStore, baseUrlProvider, safeApiCaller, wsManager, moshi)
    }

    @After
    fun tearDown() {
        wsManager.disconnect(clearQueue = true)
        server.shutdown()
    }

    @Test
    fun `server health info features and rtc config match backend schema`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"database":{"connected":true,"migrations":1},"status":"healthy","timestamp":"2026-12-10T10:00:00Z","websocket":{"active_connections":1,"status":"ready"}}"""
            )
        )
        server.enqueue(
            MockResponse().setBody(
                """{"api_version":"v1","maintenance_mode":false,"registration_enabled":true,"server_name":"AegisRelay Private Node","setup_required":false}"""
            )
        )
        server.enqueue(
            MockResponse().setBody(
                """{"max_transfer_size":104857600,"registration_enabled":true,"webrtc_file_transfer":true,"websocket_gateway":true}"""
            )
        )
        server.enqueue(
            MockResponse().setBody(
                """{"ice_servers":[{"urls":["stun:stun.l.google.com:19302"]},{"urls":["turn:turn.example.com:3478"],"username":"u","credential":"p"}],"note":"WebRTC DataChannel P2P transfers do not store file bytes on the server."}"""
            )
        )

        val health = safeApiCaller.call { api.getHealth() } as NetworkResult.Success
        val info = safeApiCaller.call { api.getServerInfo() } as NetworkResult.Success
        val features = safeApiCaller.call { api.getServerFeatures() } as NetworkResult.Success
        val rtc = safeApiCaller.call { api.getRtcConfig() } as NetworkResult.Success

        assertEquals("healthy", health.data.status)
        assertTrue(health.data.database?.connected == true)
        assertEquals("ready", health.data.websocket?.status)

        assertEquals("AegisRelay Private Node", info.data.serverName)
        assertEquals("v1", info.data.apiVersion)
        assertTrue(info.data.registrationEnabled)
        assertFalse(info.data.maintenanceMode)
        assertFalse(info.data.setupRequired)

        assertEquals(104857600L, features.data.maxTransferSize)
        assertTrue(features.data.registrationEnabled)
        assertTrue(features.data.webrtcFileTransfer)
        assertTrue(features.data.websocketGateway)

        assertEquals(2, rtc.data.iceServers.size)
        assertTrue(rtc.data.note?.contains("WebRTC DataChannel") == true)

        assertEquals("/api/v1/health", server.takeRequest().path)
        assertEquals("/api/v1/server/info", server.takeRequest().path)
        assertEquals("/api/v1/server/features", server.takeRequest().path)
        assertEquals("/api/v1/server/rtc-config", server.takeRequest().path)
    }

    @Test
    fun `server discovery fails on HTTP 200 for websocket and handles 401 and 101 cleanly`() = runBlocking {
        val restUrl = server.url("/api/v1").toString()
        val wsUrl = server.url("/ws").toString().replace("http://", "ws://")

        // Case 1: Backend returns HTTP 200 HTML instead of 101 Switching Protocols -> MUST FAIL
        server.enqueue(MockResponse().setBody("""{"database":{"connected":true,"migrations":1},"status":"healthy","websocket":{"active_connections":0,"status":"ready"}}"""))
        server.enqueue(MockResponse().setBody("""{"api_version":"v1","maintenance_mode":false,"registration_enabled":true,"server_name":"AegisRelay Private Node","setup_required":false}"""))
        server.enqueue(MockResponse().setBody("""{"max_transfer_size":104857600,"registration_enabled":true,"webrtc_file_transfer":true,"websocket_gateway":true}"""))
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "text/html").setBody("<!doctype html><html></html>"))
        server.enqueue(MockResponse().setBody("""{"ice_servers":[{"urls":["stun:stun.l.google.com:19302"]}]}"""))

        val http200Report = serverRepository.testConnection(
            existingId = null,
            name = "",
            restUrlInput = restUrl,
            wsUrlInput = wsUrl,
            description = "",
            allowInsecure = true
        )
        assertFalse("Expected HTTP 200 report to fail, warning=${http200Report.warningMessage}, error=${http200Report.errorMessage}", http200Report.overallSuccess)
        val wsStep200 = http200Report.steps.first { it.label == "WebSocket Endpoint" }
        assertFalse("Expected WS step to fail, detail=${wsStep200.detail}", wsStep200.passed)
        assertTrue("Expected HTTP 200 in detail, got: ${wsStep200.detail}", wsStep200.detail.contains("HTTP 200"))

        repeat(5) { server.takeRequest() }

        // Case 2: Ticket-gated /ws returns HTTP 401 when no ticket passed + gateway ready -> succeeds with honest detail
        server.enqueue(MockResponse().setBody("""{"database":{"connected":true,"migrations":1},"status":"healthy","websocket":{"active_connections":1,"status":"ready"}}"""))
        server.enqueue(MockResponse().setBody("""{"api_version":"v1","maintenance_mode":false,"registration_enabled":true,"server_name":"AegisRelay Private Node","setup_required":false}"""))
        server.enqueue(MockResponse().setBody("""{"max_transfer_size":104857600,"registration_enabled":true,"webrtc_file_transfer":true,"websocket_gateway":true}"""))
        server.enqueue(MockResponse().setResponseCode(401).setBody("missing websocket ticket"))
        server.enqueue(MockResponse().setBody("""{"ice_servers":[{"urls":["stun:stun.l.google.com:19302"]}]}"""))

        val auth401Report = serverRepository.testConnection(
            existingId = null,
            name = "",
            restUrlInput = restUrl,
            wsUrlInput = server.url("/wss/v1").toString().replace("http://", "ws://"),
            description = "",
            allowInsecure = true
        )
        assertTrue(auth401Report.overallSuccess)
        assertEquals("AegisRelay Private Node", auth401Report.candidateConfig?.name)
        assertEquals(wsUrl, auth401Report.candidateConfig?.webSocketUrl)
        val wsStep401 = auth401Report.steps.first { it.label == "WebSocket Endpoint" }
        assertTrue(wsStep401.passed)
        assertTrue(wsStep401.detail.contains("HTTP 401"))

        // Verify the probe actually requested /ws (rewritten from /wss/v1)
        val probedPaths = (1..5).map { server.takeRequest().path }
        assertTrue(probedPaths.contains("/ws"))

        // Case 3: Real HTTP 101 WebSocket upgrade succeeds
        server.enqueue(MockResponse().setBody("""{"database":{"connected":true,"migrations":1},"status":"healthy","websocket":{"active_connections":1,"status":"ready"}}"""))
        server.enqueue(MockResponse().setBody("""{"api_version":"v1","maintenance_mode":false,"registration_enabled":true,"server_name":"AegisRelay Private Node","setup_required":false}"""))
        server.enqueue(MockResponse().setBody("""{"max_transfer_size":104857600,"registration_enabled":true,"webrtc_file_transfer":true,"websocket_gateway":true}"""))
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.close(1000, "ok")
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }
        }))
        server.enqueue(MockResponse().setBody("""{"ice_servers":[{"urls":["stun:stun.l.google.com:19302"]}]}"""))

        val ws101Report = serverRepository.testConnection(
            existingId = null,
            name = "Custom Name",
            restUrlInput = restUrl,
            wsUrlInput = wsUrl,
            description = "",
            allowInsecure = true
        )
        assertTrue(ws101Report.overallSuccess)
        val wsStep101 = ws101Report.steps.first { it.label == "WebSocket Endpoint" }
        assertTrue(wsStep101.passed)
        assertTrue(wsStep101.detail.contains("101"))
    }

    @Test
    fun `login registration token refresh and logout endpoints work with rotation`() = runTest {
        val authJson = """
            {
              "access_token":"access-1",
              "refresh_token":"refresh-1",
              "token_type":"Bearer",
              "expires_in":900,
              "user":{"id":"u-1","username":"alice","display_name":"Alice","status":"active"}
            }
        """.trimIndent()
        server.enqueue(MockResponse().setBody(authJson))
        server.enqueue(MockResponse().setBody(authJson))

        val loginRes = safeApiCaller.call {
            api.login(LoginRequest("alice", "pw1234", DeviceInfoDto("Pixel", "android", "1.0.0")))
        } as NetworkResult.Success
        assertEquals("access-1", loginRes.data.accessToken)

        val regRes = safeApiCaller.call {
            api.register(RegisterRequest("alice", "pw1234", "Alice", DeviceInfoDto("Pixel", "android", "1.0.0")))
        } as NetworkResult.Success
        assertEquals("u-1", regRes.data.user.id)

        // Save expired-ish token, trigger 401 on GET /users/me -> auto refresh -> retry GET /users/me
        tokenStore.saveCredentials(
            AuthSessionCredentials("srv1", "u-1", "alice", "Alice", "dev-1", "access-1", "refresh-1", System.currentTimeMillis() + 60_000L)
        )
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":"TOKEN_EXPIRED","message":"Expired"}}"""))
        server.enqueue(MockResponse().setBody("""{"access_token":"access-2","refresh_token":"refresh-2","token_type":"Bearer","expires_in":900,"user":{"id":"u-1","username":"alice","display_name":"Alice","status":"active"}}"""))
        server.enqueue(MockResponse().setBody("""{"id":"u-1","username":"alice","display_name":"Alice Updated","status":"active"}"""))
        server.enqueue(MockResponse().setBody("""{"status":"ok"}"""))

        val meRes = safeApiCaller.call { api.getMe() } as NetworkResult.Success
        assertEquals("Alice Updated", meRes.data.displayName)
        assertEquals("access-2", tokenStore.getCredentials()?.accessToken)
        assertEquals("refresh-2", tokenStore.getCredentials()?.refreshToken)

        val logoutRes = safeApiCaller.call { api.logout() }
        assertTrue(logoutRes is NetworkResult.Success)
    }

    @Test
    fun `device registration revocation contact requests and transfers succeed`() = runTest {
        tokenStore.saveCredentials(
            AuthSessionCredentials("srv1", "u-1", "alice", "Alice", "dev-1", "access-2", "refresh-2", System.currentTimeMillis() + 60_000L)
        )
        server.enqueue(MockResponse().setBody("""{"id":"dev-1","device_name":"Pixel","platform":"android","app_version":"1.0.0","current":true}"""))
        server.enqueue(MockResponse().setBody("""{"status":"ok"}"""))
        server.enqueue(MockResponse().setBody("""{"id":"req-1","sender_id":"u-1","recipient_id":"u-2","username":"bob","display_name":"Bob","direction":"outgoing","status":"pending"}"""))
        server.enqueue(MockResponse().setBody("""{"status":"accepted"}"""))
        server.enqueue(MockResponse().setBody("""{"id":"tr-1","recipient_id":"u-2","file_name":"photo.jpg","mime_type":"image/jpeg","file_size":2048,"checksum":"abc123","status":"offered"}"""))
        server.enqueue(MockResponse().setBody("""{"id":"tr-1","recipient_id":"u-2","file_name":"photo.jpg","mime_type":"image/jpeg","file_size":2048,"checksum":"abc123","status":"accepted"}"""))

        val dev = safeApiCaller.call {
            api.registerDevice(RegisterDeviceRequest("dev-1", "Pixel", "android", "1.0.0", "PUBKEY"))
        } as NetworkResult.Success
        assertEquals("dev-1", dev.data.id)

        assertTrue(safeApiCaller.call { api.revokeDevice("dev-1") } is NetworkResult.Success)

        val req = safeApiCaller.call { api.sendContactRequest(SendContactRequest(username = "bob")) } as NetworkResult.Success
        assertEquals("req-1", req.data.id)

        assertTrue(safeApiCaller.call { api.acceptContactRequest("req-1") } is NetworkResult.Success)

        val transfer = safeApiCaller.call {
            api.createTransfer(CreateTransferRequest("u-2", "photo.jpg", "image/jpeg", 2048L, "abc123"))
        } as NetworkResult.Success
        assertEquals("tr-1", transfer.data.id)

        val accepted = safeApiCaller.call { api.acceptTransfer("tr-1") } as NetworkResult.Success
        assertEquals("accepted", accepted.data.status)
    }

    @Test
    fun `error envelope maps nested and flat Go backend errors cleanly`() = runTest {
        server.enqueue(MockResponse().setResponseCode(422).setBody("""{"error":{"code":"VALIDATION_ERROR","message":"Username already taken"}}"""))
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"missing bearer token"}"""))
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"code":"RATE_LIMITED","message":"Too many login attempts"}}"""))

        val err422 = safeApiCaller.call {
            api.changePassword(ChangePasswordRequest("old", "new"))
        } as NetworkResult.Failure
        val err401 = safeApiCaller.call {
            api.requestWsTicket()
        } as NetworkResult.Failure
        val err429 = safeApiCaller.call {
            api.getHealth()
        } as NetworkResult.Failure

        assertEquals("err422=${err422.error.code}:${err422.error.userMessage}", 422, err422.error.httpStatus)
        assertEquals("Username already taken", err422.error.userMessage)
        assertEquals("err401=${err401.error.code}:${err401.error.userMessage}", 401, err401.error.httpStatus)
        assertEquals("missing bearer token", err401.error.userMessage)
        assertEquals("err429=${err429.error.code}:${err429.error.userMessage}", 429, err429.error.httpStatus)
    }
}
