package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.data.*
import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate
import com.example.core.util.Money
import com.example.core.util.PersianFormat
import com.example.modules.accounting.IranianBanks
import com.example.modules.notebook.effectiveDebtStatus
import com.example.modules.notebook.ChecklistItem
import com.example.modules.notebook.NotebookRepository
import com.example.modules.notebook.ReminderKind
import com.example.ui.LocketViewModel
import com.example.ui.components.LocketFullScreenEditor
import com.example.ui.components.GlassCard
import com.example.ui.components.GlassSearchBar
import com.example.ui.components.GroupedListCard
import com.example.ui.components.JalaliDatePickerDialog
import com.example.ui.components.LiquidSegmentedControl
import com.example.ui.components.LocketBadgePill
import com.example.ui.components.LocketDialogShape
import com.example.ui.components.LocketHeaderBar
import com.example.ui.components.LocketIconTile
import com.example.ui.components.LocketListDivider
import com.example.ui.components.LocketListRow
import com.example.ui.components.LocketSectionHeader
import com.example.ui.components.SectionStatusView
import com.example.ui.components.locketTextFieldColors
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketColors
import com.example.ui.theme.LocketMotion

@Composable
fun NotebookScreen(vm: LocketViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val notes by vm.notes.collectAsStateWithLifecycle()
    val reminders by vm.reminders.collectAsStateWithLifecycle()
    val debts by vm.debts.collectAsStateWithLifecycle()
    val payments by vm.debtPayments.collectAsStateWithLifecycle()
    val linkSuggestions by vm.linkSuggestions.collectAsStateWithLifecycle()

    // M-06: sub-tab in the ViewModel; open-editor state is saveable by id
    // so rotation (and tab switches via SaveableStateHolder) restore the
    // editor the user was in, with its saveable draft fields intact.
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val subTab = uiState.notebookSubTab
    var editingNoteId by rememberSaveable { mutableStateOf<String?>(null) }
    val editingNote = notes.firstOrNull { it.id == editingNoteId }
    var creatingNoteType by rememberSaveable { mutableStateOf<String?>(null) }
    var showReminderDialog by rememberSaveable { mutableStateOf(false) }
    var editingReminderId by rememberSaveable { mutableStateOf<String?>(null) }
    val editingReminder = reminders.firstOrNull { it.id == editingReminderId }
    var showDebtDialog by rememberSaveable { mutableStateOf(false) }
    var editingDebtId by rememberSaveable { mutableStateOf<String?>(null) }
    val editingDebt = debts.firstOrNull { it.id == editingDebtId }
    var settlingDebtId by rememberSaveable { mutableStateOf<String?>(null) }
    val settlingDebt = debts.firstOrNull { it.id == settlingDebtId }

    // M-07: consume typed deep links (sub-tab + item / create-new).
    val pendingLink by vm.pendingDeepLink.collectAsStateWithLifecycle()
    LaunchedEffect(pendingLink, notes, reminders, debts) {
        when (val link = pendingLink) {
            is com.example.ui.LocketDeepLink.NotebookNotes -> {
                vm.updateUiState { it.copy(notebookSubTab = 0) }
                if (link.createNew) creatingNoteType = "NOTE"
                if (link.noteId != null) editingNoteId = link.noteId
            }
            is com.example.ui.LocketDeepLink.NotebookReminders -> {
                vm.updateUiState { it.copy(notebookSubTab = 1) }
                if (link.createNew) {
                    editingReminderId = null
                    showReminderDialog = true
                }
                if (link.reminderId != null) {
                    editingReminderId = link.reminderId
                    showReminderDialog = true
                }
            }
            is com.example.ui.LocketDeepLink.NotebookDebts -> {
                vm.updateUiState { it.copy(notebookSubTab = 2) }
                if (link.debtId != null) {
                    editingDebtId = link.debtId
                    showDebtDialog = true
                }
            }
            else -> Unit
        }
        if (pendingLink?.tab == "notebook") {
            pendingLink?.let { vm.consumeDeepLink(it) }
        }
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val activeNotesCount = remember(notes) { notes.count { !it.trashed && !it.archived } }
    val pendingRemindersCount = remember(reminders) { reminders.count { !it.completed } }
    val activeDebtsCount = remember(debts) { debts.count { com.example.modules.notebook.isDebtOpen(it) } }
    val headerSubtitle = when (subTab) {
        0 -> "${PersianFormat.formatInt(activeNotesCount)} یادداشت فعال"
        1 -> "${PersianFormat.formatInt(pendingRemindersCount)} یادآور پیش‌رو"
        else -> "${PersianFormat.formatInt(activeDebtsCount)} مورد باز"
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            LocketHeaderBar(
                title = "دفترچه",
                subtitle = headerSubtitle,
                trailingContent = {
                    FilledTonalButton(
                        onClick = {
                            when (subTab) {
                                0 -> creatingNoteType = "NOTE"
                                1 -> { editingReminderId = null; showReminderDialog = true }
                                else -> { editingDebtId = null; showDebtDialog = true }
                            }
                        },
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(when (subTab) { 0 -> "یادداشت"; 1 -> "یادآور"; else -> "مورد جدید" })
                    }
                }
            )

            LiquidSegmentedControl(
                options = listOf("یادداشت‌ها", "یادآورها", "بدهی و چک"),
                selectedIndex = subTab,
                onSelect = { idx -> vm.updateUiState { it.copy(notebookSubTab = idx) } },
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            Spacer(Modifier.height(10.dp))

            AnimatedContent(
                targetState = subTab,
                transitionSpec = {
                    val forward = targetState > initialState
                    (fadeIn(LocketMotion.smoothTween(200)) +
                        slideInHorizontally(LocketMotion.slideOffsetSpring()) { if (forward) -it / 6 else it / 6 } +
                        scaleIn(initialScale = 0.98f, animationSpec = LocketMotion.fluidSpring()))
                        .togetherWith(
                            fadeOut(LocketMotion.smoothTween(140)) +
                                slideOutHorizontally(LocketMotion.slideOffsetSpring()) { if (forward) it / 6 else -it / 6 }
                        )
                },
                label = "notebook_subtab",
                modifier = Modifier.weight(1f)
            ) { tab ->
                when (tab) {
                    0 -> NotesTab(
                        vm, notes,
                        onEdit = { editingNoteId = it.id },
                        onCreateChecklist = { creatingNoteType = "CHECKLIST" }
                    )
                    1 -> RemindersTab(
                        vm = vm,
                        reminders = reminders,
                        hideAmounts = settings.hideAmounts,
                        onEdit = { editingReminderId = it.id; showReminderDialog = true },
                        onDeletedWithUndo = { snapshot ->
                            scope.launch {
                                val res = snackbarHostState.showSnackbar(
                                    message = "یادآور «${snapshot.title}» حذف شد.",
                                    actionLabel = "لغو حذف",
                                    duration = SnackbarDuration.Short
                                )
                                if (res == SnackbarResult.ActionPerformed) {
                                    vm.restoreReminder(snapshot)
                                }
                            }
                        }
                    )
                    2 -> DebtsTab(
                        vm = vm,
                        debts = debts,
                        payments = payments,
                        linkSuggestions = linkSuggestions,
                        hideAmounts = settings.hideAmounts,
                        onCashSettle = { settlingDebtId = it.id },
                        onEditDebt = { editingDebtId = it.id; showDebtDialog = true }
                    )
                }
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 104.dp)
        )
    }

    if (editingNote != null || creatingNoteType != null) {
        val existing = editingNote
        val initialDecrypted by produceState<com.example.modules.notebook.DecryptedNote?>(
            initialValue = null,
            existing?.id,
            existing?.updatedAt
        ) {
            value = existing?.let { n -> withContext(Dispatchers.Default) { vm.decryptNoteSafe(n) } }
        }
        if (existing == null || initialDecrypted != null) {
            NoteEditorDialog(
                noteType = existing?.noteType ?: creatingNoteType ?: "NOTE",
                initialTitle = existing?.title.orEmpty(),
                initialBody = initialDecrypted?.bodyText.orEmpty(),
                initialChecklist = initialDecrypted?.checklistItems.orEmpty(),
                decryptFailed = initialDecrypted?.decryptFailed == true,
                onDismiss = { editingNoteId = null; creatingNoteType = null },
                onSave = { title, body, items ->
                    vm.saveNote(existing, title, existing?.noteType ?: creatingNoteType ?: "NOTE", body, items)
                    editingNoteId = null; creatingNoteType = null
                }
            )
        }
    }

    if (showReminderDialog) {
        AddReminderDialog(
            existing = editingReminder,
            onDismiss = { showReminderDialog = false; editingReminderId = null },
            onSave = { title, kind, date, hour, min, rec, customDays, advMin, birthYear, amtToman, notesText ->
                vm.saveReminder(
                    title = title,
                    kind = kind,
                    date = date,
                    hour = hour,
                    minute = min,
                    recurrence = rec,
                    customDays = customDays,
                    advanceMin = advMin,
                    birthYear = birthYear,
                    amountToman = amtToman,
                    notes = notesText,
                    existing = editingReminder
                ) {
                    if (it == null) {
                        showReminderDialog = false
                        editingReminderId = null
                    }
                }
            }
        )
    }

    if (showDebtDialog) {
        AddDebtDialog(
            existing = editingDebt,
            onDismiss = { showDebtDialog = false; editingDebtId = null },
            onSave = { kind, dir, person, title, amountToman, date, count, bankId, checkTail, note ->
                vm.saveDebt(
                    itemKind = kind,
                    direction = dir,
                    personName = person,
                    title = title,
                    amountToman = amountToman,
                    dueDate = date,
                    installmentCount = count,
                    bankId = bankId,
                    checkTail = checkTail,
                    note = note,
                    existing = editingDebt
                ) {
                    if (it == null) {
                        showDebtDialog = false
                        editingDebtId = null
                    }
                }
            }
        )
    }

    settlingDebt?.let { debt ->
        CashSettlementDialog(
            debt = debt,
            hideAmounts = settings.hideAmounts,
            onDismiss = { settlingDebtId = null },
            onConfirm = { amountToman, note ->
                vm.recordCashSettlement(debt.id, amountToman, note) { err ->
                    if (err == null) settlingDebtId = null
                }
            }
        )
    }
}

@Composable
private fun NotesTab(
    vm: LocketViewModel,
    notes: List<NoteEntity>,
    onEdit: (NoteEntity) -> Unit,
    onCreateChecklist: () -> Unit
) {
    // M-06: filter + search survive rotation/tab switch via the ViewModel.
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val filter = uiState.notesFilter
    val query = uiState.notesQuery
    var noteToDeleteForever by remember { mutableStateOf<NoteEntity?>(null) }

    val filtered = remember(notes, filter, query) {
        val q = PersianFormat.searchKey(query)
        notes.filter { n ->
            val matchTab = when (filter) {
                "TRASH" -> n.trashed
                "ARCHIVE" -> !n.trashed && n.archived
                "CHECKLIST" -> !n.trashed && !n.archived && n.noteType == "CHECKLIST"
                else -> !n.trashed && !n.archived
            }
            matchTab && (q.isEmpty() || PersianFormat.searchKey(n.title).contains(q))
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            GlassSearchBar(
                query = query,
                onQueryChange = { q -> vm.updateUiState { it.copy(notesQuery = q) } },
                placeholder = "جستجو در یادداشت‌ها و چک‌لیست‌ها..."
            )
            Spacer(Modifier.height(8.dp))
            // M-11: FlowRow wraps chip groups instead of hiding them
            // off-screen in a horizontal scroll at large font scales.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("ACTIVE" to "فعال", "CHECKLIST" to "چک‌لیست", "ARCHIVE" to "بایگانی", "TRASH" to "سطل زباله").forEach { (id, label) ->
                    FilterChip(
                        selected = filter == id,
                        onClick = { vm.updateUiState { it.copy(notesFilter = id) } },
                        label = { Text(label) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
                AssistChip(onClick = onCreateChecklist, label = { Text("+ چک‌لیست جدید") }, modifier = Modifier.heightIn(min = 48.dp))
            }
        }
        if (filtered.isEmpty()) {
            item {
                GlassCard {
                    SectionStatusView(
                        icon = Icons.Rounded.Description,
                        title = "یادداشتی در این بخش نیست",
                        description = "یادداشت‌ها و چک‌لیست‌ها رمزنگاری‌شده ذخیره می‌شوند و بدون برچسب یا رنگ اضافی ساده نگه داشته شده‌اند."
                    )
                }
            }
        } else {
            items(filtered, key = { it.id }) { note ->
                val dec by produceState<com.example.modules.notebook.DecryptedNote?>(
                    initialValue = null,
                    note.id,
                    note.updatedAt,
                    note.bodyEncrypted
                ) {
                    value = withContext(Dispatchers.Default) { vm.decryptNoteSafe(note) }
                }
                val isChecklist = note.noteType == "CHECKLIST"
                val tileTint = if (isChecklist) LocalLocketGlass.current.mintText else MaterialTheme.colorScheme.primary
                GlassCard(
                    elevated = note.pinned,
                    accentTint = if (note.pinned) MaterialTheme.colorScheme.primary else null,
                    onClick = { if (!note.trashed) onEdit(note) },
                    modifier = Modifier.animateItem()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        LocketIconTile(
                            icon = if (isChecklist) Icons.Rounded.Checklist else Icons.Rounded.Description,
                            tint = tileTint,
                            size = 38.dp,
                            iconSize = 19.dp,
                            cornerRadius = 12.dp
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    note.title.ifBlank { if (isChecklist) "چک‌لیست بدون عنوان" else "یادداشت بدون عنوان" },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (note.pinned) {
                                    LocketBadgePill("سنجاق", MaterialTheme.colorScheme.primary)
                                }
                            }
                            if (isChecklist) {
                                val doneCount = dec?.checklistDoneCount ?: 0
                                val totalCount = dec?.checklistTotalCount ?: 0
                                LocketBadgePill(
                                    text = if (dec == null) "چک‌لیست..." else "چک‌لیست • ${PersianFormat.formatInt(doneCount)} از ${PersianFormat.formatInt(totalCount)}",
                                    tint = LocalLocketGlass.current.mintText
                                )
                            } else if (dec?.decryptFailed == true) {
                                Text(
                                    "قابل رمزگشایی نیست",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            } else if (dec?.bodyText?.isNotBlank() == true) {
                                Text(
                                    dec!!.bodyText.take(120),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    if (isChecklist) {
                        Spacer(Modifier.height(10.dp))
                        val progress by animateFloatAsState(
                            targetValue = (dec?.checklistProgress ?: 0f).coerceIn(0f, 1f),
                            animationSpec = LocketMotion.fluidSpring(),
                            label = "checklist_progress_${note.id}"
                        )
                        val percent = ((dec?.checklistProgress ?: 0f).coerceIn(0f, 1f) * 100f).toInt()
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            LinearProgressIndicator(
                                progress = { progress },
                                color = LocalLocketGlass.current.mintText,
                                trackColor = LocketColors.AuroraMint.copy(alpha = 0.16f),
                                modifier = Modifier.weight(1f).height(7.dp).clip(CircleShape)
                            )
                            Text(
                                "${PersianFormat.formatInt(percent)}٪",
                                style = MaterialTheme.typography.labelSmall,
                                color = LocalLocketGlass.current.mintText,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (note.trashed) {
                            TextButton(onClick = { vm.restoreNote(note) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("بازیابی") }
                            TextButton(onClick = { noteToDeleteForever = note }, modifier = Modifier.heightIn(min = 48.dp)) { Text("حذف دائم", color = MaterialTheme.colorScheme.error) }
                        } else {
                            IconButton(onClick = { vm.toggleNotePin(note) }) {
                                Icon(Icons.Rounded.PushPin, "سنجاق", tint = if (note.pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                            }
                            IconButton(onClick = { vm.toggleNoteArchive(note) }) {
                                Icon(Icons.Rounded.Archive, "بایگانی", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                            }
                            IconButton(onClick = { vm.trashNote(note) }) {
                                Icon(Icons.Rounded.DeleteOutline, "انتقال به سطل زباله", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    noteToDeleteForever?.let { target ->
        AlertDialog(
            onDismissRequest = { noteToDeleteForever = null },
            shape = LocketDialogShape,
            title = { Text("حذف دائمی یادداشت", fontWeight = FontWeight.Bold) },
            text = { Text("آیا «${target.title}» برای همیشه حذف شود؟ این عمل قابل بازگشت نیست.") },
            confirmButton = {
                Button(
                    onClick = { vm.deleteNoteForever(target); noteToDeleteForever = null },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("حذف دائم") }
            },
            dismissButton = { TextButton(onClick = { noteToDeleteForever = null }) { Text("انصراف") } }
        )
    }
}

@Composable
private fun RemindersTab(
    vm: LocketViewModel,
    reminders: List<ReminderEntity>,
    hideAmounts: Boolean,
    onEdit: (ReminderEntity) -> Unit,
    onDeletedWithUndo: (ReminderEntity) -> Unit
) {
    val glass = LocalLocketGlass.current
    var reminderToDelete by remember { mutableStateOf<ReminderEntity?>(null) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (reminders.isEmpty()) {
            item {
                GlassCard {
                    SectionStatusView(
                        icon = Icons.Rounded.Alarm,
                        title = "یادآوری ثبت نشده است",
                        description = "از تولد (با نمایش سن) و دارو (معاف از ساعت سکوت) تا قبض، سفر و تمدید اشتراک را ثبت کنید."
                    )
                }
            }
        } else {
            items(reminders, key = { it.id }) { r ->
                val kind = ReminderKind.fromId(r.reminderType)
                // H-03: nextTriggerAt is the occurrence trigger; a pending
                // snooze is shown instead while it is in the future.
                val rel = JalaliCalendar.relativeDayLabel(
                    r.snoozedUntil?.takeIf { it > System.currentTimeMillis() } ?: r.nextTriggerAt
                )
                val date = JalaliDate(r.targetJalaliYear, r.targetJalaliMonth, r.targetJalaliDay)
                val accentTone = when {
                    kind.exemptFromQuietHours -> glass.depositColor
                    kind == ReminderKind.BIRTHDAY -> glass.violetText
                    kind == ReminderKind.BILL_RENT -> glass.amberText
                    else -> MaterialTheme.colorScheme.primary
                }
                val kindIcon = when (kind) {
                    ReminderKind.MEDICATION -> Icons.Rounded.Medication
                    ReminderKind.BIRTHDAY -> Icons.Rounded.Cake
                    ReminderKind.BILL_RENT -> Icons.AutoMirrored.Rounded.ReceiptLong
                    ReminderKind.TRAVEL -> Icons.Rounded.Flight
                    ReminderKind.VEHICLE -> Icons.Rounded.DirectionsCar
                    ReminderKind.SUBSCRIPTION -> Icons.Rounded.Autorenew
                    ReminderKind.ANNIVERSARY -> Icons.Rounded.Favorite
                    ReminderKind.EXPIRY -> Icons.Rounded.EventBusy
                    else -> if (kind.exemptFromQuietHours) Icons.Rounded.Medication else Icons.Rounded.Alarm
                }
                GlassCard(
                    accentTint = if (kind.exemptFromQuietHours) glass.depositColor else null,
                    modifier = Modifier.animateItem()
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        LocketIconTile(
                            icon = kindIcon,
                            tint = accentTone,
                            size = 42.dp,
                            iconSize = 20.dp,
                            cornerRadius = 13.dp
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    r.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    textDecoration = if (r.completed) TextDecoration.LineThrough else TextDecoration.None,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (r.completed) {
                                    LocketBadgePill("انجام‌شده", glass.depositColor)
                                }
                            }
                            Text(
                                "${kind.labelFa} • $rel (${date.formatShort()}) ساعت ${PersianFormat.pad2(r.hourOfDay)}:${PersianFormat.pad2(r.minuteOfHour)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (kind == ReminderKind.BIRTHDAY && r.birthYearJalali != null) {
                                    JalaliCalendar.turningAge(r.birthYearJalali, r.targetJalaliYear)?.let { age ->
                                        LocketBadgePill("تولد ${PersianFormat.formatInt(age)} سالگی", glass.violetText)
                                    }
                                }
                                if (kind.exemptFromQuietHours) {
                                    LocketBadgePill("معاف از ساعت سکوت", glass.depositColor)
                                }
                                r.amountRial?.let { amt ->
                                    LocketBadgePill(Money.formatTomanFromRial(amt, hideAmounts), glass.amberText)
                                }
                            }
                        }
                        Row {
                            IconButton(onClick = { onEdit(r) }) {
                                Icon(Icons.Rounded.Edit, "ویرایش یادآور", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { reminderToDelete = r }) {
                                Icon(Icons.Rounded.DeleteOutline, "حذف یادآور", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (!r.completed) {
                        Spacer(Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            AssistChip(onClick = { vm.snoozeReminder(r, 60) }, label = { Text("تعویق ۱ ساعت") }, modifier = Modifier.heightIn(min = 48.dp))
                            AssistChip(onClick = { vm.snoozeReminder(r, 180) }, label = { Text("تعویق ۳ ساعت") }, modifier = Modifier.heightIn(min = 48.dp))
                            AssistChip(onClick = { vm.completeReminder(r) }, label = { Text("انجام شد") }, modifier = Modifier.heightIn(min = 48.dp))
                        }
                    }
                }
            }
        }
    }

    reminderToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { reminderToDelete = null },
            shape = LocketDialogShape,
            title = { Text("حذف یادآور", fontWeight = FontWeight.Bold) },
            text = { Text("آیا یادآور «${target.title}» حذف شود؟") },
            confirmButton = {
                Button(
                    onClick = {
                        reminderToDelete = null
                        vm.deleteReminder(target.id) { snapshot ->
                            if (snapshot != null) onDeletedWithUndo(snapshot)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("حذف") }
            },
            dismissButton = { TextButton(onClick = { reminderToDelete = null }) { Text("انصراف") } }
        )
    }
}

@Composable
private fun DebtsTab(
    vm: LocketViewModel,
    debts: List<DebtEntity>,
    payments: List<DebtPaymentEntity>,
    linkSuggestions: List<com.example.modules.notebook.LinkSuggestion>,
    hideAmounts: Boolean,
    onCashSettle: (DebtEntity) -> Unit,
    onEditDebt: (DebtEntity) -> Unit
) {
    val glass = LocalLocketGlass.current
    val positions = remember(debts) { vm.computePerPersonPositions(debts) }
    var debtToDelete by remember { mutableStateOf<DebtEntity?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (linkSuggestions.isNotEmpty()) {
            item {
                LocketSectionHeader(
                    title = "پیشنهاد اتصال به حسابداری",
                    count = linkSuggestions.size,
                    accentColor = glass.warningColor
                )
            }
            items(linkSuggestions, key = { "${it.transaction.id}|${it.debt.id}" }) { s ->
                GlassCard(accentTint = glass.warningColor, modifier = Modifier.animateItem()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        LocketIconTile(Icons.Rounded.Link, glass.warningColor, size = 38.dp, iconSize = 19.dp, cornerRadius = 12.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${s.debt.title} (${s.debt.personName})", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                            Text("تراکنش: ${Money.formatTomanFromRial(s.transaction.amountRial, hideAmounts)} در ${IranianBanks.byId(s.transaction.bankId).nameFa}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.confirmLinkSuggestion(s) }, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("تأیید اتصال") }
                        OutlinedButton(onClick = { vm.rejectLinkSuggestion(s) }, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("رد") }
                    }
                }
            }
        }

        if (positions.isNotEmpty()) {
            item {
                LocketSectionHeader(
                    title = "جمع خالص به تفکیک شخص",
                    count = positions.size,
                    accentColor = MaterialTheme.colorScheme.primary
                )
            }
            item {
                GroupedListCard {
                    positions.forEachIndexed { idx, p ->
                        val isCredit = p.netRial >= 0
                        val tone = if (isCredit) glass.depositColor else glass.withdrawColor
                        LocketListRow(
                            title = p.personName,
                            badgeText = if (isCredit) "طلبکار" else "بدهکار",
                            badgeTint = tone,
                            leading = {
                                LocketIconTile(
                                    icon = if (isCredit) Icons.Rounded.ArrowDownward else Icons.Rounded.ArrowUpward,
                                    tint = tone,
                                    size = 36.dp,
                                    iconSize = 18.dp,
                                    cornerRadius = 11.dp
                                )
                            },
                            trailing = {
                                Text(
                                    text = Money.formatTomanFromRial(kotlin.math.abs(p.netRial), hideAmounts),
                                    color = tone,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        )
                        if (idx < positions.lastIndex) LocketListDivider(insetStart = 62.dp)
                    }
                }
            }
        }

        if (debts.isEmpty()) {
            item {
                GlassCard {
                    SectionStatusView(
                        icon = Icons.Rounded.Handshake,
                        title = "بدهی، قسط یا چکی ثبت نشده است",
                        description = "می‌توانید بدهی‌ها، برنامه اقساط جلالی و چک‌ها را ثبت کنید و به تراکنش‌های بانکی متصل یا نقدی تسویه نمایید."
                    )
                }
            }
        } else {
            item {
                LocketSectionHeader(
                    title = "فهرست بدهی‌ها و چک‌ها",
                    count = debts.size,
                    accentColor = MaterialTheme.colorScheme.primary
                )
            }
            items(debts, key = { it.id }) { d ->
                val remaining = (d.totalAmountRial - d.paidAmountRial).coerceAtLeast(0L)
                val due = JalaliDate(d.dueJalaliYear, d.dueJalaliMonth, d.dueJalaliDay)
                val rawInsts = remember(d.installmentScheduleJson) { NotebookRepository.parseInstallments(d.installmentScheduleJson) }
                val activePays = remember(payments, d.id) { payments.filter { it.debtId == d.id && !it.undone } }
                val insts = remember(rawInsts, activePays) { NotebookRepository.deriveInstallmentsWithPaidState(rawInsts, activePays) }
                // M-05: OVERDUE is derived from the due date at read time.
                val effectiveStatus = effectiveDebtStatus(d)
                val statusTone = when (effectiveStatus) {
                    "SETTLED", "CLEARED" -> glass.depositColor
                    "OVERDUE", "BOUNCED" -> glass.withdrawColor
                    "PENDING" -> glass.warningColor
                    else -> MaterialTheme.colorScheme.primary
                }

                val paidRatio by animateFloatAsState(
                    targetValue = if (d.totalAmountRial > 0L) (d.paidAmountRial.toFloat() / d.totalAmountRial.toFloat()).coerceIn(0f, 1f) else 0f,
                    animationSpec = LocketMotion.fluidSpring(),
                    label = "debt_progress_${d.id}"
                )

                GlassCard(modifier = Modifier.animateItem()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        LocketIconTile(
                            icon = if (d.itemKind == "CHECK") Icons.Rounded.Receipt else Icons.Rounded.Handshake,
                            tint = statusTone,
                            size = 40.dp,
                            iconSize = 20.dp,
                            cornerRadius = 12.dp
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    "${d.title} — ${d.personName}",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                LocketBadgePill(statusLabelFa(effectiveStatus), statusTone)
                            }
                            Text("سررسید: ${due.formatLong()}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("کل: ${Money.formatTomanFromRial(d.totalAmountRial, hideAmounts)} • مانده: ${Money.formatTomanFromRial(remaining, hideAmounts)}", style = MaterialTheme.typography.bodySmall)
                            if (insts.isNotEmpty()) {
                                Text("اقساط جلالی: ${PersianFormat.formatInt(insts.count { it.isPaid })} از ${PersianFormat.formatInt(insts.size)} پرداخت‌شده", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Row {
                            IconButton(onClick = { onEditDebt(d) }) {
                                Icon(Icons.Rounded.Edit, "ویرایش بدهی یا چک", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { debtToDelete = d }) {
                                Icon(Icons.Rounded.DeleteOutline, "حذف و آزادسازی اتصال", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (d.totalAmountRial > 0L) {
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { paidRatio },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape)
                        )
                    }
                    if (remaining > 0L || (d.itemKind == "CHECK" && effectiveStatus == "BOUNCED")) {
                        Spacer(Modifier.height(6.dp))
                        // M-05/M-11: full check actions, wrapping on narrow
                        // screens — cleared, returned, bounced, and
                        // revert-bounced (re-present the check).
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (remaining > 0L) {
                                FilledTonalButton(onClick = { onCashSettle(d) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("تسویه نقدی") }
                            }
                            if (d.itemKind == "CHECK") {
                                when (effectiveStatus) {
                                    "PENDING", "OVERDUE" -> {
                                        OutlinedButton(onClick = { vm.updateCheckStatus(d, "CLEARED") }, modifier = Modifier.heightIn(min = 48.dp)) { Text("وصول شد") }
                                        OutlinedButton(onClick = { vm.updateCheckStatus(d, "BOUNCED") }, modifier = Modifier.heightIn(min = 48.dp)) { Text("برگشت خورد") }
                                        OutlinedButton(onClick = { vm.updateCheckStatus(d, "RETURNED") }, modifier = Modifier.heightIn(min = 48.dp)) { Text("عودت") }
                                    }
                                    "BOUNCED" -> {
                                        OutlinedButton(onClick = { vm.updateCheckStatus(d, "PENDING") }, modifier = Modifier.heightIn(min = 48.dp)) { Text("ارائه مجدد") }
                                        OutlinedButton(onClick = { vm.updateCheckStatus(d, "CLEARED") }, modifier = Modifier.heightIn(min = 48.dp)) { Text("وصول شد") }
                                        OutlinedButton(onClick = { vm.updateCheckStatus(d, "RETURNED") }, modifier = Modifier.heightIn(min = 48.dp)) { Text("عودت") }
                                    }
                                    "RETURNED" -> {
                                        OutlinedButton(onClick = { vm.updateCheckStatus(d, "PENDING") }, modifier = Modifier.heightIn(min = 48.dp)) { Text("بازگرداندن") }
                                    }
                                }
                            }
                        }
                    }
                    if (activePays.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        activePays.take(2).forEach { pay ->
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("${if (pay.sourceKind == "CASH") "نقدی" else "بانکی"}: ${Money.formatTomanFromRial(pay.amountRial, hideAmounts)}", style = MaterialTheme.typography.labelSmall)
                                TextButton(onClick = { vm.undoDebtPayment(pay.id) }) { Text("لغو پرداخت") }
                            }
                        }
                    }
                }
            }
        }
    }

    debtToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { debtToDelete = null },
            shape = LocketDialogShape,
            title = { Text("حذف بدهی یا چک", fontWeight = FontWeight.Bold) },
            text = { Text("آیا «${target.title} — ${target.personName}» حذف و اتصال‌های بانکی آن آزاد شود؟") },
            confirmButton = {
                Button(
                    onClick = { vm.deleteDebt(target); debtToDelete = null },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("حذف") }
            },
            dismissButton = { TextButton(onClick = { debtToDelete = null }) { Text("انصراف") } }
        )
    }
}

private fun statusLabelFa(s: String): String = when (s) {
    "OPEN" -> "باز"
    "SETTLED" -> "تسویه‌شده"
    "OVERDUE" -> "سررسید گذشته"
    "PENDING" -> "در انتظار وصول"
    "CLEARED" -> "وصول‌شده"
    "BOUNCED" -> "برگشت‌خورده"
    "RETURNED" -> "عودت‌شده"
    else -> s
}

@Composable
private fun NoteEditorDialog(
    noteType: String,
    initialTitle: String,
    initialBody: String,
    initialChecklist: List<ChecklistItem>,
    decryptFailed: Boolean = false,
    onDismiss: () -> Unit,
    onSave: (String, String, List<ChecklistItem>) -> Unit
) {
    var title by rememberSaveable(initialTitle) { mutableStateOf(initialTitle) }
    var body by rememberSaveable(initialBody) { mutableStateOf(initialBody) }
    var items by remember { mutableStateOf(initialChecklist) }
    var newItemText by rememberSaveable { mutableStateOf("") }
    var confirmDiscard by remember { mutableStateOf(false) }

    val dirty = title != initialTitle || body != initialBody || items != initialChecklist

    LocketFullScreenEditor(
        onDismissRequest = { if (dirty && !decryptFailed) confirmDiscard = true else onDismiss() },
        title = { Text(if (noteType == "CHECKLIST") "چک‌لیست" else "یادداشت", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (decryptFailed) {
                    // H-05: saving is disabled so the stored ciphertext is
                    // never overwritten with an empty fallback.
                    Text(
                        "این یادداشت قابل رمزگشایی نیست؛ ذخیره غیرفعال است تا متن اصلی از بین نرود.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("عنوان") }, singleLine = true, enabled = !decryptFailed, modifier = Modifier.fillMaxWidth())
                if (noteType == "CHECKLIST") {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(value = newItemText, onValueChange = { newItemText = it }, placeholder = { Text("مورد جدید...") }, singleLine = true, modifier = Modifier.weight(1f))
                        IconButton(onClick = {
                            if (newItemText.isNotBlank()) {
                                items = items + ChecklistItem(text = newItemText.trim())
                                newItemText = ""
                            }
                        }) { Icon(Icons.Rounded.AddCircle, "افزودن مورد") }
                    }
                    items.forEachIndexed { idx, item ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Checkbox(checked = item.checked, onCheckedChange = { checked ->
                                items = items.toMutableList().apply { set(idx, item.copy(checked = checked)) }
                            })
                            Text(item.text, modifier = Modifier.weight(1f), textDecoration = if (item.checked) TextDecoration.LineThrough else TextDecoration.None)
                            IconButton(onClick = { items = items.filterIndexed { i, _ -> i != idx } }) {
                                Icon(Icons.Rounded.Close, "حذف", Modifier.size(16.dp))
                            }
                        }
                    }
                } else {
                    OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("متن یادداشت") }, minLines = 5, maxLines = 10, enabled = !decryptFailed, modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(title, body, items) },
                enabled = !decryptFailed
            ) { Text("ذخیره") }
        },
        dismissButton = { TextButton(onClick = { if (dirty && !decryptFailed) confirmDiscard = true else onDismiss() }) { Text("بستن") } }
    )

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            shape = LocketDialogShape,
            title = { Text("ذخیره تغییرات؟", fontWeight = FontWeight.Bold) },
            text = { Text("تغییرات شما هنوز ذخیره نشده است. آیا می‌خواهید بدون ذخیره خارج شوید؟") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; onDismiss() }) { Text("دور انداختن") } },
            dismissButton = { Button(onClick = { confirmDiscard = false; onSave(title, body, items) }) { Text("ذخیره") } }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddReminderDialog(
    existing: ReminderEntity? = null,
    onDismiss: () -> Unit,
    onSave: (String, ReminderKind, JalaliDate, Int, Int, String, Int, Int, Int?, Long?, String) -> Unit
) {
    val initialDate = remember(existing) {
        if (existing != null) JalaliDate(existing.targetJalaliYear, existing.targetJalaliMonth, existing.targetJalaliDay)
        else JalaliCalendar.today()
    }
    var title by rememberSaveable(existing?.id) { mutableStateOf(existing?.title.orEmpty()) }
    var kind by remember(existing?.id) { mutableStateOf(existing?.let { ReminderKind.fromId(it.reminderType) } ?: ReminderKind.APPOINTMENT) }
    var date by remember(existing?.id) { mutableStateOf(initialDate) }
    var hour by rememberSaveable(existing?.id) { mutableIntStateOf(existing?.hourOfDay ?: 9) }
    var minute by rememberSaveable(existing?.id) { mutableIntStateOf(existing?.minuteOfHour ?: 0) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    var recurrence by rememberSaveable(existing?.id) { mutableStateOf(existing?.recurrence ?: "ONCE") }
    var customDaysText by rememberSaveable(existing?.id) { mutableStateOf(existing?.customIntervalDays?.takeIf { it > 0 }?.toString().orEmpty()) }
    var advanceMinText by rememberSaveable(existing?.id) { mutableStateOf(existing?.advanceNoticeMinutes?.takeIf { it > 0 }?.toString().orEmpty()) }
    var birthYearText by rememberSaveable(existing?.id) { mutableStateOf(existing?.birthYearJalali?.toString().orEmpty()) }
    var amountText by rememberSaveable(existing?.id) { mutableStateOf(existing?.amountRial?.let { Money.rialToToman(it).toString() }.orEmpty()) }
    var notesText by rememberSaveable(existing?.id) { mutableStateOf(existing?.notes.orEmpty()) }
    var confirmDiscard by remember { mutableStateOf(false) }

    val dirty = if (existing == null) {
        title.isNotBlank() || notesText.isNotBlank() || birthYearText.isNotBlank() || amountText.isNotBlank()
    } else {
        title != existing.title ||
            kind.id != existing.reminderType ||
            date != initialDate ||
            hour != existing.hourOfDay ||
            minute != existing.minuteOfHour ||
            recurrence != existing.recurrence ||
            notesText != existing.notes ||
            (PersianFormat.toLatinDigits(advanceMinText).toIntOrNull() ?: 0) != existing.advanceNoticeMinutes ||
            (PersianFormat.toLatinDigits(customDaysText).toIntOrNull() ?: 0) != existing.customIntervalDays
    }

    LocketFullScreenEditor(
        onDismissRequest = { if (dirty) confirmDiscard = true else onDismiss() },
        title = { Text(if (existing != null) "ویرایش یادآور" else "یادآور جدید", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("عنوان") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ReminderKind.entries.forEach { k ->
                        FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k.labelFa) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                OutlinedButton(onClick = { showDatePicker = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.CalendarMonth, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("تاریخ: ${date.formatLong()}")
                }
                OutlinedButton(onClick = { showTimePicker = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Schedule, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("ساعت دقیق: ${PersianFormat.pad2(hour)}:${PersianFormat.pad2(minute)}")
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        "ONCE" to "یک‌بار",
                        "DAILY" to "روزانه",
                        "WEEKLY" to "هفتگی",
                        "MONTHLY_JALALI" to "ماهانه جلالی",
                        "YEARLY_JALALI" to "سالانه جلالی",
                        "CUSTOM_DAYS" to "هر چند روز"
                    ).forEach { (id, label) ->
                        FilterChip(selected = recurrence == id, onClick = { recurrence = id }, label = { Text(label) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                if (recurrence == "CUSTOM_DAYS") {
                    OutlinedTextField(
                        value = customDaysText,
                        onValueChange = { customDaysText = PersianFormat.toLatinDigits(it).filter(Char::isDigit).take(4) },
                        label = { Text("تکرار هر چند روز؟") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                OutlinedTextField(
                    value = advanceMinText,
                    onValueChange = { advanceMinText = PersianFormat.toLatinDigits(it).filter(Char::isDigit).take(5) },
                    label = { Text("اعلان زودتر (دقیقه قبل، اختیاری)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0 to "به‌موقع", 15 to "۱۵د قبل", 60 to "۱س قبل", 1440 to "۱روز قبل").forEach { (m, lbl) ->
                        FilterChip(
                            selected = (advanceMinText.toIntOrNull() ?: 0) == m,
                            onClick = { advanceMinText = if (m == 0) "" else m.toString() },
                            label = { Text(lbl) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                if (kind == ReminderKind.BIRTHDAY) {
                    OutlinedTextField(value = birthYearText, onValueChange = { birthYearText = it }, label = { Text("سال تولد جلالی (مثلاً ۱۳۷۲)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                }
                if (kind == ReminderKind.BILL_RENT) {
                    OutlinedTextField(value = amountText, onValueChange = { amountText = it }, label = { Text("مبلغ (تومان)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                }
                OutlinedTextField(value = notesText, onValueChange = { notesText = it }, label = { Text("توضیحات (اختیاری)") }, maxLines = 3, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(enabled = title.isNotBlank() && (recurrence != "CUSTOM_DAYS" || (customDaysText.toIntOrNull() ?: 0) > 0), onClick = {
                onSave(
                    title,
                    kind,
                    date,
                    hour,
                    minute,
                    recurrence,
                    customDaysText.toIntOrNull() ?: 0,
                    advanceMinText.toIntOrNull() ?: 0,
                    PersianFormat.toLatinDigits(birthYearText).toIntOrNull(),
                    Money.parseTomanInput(amountText),
                    notesText
                )
            }) { Text(if (existing != null) "ذخیره تغییرات" else "ثبت یادآور") }
        },
        dismissButton = { TextButton(onClick = { if (dirty) confirmDiscard = true else onDismiss() }) { Text("انصراف") } }
    )

    if (showDatePicker) {
        JalaliDatePickerDialog(initialDate = date, onDismiss = { showDatePicker = false }, onConfirm = { date = it; showDatePicker = false })
    }
    if (showTimePicker) {
        val tpState = rememberTimePickerState(initialHour = hour, initialMinute = minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            shape = LocketDialogShape,
            title = { Text("انتخاب ساعت دقیق", fontWeight = FontWeight.Bold) },
            text = {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TimePicker(state = tpState)
                }
            },
            confirmButton = {
                Button(onClick = { hour = tpState.hour; minute = tpState.minute; showTimePicker = false }) { Text("تأیید") }
            },
            dismissButton = { TextButton(onClick = { showTimePicker = false }) { Text("انصراف") } }
        )
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            shape = LocketDialogShape,
            title = { Text("خروج بدون ذخیره؟", fontWeight = FontWeight.Bold) },
            text = { Text("تغییرات یادآور ذخیره نشده است.") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; onDismiss() }) { Text("دور انداختن", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { Button(onClick = { confirmDiscard = false }) { Text("ادامه ویرایش") } }
        )
    }
}

@Composable
private fun AddDebtDialog(
    existing: DebtEntity? = null,
    onDismiss: () -> Unit,
    onSave: (String, String, String, String, Long, JalaliDate, Int, String?, String?, String) -> Unit
) {
    val initialDate = remember(existing) {
        if (existing != null) JalaliDate(existing.dueJalaliYear, existing.dueJalaliMonth, existing.dueJalaliDay)
        else JalaliCalendar.today()
    }
    val initialInstCount = remember(existing) {
        existing?.let { NotebookRepository.parseInstallments(it.installmentScheduleJson).size.coerceAtLeast(1) } ?: 1
    }
    val hasPayments = (existing?.paidAmountRial ?: 0L) > 0L

    var kind by rememberSaveable(existing?.id) { mutableStateOf(existing?.itemKind ?: "DEBT") } // DEBT, INSTALLMENT_PLAN, CHECK
    var direction by rememberSaveable(existing?.id) { mutableStateOf(existing?.direction ?: "I_OWE") }
    var person by rememberSaveable(existing?.id) { mutableStateOf(existing?.personName.orEmpty()) }
    var title by rememberSaveable(existing?.id) { mutableStateOf(existing?.title.orEmpty()) }
    var amountText by rememberSaveable(existing?.id) { mutableStateOf(existing?.totalAmountRial?.let { Money.rialToToman(it).toString() }.orEmpty()) }
    var instCountText by rememberSaveable(existing?.id) { mutableStateOf(initialInstCount.toString()) }
    var checkTail by rememberSaveable(existing?.id) { mutableStateOf(existing?.checkNumberTail.orEmpty()) }
    var note by rememberSaveable(existing?.id) { mutableStateOf(existing?.note.orEmpty()) }
    var date by remember(existing?.id) { mutableStateOf(initialDate) }
    var showDatePicker by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }

    val dirty = if (existing == null) {
        person.isNotBlank() || title.isNotBlank() || amountText.isNotBlank() || checkTail.isNotBlank() || note.isNotBlank()
    } else {
        person != existing.personName ||
            title != existing.title ||
            amountText != Money.rialToToman(existing.totalAmountRial).toString() ||
            date != initialDate ||
            note != existing.note ||
            checkTail != existing.checkNumberTail.orEmpty()
    }

    LocketFullScreenEditor(
        onDismissRequest = { if (dirty) confirmDiscard = true else onDismiss() },
        title = { Text(if (existing != null) "ویرایش بدهی، قسط یا چک" else "ثبت بدهی، قسط یا چک", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("DEBT" to "بدهی", "INSTALLMENT_PLAN" to "اقساط", "CHECK" to "چک").forEach { (id, lbl) ->
                        FilterChip(
                            selected = kind == id,
                            enabled = !hasPayments,
                            onClick = {
                                kind = id
                                direction = if (id == "CHECK") "CHECK_ISSUED" else "I_OWE"
                            },
                            label = { Text(lbl) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (kind == "CHECK") {
                        FilterChip(selected = direction == "CHECK_ISSUED", onClick = { direction = "CHECK_ISSUED" }, label = { Text("صادره") }, modifier = Modifier.heightIn(min = 48.dp))
                        FilterChip(selected = direction == "CHECK_RECEIVED", onClick = { direction = "CHECK_RECEIVED" }, label = { Text("دریافتی") }, modifier = Modifier.heightIn(min = 48.dp))
                    } else {
                        FilterChip(selected = direction == "I_OWE", onClick = { direction = "I_OWE" }, label = { Text("من بدهکارم") }, modifier = Modifier.heightIn(min = 48.dp))
                        FilterChip(selected = direction == "OWED_TO_ME", onClick = { direction = "OWED_TO_ME" }, label = { Text("طلب من است") }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                OutlinedTextField(value = person, onValueChange = { person = it }, label = { Text("نام شخص یا طرف حساب") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("عنوان") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = amountText, onValueChange = { amountText = it }, label = { Text("مبلغ کل (تومان)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                if (kind == "INSTALLMENT_PLAN") {
                    OutlinedTextField(
                        value = instCountText,
                        onValueChange = { instCountText = it },
                        enabled = !hasPayments,
                        label = { Text(if (hasPayments) "تعداد اقساط (دارای پرداخت ثبت‌شده)" else "تعداد اقساط ماهانه جلالی") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (kind == "CHECK") {
                    OutlinedTextField(value = checkTail, onValueChange = { checkTail = it }, label = { Text("۴ رقم آخر چک") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                }
                OutlinedButton(onClick = { showDatePicker = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("سررسید: ${date.formatLong()}")
                }
                OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text("یادداشت (اختیاری)") }, maxLines = 3, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            val amt = Money.parseTomanInput(amountText)
            Button(enabled = person.isNotBlank() && amt != null && amt > 0L, onClick = {
                onSave(
                    kind, direction, person, title, amt!!, date,
                    PersianFormat.toLatinDigits(instCountText).toIntOrNull()
                        ?.coerceIn(1, NotebookRepository.MAX_INSTALLMENT_COUNT) ?: 1,
                    existing?.bankId, checkTail.takeIf { it.isNotBlank() }, note
                )
            }) { Text(if (existing != null) "ذخیره تغییرات" else "ثبت") }
        },
        dismissButton = { TextButton(onClick = { if (dirty) confirmDiscard = true else onDismiss() }) { Text("انصراف") } }
    )
    if (showDatePicker) {
        JalaliDatePickerDialog(initialDate = date, onDismiss = { showDatePicker = false }, onConfirm = { date = it; showDatePicker = false })
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            shape = LocketDialogShape,
            title = { Text("خروج بدون ذخیره؟", fontWeight = FontWeight.Bold) },
            text = { Text("تغییرات واردشده ذخیره نشده است.") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; onDismiss() }) { Text("دور انداختن", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { Button(onClick = { confirmDiscard = false }) { Text("ادامه ویرایش") } }
        )
    }
}

@Composable
private fun CashSettlementDialog(
    debt: DebtEntity,
    hideAmounts: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (Long, String) -> Unit
) {
    // Strictly preserves the user's typed text even if invalid!
    var rawAmount by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    val remaining = (debt.totalAmountRial - debt.paidAmountRial).coerceAtLeast(0L)

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = LocketDialogShape,
        title = { Text("تسویه نقدی (${debt.title})", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("مانده فعلی: ${Money.formatTomanFromRial(remaining, hideAmounts)}", style = MaterialTheme.typography.bodySmall)
                Text("این پرداخت بدون دست زدن به موجودی حساب‌های بانکی ثبت می‌شود.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = rawAmount,
                    onValueChange = { rawAmount = it; errorText = null },
                    label = { Text("مبلغ پرداخت (تومان)") },
                    singleLine = true,
                    isError = errorText != null,
                    supportingText = errorText?.let { e -> { Text(e) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text("یادداشت (اختیاری)") }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(onClick = {
                val parsed = Money.parseTomanInput(rawAmount)
                if (parsed == null || parsed <= 0L) {
                    errorText = "مبلغ معتبر (فقط عدد صحیح تومان) وارد کنید."
                } else {
                    onConfirm(parsed, note)
                }
            }) { Text("ثبت تسویه") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("انصراف") } }
    )
}
