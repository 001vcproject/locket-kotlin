package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.LocketApplication
import com.example.core.account.*
import com.example.core.backup.BackupPreview
import com.example.core.backup.EncryptedBackupManager
import com.example.core.config.SupabaseConfig
import com.example.core.data.*
import com.example.core.modules.ModuleAttentionItem
import com.example.core.modules.ModuleSearchHit
import com.example.core.notifications.LocketNotifications
import com.example.core.util.*
import com.example.modules.accounting.*
import com.example.modules.notebook.*
import com.example.modules.vault.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import javax.crypto.Cipher

enum class AppGateState { SETUP_REQUIRED, LOCKED, UNLOCKED }

data class SearchHit(
    val title: String,
    val subtitle: String,
    val moduleLabel: String,
    val targetRoute: String
)

data class AttentionItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val targetRoute: String,
    val isUrgent: Boolean = false
)

@OptIn(ExperimentalCoroutinesApi::class)
class LocketViewModel(application: Application) : AndroidViewModel(application) {
    val container = (application as LocketApplication).container
    val settingsStore = container.settingsStore
    val settings: StateFlow<LocketSettings> = settingsStore.settings
    val pinLock = container.pinLockManager
    val syncStatus: StateFlow<SyncStatus> = container.syncEngine.status

    private val _importProgress = MutableStateFlow(ImportProgress())
    val importProgress: StateFlow<ImportProgress> = _importProgress.asStateFlow()

    private val _gate = MutableStateFlow(computeInitialGate())
    val gate: StateFlow<AppGateState> = _gate.asStateFlow()

    private val _activeDek = MutableStateFlow<ByteArray?>(null)
    val activeDek: StateFlow<ByteArray?> = _activeDek.asStateFlow()

    @Volatile private var activeDbKey: ByteArray? = null

    private val _profile = MutableStateFlow<AccountProfile?>(null)
    val profile: StateFlow<AccountProfile?> = _profile.asStateFlow()

    private val _pendingRecoveryKey = MutableStateFlow<String?>(null)
    val pendingRecoveryKey: StateFlow<String?> = _pendingRecoveryKey.asStateFlow()

    private val _currentTab = MutableStateFlow("home")
    val currentTab: StateFlow<String> = _currentTab.asStateFlow()

    private val _toastMessage = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toastMessage: SharedFlow<String> = _toastMessage.asSharedFlow()

    private val _incomingSharedSms = MutableStateFlow<String?>(null)
    val incomingSharedSms: StateFlow<String?> = _incomingSharedSms.asStateFlow()

    private val _vaultRevealEpoch = MutableStateFlow(0L)
    val vaultRevealEpoch: StateFlow<Long> = _vaultRevealEpoch.asStateFlow()

    private val _invites = MutableStateFlow<List<InviteRecord>>(emptyList())
    val invites: StateFlow<List<InviteRecord>> = _invites.asStateFlow()

    private val _devices = MutableStateFlow<List<DeviceSession>>(emptyList())
    val devices: StateFlow<List<DeviceSession>> = _devices.asStateFlow()

    private val _linkSuggestions = MutableStateFlow<List<LinkSuggestion>>(emptyList())
    val linkSuggestions: StateFlow<List<LinkSuggestion>> = _linkSuggestions.asStateFlow()

    private val _hasAnyAccount = MutableStateFlow(false)
    val hasAnyAccount: StateFlow<Boolean> = _hasAnyAccount.asStateFlow()

    private val dbAndAccountFlow = combine(
        container.databaseFlow,
        settings.map { it.activeAccountId.orEmpty() }.distinctUntilChanged()
    ) { db, id -> db to id }

    val bankAccounts: StateFlow<List<BankAccountEntity>> = dbAndAccountFlow
        .flatMapLatest { (db, id) ->
            if (db == null || id.isEmpty()) flowOf(emptyList()) else db.accountingDao().observeBankAccounts(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val senders: StateFlow<List<BankSenderEntity>> = dbAndAccountFlow
        .flatMapLatest { (db, id) ->
            if (db == null || id.isEmpty()) flowOf(emptyList()) else db.accountingDao().observeSenders(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val transactions: StateFlow<List<BankTransactionEntity>> = dbAndAccountFlow
        .flatMapLatest { (db, id) ->
            if (db == null || id.isEmpty()) flowOf(emptyList()) else db.accountingDao().observeTransactions(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val categories: StateFlow<List<CategoryEntity>> = dbAndAccountFlow
        .flatMapLatest { (db, id) ->
            if (db == null || id.isEmpty()) flowOf(emptyList()) else db.accountingDao().observeCategories(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val reviewQueue: StateFlow<List<ReviewQueueEntity>> = dbAndAccountFlow
        .flatMapLatest { (db, id) ->
            if (db == null || id.isEmpty()) flowOf(emptyList()) else db.accountingDao().observeReviewQueue(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val discrepancies: StateFlow<List<DiscrepancyEntity>> = dbAndAccountFlow
        .flatMapLatest { (db, id) ->
            if (db == null || id.isEmpty()) flowOf(emptyList()) else db.accountingDao().observeDiscrepancies(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val notes: StateFlow<List<NoteEntity>> = dbAndAccountFlow
        .flatMapLatest { (db, id) ->
            if (db == null || id.isEmpty()) flowOf(emptyList()) else db.notebookDao().observeNotes(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val reminders: StateFlow<List<ReminderEntity>> = dbAndAccountFlow
        .flatMapLatest { (db, id) ->
            if (db == null || id.isEmpty()) flowOf(emptyList()) else db.notebookDao().observeReminders(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val debts: StateFlow<List<DebtEntity>> = dbAndAccountFlow
        .flatMapLatest { (db, id) ->
            if (db == null || id.isEmpty()) flowOf(emptyList()) else db.notebookDao().observeDebts(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val debtPayments: StateFlow<List<DebtPaymentEntity>> = dbAndAccountFlow
        .flatMapLatest { (db, id) ->
            if (db == null || id.isEmpty()) flowOf(emptyList()) else db.notebookDao().observeDebtPayments(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val vaultItems: StateFlow<List<VaultItemEntity>> = dbAndAccountFlow
        .flatMapLatest { (db, id) ->
            if (db == null || id.isEmpty()) flowOf(emptyList()) else db.vaultDao().observeVaultItems(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val alerts: StateFlow<List<AppAlertEntity>> = dbAndAccountFlow
        .flatMapLatest { (db, id) ->
            if (db == null || id.isEmpty()) flowOf(emptyList()) else db.alertsDao().observeAlerts(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        container.bindKeyProviders(
            dekProvider = { _activeDek.value },
            deviceIdProvider = { settings.value.activeDeviceId ?: "local" }
        )
        registerBuiltInModuleHooks()
        viewModelScope.launch {
            _hasAnyAccount.value = container.authPort.hasAnyAccount()
            refreshProfileAndAdminState()
        }
        // Mirror AccountingRepository import progress whenever DB session opens
        viewModelScope.launch {
            container.databaseFlow.collectLatest { db ->
                if (db != null) {
                    container.accountingRepository?.importProgress?.collect { p ->
                        _importProgress.value = p
                    }
                }
            }
        }
        // Recompute link suggestions whenever transactions or debts change
        viewModelScope.launch {
            combine(dbAndAccountFlow, transactions, debts) { (_, id), txs, ds -> Triple(id, txs, ds) }
                .collectLatest { (id, txs, ds) ->
                    val repo = container.notebookRepository
                    if (id.isNotEmpty() && repo != null) {
                        _linkSuggestions.value = repo.computeLinkSuggestions(id, txs, ds)
                    } else {
                        _linkSuggestions.value = emptyList()
                    }
                }
        }
    }

    private fun computeInitialGate(): AppGateState {
        val s = settingsStore.settings.value
        val accId = s.activeAccountId
        return when {
            !s.setupCompleted || accId.isNullOrEmpty() || !pinLock.hasPin || !pinLock.hasPinWrappedKeys(accId) ->
                AppGateState.SETUP_REQUIRED
            else -> AppGateState.LOCKED
        }
    }

    fun selectTab(tab: String) {
        _currentTab.value = tab
    }

    fun emitToast(msg: String) {
        _toastMessage.tryEmit(msg)
    }

    fun setIncomingSharedSms(text: String?) {
        if (text.isNullOrBlank()) {
            _incomingSharedSms.value = null
            return
        }
        if (_gate.value != AppGateState.UNLOCKED || container.database == null) {
            // Queue safely in encrypted locked-state spool so nothing touches plaintext disk while locked
            viewModelScope.launch(Dispatchers.IO) {
                container.lockedSmsSpool.enqueue(RawSmsInput("BANK", text, System.currentTimeMillis()))
                emitToast("پیامک به‌صورت رمزنگاری‌شده صف شد و پس از بازگشایی قفل بررسی می‌شود.")
            }
        } else {
            _incomingSharedSms.value = text
        }
    }

    fun clearIncomingSharedSms() {
        _incomingSharedSms.value = null
    }

    fun onAppBackgrounded() {
        _vaultRevealEpoch.value = System.currentTimeMillis() // Immediately hide revealed Vault secrets
        pinLock.markBackgrounded()
        container.realtimePort.stop()
    }

    fun onAppForegrounded() {
        val s = settingsStore.settings.value
        if (s.setupCompleted && !s.activeAccountId.isNullOrEmpty() && pinLock.hasPin) {
            if (_gate.value == AppGateState.UNLOCKED && pinLock.shouldAutoLockOnForeground()) {
                lockNow()
            }
        }
        if (s.setupCompleted && s.smsTrackingEnabled) {
            LocketNotifications.syncPersistentStatusNotification(getApplication(), true)
        }
        container.realtimePort.startForeground()
    }

    fun lockNow() {
        _activeDek.value?.fill(0)
        _activeDek.value = null
        activeDbKey?.fill(0)
        activeDbKey = null
        container.closeAndLockDatabase()
        _currentTab.value = "home" // Clearing navigation stack prevents back-bypass
        _gate.value = AppGateState.LOCKED
    }

    // ---- Setup Wizard (Permissions -> Account -> Recovery Key -> PIN/DB Key -> Import/Approval) ----

    fun advanceSetupStep(nextStep: Int) {
        settingsStore.update { it.copy(setupStepIndex = nextStep.coerceIn(0, 5)) }
    }

    fun confirmBatteryGuide() {
        settingsStore.update { it.copy(batteryGuideConfirmed = true) }
    }

    fun confirmXiaomiAutostart() {
        settingsStore.update { it.copy(xiaomiAutostartConfirmed = true) }
    }

    fun deferPermissions() {
        settingsStore.update { it.copy(permissionsDeferred = true, setupStepIndex = maxOf(it.setupStepIndex, 1)) }
    }

    fun registerLocalAccount(
        displayName: String,
        email: String,
        password: String,
        inviteCode: String?,
        onResult: (AppError?) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = container.authPort.register(
                email = email,
                password = password,
                displayName = displayName,
                inviteCode = inviteCode,
                deviceName = android.os.Build.MODEL ?: "گوشی اندروید"
            )
            when (res) {
                is AppResult.Ok -> {
                    val (session, recoveryKey) = res.value
                    val dbKey = activeDbKey ?: pinLock.generateDatabaseKey().also { activeDbKey = it }
                    _activeDek.value = session.dek
                    _profile.value = session.profile
                    _pendingRecoveryKey.value = recoveryKey
                    _hasAnyAccount.value = true
                    settingsStore.update {
                        it.copy(
                            activeAccountId = session.profile.id,
                            activeDeviceId = session.deviceId,
                            setupStepIndex = maxOf(it.setupStepIndex, 2)
                        )
                    }
                    // Open SQLCipher DB immediately with the freshly generated 32-byte key
                    // (it will be cryptographically wrapped by the user's PIN in step 3 before setup completes)
                    runCatching {
                        container.openEncryptedDatabase(dbKey)
                        container.accountingRepository?.ensureDefaultCategories(session.profile.id)
                    }
                    refreshProfileAndAdminState()
                    onResult(null)
                }
                is AppResult.Err -> onResult(res.error)
            }
        }
    }

    fun signInLocalAccount(
        email: String,
        password: String,
        wipePreviousIfDifferent: Boolean = false,
        onResult: (AppError?) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val prevId = settings.value.activeAccountId
            val res = container.authPort.signIn(
                email = email,
                password = password,
                deviceName = android.os.Build.MODEL ?: "گوشی اندروید"
            )
            when (res) {
                is AppResult.Ok -> {
                    val session = res.value
                    val dbKey = activeDbKey ?: pinLock.generateDatabaseKey().also { activeDbKey = it }
                    if (wipePreviousIfDifferent && prevId != null && prevId != session.profile.id) {
                        pinLock.clearAccountKeys(prevId)
                    }
                    _activeDek.value = session.dek
                    _profile.value = session.profile
                    settingsStore.update {
                        it.copy(
                            activeAccountId = session.profile.id,
                            activeDeviceId = session.deviceId,
                            setupStepIndex = maxOf(it.setupStepIndex, if (_pendingRecoveryKey.value != null) 2 else 3)
                        )
                    }
                    runCatching {
                        container.openEncryptedDatabase(dbKey)
                        container.accountingRepository?.ensureDefaultCategories(session.profile.id)
                    }
                    refreshProfileAndAdminState()
                    onResult(null)
                }
                is AppResult.Err -> onResult(res.error)
            }
        }
    }

    fun confirmRecoveryKeySaved() {
        _pendingRecoveryKey.value = null
        settingsStore.update { it.copy(setupStepIndex = maxOf(it.setupStepIndex, 3)) }
    }

    fun setupPin(pin: String, onResult: (AppError?) -> Unit) {
        val accId = settings.value.activeAccountId
        val dek = _activeDek.value
        if (accId == null || dek == null) {
            onResult(AppError.Validation("ابتدا حساب کاربری محلی را بسازید یا وارد شوید."))
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val setRes = pinLock.setPin(pin)
            if (setRes is AppResult.Err) {
                onResult(setRes.error)
                return@launch
            }
            val dbKey = activeDbKey ?: pinLock.generateDatabaseKey().also { activeDbKey = it }
            when (val wrapRes = pinLock.storePinWrappedKeys(accId, pin, dek, dbKey)) {
                is AppResult.Ok -> {
                    runCatching {
                        container.openEncryptedDatabase(dbKey)
                        container.accountingRepository?.ensureDefaultCategories(accId)
                        container.syncEngine.refreshStatus(accId)
                    }
                    settingsStore.update { it.copy(setupStepIndex = maxOf(it.setupStepIndex, 4)) }
                    onResult(null)
                }
                is AppResult.Err -> onResult(wrapRes.error)
            }
        }
    }

    fun finishSetup() {
        settingsStore.update { it.copy(setupCompleted = true, setupStepIndex = 5) }
        LocketNotifications.syncPersistentStatusNotification(getApplication(), settings.value.smsTrackingEnabled)
        _gate.value = if (_activeDek.value != null && container.database != null) AppGateState.UNLOCKED else AppGateState.LOCKED
    }

    // ---- Unlock & Biometric ----

    fun unlockWithPin(pin: String, onResult: (Boolean, String?) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val accId = settings.value.activeAccountId
            if (accId == null) {
                onResult(false, "حساب فعالی یافت نشد.")
                return@launch
            }
            when (val res = pinLock.unlockKeysWithPin(accId, pin)) {
                is AppResult.Ok -> {
                    val devId = settings.value.activeDeviceId
                    if (devId != null && container.deviceSessionPort.isDeviceRevoked(accId, devId)) {
                        res.value.zeroize()
                        onResult(false, AppError.DeviceRevoked.userMessageFa)
                        return@launch
                    }
                    val opened = openUnlockedSession(accId, res.value.accountDek, res.value.databaseKey)
                    if (opened) onResult(true, null) else onResult(false, AppError.EncryptionFailed.userMessageFa)
                }
                is AppResult.Err -> {
                    val waitSec = ((pinLock.remainingLockoutMs() + 999L) / 1000L).toInt()
                    val msg = if (waitSec > 0) {
                        "پین اشتباه است. لطفاً ${PersianFormat.formatInt(waitSec)} ثانیه صبر کنید."
                    } else if (res.error is AppError.WrongCredentials) {
                        "پین واردشده نادرست است."
                    } else {
                        res.error.userMessageFa
                    }
                    onResult(false, msg)
                }
            }
        }
    }

    /** Verifies PIN without re-opening the database or draining spool (used by in-app PIN gates). */
    fun verifyPinOnly(pin: String, onResult: (Boolean, String?) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = pinLock.verifyPin(pin)) {
                is AppResult.Ok -> {
                    if (res.value) {
                        onResult(true, null)
                    } else {
                        val waitSec = ((pinLock.remainingLockoutMs() + 999L) / 1000L).toInt()
                        val msg = if (waitSec > 0) {
                            "پین اشتباه است. لطفاً ${PersianFormat.formatInt(waitSec)} ثانیه صبر کنید."
                        } else {
                            "پین واردشده نادرست است."
                        }
                        onResult(false, msg)
                    }
                }
                is AppResult.Err -> onResult(false, res.error.userMessageFa)
            }
        }
    }

    fun unlockWithBiometricCipher(authenticatedCipher: Cipher, onResult: (Boolean, String?) -> Unit) {
        val accId = settings.value.activeAccountId ?: return onResult(false, "حساب فعالی یافت نشد.")
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = pinLock.finishBiometricUnlock(accId, authenticatedCipher)) {
                is AppResult.Ok -> {
                    val opened = openUnlockedSession(accId, res.value.accountDek, res.value.databaseKey)
                    if (opened) onResult(true, null) else onResult(false, AppError.EncryptionFailed.userMessageFa)
                }
                is AppResult.Err -> onResult(false, res.error.userMessageFa)
            }
        }
    }

    private suspend fun openUnlockedSession(accountId: String, dek: ByteArray, dbKey: ByteArray): Boolean {
        return try {
            _activeDek.value = dek
            activeDbKey = dbKey
            container.openEncryptedDatabase(dbKey)
            container.syncEngine.refreshStatus(accountId)
            drainLockedSmsSpool(accountId)
            refreshProfileAndAdminState()
            _gate.value = AppGateState.UNLOCKED
            true
        } catch (_: Throwable) {
            dek.fill(0)
            dbKey.fill(0)
            _activeDek.value = null
            activeDbKey = null
            false
        }
    }

    private suspend fun drainLockedSmsSpool(accountId: String) {
        val repo = container.accountingRepository ?: return
        val queued = container.lockedSmsSpool.drainAll()
        if (queued.isEmpty()) return
        val result = repo.importMessages(
            accountId = accountId,
            messages = queued,
            windowSinceMillis = 0L,
            detectInternalTransfers = settings.value.detectInternalTransfers,
            autoSuggest = settings.value.autoCategorySuggestions,
            onTxRecorded = { tx ->
                if (settings.value.silentTransactionNotifications) {
                    LocketNotifications.showSilentTransactionNotification(getApplication(), tx.id)
                }
            }
        )
        if (result.addedTransactions > 0 || result.queuedForReview > 0) {
            emitToast("${PersianFormat.formatInt(result.addedTransactions)} تراکنش از صف رمزنگاری‌شده پردازش شد.")
        }
    }

    fun enrollBiometricWithCipher(authenticatedCipher: Cipher) {
        val accId = settings.value.activeAccountId ?: return
        val dek = _activeDek.value ?: return
        val dbKey = activeDbKey ?: return
        runCatching {
            pinLock.finishBiometricEnrollment(accId, dek, dbKey, authenticatedCipher)
            settingsStore.update { it.copy(fingerprintEnabled = true) }
            emitToast("بازگشایی با اثر انگشت فعال شد.")
        }.onFailure {
            emitToast("فعال‌سازی اثر انگشت انجام نشد.")
        }
    }

    fun disableFingerprint() {
        pinLock.fingerprintEnabled = false
        settingsStore.update { it.copy(fingerprintEnabled = false) }
    }

    // ---- Accounting Actions ----

    fun computeMonthlyReport(
        year: Int,
        month: Int,
        txs: List<BankTransactionEntity>,
        cats: List<CategoryEntity>
    ): MonthlyReport = container.accountingRepository?.computeMonthlyReport(year, month, txs, cats)
        ?: MonthlyReport(year, month, 0L, 0L, 0L, 0L, 0L, 0L, 0L, emptyList(), emptyList(), emptyList())

    fun importSmsTextBlock(sender: String, rawText: String, onDone: (ImportProgress) -> Unit = {}) {
        val accId = settings.value.activeAccountId ?: return
        val repo = container.accountingRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val result = repo.ingestRawTextBlock(
                accountId = accId,
                defaultSender = sender,
                rawBlock = rawText,
                onTxRecorded = { tx ->
                    if (settings.value.silentTransactionNotifications) {
                        LocketNotifications.showSilentTransactionNotification(getApplication(), tx.id)
                    }
                }
            )
            onDone(result)
        }
    }

    fun importLastThreeMonthsSms(onDone: (ImportProgress) -> Unit = {}) {
        val accId = settings.value.activeAccountId ?: return
        val repo = container.accountingRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val since = System.currentTimeMillis() - DirectAndroidSmsSource.THREE_MONTHS_MS
            val messages = repo.smsSource.readMessagesInWindow(since)
            if (messages.isEmpty()) {
                val empty = ImportProgress(active = false, processed = 0, total = 0, finished = true)
                _importProgress.value = empty
                emitToast("پیامکی در بازه ۳ ماه اخیر یافت نشد یا مجوز خواندن پیامک داده نشده است.")
                onDone(empty)
                return@launch
            }
            val result = repo.importMessages(
                accountId = accId,
                messages = messages,
                windowSinceMillis = since,
                detectInternalTransfers = settings.value.detectInternalTransfers,
                autoSuggest = settings.value.autoCategorySuggestions,
                onTxRecorded = { tx ->
                    if (settings.value.silentTransactionNotifications) {
                        LocketNotifications.showSilentTransactionNotification(getApplication(), tx.id)
                    }
                }
            )
            onDone(result)
        }
    }

    fun cancelSmsImport() {
        container.accountingRepository?.cancelImport()
    }

    fun approveSender(sender: BankSenderEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            container.accountingRepository?.approveSender(sender)
            emitToast("فرستنده «${sender.senderAddress}» تأیید شد.")
        }
    }

    fun rejectSender(sender: BankSenderEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            container.accountingRepository?.rejectSender(sender)
            emitToast("فرستنده به فهرست ردشده‌ها منتقل شد.")
        }
    }

    fun revokeSender(sender: BankSenderEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            container.accountingRepository?.revokeSender(sender)
            emitToast("تأیید فرستنده لغو شد و تاریخچه قبلی حفظ گردید.")
        }
    }

    fun updateBankAccount(acc: BankAccountEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            container.accountingRepository?.updateBankAccount(acc)
            emitToast("تغییرات حساب ذخیره شد.")
        }
    }

    fun updateTransaction(tx: BankTransactionEntity, categoryId: String?, reason: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.accountingRepository?.updateTransactionDetails(tx, categoryId, reason)
            emitToast("جزئیات تراکنش ذخیره شد.")
        }
    }

    fun acceptSuggestion(tx: BankTransactionEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            container.accountingRepository?.acceptSuggestedCategory(tx)
            emitToast("دسته‌بندی پیشنهادی تأیید شد.")
        }
    }

    fun unmarkInternalTransfer(txId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.accountingRepository?.unmarkInternalTransfer(txId)
            emitToast("از حالت انتقال داخلی خارج شد.")
        }
    }

    fun confirmAdjustment(disc: DiscrepancyEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            container.accountingRepository?.confirmDiscrepancyAdjustment(disc)
            emitToast("تعدیل خنثی تراز با تأیید شما ثبت شد.")
        }
    }

    fun addCategory(nameFa: String, kind: String) {
        val accId = settings.value.activeAccountId ?: return
        val repo = container.accountingRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            when (val r = repo.addCategory(accId, nameFa, kind)) {
                is AppResult.Ok -> emitToast("دسته‌بندی اضافه شد.")
                is AppResult.Err -> emitToast(r.error.userMessageFa)
            }
        }
    }

    // ---- Notebook Actions ----

    fun computePerPersonPositions(debtList: List<DebtEntity>): List<PersonNetPosition> =
        container.notebookRepository?.computePerPersonPositions(debtList) ?: emptyList()

    fun decryptNoteSafe(note: NoteEntity): DecryptedNote {
        val dek = _activeDek.value ?: return DecryptedNote(note, "", emptyList())
        val repo = container.notebookRepository ?: return DecryptedNote(note, "", emptyList())
        return repo.decryptNote(note, dek)
    }

    fun saveNote(
        existing: NoteEntity? = null,
        title: String,
        noteType: String,
        bodyText: String = "",
        checklistItems: List<ChecklistItem> = emptyList(),
        onSaved: (NoteEntity) -> Unit = {}
    ) {
        val accId = settings.value.activeAccountId ?: return
        val dek = _activeDek.value ?: return
        val repo = container.notebookRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val saved = repo.saveNote(accId, dek, existing, title, noteType, bodyText, checklistItems)
            onSaved(saved)
        }
    }

    fun toggleNotePin(note: NoteEntity) { viewModelScope.launch(Dispatchers.IO) { container.notebookRepository?.togglePin(note) } }
    fun toggleNoteArchive(note: NoteEntity) { viewModelScope.launch(Dispatchers.IO) { container.notebookRepository?.toggleArchive(note) } }
    fun trashNote(note: NoteEntity) { viewModelScope.launch(Dispatchers.IO) { container.notebookRepository?.moveToTrash(note) } }
    fun restoreNote(note: NoteEntity) { viewModelScope.launch(Dispatchers.IO) { container.notebookRepository?.restoreFromTrash(note) } }
    fun deleteNoteForever(note: NoteEntity) { viewModelScope.launch(Dispatchers.IO) { container.notebookRepository?.deleteNoteForever(note) } }

    fun saveReminder(
        title: String,
        kind: ReminderKind,
        date: JalaliDate,
        hour: Int,
        minute: Int,
        recurrence: String,
        customDays: Int = 0,
        advanceMin: Int = 0,
        amountToman: Long? = null,
        birthYear: Int? = null,
        notes: String = "",
        onDone: (AppError?) -> Unit = {}
    ) {
        val accId = settings.value.activeAccountId ?: return
        val repo = container.notebookRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val res = repo.saveReminder(
                accountId = accId, title = title, kind = kind, date = date, hour = hour, minute = minute,
                recurrence = recurrence, customDays = customDays, advanceNoticeMinutes = advanceMin,
                amountRial = amountToman?.let { Money.tomanToRial(it) }, birthYearJalali = birthYear, notes = notes
            )
            when (res) {
                is AppResult.Ok -> {
                    LocketNotifications.scheduleReminderAlarm(getApplication(), res.value)
                    emitToast("یادآور ذخیره شد.")
                    onDone(null)
                }
                is AppResult.Err -> onDone(res.error)
            }
        }
    }

    fun snoozeReminder(r: ReminderEntity, minutes: Int) {
        val repo = container.notebookRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val updated = repo.snoozeReminder(r, minutes)
            LocketNotifications.scheduleReminderAlarm(getApplication(), updated)
            emitToast("یادآور به تعویق افتاد.")
        }
    }

    fun completeReminder(r: ReminderEntity) {
        val repo = container.notebookRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val updated = repo.completeOrAdvanceReminder(r)
            LocketNotifications.scheduleReminderAlarm(getApplication(), updated)
            emitToast(if (updated.completed) "یادآور انجام شد." else "نوبت بعدی یادآور تنظیم گردید.")
        }
    }

    fun deleteReminder(id: String) {
        viewModelScope.launch(Dispatchers.IO) { container.notebookRepository?.deleteReminder(id) }
    }

    fun saveDebt(
        itemKind: String,
        direction: String,
        personName: String,
        title: String,
        amountToman: Long,
        dueDate: JalaliDate,
        installmentCount: Int,
        bankId: String? = null,
        checkTail: String? = null,
        note: String = "",
        onDone: (AppError?) -> Unit
    ) {
        val accId = settings.value.activeAccountId ?: return
        val repo = container.notebookRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val res = repo.saveDebtOrCheck(
                accId, itemKind, direction, personName, title, Money.tomanToRial(amountToman),
                dueDate, installmentCount, bankId, checkTail, note
            )
            when (res) {
                is AppResult.Ok -> {
                    emitToast("مورد با موفقیت ثبت شد.")
                    onDone(null)
                }
                is AppResult.Err -> onDone(res.error)
            }
        }
    }

    fun recordCashSettlement(debtId: String, amountToman: Long, note: String, onDone: (AppError?) -> Unit) {
        val accId = settings.value.activeAccountId ?: return
        val repo = container.notebookRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val res = repo.recordPayment(
                accountId = accId, debtId = debtId, amountRial = Money.tomanToRial(amountToman),
                sourceKind = "CASH", note = note
            )
            when (res) {
                is AppResult.Ok -> {
                    emitToast("تسویه نقدی ثبت شد (موجودی بانکی تغییر نکرد).")
                    onDone(null)
                }
                is AppResult.Err -> onDone(res.error)
            }
        }
    }

    fun confirmLinkSuggestion(s: LinkSuggestion) {
        val accId = settings.value.activeAccountId ?: return
        val repo = container.notebookRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val res = repo.recordPayment(
                accountId = accId, debtId = s.debt.id, amountRial = s.transaction.amountRial
                    .coerceAtMost(s.debt.totalAmountRial - s.debt.paidAmountRial),
                sourceKind = "BANK_LINK", linkedTransactionId = s.transaction.id,
                paidAt = s.transaction.occurredAt, note = "اتصال تأییدشده به تراکنش بانکی"
            )
            when (res) {
                is AppResult.Ok -> emitToast("تراکنش به بدهی/قسط متصل شد.")
                is AppResult.Err -> emitToast(res.error.userMessageFa)
            }
        }
    }

    fun rejectLinkSuggestion(s: LinkSuggestion) {
        val accId = settings.value.activeAccountId ?: return
        val repo = container.notebookRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.rejectLinkSuggestion(accId, s.transaction.id, s.debt.id)
            _linkSuggestions.value = _linkSuggestions.value.filterNot {
                it.transaction.id == s.transaction.id && it.debt.id == s.debt.id
            }
        }
    }

    fun undoDebtPayment(paymentId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.notebookRepository?.undoPayment(paymentId)
            emitToast("پرداخت لغو شد و مانده بازگردانده شد.")
        }
    }

    fun updateCheckStatus(debt: DebtEntity, status: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.notebookRepository?.updateCheckStatus(debt, status)
        }
    }

    fun deleteDebt(debt: DebtEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            container.notebookRepository?.deleteDebtAndFreeLinks(debt)
            emitToast("حذف شد و تراکنش متصل آزاد گردید.")
        }
    }

    // ---- Vault Actions ----

    fun findDuplicateVaultIds(items: List<VaultItemEntity>): Set<String> =
        container.vaultRepository?.findDuplicateIds(items) ?: emptySet()

    fun searchVaultSafe(items: List<VaultItemEntity>, query: String): List<VaultItemEntity> =
        container.vaultRepository?.searchSafe(items, query) ?: items

    fun decryptVaultItemSafe(item: VaultItemEntity): DecryptedVaultItem? {
        val dek = _activeDek.value ?: return null
        val repo = container.vaultRepository ?: return null
        return repo.decryptItem(item, dek).getOrNull()
    }

    fun saveVaultItem(
        itemKind: String,
        title: String,
        usernameOrLabel: String,
        websiteOrApp: String,
        secret: String,
        notes: String,
        algorithm: TotpAlgorithm = TotpAlgorithm.SHA1,
        digits: Int = 6,
        period: Int = 30,
        existing: VaultItemEntity? = null,
        onDone: (AppError?) -> Unit
    ) {
        val accId = settings.value.activeAccountId ?: return
        val dek = _activeDek.value ?: return
        val repo = container.vaultRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val res = repo.saveItem(
                accId, dek, itemKind, title, usernameOrLabel, websiteOrApp, secret, notes, algorithm, digits, period, existing
            )
            when (res) {
                is AppResult.Ok -> {
                    emitToast("در گاوصندوق با رمزنگاری ذخیره شد.")
                    onDone(null)
                }
                is AppResult.Err -> onDone(res.error)
            }
        }
    }

    fun toggleVaultFav(item: VaultItemEntity) { viewModelScope.launch(Dispatchers.IO) { container.vaultRepository?.toggleFavorite(item) } }
    fun trashVaultItem(item: VaultItemEntity) { viewModelScope.launch(Dispatchers.IO) { container.vaultRepository?.moveToTrash(item) } }
    fun restoreVaultItem(item: VaultItemEntity) { viewModelScope.launch(Dispatchers.IO) { container.vaultRepository?.restoreFromTrash(item) } }
    fun deleteVaultForever(item: VaultItemEntity) { viewModelScope.launch(Dispatchers.IO) { container.vaultRepository?.deletePermanently(item) } }

    fun copySecret(label: String, secret: String) {
        container.vaultRepository?.copySecretWithAutoClear(
            getApplication(), label, secret, settings.value.clipboardClearSeconds
        )
        emitToast("کپی شد و پس از ${PersianFormat.formatInt(settings.value.clipboardClearSeconds)} ثانیه خودکار پاک می‌شود.")
    }

    // ---- Settings, Account, Admin, Devices, Sync, Backup ----

    fun updateProfileName(newName: String) {
        val accId = settings.value.activeAccountId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = container.accountAdminPort.updateProfile(accId, newName)) {
                is AppResult.Ok -> {
                    _profile.value = res.value
                    emitToast("نام نمایشی به‌روزرسانی شد.")
                }
                is AppResult.Err -> emitToast(res.error.userMessageFa)
            }
        }
    }

    fun createInvite(invitedEmail: String, onCreated: (String?, AppError?) -> Unit) {
        val accId = settings.value.activeAccountId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = container.accountAdminPort.createInvite(accId, invitedEmail)) {
                is AppResult.Ok -> {
                    refreshProfileAndAdminState()
                    onCreated(res.value.plainCodeOnce, null)
                }
                is AppResult.Err -> onCreated(null, res.error)
            }
        }
    }

    fun revokeInvite(inviteId: String) {
        val accId = settings.value.activeAccountId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            container.accountAdminPort.revokeInvite(accId, inviteId)
            refreshProfileAndAdminState()
            emitToast("کد دعوت باطل شد.")
        }
    }

    fun renameDevice(deviceId: String, newName: String) {
        val accId = settings.value.activeAccountId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            container.deviceSessionPort.renameDevice(accId, deviceId, newName)
            refreshProfileAndAdminState()
            emitToast("نام دستگاه تغییر کرد.")
        }
    }

    fun revokeDevice(deviceId: String) {
        val accId = settings.value.activeAccountId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            container.deviceSessionPort.revokeDevice(accId, deviceId)
            refreshProfileAndAdminState()
            emitToast("دسترسی دستگاه لغو شد.")
        }
    }

    fun signOutEverywhere() {
        val accId = settings.value.activeAccountId ?: return
        val cur = settings.value.activeDeviceId
        viewModelScope.launch(Dispatchers.IO) {
            container.deviceSessionPort.signOutEverywhere(accId, keepDeviceId = cur)
            refreshProfileAndAdminState()
            emitToast("نشست سایر دستگاه‌ها لغو شد.")
        }
    }

    fun changePassword(current: String, next: String, onDone: (AppError?) -> Unit) {
        val accId = settings.value.activeAccountId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = container.authPort.changePassword(accId, current, next)) {
                is AppResult.Ok -> {
                    emitToast("رمز عبور تغییر کرد و کلید داده‌ها دوباره بسته‌بندی شد.")
                    onDone(null)
                }
                is AppResult.Err -> onDone(res.error)
            }
        }
    }

    fun resetPasswordWithRecoveryKey(email: String, recoveryKey: String, newPassword: String, onDone: (AppError?) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = container.authPort.resetPasswordWithRecoveryKey(email, recoveryKey, newPassword)) {
                is AppResult.Ok -> {
                    val s = res.value
                    _activeDek.value = s.dek
                    _profile.value = s.profile
                    // Keep the existing encrypted DB locked until user chooses a new PIN wrapping if needed
                    settingsStore.update { it.copy(activeAccountId = s.profile.id, activeDeviceId = s.deviceId) }
                    emitToast("رمز جدید ثبت شد. برای باز کردن پایگاه‌داده، لطفاً با پین وارد شوید یا پین جدید تنظیم کنید.")
                    onDone(null)
                }
                is AppResult.Err -> onDone(res.error)
            }
        }
    }

    fun runMockSyncCycle() {
        val accId = settings.value.activeAccountId ?: return
        val devId = settings.value.activeDeviceId ?: "local"
        val dek = _activeDek.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val res = container.syncEngine.syncOnce(accId, devId, dek, isOnWifi = true, wifiOnly = settings.value.wifiOnlySync, force = true)
            val applied = if (res.pulledRecords.isNotEmpty()) {
                container.syncRecordApplier?.applyPulledRecords(res.pulledRecords) ?: 0
            } else 0
            val msg = if (SupabaseConfig.isConfigured) {
                "همگام‌سازی انجام شد (${PersianFormat.formatInt(res.pushedCount)} ارسال • ${PersianFormat.formatInt(applied)} دریافت)."
            } else {
                "صف محلی رمزنگاری‌شده پردازش شد (${PersianFormat.formatInt(res.pushedCount)} بسته • ${PersianFormat.formatInt(applied)} اعمال). هیچ سروری متصل نیست."
            }
            emitToast(msg)
        }
    }

    fun exportEncryptedBackup(passphrase: String, onDone: (String?, AppError?) -> Unit) {
        val accId = settings.value.activeAccountId ?: return
        val dek = _activeDek.value ?: return
        val db = container.database ?: return
        val noteRepo = container.notebookRepository ?: return
        val vaultRepo = container.vaultRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val txs = db.accountingDao().getTransactionsOnce(accId)
            val ns = db.notebookDao().getNotesOnce(accId)
            val rems = db.notebookDao().getRemindersOnce(accId)
            val ds = db.notebookDao().getDebtsOnce(accId)
            val vs = db.vaultDao().getVaultItemsOnce(accId)

            val payload = JSONObject().apply {
                put("transactions", JSONArray().apply {
                    txs.forEach { t ->
                        put(JSONObject().put("id", t.id).put("bankId", t.bankId).put("amountRial", t.amountRial)
                            .put("direction", t.direction).put("occurredAt", t.occurredAt).put("reason", t.reason))
                    }
                })
                put("notes", JSONArray().apply {
                    ns.forEach { n ->
                        val dec = noteRepo.decryptNote(n, dek)
                        put(JSONObject().put("id", n.id).put("title", n.title).put("type", n.noteType).put("body", dec.bodyText))
                    }
                })
                put("reminders", JSONArray().apply {
                    rems.forEach { r ->
                        put(JSONObject().put("id", r.id).put("title", r.title).put("type", r.reminderType)
                            .put("y", r.targetJalaliYear).put("m", r.targetJalaliMonth).put("d", r.targetJalaliDay))
                    }
                })
                put("debts", JSONArray().apply {
                    ds.forEach { d ->
                        put(JSONObject().put("id", d.id).put("person", d.personName).put("title", d.title)
                            .put("totalRial", d.totalAmountRial).put("paidRial", d.paidAmountRial))
                    }
                })
                put("vault", JSONArray().apply {
                    vs.forEach { v ->
                        val dec = vaultRepo.decryptItem(v, dek).getOrNull()
                        put(JSONObject().put("id", v.id).put("kind", v.itemKind).put("title", v.title)
                            .put("username", v.usernameOrLabel).put("website", v.websiteOrApp)
                            .put("secret", dec?.secret.orEmpty()))
                    }
                })
            }
            when (val res = EncryptedBackupManager.exportEncrypted(payload, passphrase, _profile.value?.displayName.orEmpty())) {
                is AppResult.Ok -> onDone(res.value, null)
                is AppResult.Err -> onDone(null, res.error)
            }
        }
    }

    fun previewBackup(text: String, passphrase: String): AppResult<BackupPreview> =
        EncryptedBackupManager.decryptAndPreview(text, passphrase).map { it.preview }

    fun restoreBackup(text: String, passphrase: String, onDone: (AppError?) -> Unit) {
        val accId = settings.value.activeAccountId ?: return
        val dek = _activeDek.value ?: return
        val noteRepo = container.notebookRepository ?: return
        val vaultRepo = container.vaultRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = EncryptedBackupManager.decryptAndPreview(text, passphrase)) {
                is AppResult.Ok -> {
                    val data = res.value.payloadJson
                    data.optJSONArray("notes")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            noteRepo.saveNote(
                                accId, dek, null, o.optString("title"), o.optString("type", "NOTE"), o.optString("body")
                            )
                        }
                    }
                    data.optJSONArray("vault")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val secret = o.optString("secret")
                            if (secret.isNotEmpty()) {
                                vaultRepo.saveItem(
                                    accId, dek, o.optString("kind", "LOGIN"), o.optString("title"),
                                    o.optString("username"), o.optString("website"), secret, ""
                                )
                            }
                        }
                    }
                    emitToast("بازیابی فایل پشتیبان با موفقیت انجام شد.")
                    onDone(null)
                }
                is AppResult.Err -> onDone(res.error)
            }
        }
    }

    fun signOut() {
        val accId = settings.value.activeAccountId ?: return
        val devId = settings.value.activeDeviceId ?: ""
        viewModelScope.launch(Dispatchers.IO) {
            container.authPort.signOut(accId, devId)
            pinLock.clearAccountKeys(accId)
            _activeDek.value?.fill(0)
            _activeDek.value = null
            activeDbKey?.fill(0)
            activeDbKey = null
            container.closeAndLockDatabase()
            _profile.value = null
            settingsStore.update { it.copy(activeAccountId = null, activeDeviceId = null, setupCompleted = false, setupStepIndex = 1) }
            _gate.value = AppGateState.SETUP_REQUIRED
        }
    }

    fun setSmsTrackingEnabled(enabled: Boolean) {
        settingsStore.update { it.copy(smsTrackingEnabled = enabled) }
        LocketNotifications.syncPersistentStatusNotification(getApplication(), enabled && settings.value.setupCompleted)
    }

    fun markAllAlertsRead() {
        val accId = settings.value.activeAccountId ?: return
        val db = container.database ?: return
        viewModelScope.launch(Dispatchers.IO) { db.alertsDao().markAllRead(accId) }
    }

    private fun registerBuiltInModuleHooks() {
        val reg = container.moduleRegistry
        reg.registerBadgeProvider("home") { alerts.value.count { !it.read } }
        reg.registerBadgeProvider("accounting") {
            senders.value.count { it.status == "PENDING" } + discrepancies.value.size + reviewQueue.value.size
        }
        reg.registerBadgeProvider("notebook") {
            val now = System.currentTimeMillis()
            reminders.value.count { !it.completed && it.nextTriggerAt <= now + 86_400_000L } + _linkSuggestions.value.size
        }
        reg.registerSearchProvider("accounting") { query ->
            val q = PersianFormat.searchKey(query)
            if (q.isEmpty()) emptyList() else transactions.value.filter {
                PersianFormat.searchKey("${it.merchantOrCounterparty} ${it.reason} ${IranianBanks.byId(it.bankId).nameFa}").contains(q)
            }.take(8).map { tx ->
                ModuleSearchHit(
                    tx.merchantOrCounterparty.ifBlank { IranianBanks.byId(tx.bankId).nameFa },
                    Money.formatTomanFromRial(tx.amountRial, settings.value.hideAmounts),
                    "حسابداری",
                    "accounting"
                )
            }
        }
        reg.registerSearchProvider("notebook") { query ->
            val q = PersianFormat.searchKey(query)
            if (q.isEmpty()) emptyList() else {
                val noteHits = notes.value.filter { !it.trashed && PersianFormat.searchKey(it.title).contains(q) }.take(8).map { n ->
                    ModuleSearchHit(n.title, if (n.noteType == "CHECKLIST") "چک‌لیست" else "یادداشت", "دفترچه", "notebook")
                }
                val remHits = reminders.value.filter { PersianFormat.searchKey("${it.title} ${it.notes}").contains(q) }.take(8).map { r ->
                    ModuleSearchHit(r.title, ReminderKind.fromId(r.reminderType).labelFa, "یادآور", "notebook")
                }
                noteHits + remHits
            }
        }
        reg.registerSearchProvider("vault") { query ->
            val q = PersianFormat.searchKey(query)
            if (q.isEmpty()) emptyList() else searchVaultSafe(vaultItems.value.filter { !it.trashed }, query).take(8).map { v ->
                ModuleSearchHit(v.title, v.usernameOrLabel.ifBlank { v.websiteOrApp }, "گاوصندوق", "vault")
            }
        }
        reg.registerAttentionProvider("accounting") {
            val list = mutableListOf<ModuleAttentionItem>()
            val pendingSenders = senders.value.count { it.status == "PENDING" }
            if (pendingSenders > 0) {
                list.add(ModuleAttentionItem("att_senders", "فرستنده‌های بانکی منتظر تأیید", "${PersianFormat.formatInt(pendingSenders)} فرستنده نیاز به بررسی دارد", "accounting", true))
            }
            val discCount = discrepancies.value.size
            if (discCount > 0) {
                list.add(ModuleAttentionItem("att_disc", "اختلاف موجودی بانکی", "${PersianFormat.formatInt(discCount)} مورد اختلاف بیش از ۵٬۰۰۰ تومان", "accounting", true))
            }
            list
        }
        reg.registerAttentionProvider("notebook") {
            val list = mutableListOf<ModuleAttentionItem>()
            val now = System.currentTimeMillis()
            val dueReminders = reminders.value.count { !it.completed && it.nextTriggerAt <= now + 86_400_000L }
            if (dueReminders > 0) {
                list.add(ModuleAttentionItem("att_rem", "یادآورهای نزدیک یا سررسیدشده", "${PersianFormat.formatInt(dueReminders)} یادآور در ۲۴ ساعت آینده", "notebook", false))
            }
            val dueDebts = debts.value.count { !it.deleted && it.status in listOf("OPEN", "PENDING", "OVERDUE") && (it.totalAmountRial - it.paidAmountRial) > 0 }
            if (dueDebts > 0) {
                list.add(ModuleAttentionItem("att_debts", "بدهی، قسط یا چک باز", "${PersianFormat.formatInt(dueDebts)} مورد فعال", "notebook", false))
            }
            val linkSug = _linkSuggestions.value.size
            if (linkSug > 0) {
                list.add(ModuleAttentionItem("att_links", "پیشنهاد اتصال تراکنش به بدهی", "${PersianFormat.formatInt(linkSug)} اتصال پیشنهادی منتظر تأیید", "notebook", true))
            }
            list
        }
    }

    fun buildAttentionItems(): List<AttentionItem> =
        container.moduleRegistry.collectAttentionItems().map {
            AttentionItem(it.id, it.title, it.subtitle, it.targetRoute, it.isUrgent)
        }

    /** Global search dynamically aggregating every registered module (NEVER vault secrets!). */
    fun globalSearch(query: String): List<SearchHit> =
        container.moduleRegistry.searchAll(query).map {
            SearchHit(it.title, it.subtitle, it.moduleLabel, it.targetRoute)
        }

    private suspend fun refreshProfileAndAdminState() {
        val accId = settings.value.activeAccountId ?: return
        val curDev = settings.value.activeDeviceId ?: ""
        container.accountAdminPort.getProfile(accId).getOrNull()?.let { p ->
            _profile.value = p
            if (p.role == AccountRole.MAIN_ADMIN) {
                _invites.value = container.accountAdminPort.listInvites(accId).getOrNull().orEmpty()
            }
        }
        _devices.value = container.deviceSessionPort.listDevices(accId, curDev).getOrNull().orEmpty()
    }
}
