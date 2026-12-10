package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.core.config.ServerConfig
import com.example.core.config.ServerConfigDataStore
import com.example.core.config.ServerUrlValidator
import com.example.core.config.UrlValidationResult
import com.example.core.security.SignalCompatibleCryptoEngine
import com.example.core.security.TokenCipher
import com.example.data.local.AppDatabase
import com.example.data.local.MessageDeliveryStatus
import com.example.data.local.MessageEntity
import com.example.data.local.PendingOperationEntity
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class PlainTestCipher : TokenCipher {
    override fun encrypt(plaintext: String): String = plaintext
    override fun decrypt(ciphertextPayload: String): String = ciphertextPayload
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocalDatabaseAndCryptoTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var crypto: SignalCompatibleCryptoEngine

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        crypto = SignalCompatibleCryptoEngine(context, PlainTestCipher(), moshi)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `message insertion deduplication transactional status and account server isolation`() = runTest {
        val dao = db.messageDao()
        val m1 = MessageEntity(
            serverId = "srv1",
            accountId = "acctA",
            messageId = "msg-1",
            conversationId = "peer1",
            senderId = "acctA",
            senderDeviceId = "dev1",
            recipientId = "peer1",
            encryptedPayload = "ct1",
            decryptedText = "Hello",
            timestamp = 1000L,
            sentAtIso = "2026-12-10T10:00:00Z",
            deliveryStatus = MessageDeliveryStatus.PENDING.name,
            isOutgoing = true
        )

        val firstInsert = dao.insertIfAbsent(m1)
        val duplicateInsert = dao.insertIfAbsent(m1.copy(decryptedText = "Tampered"))
        assertTrue(firstInsert != -1L)
        assertEquals(-1L, duplicateInsert)

        dao.updateStatusInTransaction("srv1", "acctA", "msg-1", MessageDeliveryStatus.DELIVERED.name, "peer-dev-1")
        dao.updateStatusInTransaction("srv1", "acctA", "msg-1", MessageDeliveryStatus.DELIVERED.name, "peer-dev-2")

        val loaded = dao.getMessage("srv1", "acctA", "msg-1")!!
        assertEquals(MessageDeliveryStatus.DELIVERED.name, loaded.deliveryStatus)
        assertTrue(loaded.deliveredDeviceIds.contains("peer-dev-1"))
        assertTrue(loaded.deliveredDeviceIds.contains("peer-dev-2"))

        // Account & Server isolation checks
        assertEquals(1, dao.observeMessages("srv1", "acctA", "peer1").first().size)
        assertEquals(0, dao.observeMessages("srv1", "acctB", "peer1").first().size)
        assertEquals(0, dao.observeMessages("srv2", "acctA", "peer1").first().size)
    }

    @Test
    fun `pending operation persistence works`() = runTest {
        val opDao = db.pendingOperationDao()
        opDao.upsert(
            PendingOperationEntity(
                serverId = "srv1",
                accountId = "acctA",
                operationId = "op-1",
                operationType = "message.send",
                targetId = "peer1",
                payloadJson = "{}",
                nextRetryAt = 100L
            )
        )
        val due = opDao.getDueOperations("srv1", "acctA", 200L)
        assertEquals(1, due.size)
        opDao.delete("srv1", "acctA", "op-1")
        assertTrue(opDao.getDueOperations("srv1", "acctA", 200L).isEmpty())
    }

    @Test
    fun `database migration 1 to 2 adds new columns cleanly`() {
        val dbName = "migration_test.db"
        context.deleteDatabase(dbName)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE IF NOT EXISTS conversations (serverId TEXT NOT NULL, accountId TEXT NOT NULL, conversationId TEXT NOT NULL, peerUserId TEXT NOT NULL, peerUsername TEXT NOT NULL, peerDisplayName TEXT NOT NULL, lastMessagePreview TEXT NOT NULL, lastMessageAt INTEGER NOT NULL, unreadCount INTEGER NOT NULL, isPinned INTEGER NOT NULL, isMuted INTEGER NOT NULL, presenceStatus TEXT NOT NULL, lastSeenIso TEXT, PRIMARY KEY(serverId, accountId, conversationId))")
                        db.execSQL("CREATE TABLE IF NOT EXISTS messages (serverId TEXT NOT NULL, accountId TEXT NOT NULL, messageId TEXT NOT NULL, conversationId TEXT NOT NULL, senderId TEXT NOT NULL, senderDeviceId TEXT NOT NULL, recipientId TEXT NOT NULL, encryptedPayload TEXT NOT NULL, decryptedText TEXT, contentType TEXT NOT NULL, timestamp INTEGER NOT NULL, sentAtIso TEXT NOT NULL, deliveryStatus TEXT NOT NULL, isOutgoing INTEGER NOT NULL, encryptionVersion INTEGER NOT NULL, isRead INTEGER NOT NULL, PRIMARY KEY(serverId, accountId, messageId))")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        val rawDb = helper.writableDatabase
        AppDatabase.MIGRATION_1_2.migrate(rawDb)
        rawDb.query("SELECT isPeerTyping FROM conversations").close()
        rawDb.query("SELECT deliveredDeviceIds FROM messages").close()
        rawDb.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `x25519 e2ee encryption decrypts for recipient and rejects tampered aad`() = runTest {
        val aliceKeys = crypto.getOrCreateLocalIdentity("srv1", "alice")
        val bobKeys = crypto.getOrCreateLocalIdentity("srv1", "bob")

        assertTrue(
            SignalCompatibleCryptoEngine.verifySignedPreKey(
                aliceKeys.identitySignPublicB64,
                aliceKeys.signedPreKeyPublicB64,
                aliceKeys.signedPreKeySignatureB64
            )
        )

        val encrypted = crypto.encryptForPeer(
            serverId = "srv1",
            accountId = "alice",
            senderId = "alice",
            senderDeviceId = "devA",
            recipientId = "bob",
            recipientDeviceId = "devB",
            recipientIdentityPublicBundle = bobKeys.combinedPublicBundleB64(),
            messageId = "msg-xyz",
            plaintext = "Top secret payload"
        )
        assertNotEquals("Top secret payload", encrypted.ciphertextB64)

        val decrypted = crypto.decryptFromPeer(
            serverId = "srv1",
            accountId = "bob",
            senderId = "alice",
            senderDeviceId = "devA",
            recipientId = "bob",
            senderIdentityPublicBundle = aliceKeys.combinedPublicBundleB64(),
            messageId = "msg-xyz",
            ciphertextB64 = encrypted.ciphertextB64,
            encryptionVersion = 1
        )
        assertEquals("Top secret payload", decrypted.getOrThrow())

        // Wrong messageId AAD must fail AEAD authentication
        val tampered = crypto.decryptFromPeer(
            serverId = "srv1",
            accountId = "bob",
            senderId = "alice",
            senderDeviceId = "devA",
            recipientId = "bob",
            senderIdentityPublicBundle = aliceKeys.combinedPublicBundleB64(),
            messageId = "msg-tampered",
            ciphertextB64 = encrypted.ciphertextB64,
            encryptionVersion = 1
        )
        assertTrue(tampered.isFailure)

        val s1 = crypto.computeSafetyNumber(aliceKeys.combinedPublicBundleB64(), bobKeys.combinedPublicBundleB64())
        val s2 = crypto.computeSafetyNumber(bobKeys.combinedPublicBundleB64(), aliceKeys.combinedPublicBundleB64())
        assertEquals(s1, s2)
    }

    @Test
    fun `server url validator enforces tls normalizes wss_v1 and api_v1_ws to ws and preserves custom path`() = runTest {
        val blocked = ServerUrlValidator.validateAndNormalize("http://10.0.2.2:8080/api/v1", "ws://10.0.2.2:8080/ws", allowInsecure = false)
        assertTrue(blocked is UrlValidationResult.Invalid)

        val prodNormalized = ServerUrlValidator.validateAndNormalize(
            "https://chat.asrafmansuri.com.np/api/v1",
            "wss://chat.asrafmansuri.com.np/wss/v1",
            allowInsecure = false
        ) as UrlValidationResult.Valid
        assertEquals("https://chat.asrafmansuri.com.np/api/v1/", prodNormalized.normalizedRestBaseUrl)
        assertEquals("wss://chat.asrafmansuri.com.np/ws", prodNormalized.normalizedWebSocketUrl)

        val legacyApiWs = ServerUrlValidator.validateAndNormalize(
            "https://chat.asrafmansuri.com.np",
            "wss://chat.asrafmansuri.com.np/api/v1/ws",
            allowInsecure = false
        ) as UrlValidationResult.Valid
        assertEquals("https://chat.asrafmansuri.com.np/api/v1/", legacyApiWs.normalizedRestBaseUrl)
        assertEquals("wss://chat.asrafmansuri.com.np/ws", legacyApiWs.normalizedWebSocketUrl)

        val blankWsPath = ServerUrlValidator.validateAndNormalize(
            "https://chat.asrafmansuri.com.np/api/v1",
            "wss://chat.asrafmansuri.com.np",
            allowInsecure = false
        ) as UrlValidationResult.Valid
        assertEquals("wss://chat.asrafmansuri.com.np/ws", blankWsPath.normalizedWebSocketUrl)

        val allowedDev = ServerUrlValidator.validateAndNormalize("http://10.0.2.2:8080/api/v1", "ws://10.0.2.2:8080/custom/ws", allowInsecure = true)
        assertTrue(allowedDev is UrlValidationResult.Valid)
        val valid = allowedDev as UrlValidationResult.Valid
        assertEquals("http://10.0.2.2:8080/api/v1/", valid.normalizedRestBaseUrl)
        assertEquals("ws://10.0.2.2:8080/custom/ws", valid.normalizedWebSocketUrl)
        assertTrue(valid.isInsecure)

        // Verify DataStore sanitizes stale /wss/v1 URLs automatically
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val dataStore = ServerConfigDataStore(context, moshi)
        val saved = dataStore.saveServer(
            ServerConfig(
                id = "prod",
                name = "AegisRelay",
                restBaseUrl = "https://chat.asrafmansuri.com.np/api/v1/",
                webSocketUrl = "wss://chat.asrafmansuri.com.np/wss/v1"
            ),
            makeActive = true
        )
        assertEquals("wss://chat.asrafmansuri.com.np/ws", saved.webSocketUrl)
        assertEquals("wss://chat.asrafmansuri.com.np/ws", dataStore.getActiveServerSnapshot()?.webSocketUrl)
    }
}
