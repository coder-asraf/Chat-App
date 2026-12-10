package com.example.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

private val Context.secureAuthDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "cipherlink_secure_auth"
)

data class AuthSessionCredentials(
    val serverId: String,
    val userId: String,
    val username: String,
    val displayName: String,
    val deviceId: String,
    val accessToken: String,
    val refreshToken: String,
    val expiresAtEpochMs: Long
) {
    fun isAccessTokenExpired(nowMs: Long = System.currentTimeMillis(), skewMs: Long = 30_000L): Boolean {
        return nowMs + skewMs >= expiresAtEpochMs
    }
}

interface TokenCipher {
    fun encrypt(plaintext: String): String
    fun decrypt(ciphertextPayload: String): String?
}

@Singleton
class AndroidKeystoreTokenCipher @Inject constructor() : TokenCipher {

    private val keyAlias = "cipherlink_keystore_aes_key_v1"
    private val lock = Any()

    private fun getOrCreateKey(): SecretKey {
        synchronized(lock) {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val existing = keyStore.getKey(keyAlias, null) as? SecretKey
            if (existing != null) return existing

            val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
            keyGen.init(spec)
            return keyGen.generateKey()
        }
    }

    override fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        val dataB64 = Base64.encodeToString(encrypted, Base64.NO_WRAP)
        return "v1:$ivB64:$dataB64"
    }

    override fun decrypt(ciphertextPayload: String): String? {
        return runCatching {
            val parts = ciphertextPayload.split(":")
            if (parts.size != 3 || parts[0] != "v1") return null
            val iv = Base64.decode(parts[1], Base64.NO_WRAP)
            val encrypted = Base64.decode(parts[2], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(encrypted), Charsets.UTF_8)
        }.getOrNull()
    }
}

@JsonClass(generateAdapter = true)
data class StoredTokenBlob(
    val serverId: String,
    val userId: String,
    val username: String,
    val displayName: String,
    val deviceId: String,
    val accessToken: String,
    val refreshToken: String,
    val expiresAtEpochMs: Long
)

@Singleton
class SecureTokenStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val tokenCipher: TokenCipher,
    private val moshi: Moshi
) {
    private val encryptedSessionKey = stringPreferencesKey("encrypted_auth_session")
    private val stableDeviceIdKey = stringPreferencesKey("stable_device_id")
    private val mutex = Mutex()

    @Volatile
    private var cachedCredentials: AuthSessionCredentials? = null

    val sessionFlow: Flow<AuthSessionCredentials?> = context.secureAuthDataStore.data.map { prefs ->
        val encrypted = prefs[encryptedSessionKey] ?: return@map null
        decodeCredentials(encrypted)
    }

    suspend fun getCredentials(): AuthSessionCredentials? {
        cachedCredentials?.let { return it }
        return mutex.withLock {
            cachedCredentials?.let { return@withLock it }
            val encrypted = context.secureAuthDataStore.data.first()[encryptedSessionKey]
            val decoded = encrypted?.let { decodeCredentials(it) }
            cachedCredentials = decoded
            decoded
        }
    }

    suspend fun saveCredentials(credentials: AuthSessionCredentials) {
        mutex.withLock {
            val blob = StoredTokenBlob(
                serverId = credentials.serverId,
                userId = credentials.userId,
                username = credentials.username,
                displayName = credentials.displayName,
                deviceId = credentials.deviceId,
                accessToken = credentials.accessToken,
                refreshToken = credentials.refreshToken,
                expiresAtEpochMs = credentials.expiresAtEpochMs
            )
            val json = moshi.adapter(StoredTokenBlob::class.java).toJson(blob)
            val encrypted = tokenCipher.encrypt(json)
            context.secureAuthDataStore.edit { prefs ->
                prefs[encryptedSessionKey] = encrypted
            }
            cachedCredentials = credentials
        }
    }

    suspend fun updateDeviceId(deviceId: String) {
        mutex.withLock {
            val current = getCredentialsUnlocked() ?: return@withLock
            saveCredentialsUnlocked(current.copy(deviceId = deviceId))
        }
    }

    suspend fun clear() {
        mutex.withLock {
            context.secureAuthDataStore.edit { prefs ->
                prefs.remove(encryptedSessionKey)
            }
            cachedCredentials = null
        }
    }

    suspend fun getOrCreateStableDeviceUuid(generate: () -> String): String {
        val current = context.secureAuthDataStore.data.first()[stableDeviceIdKey]
        if (!current.isNullOrBlank()) return current
        val created = generate()
        context.secureAuthDataStore.edit { prefs ->
            prefs[stableDeviceIdKey] = created
        }
        return created
    }

    private suspend fun getCredentialsUnlocked(): AuthSessionCredentials? {
        cachedCredentials?.let { return it }
        val encrypted = context.secureAuthDataStore.data.first()[encryptedSessionKey]
        val decoded = encrypted?.let { decodeCredentials(it) }
        cachedCredentials = decoded
        return decoded
    }

    private suspend fun saveCredentialsUnlocked(credentials: AuthSessionCredentials) {
        val blob = StoredTokenBlob(
            serverId = credentials.serverId,
            userId = credentials.userId,
            username = credentials.username,
            displayName = credentials.displayName,
            deviceId = credentials.deviceId,
            accessToken = credentials.accessToken,
            refreshToken = credentials.refreshToken,
            expiresAtEpochMs = credentials.expiresAtEpochMs
        )
        val json = moshi.adapter(StoredTokenBlob::class.java).toJson(blob)
        val encrypted = tokenCipher.encrypt(json)
        context.secureAuthDataStore.edit { prefs ->
            prefs[encryptedSessionKey] = encrypted
        }
        cachedCredentials = credentials
    }

    private fun decodeCredentials(encrypted: String): AuthSessionCredentials? {
        val json = tokenCipher.decrypt(encrypted) ?: return null
        return runCatching {
            val blob = moshi.adapter(StoredTokenBlob::class.java).fromJson(json) ?: return null
            AuthSessionCredentials(
                serverId = blob.serverId,
                userId = blob.userId,
                username = blob.username,
                displayName = blob.displayName,
                deviceId = blob.deviceId,
                accessToken = blob.accessToken,
                refreshToken = blob.refreshToken,
                expiresAtEpochMs = blob.expiresAtEpochMs
            )
        }.getOrNull()
    }
}
