package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
internal fun RemindersTab(
    vm: LocketViewModel,
    reminders: List<ReminderEntity>,
    hideAmounts: Boolean,
    onEdit: (ReminderEntity) -> Unit,
    onDeletedWithUndo: (ReminderEntity) -> Unit,
    onCompletedWithUndo: (ReminderEntity) -> Unit = { vm.completeReminder(it) }
) {
    val glass = LocalLocketGlass.current
    var reminderToDelete by remember { mutableStateOf<ReminderEntity?>(null) }
    val now = remember(reminders) { System.currentTimeMillis() }
    val endOfToday = remember(now) {
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = now
        cal.set(java.util.Calendar.HOUR_OF_DAY, 23)
        cal.set(java.util.Calendar.MINUTE, 59)
        cal.set(java.util.Calendar.SECOND, 59)
        cal.timeInMillis
    }
    val dueNow = remember(reminders, endOfToday) {
        reminders.filter {
            !it.completed && ((it.snoozedUntil?.takeIf { s -> s > now } ?: it.nextTriggerAt) <= endOfToday)
        }
    }
    val upcoming = remember(reminders, endOfToday) {
        reminders.filter {
            !it.completed && ((it.snoozedUntil?.takeIf { s -> s > now } ?: it.nextTriggerAt) > endOfToday)
        }
    }
    val completed = remember(reminders) { reminders.filter { it.completed } }

    val primaryColor = MaterialTheme.colorScheme.primary
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = rememberLocketDockBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (reminders.isEmpty()) {
            item(key = "reminders_empty") {
                EditorialEmptyState(
                    icon = Icons.Rounded.Alarm,
                    title = "یادآوری ثبت نشده است",
                    description = "از تولد (با نمایش سن) و دارو (معاف از ساعت سکوت) تا قبض، سفر و تمدید اشتراک را ثبت کنید."
                )
            }
        } else {
            val sections = listOf(
                Triple("امروز و گذشته", dueNow, glass.warningColor),
                Triple("پیش‌رو", upcoming, primaryColor),
                Triple("انجام‌شده", completed, glass.depositColor)
            ).filter { it.second.isNotEmpty() }

            sections.forEach { (sectionTitle, sectionItems, sectionAccent) ->
                item(key = "rem_header_$sectionTitle") {
                    LocketSectionHeader(title = sectionTitle, count = sectionItems.size, accentColor = sectionAccent)
                }
                item(key = "rem_group_$sectionTitle") {
                    val animationsEnabled = LocalAnimationsEnabled.current
                    GroupedListCard(
                        modifier = if (animationsEnabled) {
                            Modifier.animateContentSize(animationSpec = LocketMotion.fluidSpring(true))
                        } else {
                            Modifier
                        }
                    ) {
                        sectionItems.forEachIndexed { idx, r ->
                            val kind = ReminderKind.fromId(r.reminderType)
                            val rel = JalaliCalendar.relativeDayLabel(
                                r.snoozedUntil?.takeIf { it > now } ?: r.nextTriggerAt
                            )
                            val date = JalaliDate(r.targetJalaliYear, r.targetJalaliMonth, r.targetJalaliDay)
                            val accentTone = when {
                                r.completed -> MaterialTheme.colorScheme.onSurfaceVariant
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
                            val subtitleText = buildString {
                                append("$rel • ${date.formatShort()} ساعت ${PersianFormat.pad2(r.hourOfDay)}:${PersianFormat.pad2(r.minuteOfHour)}")
                                if (kind == ReminderKind.BIRTHDAY && r.birthYearJalali != null) {
                                    JalaliCalendar.turningAge(r.birthYearJalali, r.targetJalaliYear)?.let { age ->
                                        append(" • ${PersianFormat.formatInt(age)} سالگی")
                                    }
                                }
                                r.amountRial?.let { amt ->
                                    append(" • ${Money.formatTomanFromRial(amt, hideAmounts)}")
                                }
                            }
                            var menuOpen by remember { mutableStateOf(false) }

                            val reminderRowContent: @Composable () -> Unit = {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                LocketIconTile(
                                    icon = kindIcon,
                                    tint = accentTone,
                                    size = 38.dp,
                                    iconSize = 19.dp,
                                    cornerRadius = 12.dp
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = r.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            textDecoration = if (r.completed) TextDecoration.LineThrough else TextDecoration.None,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (kind.exemptFromQuietHours && !r.completed) {
                                            LocketBadgePill("مهم", glass.depositColor)
                                        }
                                    }
                                    Text(
                                        text = subtitleText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (!r.completed) {
                                    IconButton(onClick = { onCompletedWithUndo(r) }) {
                                        Icon(
                                            imageVector = Icons.Rounded.CheckCircleOutline,
                                            contentDescription = "انجام شد",
                                            tint = glass.depositColor
                                        )
                                    }
                                }
                                Box {
                                    IconButton(onClick = { menuOpen = true }) {
                                        Icon(
                                            imageVector = Icons.Rounded.MoreVert,
                                            contentDescription = "گزینه‌های یادآور",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                        if (!r.completed) {
                                            DropdownMenuItem(
                                                text = { Text("تعویق ۱ ساعت") },
                                                leadingIcon = { Icon(Icons.Rounded.Snooze, contentDescription = null) },
                                                onClick = { menuOpen = false; vm.snoozeReminder(r, 60) }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("تعویق ۳ ساعت") },
                                                leadingIcon = { Icon(Icons.Rounded.Schedule, contentDescription = null) },
                                                onClick = { menuOpen = false; vm.snoozeReminder(r, 180) }
                                            )
                                        }
                                        DropdownMenuItem(
                                            text = { Text("ویرایش") },
                                            leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                                            onClick = { menuOpen = false; onEdit(r) }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("حذف", color = MaterialTheme.colorScheme.error) },
                                            leadingIcon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                                            onClick = { menuOpen = false; reminderToDelete = r }
                                        )
                                    }
                                }
                            }
                            }
                            if (r.completed) {
                                reminderRowContent()
                            } else {
                                val dismissState = rememberSwipeToDismissBoxState(
                                    confirmValueChange = { value ->
                                        if (value == SwipeToDismissBoxValue.StartToEnd) {
                                            onCompletedWithUndo(r)
                                        }
                                        false
                                    }
                                )
                                SwipeToDismissBox(
                                    state = dismissState,
                                    enableDismissFromEndToStart = false,
                                    backgroundContent = {
                                        val isComplete = dismissState.dismissDirection == SwipeToDismissBoxValue.StartToEnd
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(if (isComplete) glass.depositColor.copy(alpha = 0.20f) else MaterialTheme.colorScheme.surfaceContainerLow)
                                                .padding(horizontal = 20.dp),
                                            contentAlignment = Alignment.CenterStart
                                        ) {
                                            if (isComplete) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Icon(Icons.Rounded.CheckCircle, contentDescription = "انجام شد", tint = glass.depositColor)
                                                    Text("انجام شد", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = glass.depositColor)
                                                }
                                            }
                                        }
                                    }
                                ) {
                                    Box(modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainerLow)) {
                                        reminderRowContent()
                                    }
                                }
                            }
                            if (idx < sectionItems.lastIndex) LocketListDivider(insetStart = 60.dp)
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
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("حذف") }
            },
            dismissButton = { TextButton(onClick = { reminderToDelete = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text("انصراف") } }
        )
    }
}

@Composable
internal fun DebtsTab(
    vm: LocketViewModel,
    debts: List<DebtEntity>,
    payments: List<DebtPaymentEntity>,
    linkSuggestions: List<com.example.modules.notebook.LinkSuggestion>,
    hideAmounts: Boolean,
    onCashSettle: (DebtEntity) -> Unit,
    onEditDebt: (DebtEntity) -> Unit
) {
    val glass = LocalLocketGlass.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val positions = remember(debts) { vm.computePerPersonPositions(debts) }
    var debtToDelete by remember { mutableStateOf<DebtEntity?>(null) }
    var debtFilter by rememberSaveable { mutableStateOf("ALL") }
    val filterOptions = listOf(
        "ALL" to "همه",
        "OPEN" to "باز",
        "CHECK" to "چک‌ها",
        "SETTLED" to "تسویه‌شده"
    )
    val activeFilterLabel = filterOptions.firstOrNull { it.first == debtFilter }?.second ?: "همه"
    val totalOwedToMe = remember(debts) {
        debts.filter { it.direction != "I_OWE" && effectiveDebtStatus(it) !in setOf("SETTLED", "CLEARED", "RETURNED") }
            .sumOf { (it.totalAmountRial - it.paidAmountRial).coerceAtLeast(0L) }
    }
    val totalIOwe = remember(debts) {
        debts.filter { it.direction == "I_OWE" && effectiveDebtStatus(it) !in setOf("SETTLED", "CLEARED", "RETURNED") }
            .sumOf { (it.totalAmountRial - it.paidAmountRial).coerceAtLeast(0L) }
    }
    val filteredDebts = remember(debts, debtFilter) {
        debts.filter { d ->
            val st = effectiveDebtStatus(d)
            when (debtFilter) {
                "OPEN" -> st !in setOf("SETTLED", "CLEARED", "RETURNED")
                "CHECK" -> d.itemKind == "CHECK"
                "SETTLED" -> st in setOf("SETTLED", "CLEARED", "RETURNED")
                else -> true
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = rememberLocketDockBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (debts.isNotEmpty()) {
            item(key = "debts_summary_strip") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .border(0.75.dp, glass.glassBorderSubtle, RoundedCornerShape(18.dp))
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("طلب من", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            text = Money.formatTomanFromRial(totalOwedToMe, hideAmounts),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = glass.depositColor
                        )
                    }
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 12.dp)
                            .width(1.dp)
                            .height(34.dp)
                            .background(glass.glassBorderSubtle)
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("بدهی من", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            text = Money.formatTomanFromRial(totalIOwe, hideAmounts),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = glass.withdrawColor
                        )
                    }
                }
            }
        }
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
            item(key = "debts_empty") {
                EditorialEmptyState(
                    icon = Icons.Rounded.Handshake,
                    title = "بدهی، قسط یا چکی ثبت نشده است",
                    description = "می‌توانید بدهی‌ها، برنامه اقساط جلالی و چک‌ها را ثبت کنید و به تراکنش‌های بانکی متصل یا نقدی تسویه نمایید."
                )
            }
        } else {
            item(key = "debts_list_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LocketSectionHeader(
                        title = "فهرست بدهی‌ها و چک‌ها",
                        count = filteredDebts.size,
                        accentColor = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f)
                    )
                    FilterMenuButton(
                        label = activeFilterLabel,
                        options = filterOptions,
                        selectedId = debtFilter,
                        onSelect = { debtFilter = it },
                        isActiveFilter = debtFilter != "ALL",
                        leadingIcon = Icons.Rounded.FilterList
                    )
                }
            }
            if (filteredDebts.isEmpty()) {
                item(key = "debts_filtered_empty") {
                    EditorialEmptyState(
                        icon = Icons.Rounded.FilterList,
                        title = "موردی با این فیلتر نیست",
                        description = "فیلتر وضعیت را روی «همه» بگذارید تا تمام موارد نمایش داده شوند.",
                        actionLabel = "نمایش همه",
                        onAction = { debtFilter = "ALL" }
                    )
                }
            }
            items(filteredDebts, key = { it.id }) { d ->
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
                    animationSpec = LocketMotion.fluidSpring(animationsEnabled),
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
                        Spacer(Modifier.height(8.dp))
                        var checkMenuOpen by remember { mutableStateOf(false) }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (remaining > 0L) {
                                FilledTonalButton(
                                    onClick = { onCashSettle(d) },
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) { Text("تسویه نقدی") }
                            }
                            if (d.itemKind == "CHECK") {
                                Box {
                                    TextButton(
                                        onClick = { checkMenuOpen = true },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text("تغییر وضعیت چک")
                                    }
                                    DropdownMenu(expanded = checkMenuOpen, onDismissRequest = { checkMenuOpen = false }) {
                                        when (effectiveStatus) {
                                            "PENDING", "OVERDUE" -> {
                                                DropdownMenuItem(text = { Text("وصول شد") }, onClick = { checkMenuOpen = false; vm.updateCheckStatus(d, "CLEARED") })
                                                DropdownMenuItem(text = { Text("برگشت خورد", color = MaterialTheme.colorScheme.error) }, onClick = { checkMenuOpen = false; vm.updateCheckStatus(d, "BOUNCED") })
                                                DropdownMenuItem(text = { Text("عودت") }, onClick = { checkMenuOpen = false; vm.updateCheckStatus(d, "RETURNED") })
                                            }
                                            "BOUNCED" -> {
                                                DropdownMenuItem(text = { Text("ارائه مجدد") }, onClick = { checkMenuOpen = false; vm.updateCheckStatus(d, "PENDING") })
                                                DropdownMenuItem(text = { Text("وصول شد") }, onClick = { checkMenuOpen = false; vm.updateCheckStatus(d, "CLEARED") })
                                                DropdownMenuItem(text = { Text("عودت") }, onClick = { checkMenuOpen = false; vm.updateCheckStatus(d, "RETURNED") })
                                            }
                                            "RETURNED" -> {
                                                DropdownMenuItem(text = { Text("بازگرداندن") }, onClick = { checkMenuOpen = false; vm.updateCheckStatus(d, "PENDING") })
                                            }
                                        }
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
                                TextButton(onClick = { vm.undoDebtPayment(pay.id) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("لغو پرداخت") }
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
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("حذف") }
            },
            dismissButton = { TextButton(onClick = { debtToDelete = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text("انصراف") } }
        )
    }
}

internal fun statusLabelFa(s: String): String = when (s) {
    "OPEN" -> "باز"
    "SETTLED" -> "تسویه‌شده"
    "OVERDUE" -> "سررسید گذشته"
    "PENDING" -> "در انتظار وصول"
    "CLEARED" -> "وصول‌شده"
    "BOUNCED" -> "برگشت‌خورده"
    "RETURNED" -> "عودت‌شده"
    else -> s
}
