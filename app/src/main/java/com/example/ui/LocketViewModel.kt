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
import com.example.core.notifications.LocketNotifications
import com.example.core.sync.PlainSyncRecord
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
import java.util.UUID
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
    val importProgress: StateFlow<ImportProgress> = container.accountingRepository.importProgress

    private val _gate = MutableStateFlow(computeInitialGate())
    val gate: StateFlow<AppGateState> = _gate.asStateFlow()

    private val _activeDek = MutableStateFlow<ByteArray?>(null)
    val activeDek: StateFlow<ByteArray?> = _activeDek.asStateFlow()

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

    private val accountIdFlow = settings.map { it.activeAccountId.orEmpty() }.distinctUntilChanged()

    val bankAccounts: StateFlow<List<BankAccountEntity>> = accountIdFlow
        .flatMapLatest { id -> if (id.isEmpty()) flowOf(emptyList()) else container.accountingRepository.observeBankAccounts(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val senders: StateFlow<List<BankSenderEntity>> = accountIdFlow
        .flatMapLatest { id -> if (id.isEmpty()) flowOf(emptyList()) else container.accountingRepository.observeSenders(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val transactions: StateFlow<List<BankTransactionEntity>> = accountIdFlow
        .flatMapLatest { id -> if (id.isEmpty()) flowOf(emptyList()) else container.accountingRepository.observeTransactions(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val categories: StateFlow<List<CategoryEntity>> = accountIdFlow
        .flatMapLatest { id -> if (id.isEmpty()) flowOf(emptyList()) else container.accountingRepository.observeCategories(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val reviewQueue: StateFlow<List<ReviewQueueEntity>> = accountIdFlow
        .flatMapLatest { id -> if (id.isEmpty()) flowOf(emptyList()) else container.accountingRepository.observeReviewQueue(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val discrepancies: StateFlow<List<DiscrepancyEntity>> = accountIdFlow
        .flatMapLatest { id -> if (id.isEmpty()) flowOf(emptyList()) else container.accountingRepository.observeDiscrepancies(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val notes: StateFlow<List<NoteEntity>> = accountIdFlow
        .flatMapLatest { id -> if (id.isEmpty()) flowOf(emptyList()) else container.notebookRepository.observeNotes(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val reminders: StateFlow<List<ReminderEntity>> = accountIdFlow
        .flatMapLatest { id -> if (id.isEmpty()) flowOf(emptyList()) else container.notebookRepository.observeReminders(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val debts: StateFlow<List<DebtEntity>> = accountIdFlow
        .flatMapLatest { id -> if (id.isEmpty()) flowOf(emptyList()) else container.notebookRepository.observeDebts(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val debtPayments: StateFlow<List<DebtPaymentEntity>> = accountIdFlow
        .flatMapLatest { id -> if (id.isEmpty()) flowOf(emptyList()) else container.notebookRepository.observeDebtPayments(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val vaultItems: StateFlow<List<VaultItemEntity>> = accountIdFlow
        .flatMapLatest { id -> if (id.isEmpty()) flowOf(emptyList()) else container.vaultRepository.observeItems(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val alerts: StateFlow<List<AppAlertEntity>> = accountIdFlow
        .flatMapLatest { id -> if (id.isEmpty()) flowOf(emptyList()) else container.database.alertsDao().observeAlerts(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        viewModelScope.launch {
            _hasAnyAccount.value = container.authPort.hasAnyAccount()
            refreshProfileAndAdminState()
        }
        // Recompute link suggestions whenever transactions or debts change
        viewModelScope.launch {
            combine(accountIdFlow, transactions, debts) { id, txs, ds -> Triple(id, txs, ds) }
                .collectLatest { (id, txs, ds) ->
                    if (id.isNotEmpty()) {
                        _linkSuggestions.value = container.notebookRepository.computeLinkSuggestions(id, txs, ds)
                    }
                }
        }
    }

    private fun computeInitialGate(): AppGateState {
        val s = settingsStore.settings.value
        return when {
            !s.setupCompleted || s.activeAccountId.isNullOrEmpty() || !pinLock.hasPin -> AppGateState.SETUP_REQUIRED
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
        _incomingSharedSms.value = text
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
        _currentTab.value = "home" // Clearing navigation stack prevents back-bypass
        _gate.value = AppGateState.LOCKED
    }

    // ---- Setup Wizard ----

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
                    pinLock.storeDeviceWrappedDek(session.profile.id, session.dek)
                    _activeDek.value = session.dek
                    _profile.value = session.profile
                    _pendingRecoveryKey.value = recoveryKey
                    _hasAnyAccount.value = true
                    container.accountingRepository.ensureDefaultCategories(session.profile.id)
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
                    if (wipePreviousIfDifferent && prevId != null && prevId != session.profile.id) {
                        container.database.accountingDao().deleteTransactionsForAccount(prevId)
                        container.database.accountingDao().deleteBankAccountsForAccount(prevId)
                        container.database.accountingDao().deleteSendersForAccount(prevId)
                        pinLock.clearAccountDek(prevId)
                    }
                    pinLock.storeDeviceWrappedDek(session.profile.id, session.dek)
                    _activeDek.value = session.dek
                    _profile.value = session.profile
                    container.accountingRepository.ensureDefaultCategories(session.profile.id)
                    settingsStore.update {
                        it.copy(
                            activeAccountId = session.profile.id,
                            activeDeviceId = session.deviceId,
                            setupStepIndex = maxOf(it.setupStepIndex, if (_pendingRecoveryKey.value != null) 2 else 3)
                        )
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
        when (val res = pinLock.setPin(pin)) {
            is AppResult.Ok -> {
                settingsStore.update { it.copy(setupStepIndex = maxOf(it.setupStepIndex, 4)) }
                onResult(null)
            }
            is AppResult.Err -> onResult(res.error)
        }
    }

    fun finishSetup() {
        settingsStore.update { it.copy(setupCompleted = true, setupStepIndex = 5) }
        LocketNotifications.syncPersistentStatusNotification(getApplication(), settings.value.smsTrackingEnabled)
        _gate.value = if (_activeDek.value != null) AppGateState.UNLOCKED else AppGateState.LOCKED
    }

    // ---- Unlock & Biometric ----

    fun unlockWithPin(pin: String, onResult: (Boolean, String?) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = pinLock.verifyPin(pin)) {
                is AppResult.Ok -> {
                    if (res.value) {
                        val accId = settings.value.activeAccountId
                        if (accId != null) {
                            // Check if this device was revoked
                            val devId = settings.value.activeDeviceId
                            if (devId != null && container.deviceSessionPort.isDeviceRevoked(accId, devId)) {
                                onResult(false, AppError.DeviceRevoked.userMessageFa)
                                return@launch
                            }
                            val dek = pinLock.loadDeviceWrappedDek(accId).getOrNull()
                            if (dek != null) _activeDek.value = dek
                        }
                        refreshProfileAndAdminState()
                        _gate.value = AppGateState.UNLOCKED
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
        when (val res = pinLock.finishBiometricUnlock(accId, authenticatedCipher)) {
            is AppResult.Ok -> {
                _activeDek.value = res.value
                viewModelScope.launch { refreshProfileAndAdminState() }
                _gate.value = AppGateState.UNLOCKED
                onResult(true, null)
            }
            is AppResult.Err -> onResult(false, res.error.userMessageFa)
        }
    }

    fun enrollBiometricWithCipher(authenticatedCipher: Cipher) {
        val accId = settings.value.activeAccountId ?: return
        val dek = _activeDek.value ?: return
        runCatching {
            pinLock.finishBiometricEnrollment(accId, dek, authenticatedCipher)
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

    fun importSmsTextBlock(sender: String, rawText: String, onDone: (ImportProgress) -> Unit = {}) {
        val accId = settings.value.activeAccountId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val result = container.accountingRepository.ingestRawTextBlock(
                accountId = accId,
                defaultSender = sender,
                rawBlock = rawText,
                onTxRecorded = { tx ->
                    if (settings.value.silentTransactionNotifications) {
                        val bank = IranianBanks.byId(tx.bankId).shortNameFa
                        val dir = if (tx.direction == "IN") "واریز" else "برداشت"
                        LocketNotifications.showSilentTransactionNotification(getApplication(), tx.id, bank, dir)
                    }
                }
            )
            // Enqueue encrypted summary into mock sync engine so remote store always holds ciphertext only
            _activeDek.value?.let { dek ->
                val devId = settings.value.activeDeviceId ?: "local"
                val obj = JSONObject().put("added", result.addedTransactions).put("ts", System.currentTimeMillis())
                container.syncEngine.enqueueEncrypted(
                    PlainSyncRecord(accId, "accounting_import_meta", UUID.randomUUID().toString(), obj.toString(), 1, System.currentTimeMillis()),
                    dek, devId
                )
            }
            onDone(result)
        }
    }

    fun cancelSmsImport() = container.accountingRepository.cancelImport()

    fun approveSender(sender: BankSenderEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            container.accountingRepository.approveSender(sender)
            emitToast("فرستنده «${sender.senderAddress}» تأیید شد.")
        }
    }

    fun rejectSender(sender: BankSenderEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            container.accountingRepository.rejectSender(sender)
            emitToast("فرستنده به فهرست ردشده‌ها منتقل شد.")
        }
    }

    fun revokeSender(sender: BankSenderEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            container.accountingRepository.revokeSender(sender)
            emitToast("تأیید فرستنده لغو شد و تاریخچه قبلی حفظ گردید.")
        }
    }

    fun updateBankAccount(acc: BankAccountEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            container.accountingRepository.updateBankAccount(acc)
            emitToast("تغییرات حساب ذخیره شد.")
        }
    }

    fun updateTransaction(tx: BankTransactionEntity, categoryId: String?, reason: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.accountingRepository.updateTransactionDetails(tx, categoryId, reason)
            emitToast("جزئیات تراکنش ذخیره شد.")
        }
    }

    fun acceptSuggestion(tx: BankTransactionEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            container.accountingRepository.acceptSuggestedCategory(tx)
            emitToast("دسته‌بندی پیشنهادی تأیید شد.")
        }
    }

    fun unmarkInternalTransfer(txId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.accountingRepository.unmarkInternalTransfer(txId)
            emitToast("از حالت انتقال داخلی خارج شد.")
        }
    }

    fun confirmAdjustment(disc: DiscrepancyEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            container.accountingRepository.confirmDiscrepancyAdjustment(disc)
            emitToast("تعدیل خنثی تراز با تأیید شما ثبت شد.")
        }
    }

    fun addCategory(nameFa: String, kind: String) {
        val accId = settings.value.activeAccountId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            when (val r = container.accountingRepository.addCategory(accId, nameFa, kind)) {
                is AppResult.Ok -> emitToast("دسته‌بندی اضافه شد.")
                is AppResult.Err -> emitToast(r.error.userMessageFa)
            }
        }
    }

    // ---- Notebook Actions ----

    fun decryptNoteSafe(note: NoteEntity): DecryptedNote {
        val dek = _activeDek.value ?: return DecryptedNote(note, "", emptyList())
        return container.notebookRepository.decryptNote(note, dek)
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
        viewModelScope.launch(Dispatchers.IO) {
            val saved = container.notebookRepository.saveNote(accId, dek, existing, title, noteType, bodyText, checklistItems)
            container.syncEngine.enqueueEncrypted(
                PlainSyncRecord(
                    accId, "note", saved.id,
                    JSONObject().put("title", saved.title).put("type", saved.noteType).put("pinned", saved.pinned).toString(),
                    saved.version, saved.updatedAt, saved.deleted
                ),
                dek, settings.value.activeDeviceId ?: "local"
            )
            onSaved(saved)
        }
    }

    fun toggleNotePin(note: NoteEntity) { viewModelScope.launch(Dispatchers.IO) { container.notebookRepository.togglePin(note) } }
    fun toggleNoteArchive(note: NoteEntity) { viewModelScope.launch(Dispatchers.IO) { container.notebookRepository.toggleArchive(note) } }
    fun trashNote(note: NoteEntity) { viewModelScope.launch(Dispatchers.IO) { container.notebookRepository.moveToTrash(note) } }
    fun restoreNote(note: NoteEntity) { viewModelScope.launch(Dispatchers.IO) { container.notebookRepository.restoreFromTrash(note) } }
    fun deleteNoteForever(note: NoteEntity) { viewModelScope.launch(Dispatchers.IO) { container.notebookRepository.deleteNoteForever(note) } }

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
        viewModelScope.launch(Dispatchers.IO) {
            val res = container.notebookRepository.saveReminder(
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
        viewModelScope.launch(Dispatchers.IO) {
            val updated = container.notebookRepository.snoozeReminder(r, minutes)
            LocketNotifications.scheduleReminderAlarm(getApplication(), updated)
            emitToast("یادآور به تعویق افتاد.")
        }
    }

    fun completeReminder(r: ReminderEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val updated = container.notebookRepository.completeOrAdvanceReminder(r)
            LocketNotifications.scheduleReminderAlarm(getApplication(), updated)
            emitToast(if (updated.completed) "یادآور انجام شد." else "نوبت بعدی یادآور تنظیم گردید.")
        }
    }

    fun deleteReminder(id: String) {
        viewModelScope.launch(Dispatchers.IO) { container.notebookRepository.deleteReminder(id) }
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
        viewModelScope.launch(Dispatchers.IO) {
            val res = container.notebookRepository.saveDebtOrCheck(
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
        viewModelScope.launch(Dispatchers.IO) {
            val res = container.notebookRepository.recordPayment(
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
        viewModelScope.launch(Dispatchers.IO) {
            val res = container.notebookRepository.recordPayment(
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
        viewModelScope.launch(Dispatchers.IO) {
            container.notebookRepository.rejectLinkSuggestion(accId, s.transaction.id, s.debt.id)
            _linkSuggestions.value = _linkSuggestions.value.filterNot {
                it.transaction.id == s.transaction.id && it.debt.id == s.debt.id
            }
        }
    }

    fun undoDebtPayment(paymentId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.notebookRepository.undoPayment(paymentId)
            emitToast("پرداخت لغو شد و مانده بازگردانده شد.")
        }
    }

    fun updateCheckStatus(debt: DebtEntity, status: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.notebookRepository.updateCheckStatus(debt, status)
        }
    }

    fun deleteDebt(debt: DebtEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            container.notebookRepository.deleteDebtAndFreeLinks(debt)
            emitToast("حذف شد و تراکنش متصل آزاد گردید.")
        }
    }

    // ---- Vault Actions ----

    fun decryptVaultItemSafe(item: VaultItemEntity): DecryptedVaultItem? {
        val dek = _activeDek.value ?: return null
        return container.vaultRepository.decryptItem(item, dek).getOrNull()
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
        viewModelScope.launch(Dispatchers.IO) {
            val res = container.vaultRepository.saveItem(
                accId, dek, itemKind, title, usernameOrLabel, websiteOrApp, secret, notes, algorithm, digits, period, existing
            )
            when (res) {
                is AppResult.Ok -> {
                    container.syncEngine.enqueueEncrypted(
                        PlainSyncRecord(
                            accId, "vault", res.value.id,
                            JSONObject().put("title", title).put("kind", itemKind).put("secret", secret).toString(),
                            res.value.version, res.value.updatedAt, res.value.deleted
                        ),
                        dek, settings.value.activeDeviceId ?: "local"
                    )
                    emitToast("در گاوصندوق با رمزنگاری ذخیره شد.")
                    onDone(null)
                }
                is AppResult.Err -> onDone(res.error)
            }
        }
    }

    fun toggleVaultFav(item: VaultItemEntity) { viewModelScope.launch(Dispatchers.IO) { container.vaultRepository.toggleFavorite(item) } }
    fun trashVaultItem(item: VaultItemEntity) { viewModelScope.launch(Dispatchers.IO) { container.vaultRepository.moveToTrash(item) } }
    fun restoreVaultItem(item: VaultItemEntity) { viewModelScope.launch(Dispatchers.IO) { container.vaultRepository.restoreFromTrash(item) } }
    fun deleteVaultForever(item: VaultItemEntity) { viewModelScope.launch(Dispatchers.IO) { container.vaultRepository.deletePermanently(item) } }

    fun copySecret(label: String, secret: String) {
        container.vaultRepository.copySecretWithAutoClear(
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
                    pinLock.storeDeviceWrappedDek(s.profile.id, s.dek)
                    _activeDek.value = s.dek
                    _profile.value = s.profile
                    emitToast("رمز جدید ثبت شد و داده‌ها با کلید بازیابی بازگشایی گردید.")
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
            val msg = if (SupabaseConfig.isConfigured) {
                "همگام‌سازی انجام شد (${PersianFormat.formatInt(res.pushedCount)} ارسال)."
            } else {
                "صف محلی آزمایشی پردازش شد (${PersianFormat.formatInt(res.pushedCount)} بسته رمزنگاری‌شده). هیچ سروری متصل نیست."
            }
            emitToast(msg)
        }
    }

    fun exportEncryptedBackup(passphrase: String, onDone: (String?, AppError?) -> Unit) {
        val accId = settings.value.activeAccountId ?: return
        val dek = _activeDek.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val txs = container.database.accountingDao().getTransactionsOnce(accId)
            val ns = container.database.notebookDao().getNotesOnce(accId)
            val rems = container.database.notebookDao().getRemindersOnce(accId)
            val ds = container.database.notebookDao().getDebtsOnce(accId)
            val vs = container.database.vaultDao().getVaultItemsOnce(accId)

            val payload = JSONObject().apply {
                put("transactions", JSONArray().apply {
                    txs.forEach { t ->
                        put(JSONObject().put("id", t.id).put("bankId", t.bankId).put("amountRial", t.amountRial)
                            .put("direction", t.direction).put("occurredAt", t.occurredAt).put("reason", t.reason))
                    }
                })
                put("notes", JSONArray().apply {
                    ns.forEach { n ->
                        val dec = container.notebookRepository.decryptNote(n, dek)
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
                        val dec = container.vaultRepository.decryptItem(v, dek).getOrNull()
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
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = EncryptedBackupManager.decryptAndPreview(text, passphrase)) {
                is AppResult.Ok -> {
                    val data = res.value.payloadJson
                    data.optJSONArray("notes")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            container.notebookRepository.saveNote(
                                accId, dek, null, o.optString("title"), o.optString("type", "NOTE"), o.optString("body")
                            )
                        }
                    }
                    data.optJSONArray("vault")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val secret = o.optString("secret")
                            if (secret.isNotEmpty()) {
                                container.vaultRepository.saveItem(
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
            pinLock.clearAccountDek(accId)
            _activeDek.value?.fill(0)
            _activeDek.value = null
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
        viewModelScope.launch(Dispatchers.IO) { container.database.alertsDao().markAllRead(accId) }
    }

    fun buildAttentionItems(): List<AttentionItem> {
        val items = mutableListOf<AttentionItem>()
        val pendingSenders = senders.value.count { it.status == "PENDING" }
        if (pendingSenders > 0) {
            items.add(AttentionItem("att_senders", "فرستنده‌های بانکی منتظر تأیید", "${PersianFormat.formatInt(pendingSenders)} فرستنده نیاز به بررسی دارد", "accounting", true))
        }
        val discCount = discrepancies.value.size
        if (discCount > 0) {
            items.add(AttentionItem("att_disc", "اختلاف موجودی بانکی", "${PersianFormat.formatInt(discCount)} مورد اختلاف بیش از ۵٬۰۰۰ تومان", "accounting", true))
        }
        val now = System.currentTimeMillis()
        val dueReminders = reminders.value.count { !it.completed && it.nextTriggerAt <= now + 86_400_000L }
        if (dueReminders > 0) {
            items.add(AttentionItem("att_rem", "یادآورهای نزدیک یا سررسیدشده", "${PersianFormat.formatInt(dueReminders)} یادآور در ۲۴ ساعت آینده", "notebook", false))
        }
        val dueDebts = debts.value.count { !it.deleted && it.status in listOf("OPEN", "PENDING", "OVERDUE") && (it.totalAmountRial - it.paidAmountRial) > 0 }
        if (dueDebts > 0) {
            items.add(AttentionItem("att_debts", "بدهی، قسط یا چک باز", "${PersianFormat.formatInt(dueDebts)} مورد فعال", "notebook", false))
        }
        val linkSug = _linkSuggestions.value.size
        if (linkSug > 0) {
            items.add(AttentionItem("att_links", "پیشنهاد اتصال تراکنش به بدهی", "${PersianFormat.formatInt(linkSug)} اتصال پیشنهادی منتظر تأیید", "notebook", true))
        }
        return items
    }

    /** Global search across transactions, notes, reminders, and vault titles (NEVER vault secrets!). */
    fun globalSearch(query: String): List<SearchHit> {
        val q = PersianFormat.searchKey(query)
        if (q.isEmpty()) return emptyList()
        val hits = mutableListOf<SearchHit>()
        transactions.value.filter {
            PersianFormat.searchKey("${it.merchantOrCounterparty} ${it.reason} ${IranianBanks.byId(it.bankId).nameFa}").contains(q)
        }.take(8).forEach { tx ->
            hits.add(SearchHit(tx.merchantOrCounterparty.ifBlank { IranianBanks.byId(tx.bankId).nameFa }, Money.formatTomanFromRial(tx.amountRial, settings.value.hideAmounts), "حسابداری", "accounting"))
        }
        notes.value.filter { !it.trashed && PersianFormat.searchKey(it.title).contains(q) }.take(8).forEach { n ->
            hits.add(SearchHit(n.title, if (n.noteType == "CHECKLIST") "چک‌لیست" else "یادداشت", "دفترچه", "notebook"))
        }
        reminders.value.filter { PersianFormat.searchKey("${it.title} ${it.notes}").contains(q) }.take(8).forEach { r ->
            hits.add(SearchHit(r.title, ReminderKind.fromId(r.reminderType).labelFa, "یادآور", "notebook"))
        }
        container.vaultRepository.searchSafe(vaultItems.value.filter { !it.trashed }, query).take(8).forEach { v ->
            hits.add(SearchHit(v.title, v.usernameOrLabel.ifBlank { v.websiteOrApp }, "گاوصندوق", "vault"))
        }
        return hits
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
