package com.example.ui.navigation

import kotlinx.serialization.Serializable

/**
 * Type-safe Navigation Compose keys covering all 20 required CipherLink screens.
 */
sealed interface Route {
    @Serializable data object Splash : Route
    @Serializable data class ServerConfig(val serverId: String? = null) : Route
    @Serializable data class ServerConnectionTest(
        val serverId: String? = null,
        val name: String,
        val restUrl: String,
        val wsUrl: String,
        val description: String,
        val allowInsecure: Boolean
    ) : Route
    @Serializable data object Login : Route
    @Serializable data object Register : Route
    @Serializable data object Chats : Route
    @Serializable data class Conversation(val peerUserId: String) : Route
    @Serializable data object Contacts : Route
    @Serializable data object ContactRequests : Route
    @Serializable data class UserProfile(val peerUserId: String? = null) : Route
    @Serializable data object IncomingCall : Route
    @Serializable data object ActiveAudioCall : Route
    @Serializable data object ActiveVideoCall : Route
    @Serializable data object TransferManager : Route
    @Serializable data class IncomingFileRequest(val transferId: String) : Route
    @Serializable data object RegisteredDevices : Route
    @Serializable data object ActiveSessions : Route
    @Serializable data object Settings : Route
    @Serializable data object StorageManagement : Route
    @Serializable data object About : Route
}
