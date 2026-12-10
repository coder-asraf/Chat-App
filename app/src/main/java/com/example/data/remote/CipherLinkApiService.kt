package com.example.data.remote

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * Retrofit API contract for the Go communication backend.
 * Base URL always ends with "/api/v1/".
 */
interface CipherLinkApiService {

    // --- Part 2: Server Discovery & Configuration ---

    @GET("health")
    suspend fun getHealth(): Response<HealthResponse>

    @GET("server/info")
    suspend fun getServerInfo(): Response<ServerInfoResponse>

    @GET("server/features")
    suspend fun getServerFeatures(): Response<ServerFeaturesResponse>

    @GET("server/rtc-config")
    suspend fun getRtcConfig(): Response<RtcConfigResponse>

    // --- Part 3.1: Authentication ---

    @POST("auth/register")
    suspend fun register(@Body request: RegisterRequest): Response<AuthResponse>

    @POST("auth/login")
    suspend fun login(@Body request: LoginRequest): Response<AuthResponse>

    @POST("auth/refresh")
    suspend fun refreshToken(@Body request: RefreshTokenRequest): Response<AuthResponse>

    @POST("auth/logout")
    suspend fun logout(): Response<MessageOnlyResponse>

    @POST("auth/logout-all")
    suspend fun logoutAll(): Response<MessageOnlyResponse>

    @POST("auth/change-password")
    suspend fun changePassword(@Body request: ChangePasswordRequest): Response<MessageOnlyResponse>

    @POST("auth/ws-ticket")
    suspend fun requestWsTicket(): Response<WsTicketResponse>

    @GET("auth/sessions")
    suspend fun getSessions(): Response<SessionsListResponse>

    @DELETE("auth/sessions/{sessionId}")
    suspend fun revokeSession(@Path("sessionId") sessionId: String): Response<MessageOnlyResponse>

    // --- Part 3.2: Users ---

    @GET("users/me")
    suspend fun getMe(): Response<UserDto>

    @PATCH("users/me")
    suspend fun updateMe(@Body request: UpdateProfileRequest): Response<UserDto>

    @GET("users")
    suspend fun searchUsers(
        @Query("search") search: String,
        @Query("page") page: Int = 1,
        @Query("limit") limit: Int = 20
    ): Response<UsersPageResponse>

    @GET("users/{userId}")
    suspend fun getUser(@Path("userId") userId: String): Response<UserDto>

    // --- Part 3.3: Devices ---

    @POST("devices/register")
    suspend fun registerDevice(@Body request: RegisterDeviceRequest): Response<DeviceDto>

    @GET("devices")
    suspend fun getDevices(): Response<DevicesListResponse>

    @GET("devices/{deviceId}")
    suspend fun getDevice(@Path("deviceId") deviceId: String): Response<DeviceDto>

    @DELETE("devices/{deviceId}")
    suspend fun revokeDevice(@Path("deviceId") deviceId: String): Response<MessageOnlyResponse>

    // --- Part 3.4: Contacts ---

    @GET("contacts")
    suspend fun getContacts(): Response<ContactsListResponse>

    @POST("contacts/requests")
    suspend fun sendContactRequest(@Body request: SendContactRequest): Response<ContactRequestDto>

    @GET("contacts/requests")
    suspend fun getContactRequests(): Response<ContactRequestsResponse>

    @POST("contacts/requests/{requestId}/accept")
    suspend fun acceptContactRequest(@Path("requestId") requestId: String): Response<MessageOnlyResponse>

    @POST("contacts/requests/{requestId}/reject")
    suspend fun rejectContactRequest(@Path("requestId") requestId: String): Response<MessageOnlyResponse>

    @DELETE("contacts/{userId}")
    suspend fun removeContact(@Path("userId") userId: String): Response<MessageOnlyResponse>

    @POST("contacts/{userId}/block")
    suspend fun blockUser(@Path("userId") userId: String): Response<MessageOnlyResponse>

    @DELETE("contacts/{userId}/block")
    suspend fun unblockUser(@Path("userId") userId: String): Response<MessageOnlyResponse>

    // --- Part 3.5: File Transfers ---

    @POST("transfers")
    suspend fun createTransfer(@Body request: CreateTransferRequest): Response<TransferDto>

    @GET("transfers")
    suspend fun getTransfers(): Response<TransfersListResponse>

    @GET("transfers/{transferId}")
    suspend fun getTransfer(@Path("transferId") transferId: String): Response<TransferDto>

    @POST("transfers/{transferId}/accept")
    suspend fun acceptTransfer(@Path("transferId") transferId: String): Response<TransferDto>

    @POST("transfers/{transferId}/reject")
    suspend fun rejectTransfer(@Path("transferId") transferId: String): Response<TransferDto>

    @POST("transfers/{transferId}/complete")
    suspend fun completeTransfer(
        @Path("transferId") transferId: String,
        @Body request: CompleteTransferRequest = CompleteTransferRequest()
    ): Response<TransferDto>
}
