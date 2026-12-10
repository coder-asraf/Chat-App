package com.example.data.remote

import com.example.core.security.AuthSessionCredentials
import com.example.core.security.SecureTokenStore
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonEncodingException
import com.squareup.moshi.Moshi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Authenticator
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.Route
import retrofit2.Response as RetrofitResponse
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

sealed class SessionEvent {
    data class Expired(val reason: String) : SessionEvent()
    data class DeviceRevoked(val reason: String) : SessionEvent()
}

@Singleton
class DynamicBaseUrlProvider @Inject constructor() {
    private val currentBaseUrl = AtomicReference("https://placeholder.invalid/api/v1/")

    fun setBaseUrl(url: String) {
        currentBaseUrl.set(url)
    }

    fun getBaseUrl(): String = currentBaseUrl.get()
}

@Singleton
class DynamicBaseUrlInterceptor @Inject constructor(
    private val baseUrlProvider: DynamicBaseUrlProvider
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        // Allow explicit override header for connection-testing a candidate server URL
        val overrideUrl = original.header("X-Target-Base-Url")
        val targetBase = (overrideUrl ?: baseUrlProvider.getBaseUrl()).toHttpUrlOrNull()
        if (targetBase == null || original.url.host != "placeholder.invalid") {
            val cleaned = if (overrideUrl != null) {
                original.newBuilder().removeHeader("X-Target-Base-Url").build()
            } else {
                original
            }
            return chain.proceed(cleaned)
        }

        val originalSegments = original.url.encodedPathSegments.filter { it.isNotEmpty() }
        val relativeSegments = if (originalSegments.size >= 2 &&
            originalSegments[0] == "api" &&
            originalSegments[1] == "v1"
        ) {
            originalSegments.drop(2)
        } else {
            originalSegments
        }
        val baseSegments = targetBase.encodedPathSegments.filter { it.isNotEmpty() }
        val combinedPath = "/" + (baseSegments + relativeSegments).joinToString("/")

        val newUrl = original.url.newBuilder()
            .scheme(targetBase.scheme)
            .host(targetBase.host)
            .port(targetBase.port)
            .encodedPath(combinedPath)
            .build()

        val newRequest = original.newBuilder()
            .url(newUrl)
            .removeHeader("X-Target-Base-Url")
            .build()
        return chain.proceed(newRequest)
    }
}

@Singleton
class AuthHeaderInterceptor @Inject constructor(
    private val tokenStore: SecureTokenStore
) : Interceptor {

    private val publicPaths = setOf(
        "/api/v1/health",
        "/api/v1/server/info",
        "/api/v1/server/features",
        "/api/v1/server/rtc-config",
        "/api/v1/auth/login",
        "/api/v1/auth/register",
        "/api/v1/auth/refresh"
    )

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val path = original.url.encodedPath
        if (publicPaths.any { path.endsWith(it) } || original.header("Authorization") != null) {
            return chain.proceed(original)
        }
        val creds = runBlocking { tokenStore.getCredentials() }
        if (creds == null || creds.accessToken.isBlank()) {
            return chain.proceed(original)
        }
        val authed = original.newBuilder()
            .header("Authorization", "Bearer ${creds.accessToken}")
            .build()
        return chain.proceed(authed)
    }
}

@Singleton
class TokenRefreshCoordinator @Inject constructor(
    private val tokenStore: SecureTokenStore,
    private val baseUrlProvider: DynamicBaseUrlProvider,
    private val moshi: Moshi
) {
    private val refreshMutex = Mutex()
    private val _sessionEvents = MutableSharedFlow<SessionEvent>(extraBufferCapacity = 8)
    val sessionEvents: SharedFlow<SessionEvent> = _sessionEvents.asSharedFlow()

    // Dedicated lightweight OkHttpClient without Authenticator to prevent refresh recursion
    private val refreshClient = OkHttpClient.Builder().build()

    suspend fun refreshIfNeeded(failedAccessToken: String?): AuthSessionCredentials? {
        return refreshMutex.withLock {
            val current = tokenStore.getCredentials() ?: return@withLock null
            // Another coroutine already refreshed the token while we waited for the mutex
            if (failedAccessToken != null &&
                current.accessToken != failedAccessToken &&
                !current.isAccessTokenExpired()
            ) {
                return@withLock current
            }

            val refreshUrl = baseUrlProvider.getBaseUrl().trimEnd('/') + "/auth/refresh"
            val bodyJson = moshi.adapter(RefreshTokenRequest::class.java)
                .toJson(RefreshTokenRequest(current.refreshToken))
            val req = Request.Builder()
                .url(refreshUrl)
                .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            try {
                refreshClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        if (resp.code == 401 || resp.code == 403) {
                            tokenStore.clear()
                            _sessionEvents.tryEmit(
                                SessionEvent.Expired("Session expired. Please log in again.")
                            )
                        }
                        return@withLock null
                    }
                    val respBody = resp.body?.string() ?: return@withLock null
                    val parsed = moshi.adapter(AuthResponse::class.java).fromJson(respBody)
                        ?: return@withLock null
                    val updated = current.copy(
                        accessToken = parsed.accessToken,
                        refreshToken = parsed.refreshToken,
                        expiresAtEpochMs = System.currentTimeMillis() + (parsed.expiresIn * 1000L),
                        deviceId = parsed.deviceId ?: current.deviceId
                    )
                    tokenStore.saveCredentials(updated)
                    updated
                }
            } catch (_: Exception) {
                null
            }
        }
    }

    fun emitDeviceRevoked(reason: String) {
        _sessionEvents.tryEmit(SessionEvent.DeviceRevoked(reason))
    }
}

@Singleton
class SynchronizedTokenAuthenticator @Inject constructor(
    private val refreshCoordinator: TokenRefreshCoordinator
) : Authenticator {

    override fun authenticate(route: Route?, response: Response): Request? {
        val path = response.request.url.encodedPath
        if (path.endsWith("/auth/login") ||
            path.endsWith("/auth/register") ||
            path.endsWith("/auth/refresh")
        ) {
            return null
        }

        // Prevent infinite retry loops
        if (responseCount(response) >= 2) {
            return null
        }

        // Do not blindly retry non-idempotent mutations other than safe token-ticket / read endpoints
        val method = response.request.method.uppercase()
        val isSafeRetry = method in setOf("GET", "HEAD", "OPTIONS", "DELETE") ||
            path.endsWith("/auth/ws-ticket")
        if (!isSafeRetry) {
            return null
        }

        val failedToken = response.request.header("Authorization")?.removePrefix("Bearer ")?.trim()
        val refreshed = runBlocking { refreshCoordinator.refreshIfNeeded(failedToken) } ?: return null
        return response.request.newBuilder()
            .header("Authorization", "Bearer ${refreshed.accessToken}")
            .build()
    }

    private fun responseCount(response: Response): Int {
        var count = 1
        var prior = response.priorResponse
        while (prior != null) {
            count++
            prior = prior.priorResponse
        }
        return count
    }
}

@Singleton
class SafeApiCaller @Inject constructor(
    private val moshi: Moshi
) {
    suspend fun <T> call(block: suspend () -> RetrofitResponse<T>): NetworkResult<T> {
        return try {
            val response = block()
            if (response.isSuccessful) {
                val body = response.body()
                if (body != null) {
                    NetworkResult.Success(body)
                } else {
                    NetworkResult.Failure(AppError.MalformedPayload("Server returned an empty response."))
                }
            } else {
                NetworkResult.Failure(parseHttpError(response.code(), response.errorBody()?.string()))
            }
        } catch (e: SocketTimeoutException) {
            NetworkResult.Failure(AppError.NetworkTimeout())
        } catch (e: UnknownHostException) {
            NetworkResult.Failure(AppError.DnsFailure())
        } catch (e: ConnectException) {
            NetworkResult.Failure(AppError.ConnectionRefused())
        } catch (e: JsonDataException) {
            NetworkResult.Failure(AppError.MalformedPayload())
        } catch (e: JsonEncodingException) {
            NetworkResult.Failure(AppError.MalformedPayload())
        } catch (e: IOException) {
            NetworkResult.Failure(AppError.ConnectionRefused("Network I/O error: check server availability."))
        } catch (e: Exception) {
            NetworkResult.Failure(AppError.Unknown())
        }
    }

    fun parseHttpError(statusCode: Int, rawErrorBody: String?): AppError {
        val parsed = rawErrorBody?.let {
            runCatching { moshi.adapter(ApiErrorEnvelope::class.java).fromJson(it) }.getOrNull()
        }?.error
        val flatMessage = if (parsed == null && rawErrorBody != null) {
            runCatching {
                @Suppress("UNCHECKED_CAST")
                val map = moshi.adapter(Map::class.java).fromJson(rawErrorBody) as? Map<String, Any?>
                map?.get("error") as? String ?: map?.get("message") as? String
            }.getOrNull()
        } else {
            null
        }
        val code = parsed?.code ?: "HTTP_$statusCode"
        val message = parsed?.message?.takeIf { it.isNotBlank() }
            ?: flatMessage?.takeIf { it.isNotBlank() }
            ?: defaultMessageForStatus(statusCode)

        val terminalAuth = code in setOf(
            "DEVICE_REVOKED",
            "ACCOUNT_SUSPENDED",
            "SESSION_REVOKED",
            "INVALID_REFRESH_TOKEN"
        )

        return when (statusCode) {
            400 -> AppError.BadRequest(code, message)
            401 -> AppError.Unauthorized(code, message, terminalAuth)
            403 -> AppError.Forbidden(code, message, terminalAuth)
            404 -> AppError.NotFound(code, message)
            409 -> AppError.Conflict(code, message)
            422 -> AppError.Validation(code, message)
            429 -> AppError.RateLimited(code, message)
            in 500..599 -> AppError.ServerFailure(code, message, statusCode)
            else -> AppError.Unknown(message)
        }
    }

    private fun defaultMessageForStatus(status: Int): String = when (status) {
        400 -> "Invalid request parameters."
        401 -> "Authentication required."
        403 -> "You do not have permission for this action."
        404 -> "Requested resource was not found."
        409 -> "Request conflicts with existing server state."
        422 -> "Validation failed. Check your input."
        429 -> "Too many requests. Please slow down."
        in 500..599 -> "Server encountered an internal error."
        else -> "Unexpected server response ($status)."
    }
}
