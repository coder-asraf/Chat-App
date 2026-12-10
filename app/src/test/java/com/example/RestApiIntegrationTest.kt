package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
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
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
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
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `server health info features and rtc config match backend schema`() = runTest {
        server.enqueue(MockResponse().setBody("""{"status":"ok","version":"1.4.0","uptime_seconds":120}"""))
        server.enqueue(MockResponse().setBody("""{"name":"GoPrivate","version":"1.4.0","registration_enabled":true}"""))
        server.enqueue(MockResponse().setBody("""{"registration":true,"messaging":true,"voice_calls":true,"video_calls":true,"file_transfer":true,"webrtc_data_channel":true,"e2ee":true}"""))
        server.enqueue(MockResponse().setBody("""{"ice_servers":[{"urls":["stun:stun.example.com:3478"]},{"urls":["turn:turn.example.com:3478"],"username":"u","credential":"p"}]}"""))

        val health = safeApiCaller.call { api.getHealth() } as NetworkResult.Success
        val info = safeApiCaller.call { api.getServerInfo() } as NetworkResult.Success
        val features = safeApiCaller.call { api.getServerFeatures() } as NetworkResult.Success
        val rtc = safeApiCaller.call { api.getRtcConfig() } as NetworkResult.Success

        assertEquals("ok", health.data.status)
        assertEquals("GoPrivate", info.data.name)
        assertTrue(features.data.e2ee)
        assertEquals(2, rtc.data.iceServers.size)
        assertEquals("/api/v1/health", server.takeRequest().path)
        assertEquals("/api/v1/server/info", server.takeRequest().path)
        assertEquals("/api/v1/server/features", server.takeRequest().path)
        assertEquals("/api/v1/server/rtc-config", server.takeRequest().path)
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
    fun `error envelope maps HTTP codes cleanly without exposing internals`() = runTest {
        server.enqueue(MockResponse().setResponseCode(422).setBody("""{"error":{"code":"VALIDATION_ERROR","message":"Username already taken"}}"""))
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"code":"RATE_LIMITED","message":"Too many login attempts"}}"""))

        val err422 = safeApiCaller.call {
            api.changePassword(ChangePasswordRequest("old", "new"))
        } as NetworkResult.Failure
        val err429 = safeApiCaller.call {
            api.getHealth()
        } as NetworkResult.Failure

        assertEquals(422, err422.error.httpStatus)
        assertEquals("Username already taken", err422.error.userMessage)
        assertEquals(429, err429.error.httpStatus)
    }
}
