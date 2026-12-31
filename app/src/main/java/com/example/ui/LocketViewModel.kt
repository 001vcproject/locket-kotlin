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
import com.example.modules.assets.*
import com.example.modules.notebook.*
import com.example.modules.vault.*
import com.example.ui.viewmodel.AccountAdminActions
import com.example.ui.viewmodel.AccountingActions
import com.example.ui.viewmodel.AssetsActions
import com.example.ui.viewmodel.NotebookActions
import com.example.ui.viewmodel.VaultActions
import com.example.ui.viewmodel.VmActionHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import javax.crypto.Cipher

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

    private val _isUnlocking = MutableStateFlow(false)
    val isUnlocking: StateFlow<Boolean> = _isUnlocking.asStateFlow()

    private val _activeDek = MutableStateFlow<ByteArray?>(null)
    val activeDek: StateFlow<ByteArray?> = _activeDek.asStateFlow()

    @Volatile private var activeDbKey: ByteArray? = null

    /**
     * Session generation: incremented on every lock/sign-out/wipe.
     * Async flows (sign-in, register, PIN/biometric unlock, recovery,
     * sync, backup) capture the generation at start and must not commit
     * session state if it changed meanwhile — otherwise a slow unlock
     * finishing after lockNow() resurrected the session (DEK restored,
     * gate UNLOCKED, DB reopened) behind the user's back.
     */
    @Volatile private var sessionGeneration: Long = 0L
    private val sessionLock = Any()

    private fun isCurrentGeneration(generation: Long): Boolean =
        generation == sessionGeneration

    /** Runs [block] under the session lock iff [generation] is still current. */
    private fun commitIfCurrent(generation: Long, block: () -> Unit): Boolean =
        synchronized(sessionLock) {
            if (generation != sessionGeneration) {
                false
            } else {
                block()
                true
            }
        }

    private val _profile = MutableStateFlow<AccountProfile?>(null)
    val profile: StateFlow<AccountProfile?> = _profile.asStateFlow()

    private val _pendingRecoveryKey = MutableStateFlow<String?>(null)
    val pendingRecoveryKey: StateFlow<String?> = _pendingRecoveryKey.asStateFlow()

    @Volatile private var pendingRecoveryForWrap: String? = null

    // H-02: scoped to real ActivityResult launches, cleared on result.
    private val externalExemption = ExternalActivityExemption()
    @Volatile private var autoLockJob: Job? = null
    @Volatile private var autoSyncAfterChangeJob: Job? = null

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


    // M17: per-module action delegates. The host exposes only the session
    // state they already used; LocketViewModel keeps its public API and all
    // session-critical flows (gate, PIN, recovery, sync, backup, sign-out).
    private val actionHost = object : VmActionHost {
        override val container get() = this@LocketViewModel.container
        override val settings get() = this@LocketViewModel.settings
        override val scope get() = viewModelScope
        override fun application() = getApplication<android.app.Application>()
        override fun string(resId: Int): String = application().getString(resId)
        override fun emitToast(message: String) = this@LocketViewModel.emitToast(message)
        override fun activeDek(): ByteArray? = _activeDek.value
        override fun setImportProgress(progress: ImportProgress) {
            _importProgress.value = progress
        }
        override fun removeLinkSuggestion(transactionId: String, debtId: String) {
            _linkSuggestions.value = _linkSuggestions.value.filterNot {
                it.transaction.id == transactionId && it.debt.id == debtId
            }
        }
        override fun setProfile(profile: AccountProfile?) {
            _profile.value = profile
        }
        override suspend fun refreshProfileAndAdminState() =
            this@LocketViewModel.refreshProfileAndAdminState()
    }
    private val accountingActions = AccountingActions(actionHost)
    private val notebookActions = NotebookActions(actionHost)
    private val vaultActions = VaultActions(actionHost)
    private val assetsActions = AssetsActions(actionHost)
    private val accountAdminActions = AccountAdminActions(actionHost)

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

    val otherAssets: StateFlow<List<OtherAssetEntity>> = dbAndAccountFlow
        .flatMapLatest { (db, id) ->
            if (db == null || id.isEmpty()) flowOf(emptyList()) else db.assetsDao().observeOtherAssets(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val marketRates: StateFlow<Map<String, MarketRateEntity>> = container.databaseFlow
        .flatMapLatest { db ->
            if (db == null) flowOf(emptyList()) else db.assetsDao().observeMarketRates()
        }
        .map { list -> list.associateBy { it.assetKey } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val marketRatesStatus: StateFlow<MarketRatesStatus> = container.databaseFlow
        .flatMapLatest { db ->
            val repo = container.marketRatesRepository
            if (db == null || repo == null) flowOf(MarketRatesStatus()) else repo.status
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), MarketRatesStatus())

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
        container.syncEngine.seedTimestamps(
            pushAt = initialSettings.lastSyncPushAtMillis,
            pullAt = initialSettings.lastSyncPullAtMillis
        )
        container.bindKeyProviders(
            dekProvider = { _activeDek.value },
            deviceIdProvider = { settings.value.activeDeviceId ?: "local" }
        )
        container.onSyncRecordsCommitted = { scheduleAutoSyncAfterChange() }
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
        val generationAtSchedule = sessionGeneration
        autoLockJob = container.appScope.launch {
            if (delayMs > 0L) delay(delayMs)
            // Re-check: a picker may have been launched meanwhile, or the
            // user may already have locked/unlocked again (generation
            // changed) — never lock a newer session from a stale timer.
            if (!externalExemption.isActive() && _gate.value == AppGateState.UNLOCKED &&
                isCurrentGeneration(generationAtSchedule)
            ) {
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
        if (_gate.value == AppGateState.UNLOCKED) {
            assetsActions.refreshOnAppOpen()
            s.activeAccountId?.let { accId ->
                checkDeviceRevocationInBackground(accId, s.activeDeviceId)
            }
            if (s.autoSyncEnabled) {
                viewModelScope.launch(Dispatchers.IO) { runSyncCycle(force = false) }
            }
        } else if (s.setupCompleted) {
            // Even before PIN unlock, refresh public market rates on app open
            // (subject to the 30s coalescing floor) so notification stays current.
            viewModelScope.launch(Dispatchers.IO) {
                com.example.modules.assets.PublicRateRefresher.refresh(
                    getApplication(),
                    force = true
                )
            }
        }
        container.realtimePort.startForeground()
    }

    fun lockNow() {
        autoLockJob?.cancel()
        autoLockJob = null
        autoSyncAfterChangeJob?.cancel()
        autoSyncAfterChangeJob = null
        externalExemption.clear()
        synchronized(sessionLock) {
            sessionGeneration++
            _activeDek.value?.fill(0)
            _activeDek.value = null
            activeDbKey?.fill(0)
            activeDbKey = null
        }
        pendingRecoveryForWrap = null
        _pendingRecoveryKey.value = null
        container.closeAndLockDatabase()
        _pendingDeepLink.value = null
        // Deliberately NOT resetting _isUnlocking here: if an unlock attempt
        // is still in flight, clearing the flag would let a second PIN /
        // biometric attempt start in parallel, and the first attempt's
        // finally-block would then clear the second attempt's flag. The
        // in-flight attempt fails its generation check and clears the
        // flag itself when it finishes.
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
        val generation = sessionGeneration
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
                    if (!isCurrentGeneration(generation)) {
                        session.dek.fill(0)
                        onResult(AppError.Unauthorized)
                        return@launch
                    }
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
        val generation = sessionGeneration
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
                    if (!isCurrentGeneration(generation)) {
                        session.dek.fill(0)
                        onResult(AppError.Unauthorized)
                        return@launch
                    }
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
        val generation = sessionGeneration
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
                    if (!isCurrentGeneration(generation)) {
                        onResult(AppError.Unauthorized)
                        return@launch
                    }
                    activeDbKey = dbKey
                    try {
                        container.openEncryptedDatabase(dbKey, accId)
                        if (!isCurrentGeneration(generation)) {
                            container.closeAndLockDatabase()
                            onResult(AppError.Unauthorized)
                            return@launch
                        }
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
        if (_isUnlocking.value) return
        val generation = sessionGeneration
        _isUnlocking.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val accId = settings.value.activeAccountId
                if (accId == null) {
                    onResult(false, "حساب فعالی یافت نشد.")
                    return@launch
                }
                when (val res = pinLock.unlockKeysWithPin(accId, pin)) {
                    is AppResult.Ok -> {
                        val devId = settings.value.activeDeviceId
                        val opened = openUnlockedSession(accId, res.value.accountDek, res.value.databaseKey, generation)
                        if (opened) {
                            onResult(true, null)
                            checkDeviceRevocationInBackground(accId, devId)
                        } else {
                            onResult(false, AppError.EncryptionFailed.userMessageFa)
                        }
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
            } finally {
                _isUnlocking.value = false
            }
        }
    }

    /** H-10: Check device revocation asynchronously so offline/slow networks never stall unlock. */
    private fun checkDeviceRevocationInBackground(accountId: String, deviceId: String?) {
        if (deviceId.isNullOrBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            val revoked = runCatching {
                container.deviceSessionPort.isDeviceRevoked(accountId, deviceId)
            }.getOrDefault(false)
            if (revoked &&
                _gate.value == AppGateState.UNLOCKED &&
                settings.value.activeAccountId == accountId &&
                settings.value.activeDeviceId == deviceId
            ) {
                lockNow()
                emitToast(AppError.DeviceRevoked.userMessageFa)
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
        if (_isUnlocking.value) return
        val accId = settings.value.activeAccountId ?: return onResult(false, "حساب فعالی یافت نشد.")
        val generation = sessionGeneration
        _isUnlocking.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                when (val res = pinLock.finishBiometricUnlock(accId, authenticatedCipher)) {
                    is AppResult.Ok -> {
                        val devId = settings.value.activeDeviceId
                        val opened = openUnlockedSession(accId, res.value.accountDek, res.value.databaseKey, generation)
                        if (opened) {
                            onResult(true, null)
                            checkDeviceRevocationInBackground(accId, devId)
                        } else {
                            onResult(false, AppError.EncryptionFailed.userMessageFa)
                        }
                    }
                    is AppResult.Err -> {
                        if (res.error is AppError.BiometricInvalidated) {
                            pinLock.consumeBiometricInvalidationNotice()
                            settingsStore.update { it.copy(fingerprintEnabled = false) }
                        }
                        onResult(false, res.error.userMessageFa)
                    }
                }
            } finally {
                _isUnlocking.value = false
            }
        }
    }

    private suspend fun openUnlockedSession(
        accountId: String,
        dek: ByteArray,
        dbKey: ByteArray,
        generation: Long = sessionGeneration
    ): Boolean {
        if (!isCurrentGeneration(generation)) {
            dek.fill(0)
            dbKey.fill(0)
            return false
        }
        return try {
            // Ensure legacy upgraded users also get their DEK-wrapped DB key persisted
            if (!pinLock.hasDekWrappedDatabaseKey(accountId)) {
                pinLock.storeDekWrappedDatabaseKey(accountId, dek, dbKey)
            }
            // Critical path: open and verify SQLCipher database only.
            val db = container.openEncryptedDatabase(dbKey, accountId)
            // Final commit under the session lock: if lockNow() ran while
            // the DB was opening, do not resurrect the session.
            val committed = commitIfCurrent(generation) {
                _activeDek.value = dek
                activeDbKey = dbKey
                _gate.value = AppGateState.UNLOCKED
            }
            if (!committed) {
                dek.fill(0)
                dbKey.fill(0)
                container.closeAndLockDatabase()
                return false
            }
            // Defer all non-essential DB scans, spool drains, Vault migration,
            // alarm reconciliation, market rates, and remote Supabase calls
            // until AFTER the UI flips to UNLOCKED so unlock feels immediate.
            viewModelScope.launch(Dispatchers.IO) {
                if (!isCurrentGeneration(generation)) return@launch
                runCatching { container.syncEngine.refreshStatus(accountId) }
                if (!isCurrentGeneration(generation)) return@launch
                runCatching { container.vaultRepository?.migrateLegacyItemsIfNeeded(accountId, dek) }
                if (!isCurrentGeneration(generation)) return@launch
                runCatching { LocketNotifications.reconcileAllAlarmsFromDb(getApplication(), db) }
                if (!isCurrentGeneration(generation)) return@launch
                drainLockedSmsSpool(accountId)
            }
            if (settings.value.autoSyncEnabled) {
                viewModelScope.launch(Dispatchers.IO) {
                    if (isCurrentGeneration(generation)) runSyncCycle(force = false)
                }
            }
            viewModelScope.launch(Dispatchers.IO) {
                if (!isCurrentGeneration(generation)) return@launch
                val cachedPublic = com.example.core.notifications.NotificationRateCache.loadRates(getApplication()).values
                container.marketRatesRepository?.mergeExternalRates(cachedPublic)
                container.marketRatesRepository?.hydrateLastFetchedFromDb()
                container.marketRatesRepository?.refreshIfNeeded(force = true)
            }
            viewModelScope.launch(Dispatchers.IO) {
                if (!isCurrentGeneration(generation)) return@launch
                refreshProfileAndAdminState()
            }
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
                fullHistory = false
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
        val generation = sessionGeneration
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
            val opened = openUnlockedSession(accId, keys.accountDek, keys.databaseKey, generation)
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
            synchronized(sessionLock) {
                sessionGeneration++
                _activeDek.value?.fill(0)
                _activeDek.value = null
                activeDbKey?.fill(0)
                activeDbKey = null
            }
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
                AppErrorHandler.show(res.error, ::emitToast)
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

    fun computeMonthlyReport(
        year: Int,
        month: Int,
        txs: List<BankTransactionEntity>,
        cats: List<CategoryEntity>
    ): MonthlyReport =
        accountingActions.computeMonthlyReport(year, month, txs, cats)

    fun importSmsTextBlock(sender: String, rawText: String, onDone: (ImportProgress) -> Unit = {}) =
        accountingActions.importSmsTextBlock(sender, rawText, onDone)

    fun importLastThreeMonthsSms(onDone: (ImportProgress) -> Unit = {}) =
        accountingActions.importLastThreeMonthsSms(onDone)

    fun cancelSmsImport() =
        accountingActions.cancelSmsImport()

    fun approveSender(sender: BankSenderEntity) =
        accountingActions.approveSender(sender)

    fun resolveReviewItem(
        item: ReviewQueueEntity,
        approveAsTransaction: Boolean,
        direction: String = "OUT",
        amountToman: Long? = null,
        merchant: String = ""
    ) =
        accountingActions.resolveReviewItem(item, approveAsTransaction, direction, amountToman, merchant)

    fun rejectSender(sender: BankSenderEntity) =
        accountingActions.rejectSender(sender)

    fun revokeSender(sender: BankSenderEntity) =
        accountingActions.revokeSender(sender)

    fun updateBankAccount(acc: BankAccountEntity) =
        accountingActions.updateBankAccount(acc)

    fun updateTransaction(tx: BankTransactionEntity, categoryId: String?, reason: String) =
        accountingActions.updateTransaction(tx, categoryId, reason)

    fun acceptSuggestion(tx: BankTransactionEntity) =
        accountingActions.acceptSuggestion(tx)

    fun unmarkInternalTransfer(txId: String) =
        accountingActions.unmarkInternalTransfer(txId)

    fun confirmAdjustment(disc: DiscrepancyEntity) =
        accountingActions.confirmAdjustment(disc)

    fun addCategory(nameFa: String, kind: String) =
        accountingActions.addCategory(nameFa, kind)

    fun renameCategory(cat: CategoryEntity, newName: String) =
        accountingActions.renameCategory(cat, newName)

    fun toggleCategoryHidden(cat: CategoryEntity) =
        accountingActions.toggleCategoryHidden(cat)

    fun computePerPersonPositions(debtList: List<DebtEntity>): List<PersonNetPosition> =
        notebookActions.computePerPersonPositions(debtList)

    fun decryptNoteSafe(note: NoteEntity): DecryptedNote =
        notebookActions.decryptNoteSafe(note)

    fun saveNote(
        existing: NoteEntity? = null,
        title: String,
        noteType: String,
        bodyText: String = "",
        checklistItems: List<ChecklistItem> = emptyList(),
        onSaved: (NoteEntity) -> Unit = {}
    ) =
        notebookActions.saveNote(existing, title, noteType, bodyText, checklistItems, onSaved)

    fun toggleNotePin(note: NoteEntity) =
        notebookActions.toggleNotePin(note)

    fun toggleNoteArchive(note: NoteEntity) =
        notebookActions.toggleNoteArchive(note)

    fun trashNote(note: NoteEntity) =
        notebookActions.trashNote(note)

    fun restoreNote(note: NoteEntity) =
        notebookActions.restoreNote(note)

    fun deleteNoteForever(note: NoteEntity) =
        notebookActions.deleteNoteForever(note)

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
    ) =
        notebookActions.saveReminder(title, kind, date, hour, minute, recurrence, customDays, advanceMin, amountToman, birthYear, notes, existing, onDone)

    fun snoozeReminder(r: ReminderEntity, minutes: Int) =
        notebookActions.snoozeReminder(r, minutes)

    fun completeReminder(r: ReminderEntity) =
        notebookActions.completeReminder(r)

    fun deleteReminder(id: String, onDeleted: (ReminderEntity?) -> Unit = {}) =
        notebookActions.deleteReminder(id, onDeleted)

    fun restoreReminder(snapshot: ReminderEntity) =
        notebookActions.restoreReminder(snapshot)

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
    ) =
        notebookActions.saveDebt(itemKind, direction, personName, title, amountToman, dueDate, installmentCount, bankId, checkTail, note, existing, onDone)

    fun recordCashSettlement(debtId: String, amountToman: Long, note: String, onDone: (AppError?) -> Unit) =
        notebookActions.recordCashSettlement(debtId, amountToman, note, onDone)

    fun confirmLinkSuggestion(s: LinkSuggestion) =
        notebookActions.confirmLinkSuggestion(s)

    fun rejectLinkSuggestion(s: LinkSuggestion) =
        notebookActions.rejectLinkSuggestion(s)

    fun undoDebtPayment(paymentId: String) =
        notebookActions.undoDebtPayment(paymentId)

    fun updateCheckStatus(debt: DebtEntity, status: String) =
        notebookActions.updateCheckStatus(debt, status)

    fun deleteDebt(debt: DebtEntity) =
        notebookActions.deleteDebt(debt)

    fun findDuplicateVaultIds(items: List<VaultItemEntity>): Set<String> =
        vaultActions.findDuplicateVaultIds(items)

    fun searchVaultSafe(items: List<VaultItemEntity>, query: String): List<VaultItemEntity> =
        vaultActions.searchVaultSafe(items, query)

    fun decryptVaultItemSafe(item: VaultItemEntity): DecryptedVaultItem? =
        vaultActions.decryptVaultItemSafe(item)

    fun saveVaultEmail(
        email: String,
        label: String,
        password: String,
        notes: String,
        existing: VaultItemEntity? = null,
        onDone: (VaultItemEntity?, AppError?) -> Unit
    ) = vaultActions.saveVaultEmail(email, label, password, notes, existing, onDone)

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
        parentId: String? = null,
        onDone: (AppError?) -> Unit
    ) =
        vaultActions.saveVaultItem(itemKind, title, usernameOrLabel, websiteOrApp, secret, notes, algorithm, digits, period, existing, parentId, onDone)

    fun reassignVaultItemParent(item: VaultItemEntity, newParentId: String, onDone: (AppError?) -> Unit = {}) =
        vaultActions.reassignVaultItemParent(item, newParentId, onDone)

    fun migrateVaultHierarchyIfNeeded() =
        vaultActions.migrateVaultHierarchyIfNeeded()

    fun toggleVaultFav(item: VaultItemEntity) =
        vaultActions.toggleVaultFav(item)

    fun trashVaultItem(item: VaultItemEntity) =
        vaultActions.trashVaultItem(item)

    fun restoreVaultItem(item: VaultItemEntity) =
        vaultActions.restoreVaultItem(item)

    fun deleteVaultForever(item: VaultItemEntity) =
        vaultActions.deleteVaultForever(item)

    fun copySecret(label: String, secret: String) =
        vaultActions.copySecret(label, secret)

    // ---- Settings, Account, Admin, Devices, Sync, Backup ----

    // ---- Account, Admin, Devices (delegated, M17) ----

    fun updateProfileName(newName: String) =
        accountAdminActions.updateProfileName(newName)

    fun createInvite(invitedEmail: String, onCreated: (String?, AppError?) -> Unit) =
        accountAdminActions.createInvite(invitedEmail, onCreated)

    fun revokeInvite(inviteId: String) =
        accountAdminActions.revokeInvite(inviteId)

    fun refreshDevices() =
        accountAdminActions.refreshDevices()

    fun renameDevice(deviceId: String, newName: String) =
        accountAdminActions.renameDevice(deviceId, newName)

    fun revokeDevice(deviceId: String) =
        accountAdminActions.revokeDevice(deviceId, onSelfRevoked = { lockNow() })

    fun signOutEverywhere() =
        accountAdminActions.signOutEverywhere()

    fun cleanupOldDevices(deviceIds: List<String>) =
        accountAdminActions.cleanupOldDevices(deviceIds)

    /**
     * Persists a change to syncable user preferences, bumps the LWW sync
     * version/timestamp, enqueues the encrypted `settings` record in the
     * outbox, and schedules an automatic debounced sync cycle.
     */
    fun updateSyncableSettings(transform: (LocketSettings) -> LocketSettings) {
        val now = System.currentTimeMillis()
        settingsStore.update { cur ->
            val next = transform(cur)
            next.copy(
                settingsSyncVersion = cur.settingsSyncVersion.coerceAtLeast(0L) + 1L,
                settingsSyncUpdatedAt = maxOf(cur.settingsSyncUpdatedAt + 1L, now)
            )
        }
        val updated = settingsStore.settings.value
        val accId = updated.activeAccountId
        if (_gate.value == AppGateState.UNLOCKED && !accId.isNullOrEmpty()) {
            val generation = sessionGeneration
            viewModelScope.launch(Dispatchers.IO) {
                if (!isCurrentGeneration(generation)) return@launch
                runCatching { container.enqueueSettingsForSync(accId, updated) }
                scheduleAutoSyncAfterChange()
            }
        }
    }

    fun changePassword(current: String, next: String, onDone: (AppError?) -> Unit) =
        accountAdminActions.changePassword(current, next, onDone)

    fun resetPasswordWithRecoveryKey(email: String, recoveryKey: String, newPassword: String, onDone: (AppError?) -> Unit) {
        val generation = sessionGeneration
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = container.authPort.resetPasswordWithRecoveryKey(email, recoveryKey, newPassword)) {
                is AppResult.Ok -> {
                    val s = res.value
                    if (!isCurrentGeneration(generation)) {
                        s.dek.fill(0)
                        onDone(AppError.Unauthorized)
                        return@launch
                    }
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
        val generation = sessionGeneration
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
                    val opened = openUnlockedSession(accId, session.dek, dbKey, generation)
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

    /**
     * A committed local change only enqueues an encrypted outbox row;
     * without this trigger it waited for the next unlock/foreground or
     * the manual button. Debounce bursts (imports, multi-row edits)
     * into one automatic cycle shortly after the change. Wi-Fi-only
     * and failure backoff are still honoured inside the cycle.
     */
    private fun scheduleAutoSyncAfterChange() {
        if (_gate.value != AppGateState.UNLOCKED || !settings.value.autoSyncEnabled) return
        autoSyncAfterChangeJob?.cancel()
        val generation = sessionGeneration
        autoSyncAfterChangeJob = viewModelScope.launch(Dispatchers.IO) {
            delay(1_500L)
            if (!isCurrentGeneration(generation) ||
                _gate.value != AppGateState.UNLOCKED ||
                !settings.value.autoSyncEnabled
            ) return@launch
            // If another cycle was already running it may have fetched
            // its batch before this row was queued; retry once after it.
            if (runSyncCycle(force = false)) {
                delay(3_000L)
                if (isCurrentGeneration(generation) &&
                    _gate.value == AppGateState.UNLOCKED &&
                    settings.value.autoSyncEnabled
                ) {
                    runSyncCycle(force = false)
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
    /** Returns true when a cycle was already running (nothing was sent). */
    private suspend fun runSyncCycle(force: Boolean): Boolean {
        val generation = sessionGeneration
        val accId = settings.value.activeAccountId ?: return false
        val devId = settings.value.activeDeviceId ?: "local"
        // Copy DEK so lockNow() zeroing _activeDek cannot corrupt an in-flight sync operation.
        val dek = _activeDek.value?.copyOf() ?: return false
        try {
            // If this device has never completed a pull for this account yet,
            // seed all existing local rows into the encrypted outbox so signing
            // in on a second phone merges local accounts/assets upward.
            if (container.syncEngine.lastPulledSeq(accId) == 0L) {
                container.enqueueAllLocalRecordsForSync(accId)
                container.settingsStore.update { it.copy(otherAssetsReseededV1 = true) }
            } else if (!settings.value.otherAssetsReseededV1) {
                // C-01: re-enqueue all local other_assets once after the schema fix.
                container.enqueueAllOtherAssetsForSync(accId)
                container.settingsStore.update { it.copy(otherAssetsReseededV1 = true) }
            }
            val applier = container.syncRecordApplier
            val pageApplier = applier?.let { a ->
                com.example.core.sync.SyncPageApplier { aId, items, prevSeq, prevWm, prevSeen, minFail, now ->
                    a.applyPageAndCommitCursor(aId, items, prevSeq, prevWm, prevSeen, minFail, now)
                }
            }
            val res = container.syncEngine.syncOnce(
                accId, devId, dek,
                isOnWifi = isOnWifi(),
                wifiOnly = settings.value.wifiOnlySync,
                force = force,
                pageApplier = pageApplier,
                onResolveSuperseded = applier?.let { a ->
                    { aId, superseded, remote ->
                        a.buildSupersededRequeueRecords(aId, superseded, remote)
                    }
                }
            )
            val st = container.syncEngine.status.value
            val prevPush = settings.value.lastSyncPushAtMillis
            val prevPull = settings.value.lastSyncPullAtMillis
            val nextPush = maxOf(prevPush, st.lastPushAt ?: 0L)
            val nextPull = maxOf(prevPull, st.lastPullAt ?: 0L)
            if (nextPush != prevPush || nextPull != prevPull) {
                settingsStore.update {
                    it.copy(lastSyncPushAtMillis = nextPush, lastSyncPullAtMillis = nextPull)
                }
            }
            if (res.error is AppError.DeviceRevoked &&
                isCurrentGeneration(generation) &&
                _gate.value == AppGateState.UNLOCKED
            ) {
                lockNow()
                emitToast(AppError.DeviceRevoked.userMessageFa)
                return false
            }
            val applied = if (pageApplier != null) {
                res.appliedCount
            } else if (res.pulledRecords.isNotEmpty()) {
                applier?.applyPulledRecords(res.pulledRecords) ?: 0
            } else 0
            val msg = buildString {
                if (SupabaseConfig.isConfigured) {
                    append("همگام‌سازی انجام شد (${PersianFormat.formatInt(res.pushedCount)} ارسال • ${PersianFormat.formatInt(applied)} دریافت)")
                } else {
                    append("صف محلی رمزنگاری‌شده پردازش شد (${PersianFormat.formatInt(res.pushedCount)} بسته • ${PersianFormat.formatInt(applied)} اعمال). هیچ سروری متصل نیست")
                }
                if (res.permanentFailures.isNotEmpty()) {
                    append(" • ${PersianFormat.formatInt(res.permanentFailures.size)} خطای قرنطینه‌شده")
                } else if (res.quarantined.isNotEmpty()) {
                    append(" • ${PersianFormat.formatInt(res.quarantined.size)} مورد در قرنطینه")
                }
                if (res.supersededEnvelopes.isNotEmpty()) {
                    append(" • ${PersianFormat.formatInt(res.supersededEnvelopes.size)} تعارض در انتظار ادغام")
                }
                append(".")
            }
            // Automatic cycles stay silent; the manual button reports.
            // A cycle that outlived a lock does not report into the
            // locked/new session.
            if (force && isCurrentGeneration(generation)) emitToast(msg)
            return res.alreadyRunning
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            // Task B: outbox/quarantine writes now throw instead of
            // silently dropping when the DB closes mid-cycle (lock
            // race). The queued rows stay queued for the next cycle;
            // never crash the unlocked session over it.
            SafeLogger.e("LocketVM", "Sync cycle aborted", t.javaClass.simpleName)
            if (force && isCurrentGeneration(generation)) {
                emitToast("همگام‌سازی کامل نشد؛ موارد در صف محلی باقی ماندند.")
            }
        } finally {
            dek.fill(0)
        }
        return false
    }

    fun refreshMarketRates(force: Boolean = true) =
        assetsActions.refreshMarketRates(force = force)

    fun saveOtherAsset(
        assetKey: String,
        customName: String,
        unitFa: String,
        quantity: Double,
        manualUnitPriceRial: Long?,
        note: String,
        existing: OtherAssetEntity? = null,
        onDone: (AppError?) -> Unit
    ) = assetsActions.saveOtherAsset(assetKey, customName, unitFa, quantity, manualUnitPriceRial, note, existing, onDone)

    fun deleteOtherAsset(asset: OtherAssetEntity) =
        assetsActions.deleteOtherAsset(asset)

    private fun isOnWifi(): Boolean {
        val cm = getApplication<Application>()
            .getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
    }

    fun exportEncryptedBackup(passphrase: String, onDone: (String?, AppError?) -> Unit) {
        val generation = sessionGeneration
        val accId = settings.value.activeAccountId ?: return
        // Copy: lockNow() zeroes the live DEK in place.
        val dek = _activeDek.value?.copyOf() ?: return
        val db = container.database ?: run { dek.fill(0); return }
        val displayName = _profile.value?.displayName.orEmpty()
        viewModelScope.launch(Dispatchers.IO) {
          try {
            // H-05: a record that fails to decrypt aborts the export loudly.
            val payload = try {
                EncryptedBackupManager.buildFullDatabasePayload(
                    db, accId, dek, settingsStore.settings.value.categoryRulesJson
                )
            } catch (e: com.example.core.backup.BackupDecryptException) {
                onDone(null, AppError.BackupError(e.message ?: "پشتیبان ساخته نشد."))
                return@launch
            }
            val res = kotlinx.coroutines.withContext(Dispatchers.Default) {
                EncryptedBackupManager.exportEncrypted(payload, passphrase, displayName)
            }
            when (res) {
                is AppResult.Ok -> {
                    if (isCurrentGeneration(generation)) {
                        settingsStore.update { it.copy(lastBackupAtMillis = System.currentTimeMillis()) }
                        onDone(res.value, null)
                    } else onDone(null, AppError.Unauthorized)
                }
                is AppResult.Err -> onDone(null, res.error)
            }
          } finally {
            dek.fill(0)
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

    /** Phase 1: Read-only dry-run backup integrity check off the main thread. */
    fun verifyBackupIntegrityAsync(
        text: String,
        passphrase: String,
        onDone: (com.example.core.backup.BackupVerifyReport) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.Default) {
            val report = EncryptedBackupManager.verifyIntegrity(text, passphrase)
            kotlinx.coroutines.withContext(Dispatchers.Main) { onDone(report) }
        }
    }

    fun dismissBackupNudge() {
        settingsStore.update { it.copy(backupNudgeDismissedAtMillis = System.currentTimeMillis()) }
    }

    fun loadQuarantinedRecords(onLoaded: (List<com.example.core.sync.QuarantinedRecord>) -> Unit) {
        val accId = settings.value.activeAccountId ?: run {
            onLoaded(emptyList())
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val list = runCatching { container.syncEngine.quarantinedRecords(accId) }.getOrDefault(emptyList())
            kotlinx.coroutines.withContext(Dispatchers.Main) { onLoaded(list) }
        }
    }

    fun retryAllQuarantined(onDone: (Int) -> Unit = {}) {
        val accId = settings.value.activeAccountId ?: run {
            onDone(0)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val cleared = runCatching { container.syncEngine.retryAllQuarantined(accId) }.getOrDefault(0)
            if (cleared > 0) {
                emitToast("${PersianFormat.formatInt(cleared)} مورد از قرنطینه برای تلاش مجدد آماده شد.")
                runSyncCycle(force = true)
            }
            kotlinx.coroutines.withContext(Dispatchers.Main) { onDone(cleared) }
        }
    }

    fun restoreBackup(text: String, passphrase: String, onDone: (AppError?) -> Unit) {
        val generation = sessionGeneration
        val accId = settings.value.activeAccountId ?: return
        val dek = _activeDek.value?.copyOf() ?: return
        val db = container.database ?: run { dek.fill(0); return }
        viewModelScope.launch(Dispatchers.IO) {
          try {
            if (!isCurrentGeneration(generation)) {
                onDone(AppError.Unauthorized)
                return@launch
            }
            val res = kotlinx.coroutines.withContext(Dispatchers.Default) {
                EncryptedBackupManager.decryptAndPreview(text, passphrase)
            }
            when (res) {
                is AppResult.Ok -> {
                    if (!isCurrentGeneration(generation)) {
                        onDone(AppError.Unauthorized)
                        return@launch
                    }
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
                            },
                            existingCategoryRulesJson = settingsStore.settings.value.categoryRulesJson,
                            onCategoryRulesMerged = { merged ->
                                settingsStore.update { cur ->
                                    cur.copy(categoryRulesJson = CategoryRuleStore.encode(merged))
                                }
                            }
                        )
                        // Ensure legacy v2 backups containing linked sites are flattened losslessly.
                        runCatching { container.vaultRepository?.migrateLegacyItemsIfNeeded(accId, dek) }
                        // Task B: restore enqueued inside its transaction
                        // with status refresh deferred; publish counts now.
                        container.syncEngine.refreshStatus(accId)
                        if (settings.value.autoSyncEnabled) {
                            scheduleAutoSyncAfterChange()
                        }
                        emitToast("بازیابی پشتیبان با موفقیت انجام شد (${PersianFormat.formatInt(summary.total)} رکورد).")
                        onDone(null)
                    } catch (t: Throwable) {
                        SafeLogger.e("LocketVM", "Backup restore failed", t.javaClass.simpleName)
                        onDone(AppError.BackupError("بازیابی پشتیبان ناموفق بود و هیچ داده‌ای به‌صورت ناقص تغییر نکرد."))
                    }
                }
                is AppResult.Err -> onDone(res.error)
            }
          } finally {
            dek.fill(0)
          }
        }
    }

    fun signOut() {
        val accId = settings.value.activeAccountId ?: return
        val devId = settings.value.activeDeviceId ?: ""
        viewModelScope.launch(Dispatchers.IO) {
            container.authPort.signOut(accId, devId)
            pinLock.clearAccountKeys(accId)
            synchronized(sessionLock) {
                sessionGeneration++
                _activeDek.value?.fill(0)
                _activeDek.value = null
                activeDbKey?.fill(0)
                activeDbKey = null
            }
            container.closeAndLockDatabase()
            _profile.value = null
            settingsStore.update { it.copy(activeAccountId = null, activeDeviceId = null, setupCompleted = false, setupStepIndex = 1) }
            _gate.value = AppGateState.SETUP_REQUIRED
        }
    }

    fun setSmsTrackingEnabled(enabled: Boolean) {
        settingsStore.update { it.copy(smsTrackingEnabled = enabled) }
        val active = enabled && settings.value.setupCompleted
        LocketNotifications.syncPersistentStatusNotification(getApplication(), active)
        if (active) {
            com.example.modules.assets.MarketRatesRefreshScheduler.ensureScheduled(getApplication())
        } else {
            com.example.modules.assets.MarketRatesRefreshScheduler.cancel(getApplication())
        }
    }

    fun setNotificationRateKeys(firstKey: String, secondKey: String) {
        val (k1, k2) = com.example.core.notifications.PersistentNotificationFormatter.resolveRateKeys(firstKey, secondKey)
        settingsStore.update { it.copy(notifRateKey1 = k1, notifRateKey2 = k2) }
        LocketNotifications.syncPersistentStatusNotification(
            getApplication(),
            settings.value.smsTrackingEnabled && settings.value.setupCompleted
        )
        emitToast("نرخ‌های اعلان دائمی به‌روزرسانی شد.")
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
                hideAmounts = settings.value.hideAmounts,
                debts = db.notebookDao().getDebtsOnce(accId)
            )
        }
    }

    fun addCategoryRule(keyword: String, categoryId: String) {
        val kw = keyword.trim()
        if (kw.isEmpty() || categoryId.isBlank()) return
        val now = System.currentTimeMillis()
        var savedRule: CategoryRule? = null
        settingsStore.update { cur ->
            val allRules = CategoryRuleStore.parseAll(cur.categoryRulesJson).toMutableList()
            val existingIdx = allRules.indexOfFirst {
                !it.deleted && PersianFormat.searchKey(it.keyword) == PersianFormat.searchKey(kw)
            }
            val nextRule = if (existingIdx >= 0) {
                val old = allRules[existingIdx]
                old.copy(
                    keyword = kw,
                    categoryId = categoryId,
                    enabled = true,
                    version = old.version + 1L,
                    updatedAt = maxOf(old.updatedAt + 1L, now),
                    deleted = false
                )
            } else {
                CategoryRule(
                    keyword = kw,
                    categoryId = categoryId,
                    enabled = true,
                    version = 1L,
                    updatedAt = now,
                    deleted = false
                )
            }
            savedRule = nextRule
            if (existingIdx >= 0) allRules[existingIdx] = nextRule
            else allRules.add(0, nextRule)
            cur.copy(categoryRulesJson = CategoryRuleStore.encode(allRules))
        }
        savedRule?.let { enqueueCategoryRuleAndSync(it) }
        emitToast("قانون هوشمند دسته‌بندی ذخیره شد.")
    }

    fun toggleCategoryRule(ruleId: String) {
        val now = System.currentTimeMillis()
        var updatedRule: CategoryRule? = null
        settingsStore.update { cur ->
            val allRules = CategoryRuleStore.parseAll(cur.categoryRulesJson).map {
                if (it.id == ruleId && !it.deleted) {
                    it.copy(
                        enabled = !it.enabled,
                        version = it.version + 1L,
                        updatedAt = maxOf(it.updatedAt + 1L, now)
                    ).also { next -> updatedRule = next }
                } else it
            }
            cur.copy(categoryRulesJson = CategoryRuleStore.encode(allRules))
        }
        updatedRule?.let { enqueueCategoryRuleAndSync(it) }
    }

    fun deleteCategoryRule(ruleId: String) {
        val now = System.currentTimeMillis()
        var tombstone: CategoryRule? = null
        settingsStore.update { cur ->
            val allRules = CategoryRuleStore.parseAll(cur.categoryRulesJson).map {
                if (it.id == ruleId) {
                    it.copy(
                        keyword = "",
                        categoryId = "",
                        enabled = false,
                        version = it.version + 1L,
                        updatedAt = maxOf(it.updatedAt + 1L, now),
                        deleted = true
                    ).also { dead -> tombstone = dead }
                } else it
            }
            cur.copy(categoryRulesJson = CategoryRuleStore.encode(allRules))
        }
        tombstone?.let { enqueueCategoryRuleAndSync(it) }
    }

    private fun enqueueCategoryRuleAndSync(rule: CategoryRule) {
        val accId = settingsStore.settings.value.activeAccountId
        if (_gate.value == AppGateState.UNLOCKED && !accId.isNullOrEmpty()) {
            val generation = sessionGeneration
            viewModelScope.launch(Dispatchers.IO) {
                if (!isCurrentGeneration(generation)) return@launch
                runCatching { container.enqueueCategoryRuleForSync(accId, rule) }
                scheduleAutoSyncAfterChange()
            }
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
