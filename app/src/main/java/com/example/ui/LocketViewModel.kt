package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.viewModelScope
import com.example.LocketApplication
import com.example.core.account.*
import com.example.core.backup.BackupPreview
import com.example.core.backup.EncryptedBackupManager
import com.example.core.config.SupabaseConfig
import com.example.core.data.*
import com.example.core.modules.ModuleAttentionItem
import com.example.core.notifications.LocketNotifications
import com.example.core.util.*
import com.example.modules.accounting.*
import com.example.modules.notebook.*
import com.example.modules.vault.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import javax.crypto.Cipher

enum class AppGateState { SETUP_REQUIRED, LOCKED, UNLOCKED }

/**
 * C-01: the setup step that may actually be shown. Steps 2+ (recovery key,
 * PIN, import — including the biometric offer shown on the PIN step) need
 * the in-memory DEK; after process death it is gone, so an incomplete setup
 * must restart from the account step (1) where sign-in regenerates the
 * recovery key. Persisting step 2/3 alone was a dead-end: setupPin always
 * failed and there was no back button.
 */
fun effectiveSetupStep(persistedStep: Int, setupCompleted: Boolean, hasDekInMemory: Boolean): Int {
    val step = persistedStep.coerceIn(0, 4)
    return if (!setupCompleted && !hasDekInMemory && step >= 2) 1 else step
}

data class SearchHit(
    val title: String,
    val subtitle: String,
    val moduleLabel: String,
    val targetRoute: String,
    /** M-07: the specific item the hit opens, not just its tab. */
    val targetId: String? = null
) {
    val deepLink: LocketDeepLink get() = LocketDeepLink.parse(targetRoute, targetId)
}

/**
 * M-06: per-tab UI state that must survive rotation and tab switches.
 * Held in the ViewModel (never in saved state), so drafts and filters are
 * still there when the user comes back — and secrets are never part of it:
 * vault secret drafts stay in the editor's plain `remember` only.
 */
data class LocketUiState(
    val accountingSubTab: Int = 0,
    val accountingQuery: String = "",
    val accountingDirFilter: String = "ALL",
    val notebookSubTab: Int = 0,
    val notesFilter: String = "ACTIVE",
    val notesQuery: String = "",
    val vaultFilterTab: String = "ALL",
    val vaultQuery: String = "",
    val globalSearchQuery: String = ""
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

    @Volatile private var pendingRecoveryForWrap: String? = null

    // H-02: scoped to real ActivityResult launches, cleared on result.
    private val externalExemption = ExternalActivityExemption()
    @Volatile private var autoLockJob: Job? = null

    // Declared before init: registered on ProcessLifecycleOwner there.
    private val processLifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            onAppForegrounded()
        }

        override fun onStop(owner: LifecycleOwner) {
            onAppBackgrounded()
        }
    }

    private val _currentTab = MutableStateFlow("home")
    val currentTab: StateFlow<String> = _currentTab.asStateFlow()

    // M-07: pending typed deep link, consumed by the destination screen.
    private val _pendingDeepLink = MutableStateFlow<LocketDeepLink?>(null)
    val pendingDeepLink: StateFlow<LocketDeepLink?> = _pendingDeepLink.asStateFlow()

    // M-06: drafts/filters/sub-tabs that survive rotation and tab switches.
    private val _uiState = MutableStateFlow(LocketUiState())
    val uiState: StateFlow<LocketUiState> = _uiState.asStateFlow()

    fun updateUiState(transform: (LocketUiState) -> LocketUiState) {
        _uiState.value = transform(_uiState.value)
    }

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
        // C-01: process death during setup leaves a persisted step >= 2 with
        // no DEK in memory. Route back to the account step immediately so
        // sign-in can regenerate the recovery key instead of dead-ending
        // on the PIN step.
        val initialSettings = settingsStore.settings.value
        val routedStep = effectiveSetupStep(
            initialSettings.setupStepIndex,
            initialSettings.setupCompleted,
            hasDekInMemory = false
        )
        if (!initialSettings.setupCompleted &&
            routedStep != initialSettings.setupStepIndex.coerceIn(0, 4)
        ) {
            settingsStore.update { it.copy(setupStepIndex = routedStep) }
        }
        container.bindKeyProviders(
            dekProvider = { _activeDek.value },
            deviceIdProvider = { settings.value.activeDeviceId ?: "local" }
        )
        registerBuiltInModuleHooks()
        // H-01: lock management lives at application/process scope, not on
        // one Activity's ON_START. ProcessLifecycleOwner also absorbs
        // rotation (its stop dispatch is delayed), so 'immediate' mode no
        // longer locks on configuration change (H-02).
        ProcessLifecycleOwner.get().lifecycle.addObserver(processLifecycleObserver)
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
            !s.setupCompleted || accId.isNullOrEmpty() || !pinLock.hasPin || !pinLock.hasPinWrappedKeys(accId) -> {
                // T02: Clean up half-finished orphan database files created before PIN wrapping completed
                if (!accId.isNullOrEmpty() && !pinLock.hasDekWrappedDatabaseKey(accId)) {
                    LocketDatabase.deleteDatabaseFilesForAccount(getApplication(), accId)
                }
                AppGateState.SETUP_REQUIRED
            }
            else -> AppGateState.LOCKED
        }
    }

    fun selectTab(tab: String) {
        _currentTab.value = tab
    }

    /** M-07: navigate to a typed target (sub-tab + item), not just a tab. */
    fun navigate(link: LocketDeepLink) {
        _pendingDeepLink.value = link
        _currentTab.value = link.tab
    }

    fun navigate(route: String?, targetId: String? = null) {
        navigate(LocketDeepLink.parse(route, targetId))
    }

    /** Called by the destination screen once it has applied the link. */
    fun consumeDeepLink(link: LocketDeepLink) {
        if (_pendingDeepLink.value == link) _pendingDeepLink.value = null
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

    /**
     * H-02: begin the auto-lock exemption for a real ActivityResult launch
     * (file picker, permission request). BiometricPrompt must never call
     * this. The matching result callback must call
     * [clearExternalActivityExemption].
     */
    fun markExternalActivityLaunched(kind: ExternalActivityKind = ExternalActivityKind.FILE_PICKER) {
        externalExemption.begin(kind)
    }

    /** H-02: the ActivityResult returned; the next backgrounding is not exempt. */
    fun clearExternalActivityExemption() {
        externalExemption.clear()
    }

    fun onAppBackgrounded() {
        // Vault reveals always hide on backgrounding, exempt or not (H-02).
        _vaultRevealEpoch.value = System.currentTimeMillis()
        pinLock.markBackgrounded()
        container.realtimePort.stop()
        scheduleDelayedAutoLock()
    }

    /**
     * H-01: while backgrounded, a delayed job in the application scope
     * locks the app and closes the DB after the configured timeout, so
     * keys do not stay in memory until the next foreground. SMS arriving
     * after that goes to the encrypted spool (the receiver sees no open
     * DB/repository). A real external-activity launch exempts this one
     * backgrounding; its result callback clears the exemption.
     */
    private fun scheduleDelayedAutoLock() {
        autoLockJob?.cancel()
        val settings = settingsStore.settings.value
        if (!settings.setupCompleted || settings.activeAccountId.isNullOrEmpty() || !pinLock.hasPin) return
        if (_gate.value != AppGateState.UNLOCKED) return
        if (externalExemption.isActive()) return
        val delayMs = autoLockDelayMs(settings.autoLockMinutes)
        autoLockJob = container.appScope.launch {
            if (delayMs > 0L) delay(delayMs)
            // Re-check: a picker may have been launched meanwhile, or the
            // user may already have locked/unlocked again.
            if (!externalExemption.isActive() && _gate.value == AppGateState.UNLOCKED) {
                lockNow()
            }
        }
    }

    fun onAppForegrounded() {
        autoLockJob?.cancel()
        autoLockJob = null
        val s = settingsStore.settings.value
        if (!externalExemption.isActive() && s.setupCompleted &&
            !s.activeAccountId.isNullOrEmpty() && pinLock.hasPin
        ) {
            // Fallback if the delayed job never ran (e.g. process frozen):
            // the monotonic background timestamp still decides.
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
        autoLockJob?.cancel()
        autoLockJob = null
        externalExemption.clear()
        _activeDek.value?.fill(0)
        _activeDek.value = null
        activeDbKey?.fill(0)
        activeDbKey = null
        pendingRecoveryForWrap = null
        _pendingRecoveryKey.value = null
        container.closeAndLockDatabase()
        _pendingDeepLink.value = null
        _uiState.value = _uiState.value.copy(globalSearchQuery = "", vaultQuery = "")
        _currentTab.value = "home" // Clearing navigation stack prevents back-bypass
        // During setup there is nothing to lock yet; stay in the wizard
        // (C-01 routes a DEK-less setup back to the account step).
        _gate.value = if (settingsStore.settings.value.setupCompleted) {
            AppGateState.LOCKED
        } else {
            AppGateState.SETUP_REQUIRED
        }
    }

    /** H-01: explicit exit and ViewModel teardown always lock. */
    fun lockForExit() {
        if (_gate.value == AppGateState.UNLOCKED || container.database != null) {
            lockNow()
        }
    }

    override fun onCleared() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(processLifecycleObserver)
        lockForExit()
        super.onCleared()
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
                    _activeDek.value = session.dek
                    _profile.value = session.profile
                    _pendingRecoveryKey.value = recoveryKey
                    pendingRecoveryForWrap = recoveryKey
                    _hasAnyAccount.value = true
                    // T02: Do NOT create/open the SQLCipher DB file before the PIN wraps the key bundle.
                    activeDbKey = null
                    settingsStore.update {
                        it.copy(
                            activeAccountId = session.profile.id,
                            activeDeviceId = session.deviceId,
                            setupStepIndex = maxOf(it.setupStepIndex, 2)
                        )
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
                    val accId = session.profile.id
                    if (wipePreviousIfDifferent && prevId != null && prevId != accId) {
                        pinLock.clearAccountKeys(prevId)
                    }
                    // T01: Recover this account's existing database key via accountDek if its DB already exists
                    val existingDbFile = LocketDatabase.databaseFileForAccount(getApplication(), accId)
                    val recoveredDbKey = pinLock.unwrapDatabaseKeyWithDek(accId, session.dek)
                    if (existingDbFile.exists() && recoveredDbKey == null) {
                        session.dek.fill(0)
                        onResult(
                            AppError.Validation("کلید پایگاه‌داده قبلی این حساب بازیابی نشد. لطفاً با کلید بازیابی یا نسخه پشتیبان اقدام کنید.")
                        )
                        return@launch
                    }
                    _activeDek.value = session.dek
                    activeDbKey = recoveredDbKey
                    _profile.value = session.profile
                    if (!settings.value.setupCompleted) {
                        // C-01: setup was interrupted (or restarted from the
                        // account step) — the previously shown recovery key
                        // may never have been saved, so regenerate it,
                        // re-wrap the DEK under the new key, and show it
                        // again at step 2 before PIN setup.
                        when (val regen = container.authPort.regenerateRecoveryKey(accId, session.dek)) {
                            is AppResult.Ok -> {
                                _pendingRecoveryKey.value = regen.value
                                pendingRecoveryForWrap = regen.value
                                // If the DB key is already recoverable, sync
                                // the PIN-lock recovery wrap right away;
                                // otherwise setupPin stores it.
                                recoveredDbKey?.let { dbKey ->
                                    pinLock.storeRecoveryWrappedKeys(accId, regen.value, session.dek, dbKey)
                                }
                            }
                            is AppResult.Err -> {
                                session.dek.fill(0)
                                _activeDek.value = null
                                activeDbKey = null
                                onResult(regen.error)
                                return@launch
                            }
                        }
                        settingsStore.update {
                            it.copy(
                                activeAccountId = accId,
                                activeDeviceId = session.deviceId,
                                setupStepIndex = 2
                            )
                        }
                    } else {
                        settingsStore.update {
                            it.copy(
                                activeAccountId = accId,
                                activeDeviceId = session.deviceId,
                                setupStepIndex = maxOf(it.setupStepIndex, if (_pendingRecoveryKey.value != null) 2 else 3)
                            )
                        }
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

    fun setupPin(pin: String, advanceStep: Boolean = true, onResult: (AppError?) -> Unit) {
        val accId = settings.value.activeAccountId
        val dek = _activeDek.value
        if (accId == null || dek == null) {
            onResult(AppError.Validation("ابتدا حساب کاربری محلی را بسازید یا وارد شوید."))
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val existingDbFile = LocketDatabase.databaseFileForAccount(getApplication(), accId)
            val dbKey = activeDbKey ?: pinLock.unwrapDatabaseKeyWithDek(accId, dek) ?: run {
                if (existingDbFile.exists()) {
                    onResult(AppError.EncryptionFailed)
                    return@launch
                }
                pinLock.generateDatabaseKey()
            }
            val setRes = pinLock.setPin(pin)
            if (setRes is AppResult.Err) {
                onResult(setRes.error)
                return@launch
            }
            when (val wrapRes = pinLock.storePinWrappedKeys(accId, pin, dek, dbKey)) {
                is AppResult.Ok -> {
                    // T01: Persist DEK-wrapped DB key BEFORE creating the DB so sign-out -> sign-in never orphans data.
                    pinLock.storeDekWrappedDatabaseKey(accId, dek, dbKey)
                    // U01: Also wrap DB/DEK bundle with the one-time recovery key so forgotten PIN can recover data.
                    pendingRecoveryForWrap?.let { rk ->
                        pinLock.storeRecoveryWrappedKeys(accId, rk, dek, dbKey)
                        pendingRecoveryForWrap = null
                    }
                    activeDbKey = dbKey
                    try {
                        container.openEncryptedDatabase(dbKey, accId)
                        container.accountingRepository?.ensureDefaultCategories(accId)
                        container.syncEngine.refreshStatus(accId)
                    } catch (t: Throwable) {
                        SafeLogger.e("LocketVM", "Failed to open encrypted DB during PIN setup", t.javaClass.simpleName)
                        onResult(AppError.Validation("باز کردن پایگاه‌داده رمزنگاری‌شده ناموفق بود."))
                        return@launch
                    }
                    if (advanceStep) {
                        settingsStore.update { it.copy(setupStepIndex = maxOf(it.setupStepIndex, 4)) }
                    }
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
            val accId = settings.value.activeAccountId
            val res = if (!accId.isNullOrEmpty()) {
                pinLock.verifyPinForAccount(accId, pin)
            } else {
                pinLock.verifyPin(pin)
            }
            when (res) {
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
                is AppResult.Err -> {
                    if (res.error is AppError.BiometricInvalidated) {
                        pinLock.consumeBiometricInvalidationNotice()
                        settingsStore.update { it.copy(fingerprintEnabled = false) }
                    }
                    onResult(false, res.error.userMessageFa)
                }
            }
        }
    }

    private suspend fun openUnlockedSession(accountId: String, dek: ByteArray, dbKey: ByteArray): Boolean {
        return try {
            _activeDek.value = dek
            activeDbKey = dbKey
            // Ensure legacy upgraded users also get their DEK-wrapped DB key persisted
            if (!pinLock.hasDekWrappedDatabaseKey(accountId)) {
                pinLock.storeDekWrappedDatabaseKey(accountId, dek, dbKey)
            }
            val db = container.openEncryptedDatabase(dbKey, accountId)
            container.syncEngine.refreshStatus(accountId)
            // M-09: the auto-sync toggle is wired — when on, the encrypted
            // queue is processed automatically after unlock (local-only
            // until Supabase is connected; the status copy stays honest).
            if (settings.value.autoSyncEnabled) {
                viewModelScope.launch(Dispatchers.IO) { runSyncCycle(force = false) }
            }
            runCatching { LocketNotifications.reconcileAllAlarmsFromDb(getApplication(), db) }
            drainLockedSmsSpool(accountId)
            refreshProfileAndAdminState()
            _gate.value = AppGateState.UNLOCKED
            true
        } catch (t: Throwable) {
            SafeLogger.e("LocketVM", "Failed to open encrypted DB session", t.javaClass.simpleName)
            dek.fill(0)
            dbKey.fill(0)
            _activeDek.value = null
            activeDbKey = null
            false
        }
    }

    private suspend fun drainLockedSmsSpool(accountId: String) {
        val repo = container.accountingRepository ?: return
        // T11: Peek first, commit into encrypted DB, then remove processed IDs so failures never drop SMS.
        val spooled = container.lockedSmsSpool.peekAll()
        if (spooled.isEmpty()) return
        val result = try {
            repo.importMessages(
                accountId = accountId,
                messages = spooled.map { it.input },
                windowSinceMillis = 0L,
                detectInternalTransfers = settings.value.detectInternalTransfers,
                autoSuggest = settings.value.autoCategorySuggestions,
                fullHistory = false,
                onTxRecorded = { tx ->
                    if (settings.value.silentTransactionNotifications) {
                        LocketNotifications.showSilentTransactionNotification(getApplication(), tx.id)
                    }
                }
            )
        } catch (t: Throwable) {
            SafeLogger.e("LocketVM", "Failed to drain locked SMS spool; preserving entries", t.javaClass.simpleName)
            return
        }
        if (result.finished && !result.cancelled) {
            container.lockedSmsSpool.removeByIds(spooled.map { it.id }.toSet())
        }
        if (result.addedTransactions > 0 || result.queuedForReview > 0) {
            emitToast("${PersianFormat.formatInt(result.addedTransactions)} تراکنش از صف رمزنگاری‌شده پردازش شد.")
        }
    }

    /** U01: Unlocks the encrypted DB using the user's recovery key and re-wraps it with a new PIN. */
    fun recoverWithKeyAndSetNewPin(
        recoveryKey: String,
        newPin: String,
        onResult: (AppError?) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val accId = settings.value.activeAccountId
            if (accId == null) {
                onResult(AppError.Validation("حساب فعالی یافت نشد."))
                return@launch
            }
            val recovered = pinLock.unlockKeysWithRecoveryKey(accId, recoveryKey)
            val keys = recovered.getOrNull() ?: run {
                onResult(recovered.errorOrNull() ?: AppError.WrongCredentials)
                return@launch
            }
            val pinRes = pinLock.setPin(newPin)
            if (pinRes is AppResult.Err) {
                keys.zeroize()
                onResult(pinRes.error)
                return@launch
            }
            val wrapRes = pinLock.storePinWrappedKeys(accId, newPin, keys.accountDek, keys.databaseKey)
            if (wrapRes is AppResult.Err) {
                keys.zeroize()
                onResult(wrapRes.error)
                return@launch
            }
            pinLock.storeDekWrappedDatabaseKey(accId, keys.accountDek, keys.databaseKey)
            val opened = openUnlockedSession(accId, keys.accountDek, keys.databaseKey)
            if (opened) {
                emitToast("قفل با کلید بازیابی باز شد و پین جدید ثبت گردید.")
                onResult(null)
            } else {
                onResult(AppError.EncryptionFailed)
            }
        }
    }

    /** U01: Changes the daily PIN without touching the encrypted database file. */
    fun changePin(oldPin: String, newPin: String, onResult: (AppError?) -> Unit) {
        val accId = settings.value.activeAccountId
        if (accId == null) {
            onResult(AppError.Validation("حساب فعالی یافت نشد."))
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = pinLock.rotatePinWrapping(accId, oldPin, newPin)) {
                is AppResult.Ok -> {
                    emitToast("پین جدید با موفقیت ثبت شد.")
                    onResult(null)
                }
                is AppResult.Err -> onResult(res.error)
            }
        }
    }

    /** U01: Explicit two-step permanent wipe of this account's local database and keys on device. */
    fun wipeLocalAccountAndReset() {
        val accId = settings.value.activeAccountId
        viewModelScope.launch(Dispatchers.IO) {
            _activeDek.value?.fill(0)
            _activeDek.value = null
            activeDbKey?.fill(0)
            activeDbKey = null
            pendingRecoveryForWrap = null
            container.closeAndLockDatabase()
            container.lockedSmsSpool.clear()
            if (accId != null) {
                pinLock.wipeAccountCompletely(accId)
                LocketDatabase.deleteDatabaseFilesForAccount(getApplication(), accId)
                // Also clear alarm index entries to avoid orphan alerts
                LocketNotifications.readAlarmIndex(getApplication()).forEach {
                    LocketNotifications.cancelReminderAlarm(getApplication(), it.id)
                }
            }
            _profile.value = null
            settingsStore.update {
                it.copy(
                    activeAccountId = null,
                    activeDeviceId = null,
                    setupCompleted = false,
                    setupStepIndex = 0,
                    fingerprintEnabled = false
                )
            }
            _gate.value = AppGateState.SETUP_REQUIRED
            emitToast("داده‌های محلی این دستگاه به‌طور کامل پاک شد.")
        }
    }

    fun enrollBiometricWithCipher(authenticatedCipher: Cipher) {
        val accId = settings.value.activeAccountId ?: return
        val dek = _activeDek.value ?: return
        val dbKey = activeDbKey ?: return
        when (val res = pinLock.finishBiometricEnrollment(accId, dek, dbKey, authenticatedCipher)) {
            is AppResult.Ok -> {
                settingsStore.update { it.copy(fingerprintEnabled = true) }
                emitToast("بازگشایی با اثر انگشت فعال شد.")
            }
            is AppResult.Err -> {
                if (res.error is AppError.BiometricInvalidated) {
                    settingsStore.update { it.copy(fingerprintEnabled = false) }
                }
                emitToast(res.error.userMessageFa)
            }
        }
    }

    fun disableFingerprint() {
        pinLock.clearBiometricEnrollment(settings.value.activeAccountId)
        settingsStore.update { it.copy(fingerprintEnabled = false) }
    }

    /**
     * H-08: prepare a biometric cipher, and if the key was permanently
     * invalidated (alias + blob already deleted by PinLockManager), sync
     * the setting off and tell the user to re-enroll after PIN entry.
     */
    fun prepareBiometricEnrollCipher(): Cipher? {
        val cipher = pinLock.prepareBiometricEnrollCipher(settings.value.activeAccountId)
        if (cipher == null && pinLock.consumeBiometricInvalidationNotice()) {
            settingsStore.update { it.copy(fingerprintEnabled = false) }
            emitToast(AppError.BiometricInvalidated.userMessageFa)
        }
        return cipher
    }

    fun prepareBiometricUnlockCipher(accountId: String): Cipher? {
        val cipher = pinLock.prepareBiometricUnlockCipher(accountId)
        if (cipher == null && pinLock.consumeBiometricInvalidationNotice()) {
            settingsStore.update { it.copy(fingerprintEnabled = false) }
            emitToast(AppError.BiometricInvalidated.userMessageFa)
        }
        return cipher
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

    private fun requireAccountingRepo(): AccountingRepository? {
        val repo = container.accountingRepository
        if (repo == null) emitToast("برنامه قفل است؛ ابتدا قفل را باز کنید.")
        return repo
    }

    private fun requireNotebookRepo(): NotebookRepository? {
        val repo = container.notebookRepository
        if (repo == null) emitToast("برنامه قفل است؛ ابتدا قفل را باز کنید.")
        return repo
    }

    private fun requireVaultRepo(): VaultRepository? {
        val repo = container.vaultRepository
        if (repo == null) emitToast("برنامه قفل است؛ ابتدا قفل را باز کنید.")
        return repo
    }

    fun approveSender(sender: BankSenderEntity) {
        val repo = requireAccountingRepo() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val activated = repo.approveSender(sender)
            if (activated > 0) {
                emitToast("فرستنده «${sender.senderAddress}» تأیید شد (${PersianFormat.formatInt(activated)} تراکنش فعال شد).")
            } else {
                emitToast("فرستنده «${sender.senderAddress}» تأیید شد.")
            }
        }
    }

    fun resolveReviewItem(
        item: ReviewQueueEntity,
        approveAsTransaction: Boolean,
        direction: String = "OUT",
        amountToman: Long? = null,
        merchant: String = ""
    ) {
        val repo = requireAccountingRepo() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val rial = amountToman?.takeIf { it > 0L }?.let { Money.tomanToRial(it) }
            repo.resolveReviewItem(
                item = item,
                approveAsTransaction = approveAsTransaction,
                direction = direction,
                amountRial = rial,
                merchant = merchant
            )
            emitToast(if (approveAsTransaction) "تراکنش تأیید و به دفتر کل افزوده شد." else "مورد بررسی نادیده گرفته شد.")
        }
    }

    fun rejectSender(sender: BankSenderEntity) {
        val repo = requireAccountingRepo() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.rejectSender(sender)
            emitToast("فرستنده به فهرست ردشده‌ها منتقل شد.")
        }
    }

    fun revokeSender(sender: BankSenderEntity) {
        val repo = requireAccountingRepo() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.revokeSender(sender)
            emitToast("تأیید فرستنده لغو شد و تاریخچه قبلی حفظ گردید.")
        }
    }

    fun updateBankAccount(acc: BankAccountEntity) {
        val repo = requireAccountingRepo() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.updateBankAccount(acc)
            emitToast("تغییرات حساب ذخیره شد.")
        }
    }

    fun updateTransaction(tx: BankTransactionEntity, categoryId: String?, reason: String) {
        val repo = requireAccountingRepo() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.updateTransactionDetails(tx, categoryId, reason)
            emitToast("جزئیات تراکنش ذخیره شد.")
        }
    }

    fun acceptSuggestion(tx: BankTransactionEntity) {
        val repo = requireAccountingRepo() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.acceptSuggestedCategory(tx)
            emitToast("دسته‌بندی پیشنهادی تأیید شد.")
        }
    }

    fun unmarkInternalTransfer(txId: String) {
        val repo = requireAccountingRepo() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.unmarkInternalTransfer(txId)
            emitToast("از حالت انتقال داخلی خارج شد.")
        }
    }

    fun confirmAdjustment(disc: DiscrepancyEntity) {
        val repo = requireAccountingRepo() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.confirmDiscrepancyAdjustment(disc)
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

    fun renameCategory(cat: CategoryEntity, newName: String) {
        val repo = container.accountingRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.renameCategory(cat, newName)
            emitToast("نام دسته‌بندی تغییر کرد.")
        }
    }

    fun toggleCategoryHidden(cat: CategoryEntity) {
        val repo = container.accountingRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.toggleCategoryHidden(cat)
            emitToast(if (cat.hidden) "دسته‌بندی نمایش داده می‌شود." else "دسته‌بندی مخفی شد.")
        }
    }

    // ---- Notebook Actions ----

    fun computePerPersonPositions(debtList: List<DebtEntity>): List<PersonNetPosition> =
        container.notebookRepository?.computePerPersonPositions(debtList) ?: emptyList()

    fun decryptNoteSafe(note: NoteEntity): DecryptedNote {
        // H-05: no key/repository is a decrypt failure, not an empty note.
        val dek = _activeDek.value
            ?: return DecryptedNote(note, "", emptyList(), decryptFailed = true)
        val repo = container.notebookRepository
            ?: return DecryptedNote(note, "", emptyList(), decryptFailed = true)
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
        existing: ReminderEntity? = null,
        onDone: (AppError?) -> Unit = {}
    ) {
        val accId = settings.value.activeAccountId ?: run {
            emitToast("حساب فعالی یافت نشد.")
            return
        }
        val repo = requireNotebookRepo() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val res = repo.saveReminder(
                accountId = accId, title = title, kind = kind, date = date, hour = hour, minute = minute,
                recurrence = recurrence, customDays = customDays, advanceNoticeMinutes = advanceMin,
                amountRial = amountToman?.let { Money.tomanToRial(it) }, birthYearJalali = birthYear,
                notes = notes, existing = existing
            )
            when (res) {
                is AppResult.Ok -> {
                    // T12: NotebookRepository already schedules the OS alarm via ReminderScheduler.
                    emitToast(if (existing != null) "یادآور به‌روزرسانی شد." else "یادآور ذخیره شد.")
                    onDone(null)
                }
                is AppResult.Err -> onDone(res.error)
            }
        }
    }

    fun snoozeReminder(r: ReminderEntity, minutes: Int) {
        val repo = requireNotebookRepo() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.snoozeReminder(r, minutes)
            emitToast("یادآور به تعویق افتاد.")
        }
    }

    fun completeReminder(r: ReminderEntity) {
        val repo = requireNotebookRepo() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val updated = repo.completeOrAdvanceReminder(r)
            emitToast(if (updated.completed) "یادآور انجام شد." else "نوبت بعدی یادآور تنظیم گردید.")
        }
    }

    fun deleteReminder(id: String, onDeleted: (ReminderEntity?) -> Unit = {}) {
        val repo = requireNotebookRepo() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val snapshot = repo.deleteReminder(id)
            kotlinx.coroutines.withContext(Dispatchers.Main) { onDeleted(snapshot) }
        }
    }

    fun restoreReminder(snapshot: ReminderEntity) {
        val repo = requireNotebookRepo() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.restoreReminder(snapshot)
            emitToast("یادآور بازگردانده شد.")
        }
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
        existing: DebtEntity? = null,
        onDone: (AppError?) -> Unit
    ) {
        val accId = settings.value.activeAccountId ?: run {
            emitToast("حساب فعالی یافت نشد.")
            return
        }
        val repo = requireNotebookRepo() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val res = repo.saveDebtOrCheck(
                accId, itemKind, direction, personName, title, Money.tomanToRial(amountToman),
                dueDate, installmentCount, bankId, checkTail, note, existing
            )
            when (res) {
                is AppResult.Ok -> {
                    emitToast(if (existing != null) "تغییرات ذخیره شد." else "مورد با موفقیت ثبت شد.")
                    onDone(null)
                }
                is AppResult.Err -> onDone(res.error)
            }
        }
    }

    fun recordCashSettlement(debtId: String, amountToman: Long, note: String, onDone: (AppError?) -> Unit) {
        val accId = settings.value.activeAccountId ?: run {
            emitToast("حساب فعالی یافت نشد.")
            return
        }
        val repo = requireNotebookRepo() ?: return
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
        val accId = settings.value.activeAccountId ?: run {
            emitToast("حساب فعالی یافت نشد.")
            return
        }
        val repo = requireNotebookRepo() ?: return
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
        val repo = requireNotebookRepo() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.rejectLinkSuggestion(accId, s.transaction.id, s.debt.id)
            _linkSuggestions.value = _linkSuggestions.value.filterNot {
                it.transaction.id == s.transaction.id && it.debt.id == s.debt.id
            }
        }
    }

    fun undoDebtPayment(paymentId: String) {
        val repo = requireNotebookRepo() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.undoPayment(paymentId)
            emitToast("پرداخت لغو شد و مانده بازگردانده شد.")
        }
    }

    fun updateCheckStatus(debt: DebtEntity, status: String) {
        val repo = requireNotebookRepo() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val applied = repo.updateCheckStatus(debt, status)
            emitToast(
                if (applied) "وضعیت چک به‌روز شد."
                else "این تغییر وضعیت برای چک ممکن نیست."
            )
        }
    }

    fun deleteDebt(debt: DebtEntity) {
        val repo = requireNotebookRepo() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.deleteDebtAndFreeLinks(debt)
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
        val repo = requireVaultRepo() ?: return
        repo.copySecretWithAutoClear(
            getApplication(), label, secret, settings.value.clipboardClearSeconds
        )
        emitToast("کپی شد و پس از ${PersianFormat.formatInt(settings.value.clipboardClearSeconds)} ثانیه حافظه کلیپ‌بورد پاک‌سازی می‌شود.")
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
            when (val res = container.accountAdminPort.revokeInvite(accId, inviteId)) {
                is AppResult.Ok -> {
                    refreshProfileAndAdminState()
                    emitToast("کد دعوت باطل شد.")
                }
                is AppResult.Err -> emitToast(res.error.userMessageFa)
            }
        }
    }

    fun renameDevice(deviceId: String, newName: String) {
        val accId = settings.value.activeAccountId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = container.deviceSessionPort.renameDevice(accId, deviceId, newName)) {
                is AppResult.Ok -> {
                    refreshProfileAndAdminState()
                    emitToast("نام دستگاه تغییر کرد.")
                }
                is AppResult.Err -> emitToast(res.error.userMessageFa)
            }
        }
    }

    fun revokeDevice(deviceId: String) {
        val accId = settings.value.activeAccountId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = container.deviceSessionPort.revokeDevice(accId, deviceId)) {
                is AppResult.Ok -> {
                    refreshProfileAndAdminState()
                    emitToast("دسترسی دستگاه لغو شد.")
                }
                is AppResult.Err -> emitToast(res.error.userMessageFa)
            }
        }
    }

    fun signOutEverywhere() {
        val accId = settings.value.activeAccountId ?: return
        val cur = settings.value.activeDeviceId
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = container.deviceSessionPort.signOutEverywhere(accId, keepDeviceId = cur)) {
                is AppResult.Ok -> {
                    refreshProfileAndAdminState()
                    emitToast("نشست سایر دستگاه‌ها لغو شد.")
                }
                is AppResult.Err -> emitToast(res.error.userMessageFa)
            }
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

    /**
     * H-10: 'forgot password' from the sign-in step. Verifies the recovery
     * key, sets the new account password, then wraps the recovered DEK/DB
     * key under a new user-chosen PIN (4 or 6 digits) and opens the
     * encrypted DB — the flow ends with real DB access, not a dead end.
     */
    fun resetPasswordWithRecoveryKeyAndSetPin(
        email: String,
        recoveryKey: String,
        newPassword: String,
        newPin: String,
        onDone: (AppError?) -> Unit
    ) {
        if (!Regex("^(\\d{4}|\\d{6})$").matches(PersianFormat.toLatinDigits(newPin))) {
            onDone(AppError.Validation("پین جدید باید دقیقاً ۴ یا ۶ رقم باشد."))
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = container.authPort.resetPasswordWithRecoveryKey(email, recoveryKey, newPassword)) {
                is AppResult.Err -> onDone(res.error)
                is AppResult.Ok -> {
                    val session = res.value
                    val accId = session.profile.id
                    // Recover the DB key: recovery-wrapped bundle first,
                    // then DEK-wrapped; generate only for a fresh account
                    // with no existing DB file (never orphan existing data).
                    val recovered = pinLock.unlockKeysWithRecoveryKey(accId, recoveryKey).getOrNull()
                    val dbKey = recovered?.databaseKey
                        ?: pinLock.unwrapDatabaseKeyWithDek(accId, session.dek)
                        ?: run {
                            val existingDbFile =
                                LocketDatabase.databaseFileForAccount(getApplication(), accId)
                            if (existingDbFile.exists()) {
                                recovered?.zeroize()
                                session.dek.fill(0)
                                onDone(
                                    AppError.Validation(
                                        "کلید پایگاه‌داده قبلی این حساب بازیابی نشد. لطفاً از نسخه پشتیبان رمزنگاری‌شده استفاده کنید."
                                    )
                                )
                                return@launch
                            }
                            pinLock.generateDatabaseKey()
                        }
                    val pinRes = pinLock.setPin(newPin)
                    if (pinRes is AppResult.Err) {
                        recovered?.zeroize()
                        session.dek.fill(0)
                        dbKey.fill(0)
                        onDone(pinRes.error)
                        return@launch
                    }
                    val wrapRes = pinLock.storePinWrappedKeys(accId, newPin, session.dek, dbKey)
                    if (wrapRes is AppResult.Err) {
                        recovered?.zeroize()
                        session.dek.fill(0)
                        dbKey.fill(0)
                        onDone(wrapRes.error)
                        return@launch
                    }
                    pinLock.storeDekWrappedDatabaseKey(accId, session.dek, dbKey)
                    pinLock.storeRecoveryWrappedKeys(accId, recoveryKey, session.dek, dbKey)
                    recovered?.accountDek?.fill(0)
                    _profile.value = session.profile
                    settingsStore.update {
                        it.copy(
                            activeAccountId = accId,
                            activeDeviceId = session.deviceId,
                            setupCompleted = true,
                            setupStepIndex = 5
                        )
                    }
                    val opened = openUnlockedSession(accId, session.dek, dbKey)
                    if (opened) {
                        container.accountingRepository?.ensureDefaultCategories(accId)
                        emitToast("رمز عبور و پین جدید ثبت شد و پایگاه‌داده باز گردید.")
                        onDone(null)
                    } else {
                        onDone(AppError.EncryptionFailed)
                    }
                }
            }
        }
    }

    fun runMockSyncCycle() {
        viewModelScope.launch(Dispatchers.IO) { runSyncCycle(force = true) }
    }

    /**
     * M-09: one sync cycle. [force] is the manual button; automatic cycles
     * (auto-sync toggle) respect the Wi-Fi-only setting with a real
     * connectivity check instead of a hardcoded "on Wi-Fi".
     */
    private suspend fun runSyncCycle(force: Boolean) {
        val accId = settings.value.activeAccountId ?: return
        val devId = settings.value.activeDeviceId ?: "local"
        val dek = _activeDek.value ?: return
        run {
            val res = container.syncEngine.syncOnce(
                accId, devId, dek,
                isOnWifi = isOnWifi(),
                wifiOnly = settings.value.wifiOnlySync,
                force = force
            )
            val applied = if (res.pulledRecords.isNotEmpty()) {
                container.syncRecordApplier?.applyPulledRecords(res.pulledRecords) ?: 0
            } else 0
            val msg = if (SupabaseConfig.isConfigured) {
                "همگام‌سازی انجام شد (${PersianFormat.formatInt(res.pushedCount)} ارسال • ${PersianFormat.formatInt(applied)} دریافت)."
            } else {
                "صف محلی رمزنگاری‌شده پردازش شد (${PersianFormat.formatInt(res.pushedCount)} بسته • ${PersianFormat.formatInt(applied)} اعمال). هیچ سروری متصل نیست."
            }
            // Automatic cycles stay silent; the manual button reports.
            if (force) emitToast(msg)
        }
    }

    private fun isOnWifi(): Boolean {
        val cm = getApplication<Application>()
            .getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
    }

    fun exportEncryptedBackup(passphrase: String, onDone: (String?, AppError?) -> Unit) {
        val accId = settings.value.activeAccountId ?: return
        val dek = _activeDek.value ?: return
        val db = container.database ?: return
        val displayName = _profile.value?.displayName.orEmpty()
        viewModelScope.launch(Dispatchers.IO) {
            // H-05: a record that fails to decrypt aborts the export loudly.
            val payload = try {
                EncryptedBackupManager.buildFullDatabasePayload(db, accId, dek)
            } catch (e: com.example.core.backup.BackupDecryptException) {
                onDone(null, AppError.BackupError(e.message ?: "پشتیبان ساخته نشد."))
                return@launch
            }
            val res = kotlinx.coroutines.withContext(Dispatchers.Default) {
                EncryptedBackupManager.exportEncrypted(payload, passphrase, displayName)
            }
            when (res) {
                is AppResult.Ok -> onDone(res.value, null)
                is AppResult.Err -> onDone(null, res.error)
            }
        }
    }

    fun previewBackup(text: String, passphrase: String): AppResult<BackupPreview> =
        EncryptedBackupManager.decryptAndPreview(text, passphrase).map { it.preview }

    /** U02: Offloads PBKDF2 + AES-GCM backup decryption to Dispatchers.Default. */
    fun previewBackupAsync(text: String, passphrase: String, onDone: (AppResult<BackupPreview>) -> Unit) {
        viewModelScope.launch(Dispatchers.Default) {
            val res = EncryptedBackupManager.decryptAndPreview(text, passphrase).map { it.preview }
            kotlinx.coroutines.withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun restoreBackup(text: String, passphrase: String, onDone: (AppError?) -> Unit) {
        val accId = settings.value.activeAccountId ?: return
        val dek = _activeDek.value ?: return
        val db = container.database ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val res = kotlinx.coroutines.withContext(Dispatchers.Default) {
                EncryptedBackupManager.decryptAndPreview(text, passphrase)
            }
            when (res) {
                is AppResult.Ok -> {
                    try {
                        // H-06: enqueue applied rows for sync and reschedule
                        // alarms from the restored reminders.
                        val summary = EncryptedBackupManager.restoreFullDatabasePayload(
                            db, accId, dek, res.value.payloadJson,
                            onRecordChanged = { record -> container.enqueueSyncRecord(record) },
                            afterRestore = {
                                runCatching {
                                    LocketNotifications.reconcileAllAlarmsFromDb(getApplication(), db)
                                }
                            }
                        )
                        emitToast("بازیابی پشتیبان با موفقیت انجام شد (${PersianFormat.formatInt(summary.total)} رکورد).")
                        onDone(null)
                    } catch (t: Throwable) {
                        SafeLogger.e("LocketVM", "Backup restore failed", t.javaClass.simpleName)
                        onDone(AppError.BackupError("بازیابی پشتیبان ناموفق بود و هیچ داده‌ای به‌صورت ناقص تغییر نکرد."))
                    }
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

    /** M-14: re-arm all reminder alarms (e.g. exact-alarm permission granted). */
    fun rescheduleAllAlarms() {
        val db = container.database
        viewModelScope.launch(Dispatchers.IO) {
            if (db != null) {
                runCatching {
                    LocketNotifications.reconcileAllAlarmsFromDb(getApplication(), db)
                }
            } else {
                LocketNotifications.rescheduleAllFromIndex(getApplication())
            }
        }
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
        reg.registerAttentionProvider("accounting") {
            val list = mutableListOf<ModuleAttentionItem>()
            val pendingSenders = senders.value.count { it.status == "PENDING" }
            if (pendingSenders > 0) {
                list.add(ModuleAttentionItem("att_senders", "فرستنده‌های بانکی منتظر تأیید", "${PersianFormat.formatInt(pendingSenders)} فرستنده نیاز به بررسی دارد", "accounting_senders", true))
            }
            val discCount = discrepancies.value.size
            if (discCount > 0) {
                list.add(ModuleAttentionItem("att_disc", "اختلاف موجودی بانکی", "${PersianFormat.formatInt(discCount)} مورد اختلاف بیش از ۵٬۰۰۰ تومان", "accounting_discrepancies", true))
            }
            list
        }
        reg.registerAttentionProvider("notebook") {
            val list = mutableListOf<ModuleAttentionItem>()
            val now = System.currentTimeMillis()
            val dueReminders = reminders.value.count { !it.completed && it.nextTriggerAt <= now + 86_400_000L }
            if (dueReminders > 0) {
                list.add(ModuleAttentionItem("att_rem", "یادآورهای نزدیک یا سررسیدشده", "${PersianFormat.formatInt(dueReminders)} یادآور در ۲۴ ساعت آینده", "notebook_reminders", false))
            }
            // M-05: overdue is derived from the due date.
            val dueDebts = debts.value.count { isDebtOpen(it) }
            if (dueDebts > 0) {
                list.add(ModuleAttentionItem("att_debts", "بدهی، قسط یا چک باز", "${PersianFormat.formatInt(dueDebts)} مورد فعال", "notebook_debts", false))
            }
            val linkSug = _linkSuggestions.value.size
            if (linkSug > 0) {
                list.add(ModuleAttentionItem("att_links", "پیشنهاد اتصال تراکنش به بدهی", "${PersianFormat.formatInt(linkSug)} اتصال پیشنهادی منتظر تأیید", "notebook_debts", true))
            }
            list
        }
    }

    fun buildAttentionItems(): List<AttentionItem> =
        container.moduleRegistry.collectAttentionItems().map {
            AttentionItem(it.id, it.title, it.subtitle, it.targetRoute, it.isUrgent)
        }

    /**
     * C-06: global search queries the DAOs directly (one-shot suspend reads),
     * so notes/reminders/vault items are found from Home even if those tabs
     * were never visited. The old implementation read WhileSubscribed
     * StateFlow values, which are empty until their screen collects them.
     * Vault secrets are never searched.
     */
    suspend fun globalSearch(query: String): List<SearchHit> {
        if (query.isBlank()) return emptyList()
        val db = container.database ?: return emptyList()
        val accId = settings.value.activeAccountId ?: return emptyList()
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
            GlobalSearch.search(
                query = query,
                transactions = db.accountingDao().getTransactionsOnce(accId),
                notes = db.notebookDao().getNotesOnce(accId),
                reminders = db.notebookDao().getRemindersOnce(accId),
                vaultItems = db.vaultDao().getVaultItemsOnce(accId),
                hideAmounts = settings.value.hideAmounts
            )
        }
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
