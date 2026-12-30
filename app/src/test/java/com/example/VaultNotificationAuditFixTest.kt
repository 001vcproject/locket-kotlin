package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.backup.EncryptedBackupManager
import com.example.core.crypto.CryptoEngine
import com.example.core.data.LocketDatabase
import com.example.core.data.MarketRateEntity
import com.example.core.data.VaultItemEntity
import com.example.core.notifications.NotificationRateCache
import com.example.core.sync.SyncRecordApplier
import com.example.core.sync.SyncRecordSerializer
import com.example.core.util.AppResult
import com.example.modules.assets.AssetCatalog
import com.example.modules.vault.VaultHierarchyBuilder
import com.example.modules.vault.VaultItemKind
import com.example.modules.vault.VaultRepository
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

/**
 * Regression tests for the audit of the Gemini vault-hierarchy (f7f1109)
 * and notification-rates (0e827d6) commits.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VaultNotificationAuditFixTest {

    private val accountId = "acc-audit-fix"
    private val dek = CryptoEngine.generateDek()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private fun newDb(): LocketDatabase =
        Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            LocketDatabase::class.java
        ).allowMainThreadQueries().build()

    @Test
    fun detachedItemStaysUnassignedAcrossRemigration() = runBlocking {
        val db = newDb()
        try {
            val repo = VaultRepository(db.vaultDao(), scope, database = db)
            val login = (repo.saveItem(
                accountId, dek, VaultItemKind.LOGIN, "GitHub",
                "alice@example.com", "github.com", "fake-pw", ""
            ) as AppResult.Ok).value
            repo.migrateLegacyItemsIfNeeded(accountId, dek)
            val migrated = db.vaultDao().findById(login.id)!!
            assertTrue(migrated.parentId.isNotBlank())

            // User deliberately detaches the site to «موارد بدون ایمیل».
            val detached = (repo.reassignItemParent(migrated, "") as AppResult.Ok).value
            assertEquals(VaultHierarchyBuilder.UNASSIGNED_PARENT_ID, detached.parentId)

            // The next unlock's migration must not re-attach it.
            assertEquals(0, repo.migrateLegacyItemsIfNeeded(accountId, dek))
            val hierarchy = VaultHierarchyBuilder.build(db.vaultDao().getVaultItemsOnce(accountId))
            assertEquals(listOf(login.id), hierarchy.unassignedItems.map { it.id })
            assertTrue(hierarchy.inboxes.single().extraFields.isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun duplicateEmailRejectedEvenAfterTombstoneRecreateWithUuid() = runBlocking {
        val db = newDb()
        try {
            val repo = VaultRepository(db.vaultDao(), scope, database = db)
            val first = (repo.saveEmail(
                accountId, dek, "dup@example.com", "", "fake-1", ""
            ) as AppResult.Ok).value
            repo.deletePermanentlyCascade(first)
            // Re-create: deterministic row is tombstoned, so this gets a UUID.
            val recreated = (repo.saveEmail(
                accountId, dek, "dup@example.com", "", "fake-2", ""
            ) as AppResult.Ok).value
            assertNotEquals(first.id, recreated.id)
            // Registering the same address again must be rejected, not
            // create a second active inbox.
            val third = repo.saveEmail(accountId, dek, "DUP@example.com", "", "fake-3", "")
            assertTrue(third is AppResult.Err)
            val inboxes = VaultHierarchyBuilder.build(db.vaultDao().getVaultItemsOnce(accountId)).inboxes
            assertEquals(1, inboxes.size)
        } finally {
            db.close()
        }
    }

    @Test
    fun parentValidationRejectsInvalidKindsAndCrossAccount() = runBlocking {
        val db = newDb()
        try {
            val repo = VaultRepository(db.vaultDao(), scope, database = db)
            val email = (repo.saveEmail(
                accountId, dek, "ops@example.com", "", "fake-e", ""
            ) as AppResult.Ok).value
            val site = (repo.saveItem(
                accountId, dek, VaultItemKind.LOGIN, "Cloud", "ops",
                "cloud.test", "fake-s", "", parentId = email.id
            ) as AppResult.Ok).value
            val token = (repo.saveItem(
                accountId, dek, VaultItemKind.TOKEN, "Key", "k",
                "", "fake-k", "", parentId = email.id
            ) as AppResult.Ok).value

            // In the simplified model, only EMAIL can be a parent — TOKEN/LOGIN cannot.
            assertTrue(
                repo.saveItem(
                    accountId, dek, VaultItemKind.TOKEN, "UnderLogin", "u",
                    "", "fake-u", "", parentId = site.id
                ) is AppResult.Err
            )
            assertTrue(
                repo.saveItem(
                    accountId, dek, VaultItemKind.TOKEN, "Bad", "b",
                    "", "fake-b", "", parentId = token.id
                ) is AppResult.Err
            )
            assertTrue(
                repo.saveItem(
                    accountId, dek, VaultItemKind.LOGIN, "BadSite", "b",
                    "bad.test", "fake-b", "", parentId = site.id
                ) is AppResult.Err
            )
            // Parent from another account.
            val otherEmail = (repo.saveEmail(
                "other-acc", dek, "other@example.com", "", "fake-o", ""
            ) as AppResult.Ok).value
            assertTrue(
                repo.saveItem(
                    accountId, dek, VaultItemKind.TOKEN, "Cross", "c",
                    "cross.test", "fake-c", "", parentId = otherEmail.id
                ) is AppResult.Err
            )
            // Reassign to a nonexistent parent.
            assertTrue(repo.reassignItemParent(token, "missing-id") is AppResult.Err)
            // Nothing extra was written.
            assertEquals(3, db.vaultDao().getVaultItemsOnce(accountId).size)
        } finally {
            db.close()
        }
    }

    @Test
    fun kindChangeWithChildrenRejected() = runBlocking {
        val db = newDb()
        try {
            val repo = VaultRepository(db.vaultDao(), scope, database = db)
            val email = (repo.saveEmail(
                accountId, dek, "kind@example.com", "", "fake-e", ""
            ) as AppResult.Ok).value
            val legacyParent = VaultItemEntity(
                id = "legacy-parent-with-child", accountId = accountId, parentId = email.id,
                itemKind = VaultItemKind.LOGIN, title = "Cloud", usernameOrLabel = "ops",
                websiteOrApp = "cloud.test",
                secretEncrypted = CryptoEngine.encryptString("fake-s", dek).ciphertextBase64,
                secretIv = CryptoEngine.encryptString("fake-s", dek).ivBase64,
                totpMetaEncrypted = "", totpMetaIv = "", notesEncrypted = "", notesIv = "",
                createdAt = 1L, updatedAt = 1L, version = 1L
            )
            db.vaultDao().upsertItem(legacyParent)
            val childEnc = CryptoEngine.encryptString("fake-k", dek)
            db.vaultDao().upsertItem(
                VaultItemEntity(
                    id = "legacy-child", accountId = accountId, parentId = legacyParent.id,
                    itemKind = VaultItemKind.TOKEN, title = "Key", usernameOrLabel = "k",
                    websiteOrApp = "",
                    secretEncrypted = childEnc.ciphertextBase64, secretIv = childEnc.ivBase64,
                    totpMetaEncrypted = "", totpMetaIv = "", notesEncrypted = "", notesIv = "",
                    createdAt = 1L, updatedAt = 1L, version = 1L
                )
            )
            val changed = repo.saveItem(
                accountId, dek, VaultItemKind.TOKEN, "Cloud", "ops",
                "cloud.test", "fake-s", "", existing = legacyParent, parentId = email.id
            )
            assertTrue(changed is AppResult.Err)
            assertEquals(VaultItemKind.LOGIN, db.vaultDao().findById(legacyParent.id)!!.itemKind)
        } finally {
            db.close()
        }
    }

    @Test
    fun staleSnapshotToggleAndTrashPreserveNewerSecret() = runBlocking {
        val db = newDb()
        try {
            val repo = VaultRepository(db.vaultDao(), scope, database = db)
            val created = (repo.saveItem(
                accountId, dek, VaultItemKind.LOGIN, "Bank", "user",
                "bank.test", "old-secret", ""
            ) as AppResult.Ok).value
            // Newer edit arrives (e.g. via sync) after the UI snapshot.
            val edited = (repo.saveItem(
                accountId, dek, VaultItemKind.LOGIN, "Bank", "user",
                "bank.test", "new-secret", "", existing = created
            ) as AppResult.Ok).value
            assertEquals(created.version + 1, edited.version)

            repo.toggleFavorite(created) // stale snapshot
            var row = db.vaultDao().findById(created.id)!!
            assertTrue(row.favorite)
            assertEquals("new-secret", repo.decryptItem(row, dek).getOrNull()?.secret)

            repo.moveToTrashCascade(created) // stale snapshot again
            row = db.vaultDao().findById(created.id)!!
            assertTrue(row.trashed)
            assertEquals("new-secret", repo.decryptItem(row, dek).getOrNull()?.secret)

            // Editing from the stale snapshot is refused outright.
            val staleEdit = repo.saveItem(
                accountId, dek, VaultItemKind.LOGIN, "Bank", "user",
                "bank.test", "stale-secret", "", existing = created
            )
            assertTrue(staleEdit is AppResult.Err)
            assertEquals(
                "new-secret",
                repo.decryptItem(db.vaultDao().findById(created.id)!!, dek).getOrNull()?.secret
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun deepChainCascadeReachesEveryDescendant() = runBlocking {
        val db = newDb()
        try {
            val repo = VaultRepository(db.vaultDao(), scope, database = db)
            val email = (repo.saveEmail(
                accountId, dek, "deep@example.com", "", "fake-e", ""
            ) as AppResult.Ok).value
            val site = (repo.saveItem(
                accountId, dek, VaultItemKind.LOGIN, "Cloud", "ops",
                "cloud.test", "fake-s", "", parentId = email.id
            ) as AppResult.Ok).value
            // Insert legacy nested token directly as sync/old backup would deliver it.
            val tokEnc = CryptoEngine.encryptString("fake-k", dek)
            val token = VaultItemEntity(
                id = "nested-tok", accountId = accountId, parentId = site.id,
                itemKind = VaultItemKind.TOKEN, title = "Key", usernameOrLabel = "k",
                websiteOrApp = "",
                secretEncrypted = tokEnc.ciphertextBase64, secretIv = tokEnc.ivBase64,
                totpMetaEncrypted = "", totpMetaIv = "", notesEncrypted = "", notesIv = "",
                createdAt = 1L, updatedAt = 1L, version = 1L
            )
            db.vaultDao().upsertItem(token)
            // Corrupt/future-client depth: a field under the token, inserted
            // directly the way sync apply would write it.
            val enc = CryptoEngine.encryptString("fake-deep", dek)
            db.vaultDao().upsertItem(
                VaultItemEntity(
                    id = "deep-field", accountId = accountId, parentId = token.id,
                    itemKind = VaultItemKind.TOKEN, title = "Deep",
                    usernameOrLabel = "d", websiteOrApp = "",
                    secretEncrypted = enc.ciphertextBase64, secretIv = enc.ivBase64,
                    totpMetaEncrypted = "", totpMetaIv = "",
                    notesEncrypted = "", notesIv = "",
                    createdAt = 1L, updatedAt = 1L, version = 1L
                )
            )
            val all = db.vaultDao().getVaultItemsOnce(accountId)
            assertEquals(3, VaultHierarchyBuilder.countDescendants(all, email).totalDescendants)

            repo.moveToTrashCascade(db.vaultDao().findById(email.id)!!)
            assertTrue(db.vaultDao().findById("deep-field")!!.trashed)

            repo.restoreFromTrashCascade(db.vaultDao().findById(email.id)!!)
            assertFalse(db.vaultDao().findById("deep-field")!!.trashed)

            repo.deletePermanentlyCascade(db.vaultDao().findById(email.id)!!)
            assertTrue(db.vaultDao().getVaultItemsOnce(accountId).isEmpty())
            assertTrue(db.vaultDao().findById("deep-field")!!.deleted)
        } finally {
            db.close()
        }
    }

    @Test
    fun legacySyncPayloadWithoutParentIdPreservesHierarchy() = runBlocking {
        val db = newDb()
        try {
            val repo = VaultRepository(db.vaultDao(), scope, database = db)
            val email = (repo.saveEmail(
                accountId, dek, "sync@example.com", "", "fake-e", ""
            ) as AppResult.Ok).value
            val site = (repo.saveItem(
                accountId, dek, VaultItemKind.LOGIN, "Cloud", "ops",
                "cloud.test", "fake-s", "", parentId = email.id
            ) as AppResult.Ok).value

            // A pre-hierarchy app version edits the site: its payload has no
            // parentId field, but a higher version.
            val legacyPayload = JSONObject(SyncRecordSerializer.fromVaultItem(site).jsonPayload)
                .apply { remove("parentId") }
            val legacyRecord = SyncRecordSerializer.fromVaultItem(
                site.copy(version = site.version + 5, updatedAt = site.updatedAt + 10_000)
            ).copy(jsonPayload = legacyPayload.toString())
            SyncRecordApplier(db).applyPulledRecords(listOf(legacyRecord))

            assertEquals(email.id, db.vaultDao().findById(site.id)!!.parentId)
        } finally {
            db.close()
        }
    }

    @Test
    fun legacyBackupRestoreWithoutParentIdPreservesHierarchyAndBlankEmailSecretBacksUp() = runBlocking {
        val db = newDb()
        try {
            val repo = VaultRepository(db.vaultDao(), scope, database = db)
            // Email inbox with no password ciphertext at all.
            db.vaultDao().upsertItem(
                VaultItemEntity(
                    id = "blank-email", accountId = accountId, parentId = "",
                    itemKind = VaultItemKind.EMAIL, title = "blank@example.com",
                    usernameOrLabel = "blank@example.com", websiteOrApp = "example.com",
                    secretEncrypted = "", secretIv = "",
                    totpMetaEncrypted = "", totpMetaIv = "",
                    notesEncrypted = "", notesIv = "",
                    createdAt = 1L, updatedAt = 1L, version = 1L
                )
            )
            val site = (repo.saveItem(
                accountId, dek, VaultItemKind.LOGIN, "Cloud", "ops",
                "cloud.test", "fake-s", "", parentId = "blank-email"
            ) as AppResult.Ok).value

            // Backup export must not fail on the password-less inbox.
            val payload = EncryptedBackupManager.buildFullDatabasePayload(db, accountId, dek)
            val vaultArr = payload.getJSONArray("vault")
            assertEquals(2, vaultArr.length())

            // Legacy backup JSON (no parentId) restored over existing data
            // with a newer version must keep the current parent.
            val legacyJson = JSONObject().put(
                "vault",
                JSONArray().put(
                    JSONObject()
                        .put("id", site.id)
                        .put("accountId", accountId)
                        .put("itemKind", "LOGIN")
                        .put("title", "Cloud Renamed")
                        .put("usernameOrLabel", "ops")
                        .put("websiteOrApp", "cloud.test")
                        .put("secret", "fake-s2")
                        .put("notes", "")
                        .put("createdAt", site.createdAt)
                        .put("updatedAt", site.updatedAt + 10_000)
                        .put("version", site.version + 5)
                )
            )
            EncryptedBackupManager.restoreFullDatabasePayload(db, accountId, dek, legacyJson)
            val restored = db.vaultDao().findById(site.id)!!
            assertEquals("Cloud Renamed", restored.title)
            assertEquals("blank-email", restored.parentId)
        } finally {
            db.close()
        }
    }

    @Test
    fun twoDeviceLegacyMigrationProducesIdenticalInboxTimestamp() = runBlocking {
        val dbA = newDb()
        val dbB = newDb()
        try {
            // The same legacy provider login exists on both phones.
            val enc = CryptoEngine.encryptString("fake-mail-pass", dek)
            val legacy = VaultItemEntity(
                id = "legacy-login-1", accountId = accountId, parentId = "",
                itemKind = VaultItemKind.LOGIN, title = "Google",
                usernameOrLabel = "alice@gmail.com", websiteOrApp = "mail.google.com",
                secretEncrypted = enc.ciphertextBase64, secretIv = enc.ivBase64,
                totpMetaEncrypted = "", totpMetaIv = "",
                notesEncrypted = "", notesIv = "",
                createdAt = 1_000L, updatedAt = 2_000L, version = 3L
            )
            dbA.vaultDao().upsertItem(legacy)
            dbB.vaultDao().upsertItem(legacy)
            val repoA = VaultRepository(dbA.vaultDao(), scope, database = dbA)
            val repoB = VaultRepository(dbB.vaultDao(), scope, database = dbB)
            repoA.migrateLegacyItemsIfNeeded(accountId, dek)
            Thread.sleep(5L)
            repoB.migrateLegacyItemsIfNeeded(accountId, dek)

            val detId = VaultHierarchyBuilder.deterministicEmailId(accountId, "alice@gmail.com")
            val inboxA = dbA.vaultDao().findById(detId)!!
            val inboxB = dbB.vaultDao().findById(detId)!!
            assertEquals(2_000L, inboxA.updatedAt)
            assertEquals(inboxA.updatedAt, inboxB.updatedAt)
            assertEquals(inboxA.version, inboxB.version)

            // B's copy arriving at A is a re-delivery, not an overwrite.
            SyncRecordApplier(dbA).applyPulledRecords(
                listOf(SyncRecordSerializer.fromVaultItem(inboxB))
            )
            assertEquals(
                "fake-mail-pass",
                repoA.decryptItem(dbA.vaultDao().findById(detId)!!, dek).getOrNull()?.secret
            )
        } finally {
            dbA.close()
            dbB.close()
        }
    }

    @Test
    fun notificationRateCacheMergesPartialRefreshAndKeepsNewest() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        NotificationRateCache.clear(context)
        val now = 1_760_000_000_000L
        NotificationRateCache.saveRates(
            context,
            listOf(
                MarketRateEntity(AssetCatalog.USD.key, 800_000L, fetchedAt = now),
                MarketRateEntity(AssetCatalog.GOLD_18K.key, 60_000_000L, fetchedAt = now)
            )
        )
        // Partial refresh carrying only EUR must not blank USD/gold.
        NotificationRateCache.saveRates(
            context,
            listOf(MarketRateEntity(AssetCatalog.EUR.key, 900_000L, fetchedAt = now + 1_000))
        )
        var loaded = NotificationRateCache.loadRates(context)
        assertEquals(3, loaded.size)
        assertEquals(800_000L, loaded[AssetCatalog.USD.key]?.priceRial)
        assertEquals(60_000_000L, loaded[AssetCatalog.GOLD_18K.key]?.priceRial)

        // An older USD row (e.g. hydrated from DB) must not overwrite newer.
        NotificationRateCache.saveRates(
            context,
            listOf(MarketRateEntity(AssetCatalog.USD.key, 700_000L, fetchedAt = now - 60_000))
        )
        loaded = NotificationRateCache.loadRates(context)
        assertEquals(800_000L, loaded[AssetCatalog.USD.key]?.priceRial)

        // A newer USD row does replace it.
        NotificationRateCache.saveRates(
            context,
            listOf(MarketRateEntity(AssetCatalog.USD.key, 810_000L, fetchedAt = now + 60_000))
        )
        loaded = NotificationRateCache.loadRates(context)
        assertEquals(810_000L, loaded[AssetCatalog.USD.key]?.priceRial)
        NotificationRateCache.clear(context)
    }
}
