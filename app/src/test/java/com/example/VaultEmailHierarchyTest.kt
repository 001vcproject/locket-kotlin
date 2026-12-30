package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.core.account.EncryptedEnvelope
import com.example.core.backup.EncryptedBackupManager
import com.example.core.crypto.CryptoEngine
import com.example.core.data.LocketDatabase
import com.example.core.data.VaultItemEntity
import com.example.core.sync.PlainSyncRecord
import com.example.core.sync.SyncRecordApplier
import com.example.core.sync.SyncRecordCrypto
import com.example.core.sync.SyncRecordSerializer
import com.example.core.util.AppResult
import com.example.modules.vault.TotpAlgorithm
import com.example.modules.vault.VaultHierarchyBuilder
import com.example.modules.vault.VaultItemKind
import com.example.modules.vault.VaultRepository
import com.example.ui.screens.computeSparklineX
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VaultEmailHierarchyTest {

    private val accountId = "acc-vault-test"
    private val dek = CryptoEngine.generateDek()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private fun newDb(): LocketDatabase =
        Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            LocketDatabase::class.java
        ).allowMainThreadQueries().build()

    @Test
    fun migration7To8PreservesExistingVaultItemsAndAddsParentIdIndex() {
        val dbName = "migration_7_8_vault_test.db"
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.deleteDatabase(dbName)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(7) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `vault_items` (" +
                                "`id` TEXT NOT NULL, `accountId` TEXT NOT NULL, " +
                                "`itemKind` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                                "`usernameOrLabel` TEXT NOT NULL, `websiteOrApp` TEXT NOT NULL, " +
                                "`secretEncrypted` TEXT NOT NULL, `secretIv` TEXT NOT NULL, " +
                                "`totpMetaEncrypted` TEXT NOT NULL, `totpMetaIv` TEXT NOT NULL, " +
                                "`notesEncrypted` TEXT NOT NULL, `notesIv` TEXT NOT NULL, " +
                                "`favorite` INTEGER NOT NULL, `trashed` INTEGER NOT NULL, " +
                                "`trashedAt` INTEGER, `createdAt` INTEGER NOT NULL, " +
                                "`updatedAt` INTEGER NOT NULL, `version` INTEGER NOT NULL, " +
                                "`deleted` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "INSERT INTO `vault_items` VALUES (" +
                                "'v1', 'acc1', 'LOGIN', 'GitHub', 'user@example.com', 'github.com', " +
                                "'ct', 'iv', '', '', '', '', 1, 0, NULL, 100, 200, 3, 0)"
                        )
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        try {
            val sqlDb = helper.writableDatabase
            LocketDatabase.MIGRATION_7_8.migrate(sqlDb)
            sqlDb.query("SELECT id, title, parentId, version FROM vault_items WHERE id='v1'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("v1", c.getString(0))
                assertEquals("GitHub", c.getString(1))
                assertEquals("", c.getString(2))
                assertEquals(3L, c.getLong(3))
            }
            var foundIndex = false
            sqlDb.query("PRAGMA index_list('vault_items')").use { c ->
                while (c.moveToNext()) {
                    if (c.getString(c.getColumnIndexOrThrow("name")) == "index_vault_items_accountId_parentId") {
                        foundIndex = true
                    }
                }
            }
            assertTrue("Expected index_vault_items_accountId_parentId after MIGRATION_7_8", foundIndex)
        } finally {
            helper.close()
            ctx.deleteDatabase(dbName)
        }
    }

    @Test
    fun legacyMigrationGroupsEmailsAttachesTokensKeepsUnassignedAndIsIdempotent() = runBlocking {
        val db = newDb()
        try {
            val repo = VaultRepository(db.vaultDao(), scope, database = db)
            val gmailLogin = (repo.saveItem(
                accountId, dek, VaultItemKind.LOGIN, "Google", "alice@gmail.com", "mail.google.com", "fake-mail-pass", "mail-note"
            ) as AppResult.Ok).value
            val ghLogin = (repo.saveItem(
                accountId, dek, VaultItemKind.LOGIN, "GitHub", "alice@gmail.com", "https://www.github.com/login", "fake-gh-pass", ""
            ) as AppResult.Ok).value
            val ghToken = (repo.saveItem(
                accountId, dek, VaultItemKind.TOKEN, "GitHub PAT", "deploy", "github.com", "fake-gh-tok", ""
            ) as AppResult.Ok).value
            val mailToken = (repo.saveItem(
                accountId, dek, VaultItemKind.TOKEN, "Supabase PAT", "alice@gmail.com", "supabase.com", "fake-sb-tok", ""
            ) as AppResult.Ok).value
            val looseToken = (repo.saveItem(
                accountId, dek, VaultItemKind.TOKEN, "Loose API", "prod", "unknown-service.local", "fake-loose-tok", ""
            ) as AppResult.Ok).value

            val firstRunChanges = repo.migrateLegacyItemsIfNeeded(accountId, dek)
            assertTrue(firstRunChanges > 0)

            val allAfterFirst = db.vaultDao().getVaultItemsOnce(accountId)
            val hierarchy = VaultHierarchyBuilder.build(allAfterFirst)
            assertEquals(1, hierarchy.inboxes.size)
            val inbox = hierarchy.inboxes.single()
            assertEquals(VaultHierarchyBuilder.deterministicEmailId(accountId, "alice@gmail.com"), inbox.email.id)
            // Provider login password copied to the new EMAIL inbox without losing any secret
            assertEquals("fake-mail-pass", repo.decryptItem(inbox.email, dek).getOrNull()?.secret)
            assertEquals("mail-note", repo.decryptItem(inbox.email, dek).getOrNull()?.notes)
            // Legacy LOGINs are losslessly flattened to TOKEN directly under the email alongside mailToken & ghToken
            val fieldIds = inbox.extraFields.map { it.id }.toSet()
            assertEquals(setOf(gmailLogin.id, ghLogin.id, mailToken.id, ghToken.id), fieldIds)
            assertTrue(inbox.extraFields.all { it.itemKind == VaultItemKind.TOKEN })
            assertEquals("fake-gh-pass", repo.decryptItem(inbox.extraFields.first { it.id == ghLogin.id }, dek).getOrNull()?.secret)
            assertEquals("fake-gh-tok", repo.decryptItem(inbox.extraFields.first { it.id == ghToken.id }, dek).getOrNull()?.secret)
            // Unmapped item stays reachable in Unassigned (never deleted/hidden)
            assertEquals(listOf(looseToken.id), hierarchy.unassignedItems.map { it.id })

            // Second run must be a complete no-op
            assertEquals(0, repo.migrateLegacyItemsIfNeeded(accountId, dek))
        } finally {
            db.close()
        }
    }

    @Test
    fun legacyMigrationNeverResurrectsDeletedEmailInbox() = runBlocking {
        val db = newDb()
        try {
            val repo = VaultRepository(db.vaultDao(), scope, database = db)
            val deletedId = VaultHierarchyBuilder.deterministicEmailId(accountId, "bob@example.com")
            db.vaultDao().upsertItem(
                VaultItemEntity(
                    id = deletedId, accountId = accountId, parentId = "",
                    itemKind = VaultItemKind.EMAIL, title = "bob@example.com",
                    usernameOrLabel = "bob@example.com", websiteOrApp = "example.com",
                    secretEncrypted = "", secretIv = "", totpMetaEncrypted = "", totpMetaIv = "",
                    notesEncrypted = "", notesIv = "", createdAt = 1L, updatedAt = 2L, version = 2L, deleted = true
                )
            )
            val legacy = (repo.saveItem(
                accountId, dek, VaultItemKind.LOGIN, "Site", "bob@example.com", "site.example", "fake-pw", ""
            ) as AppResult.Ok).value

            repo.migrateLegacyItemsIfNeeded(accountId, dek)
            val inbox = db.vaultDao().findById(deletedId)
            assertTrue("Tombstoned inbox must remain deleted", inbox?.deleted == true)
            val hierarchy = VaultHierarchyBuilder.build(db.vaultDao().getVaultItemsOnce(accountId))
            assertTrue(hierarchy.inboxes.isEmpty())
            assertEquals(listOf(legacy.id), hierarchy.unassignedItems.map { it.id })
        } finally {
            db.close()
        }
    }

    @Test
    fun cascadeTrashRestoreAndPermanentTombstoneSyncSafely() = runBlocking {
        val dbA = newDb()
        val dbB = newDb()
        try {
            val outboxA = mutableListOf<PlainSyncRecord>()
            val repoA = VaultRepository(
                dbA.vaultDao(), scope,
                onRecordChanged = { outboxA.add(it) },
                database = dbA
            )
            val email = (repoA.saveEmail(accountId, dek, "ops@example.com", "Ops", "fake-e-pw", "") as AppResult.Ok).value
            val site1 = (repoA.saveItem(accountId, dek, VaultItemKind.LOGIN, "Cloud", "ops", "cloud.test", "fake-s1", "", parentId = email.id) as AppResult.Ok).value
            val encSite1Field = CryptoEngine.encryptString("fake-k1", dek)
            val site1Field = VaultItemEntity(
                id = "legacy-site1-field", accountId = accountId, parentId = site1.id,
                itemKind = VaultItemKind.TOKEN, title = "API Key",
                usernameOrLabel = "k1", websiteOrApp = "",
                secretEncrypted = encSite1Field.ciphertextBase64, secretIv = encSite1Field.ivBase64,
                totpMetaEncrypted = "", totpMetaIv = "", notesEncrypted = "", notesIv = "",
                createdAt = site1.createdAt, updatedAt = site1.updatedAt, version = 1L
            )
            dbA.vaultDao().upsertItem(site1Field)
            outboxA.add(SyncRecordSerializer.fromVaultItem(site1Field))
            val emailToken = (repoA.saveItem(accountId, dek, VaultItemKind.TOKEN, "GH Token", "gh", "", "fake-gh", "", parentId = email.id) as AppResult.Ok).value
            val preTrashedSite = (repoA.saveItem(accountId, dek, VaultItemKind.LOGIN, "Old", "ops", "old.test", "fake-old", "", parentId = email.id) as AppResult.Ok).value

            // Trash one site separately BEFORE trashing the email
            repoA.moveToTrashCascade(preTrashedSite)
            val preTrashedAt = dbA.vaultDao().findById(preTrashedSite.id)!!.trashedAt
            Thread.sleep(5L)

            // Sync initial state to Phone B
            SyncRecordApplier(dbB).applyPulledRecords(outboxA)
            outboxA.clear()

            // Trash email -> cascades to all 3 descendants (same batch trashedAt)
            val counts = repoA.moveToTrashCascade(dbA.vaultDao().findById(email.id)!!)
            assertEquals(3, counts.fieldCount)
            assertEquals(3, counts.totalDescendants)
            assertTrue(dbA.vaultDao().findById(site1.id)!!.trashed)
            assertTrue(dbA.vaultDao().findById(site1Field.id)!!.trashed)
            assertTrue(dbA.vaultDao().findById(emailToken.id)!!.trashed)

            // Restore email -> restores batch items, keeps pre-trashed site trashed!
            repoA.restoreFromTrashCascade(dbA.vaultDao().findById(email.id)!!)
            assertFalse(dbA.vaultDao().findById(email.id)!!.trashed)
            assertFalse(dbA.vaultDao().findById(site1.id)!!.trashed)
            assertFalse(dbA.vaultDao().findById(site1Field.id)!!.trashed)
            assertFalse(dbA.vaultDao().findById(emailToken.id)!!.trashed)
            val oldAfterRestore = dbA.vaultDao().findById(preTrashedSite.id)!!
            assertTrue("Separately trashed site must stay trashed", oldAfterRestore.trashed)
            assertEquals(preTrashedAt, oldAfterRestore.trashedAt)

            // Permanent delete cascades tombstones to Phone B; Phone B cannot see email or children
            outboxA.clear()
            repoA.deletePermanentlyCascade(dbA.vaultDao().findById(email.id)!!)
            SyncRecordApplier(dbB).applyPulledRecords(outboxA)
            val phoneBActive = dbB.vaultDao().getVaultItemsOnce(accountId)
            assertTrue("Deleted email + descendants must be gone on Phone B", phoneBActive.isEmpty())

            // Re-applying an older copy of the email must NOT resurrect it
            val staleEmail = SyncRecordSerializer.fromVaultItem(email.copy(version = 1L, updatedAt = 1L))
            SyncRecordApplier(dbB).applyPulledRecords(listOf(staleEmail))
            assertTrue(dbB.vaultDao().getVaultItemsOnce(accountId).isEmpty())
        } finally {
            dbA.close()
            dbB.close()
        }
    }

    @Test
    fun concurrentSiteUnderDeletedEmailRemainsVisibleInUnassigned() = runBlocking {
        val dbA = newDb()
        try {
            val repoA = VaultRepository(dbA.vaultDao(), scope, database = dbA)
            val email = (repoA.saveEmail(accountId, dek, "gone@example.com", "Gone", "fake-pw", "") as AppResult.Ok).value
            repoA.deletePermanentlyCascade(email)

            // Concurrent site created on Phone B referencing deleted email's ID arrives later
            val enc = CryptoEngine.encryptString("fake-site-pw", dek)
            val remoteSite = VaultItemEntity(
                id = "concurrent-site-1", accountId = accountId, parentId = email.id,
                itemKind = VaultItemKind.LOGIN, title = "Concurrent Site",
                usernameOrLabel = "gone@example.com", websiteOrApp = "concurrent.test",
                secretEncrypted = enc.ciphertextBase64, secretIv = enc.ivBase64,
                totpMetaEncrypted = "", totpMetaIv = "", notesEncrypted = "", notesIv = "",
                createdAt = 100L, updatedAt = 500L, version = 1L
            )
            SyncRecordApplier(dbA).applyPulledRecords(listOf(SyncRecordSerializer.fromVaultItem(remoteSite)))

            val hierarchy = VaultHierarchyBuilder.build(dbA.vaultDao().getVaultItemsOnce(accountId))
            assertTrue("Deleted email must NOT resurrect", hierarchy.inboxes.isEmpty())
            assertEquals(listOf("concurrent-site-1"), hierarchy.unassignedItems.map { it.id })
        } finally {
            dbA.close()
        }
    }

    @Test
    fun encryptedBackupRoundTripsHierarchyAndRestoresLegacyV2WithoutParentId() = runBlocking {
        val dbSource = newDb()
        val dbDest = newDb()
        val dbLegacyDest = newDb()
        try {
            val repo = VaultRepository(dbSource.vaultDao(), scope, database = dbSource)
            val email = (repo.saveEmail(accountId, dek, "dev@example.com", "Dev", "fake-dev-pw", "note") as AppResult.Ok).value
            val token = (repo.saveItem(accountId, dek, VaultItemKind.TOKEN, "Supabase", "sb", "supabase.co", "fake-sb", "", parentId = email.id) as AppResult.Ok).value
            val site = (repo.saveItem(accountId, dek, VaultItemKind.LOGIN, "GitHub", "dev", "github.com", "fake-gh", "", parentId = email.id) as AppResult.Ok).value
            val encTotp = CryptoEngine.encryptString("JBSWY3DPEHPK3PXP", dek)
            val encTotpMeta = CryptoEngine.encryptString(
                """{"algorithm":"SHA1","digits":6,"period":30,"issuer":"GitHub"}""",
                dek
            )
            val totp = VaultItemEntity(
                id = "legacy-gh-totp", accountId = accountId, parentId = site.id,
                itemKind = VaultItemKind.TOTP, title = "GitHub 2FA",
                usernameOrLabel = "dev", websiteOrApp = "github.com",
                secretEncrypted = encTotp.ciphertextBase64, secretIv = encTotp.ivBase64,
                totpMetaEncrypted = encTotpMeta.ciphertextBase64, totpMetaIv = encTotpMeta.ivBase64,
                notesEncrypted = "", notesIv = "",
                createdAt = site.createdAt, updatedAt = site.updatedAt, version = 1L
            )
            dbSource.vaultDao().upsertItem(totp)

            val payload = EncryptedBackupManager.buildFullDatabasePayload(dbSource, accountId, dek)
            val blob = EncryptedBackupManager.exportEncrypted(
                payload, "TestBackupPass!", "test", kdfIterations = 1_500
            ).getOrNull()!!
            val decrypted = EncryptedBackupManager.decryptAndPreview(blob, "TestBackupPass!").getOrNull()!!
            EncryptedBackupManager.restoreFullDatabasePayload(dbDest, accountId, dek, decrypted.payloadJson)

            val h = VaultHierarchyBuilder.build(dbDest.vaultDao().getVaultItemsOnce(accountId))
            assertEquals(1, h.inboxes.size)
            assertEquals(email.id, h.inboxes.single().email.id)
            assertEquals(setOf(token.id, site.id, totp.id), h.inboxes.single().extraFields.map { it.id }.toSet())

            // Simulate legacy v2 backup payload JSON lacking parentId on vault items
            val legacyJson = JSONObject().put(
                "vault",
                JSONArray().put(
                    JSONObject()
                        .put("id", "legacy-v1")
                        .put("accountId", accountId)
                        .put("itemKind", "LOGIN")
                        .put("title", "Legacy Site")
                        .put("usernameOrLabel", "legacy@example.com")
                        .put("websiteOrApp", "legacy.test")
                        .put("secret", "fake-legacy-secret")
                        .put("notes", "")
                        .put("createdAt", 10L)
                        .put("updatedAt", 20L)
                        .put("version", 1L)
                )
            )
            EncryptedBackupManager.restoreFullDatabasePayload(dbLegacyDest, accountId, dek, legacyJson)
            val legacyRow = dbLegacyDest.vaultDao().findById("legacy-v1")
            assertNotNull(legacyRow)
            assertEquals("", legacyRow!!.parentId)
        } finally {
            dbSource.close()
            dbDest.close()
            dbLegacyDest.close()
        }
    }

    @Test
    fun safeSearchMatchesEmailsSitesTokensAndNeverSecrets() = runBlocking {
        val db = newDb()
        try {
            val repo = VaultRepository(db.vaultDao(), scope, database = db)
            val email = (repo.saveEmail(accountId, dek, "me@domain.test", "Personal", "SUPER_SECRET_INBOX", "secret-note-xyz") as AppResult.Ok).value
            val site = (repo.saveItem(accountId, dek, VaultItemKind.LOGIN, "GitLab", "me", "gitlab.test", "ULTRA_SECRET_SITE", "", parentId = email.id) as AppResult.Ok).value
            val encCiTok = CryptoEngine.encryptString("TOKEN_SECRET_VALUE", dek)
            val ciTok = VaultItemEntity(
                id = "legacy-ci-tok", accountId = accountId, parentId = site.id,
                itemKind = VaultItemKind.TOKEN, title = "CI Token",
                usernameOrLabel = "runner", websiteOrApp = "",
                secretEncrypted = encCiTok.ciphertextBase64, secretIv = encCiTok.ivBase64,
                totpMetaEncrypted = "", totpMetaIv = "", notesEncrypted = "", notesIv = "",
                createdAt = site.createdAt, updatedAt = site.updatedAt, version = 1L
            )
            db.vaultDao().upsertItem(ciTok)

            val h = VaultHierarchyBuilder.build(db.vaultDao().getVaultItemsOnce(accountId))
            assertEquals(1, VaultHierarchyBuilder.search(h, "domain.test").inboxes.size)
            assertEquals(2, VaultHierarchyBuilder.search(h, "domain.test").inboxes.single().extraFields.size)
            assertTrue(VaultHierarchyBuilder.search(h, "gitlab").inboxes.single().extraFields.any { it.title == "GitLab" })
            assertTrue(VaultHierarchyBuilder.search(h, "CI Token").inboxes.single().extraFields.any { it.title == "CI Token" })
            // Must NEVER match secret values or notes
            assertTrue(VaultHierarchyBuilder.search(h, "SUPER_SECRET_INBOX").inboxes.isEmpty())
            assertTrue(VaultHierarchyBuilder.search(h, "ULTRA_SECRET_SITE").inboxes.isEmpty())
            assertTrue(VaultHierarchyBuilder.search(h, "TOKEN_SECRET_VALUE").inboxes.isEmpty())
            assertTrue(VaultHierarchyBuilder.search(h, "secret-note-xyz").inboxes.isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun aadV2SyncEncryptsParentIdAndRejectsTampering() {
        val item = VaultItemEntity(
            id = "v-aad-1", accountId = accountId, parentId = "vmail_parent_123",
            itemKind = VaultItemKind.TOKEN, title = "Supabase Token",
            usernameOrLabel = "prod", websiteOrApp = "supabase.co",
            secretEncrypted = "ct", secretIv = "iv", totpMetaEncrypted = "", totpMetaIv = "",
            notesEncrypted = "", notesIv = "", createdAt = 1L, updatedAt = 50L, version = 2L
        )
        val rec = SyncRecordSerializer.fromVaultItem(item)
        assertTrue(rec.jsonPayload.contains("\"parentId\":\"vmail_parent_123\""))
        val encrypted = SyncRecordCrypto.encrypt(rec, dek)
        assertTrue(encrypted.ciphertextBase64.startsWith(SyncRecordCrypto.V2_PREFIX))
        val env = EncryptedEnvelope(
            accountId = rec.accountId, recordType = rec.recordType, recordId = rec.recordId,
            ciphertextBase64 = encrypted.ciphertextBase64, ivBase64 = encrypted.ivBase64,
            version = rec.version, updatedAt = rec.updatedAt, deleted = rec.deleted,
            originDeviceId = "dev1", serverSeq = 1L
        )
        val ok = SyncRecordCrypto.decrypt(env, dek)
        assertTrue(ok is AppResult.Ok)
        assertEquals("vmail_parent_123", JSONObject((ok as AppResult.Ok).value).getString("parentId"))
        assertTrue(SyncRecordCrypto.decrypt(env.copy(version = 99L), dek) is AppResult.Err)
    }

    @Test
    fun balanceSparklinePlotsChronologicallyLeftToRight() {
        assertEquals(0f, computeSparklineX(index = 0, count = 5, width = 200f), 0.001f)
        assertEquals(100f, computeSparklineX(index = 2, count = 5, width = 200f), 0.001f)
        assertEquals(200f, computeSparklineX(index = 4, count = 5, width = 200f), 0.001f)
        assertEquals(0f, computeSparklineX(index = 0, count = 1, width = 200f), 0.001f)
    }
}
