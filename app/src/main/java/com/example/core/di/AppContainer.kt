package com.example.core.di

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.*
import com.example.core.account.*
import com.example.core.config.SupabaseConfig
import com.example.core.crypto.AndroidKeystoreProvider
import com.example.core.crypto.PinLockManager
import com.example.core.data.AppSettingsStore
import com.example.core.data.LocketDatabase
import com.example.core.data.LocketSettings
import com.example.core.modules.LocketModuleDescriptor
import com.example.core.modules.ModuleRegistry
import com.example.core.sync.PlainSyncRecord
import com.example.core.sync.RoomSyncOutboxStore
import com.example.core.sync.SyncEngine
import com.example.core.sync.SyncOutboxUnavailableException
import com.example.core.sync.SyncRecordApplier
import com.example.core.sync.SyncRecordSerializer
import com.example.modules.accounting.AccountingRepository
import com.example.modules.accounting.DirectAndroidSmsSource
import com.example.modules.accounting.LockedSmsSpool
import com.example.modules.assets.MarketRatesRepository
import com.example.modules.assets.OtherAssetsRepository
import com.example.modules.notebook.NotebookRepository
import com.example.modules.vault.VaultRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manual dependency-injection container (single source of truth).
 *
 * Security lifecycle:
 * - The SQLCipher database is NOT opened at Application startup while locked.
 * - Repositories are created only when [openEncryptedSession] opens the encrypted DB
 *   using the PIN- or biometric-unwrapped 32-byte `databaseKey`.
 * - Calling [closeAndLockDatabase] immediately closes the SQLCipher handle, releases
 *   all repositories, and prevents any further reads/writes until unlocked again.
 */
class AppContainer(
    val appContext: Context,
    // Test seam only: unit/Robolectric tests must never touch the
    // live Supabase project (registering there would consume the
    // first-admin bootstrap). Production always uses the default.
    private val forceLocalBackend: Boolean = false
) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val keystoreProvider = AndroidKeystoreProvider()
    val pinLockManager = PinLockManager(appContext, keystoreProvider)
    val settingsStore = AppSettingsStore(appContext)
    val lockedSmsSpool = LockedSmsSpool(appContext, keystoreProvider)

    // Backend seam: SupabaseBackend is the real cloud backend
    // (mandatory account, first = main_admin, invite-only after).
    // LocalMockBackend remains only as the offline fallback if the
    // Supabase config is ever blanked; local data/PIN unlock work
    // offline either way.
    private val localMockBackend = LocalMockBackend(appContext)
    private val supabaseBackend = SupabaseBackend(
        sessionStore = FileSupabaseSessionStore(
            java.io.File(appContext.filesDir, "supabase"),
            keystoreProvider
        )
    )

    private val activeBackend = if (!forceLocalBackend && SupabaseConfig.isConfigured) supabaseBackend else localMockBackend
    val authPort: AuthPort = activeBackend as AuthPort
    val accountAdminPort: AccountAdminPort = activeBackend as AccountAdminPort
    val remoteStorePort: RemoteStorePort = activeBackend as RemoteStorePort
    val realtimePort: RealtimePort = activeBackend as RealtimePort
    val deviceSessionPort: DeviceSessionPort = activeBackend as DeviceSessionPort

    private val _database = MutableStateFlow<LocketDatabase?>(null)
    val databaseFlow: StateFlow<LocketDatabase?> = _database.asStateFlow()

    val database: LocketDatabase?
        get() = _database.value

    val syncEngine = SyncEngine(
        remoteStore = remoteStorePort,
        isCloudConfigured = !forceLocalBackend && SupabaseConfig.isConfigured,
        outboxStore = RoomSyncOutboxStore { _database.value?.syncDao() }
    )

    /** Invoked after a data+outbox transaction commits (never inside it). */
    @Volatile var onSyncRecordsCommitted: (() -> Unit)? = null

    @Volatile private var activeDekProvider: () -> ByteArray? = { null }
    @Volatile private var activeDeviceIdProvider: () -> String = { "local" }

    var accountingRepository: AccountingRepository? = null
        private set
    var notebookRepository: NotebookRepository? = null
        private set
    var vaultRepository: VaultRepository? = null
        private set
    var otherAssetsRepository: OtherAssetsRepository? = null
        private set
    var marketRatesRepository: MarketRatesRepository? = null
        private set
    var syncRecordApplier: SyncRecordApplier? = null
        private set

    fun bindKeyProviders(dekProvider: () -> ByteArray?, deviceIdProvider: () -> String) {
        activeDekProvider = dekProvider
        activeDeviceIdProvider = deviceIdProvider
    }

    /** H-06: backup restore enqueues every applied row through the same sync hook. */
    suspend fun enqueueSyncRecord(record: PlainSyncRecord) = enqueueIfUnlocked(record)

    /**
     * Task B (atomic data+outbox): every caller of this hook runs inside
     * the Room transaction that writes the data row (repository
     * mutations, SMS import flush, backup-restore flush, reminder
     * persist). A missing DEK therefore THROWS so the transaction rolls
     * back, instead of silently committing a change that would never
     * sync. Caller audit: repositories exist only while the DB is open
     * and the DEK is bound before open in unlock/setup/recovery;
     * reminder receivers only persist when a DB instance is open; the
     * only way to reach the throw is a lock racing an in-flight write,
     * where failing closed (rollback) is the correct outcome.
     *
     * Status refresh is deferred to after commit
     * (onTransactionCommitted / onReminderPersisted), never inside the
     * transaction.
     */
    private suspend fun enqueueIfUnlocked(record: PlainSyncRecord) {
        val dek = activeDekProvider()
            ?: throw SyncOutboxUnavailableException(
                "Account key is unavailable (locked); sync record was not queued."
            )
        syncEngine.enqueueEncrypted(
            record, dek, activeDeviceIdProvider(), refreshStatus = false
        )
    }

    /**
     * Seeds every local syncable row into the encrypted outbox (preserving its
     * existing version, updatedAt and tombstone state) so a second device that
     * signs into an existing account merges its local records upward instead of
     * leaving them orphaned on-device.
     */
    suspend fun enqueueAllLocalRecordsForSync(accountId: String) {
        val db = _database.value ?: return
        val dek = activeDekProvider() ?: return
        val deviceId = activeDeviceIdProvider()
        val records = buildList {
            db.accountingDao().getSendersIncludingDeleted(accountId).forEach {
                add(SyncRecordSerializer.fromSender(it))
            }
            db.accountingDao().getCategoriesIncludingDeleted(accountId).forEach {
                add(SyncRecordSerializer.fromCategory(it))
            }
            val allTransactions = db.accountingDao().getTransactionsIncludingDeleted(accountId)
            val approvedBankAccountIds = allTransactions
                .filter { !it.pendingApproval && !it.deleted }
                .map { it.bankAccountId }.toSet()
            db.accountingDao().getBankAccountsIncludingDeleted(accountId)
                .filter { it.deleted || it.id in approvedBankAccountIds }
                .forEach { add(SyncRecordSerializer.fromBankAccount(it)) }
            allTransactions.filter { !it.pendingApproval }
                .forEach { add(SyncRecordSerializer.fromTransaction(it)) }
            db.assetsDao().getOtherAssetsIncludingDeleted(accountId).forEach {
                add(SyncRecordSerializer.fromOtherAsset(it))
            }
            db.notebookDao().getDebtsIncludingDeleted(accountId).forEach {
                add(SyncRecordSerializer.fromDebt(it))
            }
            db.notebookDao().getPaymentsOnce(accountId).forEach {
                add(SyncRecordSerializer.fromDebtPayment(it))
            }
            db.notebookDao().getRemindersIncludingDeleted(accountId).forEach {
                add(SyncRecordSerializer.fromReminder(it))
            }
            db.notebookDao().getNotesIncludingDeleted(accountId).forEach {
                add(SyncRecordSerializer.fromNote(it))
            }
            db.vaultDao().getVaultItemsIncludingDeleted(accountId).forEach {
                add(SyncRecordSerializer.fromVaultItem(it))
            }
            if (settingsStore.settings.value.settingsSyncUpdatedAt > 0L) {
                add(SyncRecordSerializer.fromSettings(accountId, settingsStore.settings.value))
            }
            com.example.modules.accounting.CategoryRuleStore.parseAll(
                settingsStore.settings.value.categoryRulesJson
            ).forEach { rule ->
                add(SyncRecordSerializer.fromCategoryRule(accountId, rule))
            }
        }
        records.forEach { syncEngine.enqueueEncrypted(it, dek, deviceId, refreshStatus = false) }
    }

    /** Encrypts and queues the current syncable user preferences in the outbox. */
    suspend fun enqueueSettingsForSync(accountId: String, settings: LocketSettings = settingsStore.settings.value) {
        val dek = activeDekProvider() ?: return
        val deviceId = activeDeviceIdProvider()
        syncEngine.enqueueEncrypted(
            SyncRecordSerializer.fromSettings(accountId, settings),
            dek,
            deviceId,
            refreshStatus = true
        )
    }

    /** Encrypts and queues a single category rule (or tombstone) in the outbox. */
    suspend fun enqueueCategoryRuleForSync(
        accountId: String,
        rule: com.example.modules.accounting.CategoryRule
    ) {
        val dek = activeDekProvider() ?: return
        val deviceId = activeDeviceIdProvider()
        syncEngine.enqueueEncrypted(
            SyncRecordSerializer.fromCategoryRule(accountId, rule),
            dek,
            deviceId,
            refreshStatus = true
        )
    }

    /**
     * C-01: Re-enqueues all local other_asset rows once after the server
     * schema migration enables syncing them, so nothing created earlier is lost.
     */
    suspend fun enqueueAllOtherAssetsForSync(accountId: String): Int {
        val db = _database.value ?: return 0
        val dek = activeDekProvider() ?: return 0
        val deviceId = activeDeviceIdProvider()
        val assets = db.assetsDao().getOtherAssetsIncludingDeleted(accountId)
        assets.forEach { syncEngine.enqueueEncrypted(SyncRecordSerializer.fromOtherAsset(it), dek, deviceId, refreshStatus = false) }
        return assets.size
    }

    /** Opens the SQLCipher database for [accountId] with [databaseKey] and constructs module repositories. */
    fun openEncryptedDatabase(databaseKey: ByteArray, accountId: String? = null): LocketDatabase {
        val db = LocketDatabase.openEncrypted(appContext, databaseKey, accountId)
        if (_database.value !== db) {
            _database.value = db
            val syncHook: suspend (PlainSyncRecord) -> Unit = { record -> enqueueIfUnlocked(record) }
            // Task B: the hook enqueues inside the mutation transaction
            // with refreshStatus=false; the pending/quarantine counts are
            // refreshed once, after the outermost transaction commits.
            val onTransactionCommitted: (suspend () -> Unit)? = accountId?.let { accId ->
                suspend {
                    syncEngine.refreshStatus(accId)
                    onSyncRecordsCommitted?.invoke()
                }
            }
            accountingRepository = AccountingRepository(
                accountingDao = db.accountingDao(),
                alertsDao = db.alertsDao(),
                smsSource = DirectAndroidSmsSource(appContext),
                onRecordChanged = syncHook,
                // M-03: imports run in one Room transaction.
                database = db,
                onTransactionCommitted = onTransactionCommitted,
                userCategoryRulesProvider = {
                    com.example.modules.accounting.CategoryRuleStore.parse(
                        settingsStore.settings.value.categoryRulesJson
                    )
                }
            )
            // M-04: reminder writes from broadcast receivers (fire, snooze,
            // boot reconcile) enqueue sync records through the same hook
            // the repositories use, instead of writing the DAO silently.
            com.example.core.notifications.LocketNotifications.onReminderChanged =
                { reminder ->
                    enqueueIfUnlocked(
                        SyncRecordSerializer.fromReminder(reminder)
                    )
                }
            com.example.core.notifications.LocketNotifications.onReminderPersisted =
                { reminder ->
                    syncEngine.refreshStatus(reminder.accountId)
                    onSyncRecordsCommitted?.invoke()
                }
            val reminderScheduler = object : com.example.modules.notebook.ReminderScheduler {
                override fun schedule(reminder: com.example.core.data.ReminderEntity) {
                    com.example.core.notifications.LocketNotifications.scheduleReminderAlarm(appContext, reminder)
                }
                override fun cancel(reminderId: String) {
                    com.example.core.notifications.LocketNotifications.cancelReminderAlarm(appContext, reminderId)
                }
            }
            notebookRepository = NotebookRepository(
                notebookDao = db.notebookDao(),
                accountingDao = db.accountingDao(),
                alertsDao = db.alertsDao(),
                onRecordChanged = syncHook,
                reminderScheduler = reminderScheduler,
                database = db,
                onTransactionCommitted = onTransactionCommitted
            )
            vaultRepository = VaultRepository(
                vaultDao = db.vaultDao(),
                appScope = appScope,
                onRecordChanged = syncHook,
                database = db,
                onTransactionCommitted = onTransactionCommitted
            )
            otherAssetsRepository = OtherAssetsRepository(
                assetsDao = db.assetsDao(),
                onRecordChanged = syncHook,
                database = db,
                onTransactionCommitted = onTransactionCommitted
            )
            marketRatesRepository = MarketRatesRepository(
                assetsDao = db.assetsDao(),
                onRatesUpdated = { updatedRates ->
                    com.example.core.notifications.NotificationRateCache.saveRates(appContext, updatedRates)
                    val s = settingsStore.settings.value
                    if (s.setupCompleted && s.smsTrackingEnabled) {
                        com.example.core.notifications.LocketNotifications.syncPersistentStatusNotification(
                            appContext,
                            enabled = true
                        )
                        val latest = com.example.core.notifications.NotificationRateCache.getLatestFetchedAt(appContext)
                        val delayMs = com.example.modules.assets.PublicRateRefresher.computeNextDelayMs(
                            latest,
                            System.currentTimeMillis()
                        )
                        com.example.modules.assets.MarketRatesRefreshScheduler.scheduleNext(
                            appContext,
                            delayMs = delayMs,
                            replace = true
                        )
                    }
                },
                onAttemptStarted = { ts ->
                    com.example.core.notifications.NotificationRateCache.setLastAttemptAt(appContext, ts)
                },
                externalAttemptProvider = {
                    com.example.core.notifications.NotificationRateCache.getLastAttemptAt(appContext)
                }
            )
            syncRecordApplier = SyncRecordApplier(db, reminderScheduler, settingsStore)
        }
        return db
    }

    /** Closes the encrypted database handle and drops repository references on lock/sign-out. */
    fun closeAndLockDatabase() {
        com.example.core.notifications.LocketNotifications.onReminderChanged = null
        com.example.core.notifications.LocketNotifications.onReminderPersisted = null
        accountingRepository = null
        notebookRepository = null
        vaultRepository = null
        otherAssetsRepository = null
        marketRatesRepository = null
        syncRecordApplier = null
        _database.value = null
        LocketDatabase.closeAndRelease()
    }

    /** Pluggable module registry — new modules can be added here without rewriting existing ones. */
    val moduleRegistry = ModuleRegistry(
        listOf(
            object : LocketModuleDescriptor {
                override val moduleId = "home"
                override val titleFa = "خانه"
                override val route = "home"
                override val icon = Icons.Rounded.Home
                override val order = 0
            },
            object : LocketModuleDescriptor {
                override val moduleId = "accounting"
                override val titleFa = "حسابداری"
                override val route = "accounting"
                override val icon = Icons.Rounded.AccountBalanceWallet
                override val order = 1
                override val syncRecordTypes = listOf(
                    SyncRecordSerializer.TYPE_BANK_SENDER,
                    SyncRecordSerializer.TYPE_BANK_ACCOUNT,
                    SyncRecordSerializer.TYPE_BANK_TRANSACTION,
                    SyncRecordSerializer.TYPE_CATEGORY,
                    SyncRecordSerializer.TYPE_CATEGORY_RULE,
                    SyncRecordSerializer.TYPE_OTHER_ASSET
                )
                override val backupSectionKeys = listOf("transactions", "otherAssets", "categoryRules")
                override val settingsSummaryFa = "دریافت مستقیم پیامک، تأیید فرستنده، آستانه کارمزد ۵٬۰۰۰ تومان"
            },
            object : LocketModuleDescriptor {
                override val moduleId = "notebook"
                override val titleFa = "دفترچه"
                override val route = "notebook"
                override val icon = Icons.AutoMirrored.Rounded.MenuBook
                override val order = 2
                override val syncRecordTypes = listOf(
                    SyncRecordSerializer.TYPE_NOTE,
                    SyncRecordSerializer.TYPE_REMINDER,
                    SyncRecordSerializer.TYPE_DEBT,
                    SyncRecordSerializer.TYPE_DEBT_PAYMENT
                )
                override val backupSectionKeys = listOf("notes", "reminders", "debts")
                override val settingsSummaryFa = "یادداشت رمزنگاری‌شده، یادآورها و ساعت سکوت (دارو معاف)"
            },
            object : LocketModuleDescriptor {
                override val moduleId = "vault"
                override val titleFa = "گاوصندوق"
                override val route = "vault"
                override val icon = Icons.Rounded.Shield
                override val order = 3
                override val syncRecordTypes = listOf(SyncRecordSerializer.TYPE_VAULT_ITEM)
                override val backupSectionKeys = listOf("vault")
                override val settingsSummaryFa = "مسدودسازی اسکرین‌شات و پاک‌سازی خودکار کلیپ‌بورد"
            },
            object : LocketModuleDescriptor {
                override val moduleId = "settings"
                override val titleFa = "تنظیمات"
                override val route = "settings"
                override val icon = Icons.Rounded.Settings
                override val order = 4
                override val syncRecordTypes = listOf(SyncRecordSerializer.TYPE_SETTINGS)
                override val settingsSummaryFa = "ظاهر، حریم خصوصی، ساعت سکوت و ترجیحات همگام‌سازی‌شده"
            }
        )
    )
}
