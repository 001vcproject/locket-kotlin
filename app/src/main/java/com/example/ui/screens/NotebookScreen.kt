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
import com.example.ui.components.rememberLocketDockBottomPadding
import com.example.ui.components.EditorialEmptyState
import com.example.ui.components.FilterMenuButton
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
import com.example.ui.components.locketTextFieldColors
import com.example.ui.theme.LocalAnimationsEnabled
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
                    val composeLabel = when (subTab) { 0 -> "یادداشت جدید"; 1 -> "یادآور جدید"; else -> "بدهی یا چک جدید" }
                    FilledTonalIconButton(
                        onClick = {
                            when (subTab) {
                                0 -> creatingNoteType = "NOTE"
                                1 -> { editingReminderId = null; showReminderDialog = true }
                                else -> { editingDebtId = null; showDebtDialog = true }
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = if (subTab == 0) Icons.Rounded.EditNote else Icons.Rounded.Add,
                            contentDescription = composeLabel
                        )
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

            val animationsEnabled = LocalAnimationsEnabled.current
            AnimatedContent(
                targetState = subTab,
                transitionSpec = {
                    if (!animationsEnabled) {
                        fadeIn(androidx.compose.animation.core.snap()) togetherWith
                            fadeOut(androidx.compose.animation.core.snap())
                    } else {
                        val forward = targetState > initialState
                        (fadeIn(LocketMotion.smoothTween(200, true)) +
                            slideInHorizontally(LocketMotion.slideOffsetSpring(true)) { if (forward) -it / 6 else it / 6 } +
                            scaleIn(initialScale = 0.98f, animationSpec = LocketMotion.fluidSpring(true)))
                            .togetherWith(
                                fadeOut(LocketMotion.exitTween(140, true)) +
                                    slideOutHorizontally(LocketMotion.slideOffsetSpring(true)) { if (forward) it / 6 else -it / 6 }
                            )
                    }
                },
                label = "notebook_subtab",
                modifier = Modifier.weight(1f)
            ) { tab ->
                when (tab) {
                    0 -> NotesTab(
                        vm, notes,
                        onEdit = { editingNoteId = it.id },
                        onCreateChecklist = { creatingNoteType = "CHECKLIST" },
                        onPinWithUndo = { note ->
                            val wasPinned = note.pinned
                            val title = note.title.ifBlank { "یادداشت" }
                            vm.toggleNotePin(note)
                            scope.launch {
                                val res = snackbarHostState.showSnackbar(
                                    message = if (wasPinned) "سنجاق «$title» برداشته شد." else "«$title» سنجاق شد.",
                                    actionLabel = "لغو",
                                    duration = SnackbarDuration.Short
                                )
                                if (res == SnackbarResult.ActionPerformed) {
                                    vm.toggleNotePin(note.copy(pinned = !wasPinned, version = note.version + 1))
                                }
                            }
                        },
                        onTrashWithUndo = { note ->
                            val title = note.title.ifBlank { "یادداشت" }
                            vm.trashNote(note)
                            scope.launch {
                                val res = snackbarHostState.showSnackbar(
                                    message = "«$title» به سطل زباله منتقل شد.",
                                    actionLabel = "لغو",
                                    duration = SnackbarDuration.Short
                                )
                                if (res == SnackbarResult.ActionPerformed) {
                                    vm.restoreNote(note.copy(trashed = true, version = note.version + 1))
                                }
                            }
                        }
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
                        },
                        onCompletedWithUndo = { snapshot ->
                            vm.completeReminder(snapshot)
                            scope.launch {
                                val res = snackbarHostState.showSnackbar(
                                    message = "یادآور «${snapshot.title}» انجام شد.",
                                    actionLabel = "لغو",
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
                .padding(bottom = rememberLocketDockBottomPadding(16.dp))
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
internal fun NotesTab(
    vm: LocketViewModel,
    notes: List<NoteEntity>,
    onEdit: (NoteEntity) -> Unit,
    onCreateChecklist: () -> Unit,
    onPinWithUndo: (NoteEntity) -> Unit = { vm.toggleNotePin(it) },
    onTrashWithUndo: (NoteEntity) -> Unit = { vm.trashNote(it) }
) {
    // M-06: filter + search survive rotation/tab switch via the ViewModel.
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val filter = uiState.notesFilter
    val query = uiState.notesQuery
    var noteToDeleteForever by remember { mutableStateOf<NoteEntity?>(null) }
    var searchExpanded by remember { mutableStateOf(query.isNotEmpty()) }
    LaunchedEffect(query) {
        if (query.isNotEmpty()) searchExpanded = true
    }

    val filterOptions = listOf(
        "ACTIVE" to "فعال",
        "CHECKLIST" to "چک‌لیست‌ها",
        "ARCHIVE" to "بایگانی",
        "TRASH" to "سطل زباله"
    )
    val activeFilterLabel = filterOptions.firstOrNull { it.first == filter }?.second ?: "فعال"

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
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = rememberLocketDockBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "notes_toolbar") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterMenuButton(
                        label = activeFilterLabel,
                        options = filterOptions,
                        selectedId = filter,
                        onSelect = { id -> vm.updateUiState { it.copy(notesFilter = id) } },
                        isActiveFilter = filter != "ACTIVE",
                        leadingIcon = when (filter) {
                            "TRASH" -> Icons.Rounded.DeleteOutline
                            "ARCHIVE" -> Icons.Rounded.Archive
                            "CHECKLIST" -> Icons.Rounded.Checklist
                            else -> Icons.Rounded.FolderOpen
                        },
                        testTag = "notes_filter_menu"
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        TextButton(
                            onClick = onCreateChecklist,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.PlaylistAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("چک‌لیست")
                        }
                        val animationsEnabled = LocalAnimationsEnabled.current
                        IconButton(
                            onClick = {
                                if (searchExpanded && query.isNotEmpty()) {
                                    vm.updateUiState { it.copy(notesQuery = "") }
                                }
                                searchExpanded = !searchExpanded
                            }
                        ) {
                            AnimatedContent(
                                targetState = searchExpanded,
                                transitionSpec = {
                                    androidx.compose.animation.ContentTransform(
                                        targetContentEnter = fadeIn(LocketMotion.smoothTween(150, animationsEnabled)) +
                                            scaleIn(initialScale = 0.8f, animationSpec = LocketMotion.snappySpring(animationsEnabled)),
                                        initialContentExit = fadeOut(LocketMotion.exitTween(100, animationsEnabled)) +
                                            androidx.compose.animation.scaleOut(targetScale = 0.8f, animationSpec = LocketMotion.exitTween(100, animationsEnabled))
                                    )
                                },
                                label = "notes_search_icon"
                            ) { expanded ->
                                Icon(
                                    imageVector = if (expanded) Icons.Rounded.Close else Icons.Rounded.Search,
                                    contentDescription = if (expanded) "بستن جستجو" else "جستجو در یادداشت‌ها",
                                    tint = if (expanded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                val searchAnimEnabled = LocalAnimationsEnabled.current
                androidx.compose.animation.AnimatedVisibility(
                    visible = searchExpanded,
                    enter = androidx.compose.animation.expandVertically(LocketMotion.fluidSpring(searchAnimEnabled)) +
                        fadeIn(LocketMotion.smoothTween(180, searchAnimEnabled)),
                    exit = androidx.compose.animation.shrinkVertically(LocketMotion.exitTween(150, searchAnimEnabled)) +
                        fadeOut(LocketMotion.exitTween(110, searchAnimEnabled))
                ) {
                    GlassSearchBar(
                        query = query,
                        onQueryChange = { q -> vm.updateUiState { it.copy(notesQuery = q) } },
                        placeholder = "جستجو در عنوان یادداشت‌ها و چک‌لیست‌ها..."
                    )
                }
            }
        }
        if (filtered.isEmpty()) {
            item(key = "notes_empty") {
                EditorialEmptyState(
                    icon = when (filter) {
                        "TRASH" -> Icons.Rounded.DeleteOutline
                        "ARCHIVE" -> Icons.Rounded.Archive
                        "CHECKLIST" -> Icons.Rounded.Checklist
                        else -> Icons.Rounded.Description
                    },
                    title = when (filter) {
                        "TRASH" -> "سطل زباله خالی است"
                        "ARCHIVE" -> "یادداشتی بایگانی نشده است"
                        "CHECKLIST" -> "چک‌لیستی ثبت نشده است"
                        else -> "هنوز یادداشتی ندارید"
                    },
                    description = if (query.isNotBlank()) {
                        "عبارت جستجو را تغییر دهید یا فیلتر دیگری انتخاب کنید."
                    } else {
                        "یادداشت‌ها و چک‌لیست‌ها رمزنگاری‌شده ذخیره می‌شوند و با آرامش بدون شلوغی نمایش داده می‌شوند."
                    },
                    actionLabel = if (filter == "CHECKLIST" && query.isBlank()) "ساخت چک‌لیست" else null,
                    onAction = if (filter == "CHECKLIST" && query.isBlank()) onCreateChecklist else null
                )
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
                var menuOpen by remember { mutableStateOf(false) }

                val noteCard: @Composable (Modifier) -> Unit = { cardMod ->
                GlassCard(
                    elevated = note.pinned,
                    accentTint = if (note.pinned) MaterialTheme.colorScheme.primary else null,
                    padding = 16.dp,
                    onClick = { if (!note.trashed) onEdit(note) },
                    modifier = cardMod
                ) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (note.pinned) {
                                    Icon(
                                        imageVector = Icons.Rounded.PushPin,
                                        contentDescription = "سنجاق‌شده",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                                if (isChecklist) {
                                    Icon(
                                        imageVector = Icons.Rounded.Checklist,
                                        contentDescription = "چک‌لیست",
                                        tint = LocalLocketGlass.current.mintText,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                                Text(
                                    note.title.ifBlank { if (isChecklist) "چک‌لیست بدون عنوان" else "یادداشت بدون عنوان" },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                            }
                            if (isChecklist) {
                                val doneCount = dec?.checklistDoneCount ?: 0
                                val totalCount = dec?.checklistTotalCount ?: 0
                                val animationsEnabled = LocalAnimationsEnabled.current
                                val progress by animateFloatAsState(
                                    targetValue = (dec?.checklistProgress ?: 0f).coerceIn(0f, 1f),
                                    animationSpec = LocketMotion.fluidSpring(animationsEnabled),
                                    label = "checklist_progress_${note.id}"
                                )
                                Text(
                                    text = if (dec == null) "در حال رمزگشایی..." else "${PersianFormat.formatInt(doneCount)} از ${PersianFormat.formatInt(totalCount)} مورد انجام‌شده",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                LinearProgressIndicator(
                                    progress = { progress },
                                    color = LocalLocketGlass.current.mintText,
                                    trackColor = LocalLocketGlass.current.mintText.copy(alpha = 0.16f),
                                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape)
                                )
                            } else if (dec?.decryptFailed == true) {
                                Text(
                                    "قابل رمزگشایی نیست",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            } else if (dec?.bodyText?.isNotBlank() == true) {
                                Text(
                                    dec!!.bodyText.take(180),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        if (note.trashed) {
                            Row {
                                TextButton(onClick = { vm.restoreNote(note) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("بازیابی") }
                                TextButton(onClick = { noteToDeleteForever = note }, modifier = Modifier.heightIn(min = 48.dp)) { Text("حذف دائم", color = MaterialTheme.colorScheme.error) }
                            }
                        } else {
                            Box {
                                IconButton(onClick = { menuOpen = true }) {
                                    Icon(
                                        imageVector = Icons.Rounded.MoreVert,
                                        contentDescription = "گزینه‌های یادداشت",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                DropdownMenu(
                                    expanded = menuOpen,
                                    onDismissRequest = { menuOpen = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(if (note.pinned) "برداشتن سنجاق" else "سنجاق کردن") },
                                        leadingIcon = { Icon(Icons.Rounded.PushPin, contentDescription = null) },
                                        onClick = { menuOpen = false; vm.toggleNotePin(note) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(if (note.archived) "خروج از بایگانی" else "بایگانی") },
                                        leadingIcon = { Icon(Icons.Rounded.Archive, contentDescription = null) },
                                        onClick = { menuOpen = false; vm.toggleNoteArchive(note) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("انتقال به سطل زباله", color = MaterialTheme.colorScheme.error) },
                                        leadingIcon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                                        onClick = { menuOpen = false; vm.trashNote(note) }
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = JalaliCalendar.relativeDayLabel(note.updatedAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                    )
                }
                }
                if (note.trashed) {
                    noteCard(Modifier.animateItem())
                } else {
                    val dismissState = rememberSwipeToDismissBoxState(
                        confirmValueChange = { value ->
                            when (value) {
                                SwipeToDismissBoxValue.StartToEnd -> {
                                    onPinWithUndo(note)
                                    false
                                }
                                SwipeToDismissBoxValue.EndToStart -> {
                                    onTrashWithUndo(note)
                                    false
                                }
                                SwipeToDismissBoxValue.Settled -> false
                            }
                        }
                    )
                    SwipeToDismissBox(
                        state = dismissState,
                        modifier = Modifier.animateItem(),
                        backgroundContent = {
                            val dir = dismissState.dismissDirection
                            val isPin = dir == SwipeToDismissBoxValue.StartToEnd
                            val isTrash = dir == SwipeToDismissBoxValue.EndToStart
                            val bgColor = when {
                                isPin -> MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                                isTrash -> MaterialTheme.colorScheme.error.copy(alpha = 0.18f)
                                else -> MaterialTheme.colorScheme.surfaceContainerLow
                            }
                            val align = if (isTrash) Alignment.CenterEnd else Alignment.CenterStart
                            val tint = if (isTrash) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                            val icon = if (isTrash) Icons.Rounded.DeleteOutline else Icons.Rounded.PushPin
                            val label = if (isTrash) "سطل زباله" else if (note.pinned) "برداشتن سنجاق" else "سنجاق"
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(22.dp))
                                    .background(bgColor)
                                    .padding(horizontal = 20.dp),
                                contentAlignment = align
                            ) {
                                if (isPin || isTrash) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(icon, contentDescription = label, tint = tint)
                                        Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = tint)
                                    }
                                }
                            }
                        }
                    ) {
                        noteCard(Modifier)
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
