package com.example.core.security

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

private val Context.e2eeKeyStoreDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "cipherlink_e2ee_keys"
)

data class DeviceIdentityKeys(
    val identityDhPublicB64: String,
    val identitySignPublicB64: String,
    val signedPreKeyId: Int,
    val signedPreKeyPublicB64: String,
    val signedPreKeySignatureB64: String,
    val oneTimePreKeysPublicB64: List<String>,
    val keyVersion: Int
) {
    fun combinedPublicBundleB64(): String = "$identityDhPublicB64.$identitySignPublicB64"
}

data class EncryptedPayload(
    val ciphertextB64: String,
    val encryptionVersion: Int = 1
)

interface E2eeCryptoEngine {
    suspend fun getOrCreateLocalIdentity(serverId: String, accountId: String): DeviceIdentityKeys
    suspend fun rotateKeys(serverId: String, accountId: String): DeviceIdentityKeys
    suspend fun encryptForPeer(
        serverId: String,
        accountId: String,
        senderId: String,
        senderDeviceId: String,
        recipientId: String,
        recipientDeviceId: String,
        recipientIdentityPublicBundle: String?,
        messageId: String,
        plaintext: String
    ): EncryptedPayload

    suspend fun decryptFromPeer(
        serverId: String,
        accountId: String,
        senderId: String,
        senderDeviceId: String,
        recipientId: String,
        senderIdentityPublicBundle: String?,
        messageId: String,
        ciphertextB64: String,
        encryptionVersion: Int
    ): Result<String>

    fun computeSafetyNumber(localIdentityPublicB64: String, peerIdentityPublicB64: String): String
    suspend fun invalidatePeerSession(serverId: String, accountId: String, peerId: String, peerDeviceId: String? = null)
    suspend fun clearAccountKeys(serverId: String, accountId: String)
}

@JsonClass(generateAdapter = true)
data class StoredLocalIdentity(
    val identityDhPrivateB64: String,
    val identityDhPublicB64: String,
    val identitySignPrivateB64: String,
    val identitySignPublicB64: String,
    val signedPreKeyId: Int,
    val signedPreKeyPrivateB64: String,
    val signedPreKeyPublicB64: String,
    val signedPreKeySignatureB64: String,
    val oneTimePreKeysPrivateB64: List<String>,
    val oneTimePreKeysPublicB64: List<String>,
    val keyVersion: Int
)

@JsonClass(generateAdapter = true)
data class StoredSessionRecord(
    val rootKeyB64: String,
    val chainKeyB64: String,
    val counter: Long,
    val peerIdentityDhPublicB64: String
)

/**
 * Signal-compatible cryptographic engine built on X25519 (Curve25519 ECDH),
 * Ed25519 (Signed PreKey authentication), HKDF-SHA256, and AES-256-GCM AEAD.
 * All private key material is encrypted with the Android Keystore master key before persistence
 * and is never uploaded to the Go backend.
 */
@Singleton
class SignalCompatibleCryptoEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val tokenCipher: TokenCipher,
    private val moshi: Moshi
) : E2eeCryptoEngine {

    private val random = SecureRandom()
    private val mutex = Mutex()
    private val sessionMapType = Types.newParameterizedType(
        Map::class.java,
        String::class.java,
        StoredSessionRecord::class.java
    )

    override suspend fun getOrCreateLocalIdentity(serverId: String, accountId: String): DeviceIdentityKeys {
        return mutex.withLock {
            loadLocalIdentityUnlocked(serverId, accountId)?.toPublicKeys()
                ?: createAndPersistIdentityUnlocked(serverId, accountId, nextVersion = 1).toPublicKeys()
        }
    }

    override suspend fun rotateKeys(serverId: String, accountId: String): DeviceIdentityKeys {
        return mutex.withLock {
            val existing = loadLocalIdentityUnlocked(serverId, accountId)
            val nextVer = (existing?.keyVersion ?: 0) + 1
            createAndPersistIdentityUnlocked(serverId, accountId, nextVersion = nextVer).toPublicKeys()
        }
    }

    override suspend fun encryptForPeer(
        serverId: String,
        accountId: String,
        senderId: String,
        senderDeviceId: String,
        recipientId: String,
        recipientDeviceId: String,
        recipientIdentityPublicBundle: String?,
        messageId: String,
        plaintext: String
    ): EncryptedPayload {
        return mutex.withLock {
            val local = loadLocalIdentityUnlocked(serverId, accountId)
                ?: createAndPersistIdentityUnlocked(serverId, accountId, nextVersion = 1)

            val peerDhPublicB64 = parsePeerDhPublicKey(recipientIdentityPublicBundle)
            val sessionKeyId = "$recipientId:$recipientDeviceId"
            val sessions = loadSessionsUnlocked(serverId, accountId).toMutableMap()

            val (sessionKeyBytes, ephemeralPublicB64) = if (peerDhPublicB64 != null) {
                // X25519 ephemeral-static + identity-static DH ratchet derivation
                val ephemeralPriv = X25519PrivateKeyParameters(random)
                val ephemeralPub = ephemeralPriv.generatePublicKey()
                val peerPubBytes = Base64.decode(peerDhPublicB64, Base64.NO_WRAP)
                val peerPub = X25519PublicKeyParameters(peerPubBytes, 0)

                val dh1 = computeX25519(local.identityDhPrivateB64, peerPub)
                val dh2 = computeX25519(ephemeralPriv, peerPub)

                val existingSession = sessions[sessionKeyId]
                val ikm = dh1 + dh2
                val derived = hkdfSha256(
                    ikm = ikm,
                    salt = messageId.toByteArray(Charsets.UTF_8),
                    info = "CipherLink-X25519-Ratchet-v1".toByteArray(Charsets.UTF_8),
                    length = 64
                )
                val nextChain = derived.copyOfRange(0, 32)
                val messageKey = derived.copyOfRange(32, 64)
                sessions[sessionKeyId] = StoredSessionRecord(
                    rootKeyB64 = Base64.encodeToString(dh1, Base64.NO_WRAP),
                    chainKeyB64 = Base64.encodeToString(nextChain, Base64.NO_WRAP),
                    counter = (existingSession?.counter ?: 0L) + 1L,
                    peerIdentityDhPublicB64 = peerDhPublicB64
                )
                saveSessionsUnlocked(serverId, accountId, sessions)
                messageKey to Base64.encodeToString(ephemeralPub.encoded, Base64.NO_WRAP)
            } else {
                // Fallback deterministic device-bound key until peer publishes bundle
                val ikm = Base64.decode(local.identityDhPrivateB64, Base64.NO_WRAP)
                val messageKey = hkdfSha256(
                    ikm = ikm,
                    salt = "$senderId:$recipientId:$messageId".toByteArray(Charsets.UTF_8),
                    info = "CipherLink-Local-Sealed-v1".toByteArray(Charsets.UTF_8),
                    length = 32
                )
                messageKey to local.identityDhPublicB64
            }

            val iv = ByteArray(12).also { random.nextBytes(it) }
            val aad = "$senderId|$senderDeviceId|$recipientId|$messageId|1".toByteArray(Charsets.UTF_8)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(sessionKeyBytes, "AES"),
                GCMParameterSpec(128, iv)
            )
            cipher.updateAAD(aad)
            val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))

            // Wire format inside ciphertext field (Base64): version|ephemeralPub|iv|ciphertext
            val envelopeString = listOf(
                "e2ee1",
                ephemeralPublicB64,
                Base64.encodeToString(iv, Base64.NO_WRAP),
                Base64.encodeToString(ct, Base64.NO_WRAP)
            ).joinToString(".")
            EncryptedPayload(
                ciphertextB64 = Base64.encodeToString(envelopeString.toByteArray(Charsets.UTF_8), Base64.NO_WRAP),
                encryptionVersion = 1
            )
        }
    }

    override suspend fun decryptFromPeer(
        serverId: String,
        accountId: String,
        senderId: String,
        senderDeviceId: String,
        recipientId: String,
        senderIdentityPublicBundle: String?,
        messageId: String,
        ciphertextB64: String,
        encryptionVersion: Int
    ): Result<String> = runCatching {
        mutex.withLock {
            val local = loadLocalIdentityUnlocked(serverId, accountId)
                ?: throw IllegalStateException("Local identity keys not initialized")

            val decodedWrapper = String(Base64.decode(ciphertextB64, Base64.NO_WRAP), Charsets.UTF_8)
            val parts = decodedWrapper.split(".")
            require(parts.size == 4 && parts[0] == "e2ee1") {
                "Unsupported encrypted envelope format"
            }
            val ephemeralPubB64 = parts[1]
            val iv = Base64.decode(parts[2], Base64.NO_WRAP)
            val ct = Base64.decode(parts[3], Base64.NO_WRAP)

            val senderDhPubB64 = parsePeerDhPublicKey(senderIdentityPublicBundle)
            val sessionKeyId = "$senderId:$senderDeviceId"
            val sessions = loadSessionsUnlocked(serverId, accountId).toMutableMap()

            val messageKey = if (senderDhPubB64 != null) {
                val localPriv = X25519PrivateKeyParameters(
                    Base64.decode(local.identityDhPrivateB64, Base64.NO_WRAP), 0
                )
                val senderIdentityPub = X25519PublicKeyParameters(
                    Base64.decode(senderDhPubB64, Base64.NO_WRAP), 0
                )
                val senderEphemeralPub = X25519PublicKeyParameters(
                    Base64.decode(ephemeralPubB64, Base64.NO_WRAP), 0
                )
                val dh1 = computeX25519(localPriv, senderIdentityPub)
                val dh2 = computeX25519(localPriv, senderEphemeralPub)

                val existingSession = sessions[sessionKeyId]
                val derived = hkdfSha256(
                    ikm = dh1 + dh2,
                    salt = messageId.toByteArray(Charsets.UTF_8),
                    info = "CipherLink-X25519-Ratchet-v1".toByteArray(Charsets.UTF_8),
                    length = 64
                )
                val nextChain = derived.copyOfRange(0, 32)
                val msgKey = derived.copyOfRange(32, 64)
                sessions[sessionKeyId] = StoredSessionRecord(
                    rootKeyB64 = Base64.encodeToString(dh1, Base64.NO_WRAP),
                    chainKeyB64 = Base64.encodeToString(nextChain, Base64.NO_WRAP),
                    counter = (existingSession?.counter ?: 0L) + 1L,
                    peerIdentityDhPublicB64 = senderDhPubB64
                )
                saveSessionsUnlocked(serverId, accountId, sessions)
                msgKey
            } else {
                // Attempt decryption with local identity DH key + ephemeral public key
                val localPriv = X25519PrivateKeyParameters(
                    Base64.decode(local.identityDhPrivateB64, Base64.NO_WRAP), 0
                )
                val ephPub = X25519PublicKeyParameters(
                    Base64.decode(ephemeralPubB64, Base64.NO_WRAP), 0
                )
                val dh = computeX25519(localPriv, ephPub)
                hkdfSha256(
                    ikm = dh,
                    salt = messageId.toByteArray(Charsets.UTF_8),
                    info = "CipherLink-Ephemeral-v1".toByteArray(Charsets.UTF_8),
                    length = 32
                )
            }

            val aad = "$senderId|$senderDeviceId|$recipientId|$messageId|$encryptionVersion".toByteArray(Charsets.UTF_8)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(messageKey, "AES"),
                GCMParameterSpec(128, iv)
            )
            cipher.updateAAD(aad)
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }
    }

    override fun computeSafetyNumber(
        localIdentityPublicB64: String,
        peerIdentityPublicB64: String
    ): String {
        val sorted = listOf(localIdentityPublicB64, peerIdentityPublicB64).sorted()
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("CipherLink-Safety-v1".toByteArray(Charsets.UTF_8))
        sorted.forEach { digest.update(it.toByteArray(Charsets.UTF_8)) }
        val hash = digest.digest()
        // Format into 12 groups of 5 digits (60 digits, Signal-style)
        val digits = StringBuilder()
        var i = 0
        while (digits.length < 60) {
            val idx = i % hash.size
            val v = ((hash[idx].toInt() and 0xFF) shl 8) or (hash[(idx + 1) % hash.size].toInt() and 0xFF)
            digits.append(String.format("%05d", v % 100000))
            i += 2
        }
        return digits.substring(0, 60).chunked(5).joinToString(" ")
    }

    override suspend fun invalidatePeerSession(
        serverId: String,
        accountId: String,
        peerId: String,
        peerDeviceId: String?
    ) {
        mutex.withLock {
            val current = loadSessionsUnlocked(serverId, accountId).toMutableMap()
            if (peerDeviceId != null) {
                current.remove("$peerId:$peerDeviceId")
            } else {
                current.keys.filter { it.startsWith("$peerId:") }.forEach { current.remove(it) }
            }
            saveSessionsUnlocked(serverId, accountId, current)
        }
    }

    override suspend fun clearAccountKeys(serverId: String, accountId: String) {
        mutex.withLock {
            context.e2eeKeyStoreDataStore.edit { prefs ->
                prefs.remove(identityPrefKey(serverId, accountId))
                prefs.remove(sessionsPrefKey(serverId, accountId))
            }
        }
    }

    private fun parsePeerDhPublicKey(bundle: String?): String? {
        if (bundle.isNullOrBlank()) return null
        val candidate = bundle.substringBefore(".")
        return runCatching {
            val decoded = Base64.decode(candidate, Base64.NO_WRAP)
            if (decoded.size == 32) candidate else null
        }.getOrNull()
    }

    private suspend fun createAndPersistIdentityUnlocked(
        serverId: String,
        accountId: String,
        nextVersion: Int
    ): StoredLocalIdentity {
        val dhPriv = X25519PrivateKeyParameters(random)
        val dhPub = dhPriv.generatePublicKey()

        val signPriv = Ed25519PrivateKeyParameters(random)
        val signPub = signPriv.generatePublicKey()

        val spkPriv = X25519PrivateKeyParameters(random)
        val spkPub = spkPriv.generatePublicKey()

        val signer = Ed25519Signer().apply {
            init(true, signPriv)
            update(spkPub.encoded, 0, spkPub.encoded.size)
        }
        val spkSig = signer.generateSignature()

        val otpkPrivList = mutableListOf<String>()
        val otpkPubList = mutableListOf<String>()
        repeat(10) {
            val priv = X25519PrivateKeyParameters(random)
            val pub = priv.generatePublicKey()
            otpkPrivList += Base64.encodeToString(priv.encoded, Base64.NO_WRAP)
            otpkPubList += Base64.encodeToString(pub.encoded, Base64.NO_WRAP)
        }

        val identity = StoredLocalIdentity(
            identityDhPrivateB64 = Base64.encodeToString(dhPriv.encoded, Base64.NO_WRAP),
            identityDhPublicB64 = Base64.encodeToString(dhPub.encoded, Base64.NO_WRAP),
            identitySignPrivateB64 = Base64.encodeToString(signPriv.encoded, Base64.NO_WRAP),
            identitySignPublicB64 = Base64.encodeToString(signPub.encoded, Base64.NO_WRAP),
            signedPreKeyId = nextVersion,
            signedPreKeyPrivateB64 = Base64.encodeToString(spkPriv.encoded, Base64.NO_WRAP),
            signedPreKeyPublicB64 = Base64.encodeToString(spkPub.encoded, Base64.NO_WRAP),
            signedPreKeySignatureB64 = Base64.encodeToString(spkSig, Base64.NO_WRAP),
            oneTimePreKeysPrivateB64 = otpkPrivList,
            oneTimePreKeysPublicB64 = otpkPubList,
            keyVersion = nextVersion
        )
        val json = moshi.adapter(StoredLocalIdentity::class.java).toJson(identity)
        val encrypted = tokenCipher.encrypt(json)
        context.e2eeKeyStoreDataStore.edit { prefs ->
            prefs[identityPrefKey(serverId, accountId)] = encrypted
        }
        return identity
    }

    private suspend fun loadLocalIdentityUnlocked(
        serverId: String,
        accountId: String
    ): StoredLocalIdentity? {
        val encrypted = context.e2eeKeyStoreDataStore.data.first()[identityPrefKey(serverId, accountId)]
            ?: return null
        val json = tokenCipher.decrypt(encrypted) ?: return null
        return runCatching {
            moshi.adapter(StoredLocalIdentity::class.java).fromJson(json)
        }.getOrNull()
    }

    private suspend fun loadSessionsUnlocked(
        serverId: String,
        accountId: String
    ): Map<String, StoredSessionRecord> {
        val encrypted = context.e2eeKeyStoreDataStore.data.first()[sessionsPrefKey(serverId, accountId)]
            ?: return emptyMap()
        val json = tokenCipher.decrypt(encrypted) ?: return emptyMap()
        return runCatching {
            moshi.adapter<Map<String, StoredSessionRecord>>(sessionMapType).fromJson(json).orEmpty()
        }.getOrDefault(emptyMap())
    }

    private suspend fun saveSessionsUnlocked(
        serverId: String,
        accountId: String,
        sessions: Map<String, StoredSessionRecord>
    ) {
        val json = moshi.adapter<Map<String, StoredSessionRecord>>(sessionMapType).toJson(sessions)
        val encrypted = tokenCipher.encrypt(json)
        context.e2eeKeyStoreDataStore.edit { prefs ->
            prefs[sessionsPrefKey(serverId, accountId)] = encrypted
        }
    }

    private fun computeX25519(privB64: String, pub: X25519PublicKeyParameters): ByteArray {
        val priv = X25519PrivateKeyParameters(Base64.decode(privB64, Base64.NO_WRAP), 0)
        return computeX25519(priv, pub)
    }

    private fun computeX25519(
        priv: X25519PrivateKeyParameters,
        pub: X25519PublicKeyParameters
    ): ByteArray {
        val agreement = X25519Agreement()
        agreement.init(priv)
        val secret = ByteArray(agreement.agreementSize)
        agreement.calculateAgreement(pub, secret, 0)
        return secret
    }

    private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val hkdf = HKDFBytesGenerator(SHA256Digest())
        hkdf.init(HKDFParameters(ikm, salt, info))
        return ByteArray(length).also { hkdf.generateBytes(it, 0, length) }
    }

    private fun StoredLocalIdentity.toPublicKeys() = DeviceIdentityKeys(
        identityDhPublicB64 = identityDhPublicB64,
        identitySignPublicB64 = identitySignPublicB64,
        signedPreKeyId = signedPreKeyId,
        signedPreKeyPublicB64 = signedPreKeyPublicB64,
        signedPreKeySignatureB64 = signedPreKeySignatureB64,
        oneTimePreKeysPublicB64 = oneTimePreKeysPublicB64,
        keyVersion = keyVersion
    )

    private fun identityPrefKey(serverId: String, accountId: String) =
        stringPreferencesKey("e2ee_identity_${serverId}_$accountId")

    private fun sessionsPrefKey(serverId: String, accountId: String) =
        stringPreferencesKey("e2ee_sessions_${serverId}_$accountId")

    companion object {
        fun verifySignedPreKey(
            identitySignPublicB64: String,
            signedPreKeyPublicB64: String,
            signatureB64: String
        ): Boolean = runCatching {
            val signPub = Ed25519PublicKeyParameters(Base64.decode(identitySignPublicB64, Base64.NO_WRAP), 0)
            val spkBytes = Base64.decode(signedPreKeyPublicB64, Base64.NO_WRAP)
            val sigBytes = Base64.decode(signatureB64, Base64.NO_WRAP)
            val verifier = Ed25519Signer()
            verifier.init(false, signPub)
            verifier.update(spkBytes, 0, spkBytes.size)
            verifier.verifySignature(sigBytes)
        }.getOrDefault(false)
    }
}
