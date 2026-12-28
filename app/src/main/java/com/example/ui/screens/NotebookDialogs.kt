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
import com.example.ui.components.LocketAmountField
import com.example.ui.components.LocketCodeField
import com.example.ui.components.LocketDateField
import com.example.ui.components.LocketTextField
import com.example.ui.components.LocketTimeField
import com.example.ui.components.locketTextFieldColors
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketColors
import com.example.ui.theme.LocketMotion
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically


@Composable
internal fun NoteEditorDialog(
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
                LocketTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = "عنوان",
                    singleLine = true,
                    enabled = !decryptFailed
                )
                if (noteType == "CHECKLIST") {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        LocketTextField(
                            value = newItemText,
                            onValueChange = { newItemText = it },
                            label = "مورد جدید",
                            placeholder = "مثلاً خرید نان...",
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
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
                    LocketTextField(
                        value = body,
                        onValueChange = { body = it },
                        label = "متن یادداشت",
                        singleLine = false,
                        minLines = 5,
                        maxLines = 10,
                        showClearButton = false,
                        enabled = !decryptFailed
                    )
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
internal fun AddReminderDialog(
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
                LocketTextField(value = title, onValueChange = { title = it }, label = "عنوان", singleLine = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ReminderKind.entries.forEach { k ->
                        FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k.labelFa) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                LocketDateField(label = "تاریخ یادآور", date = date, onClick = { showDatePicker = true })
                LocketTimeField(label = "ساعت دقیق", hour = hour, minute = minute, onClick = { showTimePicker = true })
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
                val animsOn = LocalAnimationsEnabled.current
                AnimatedVisibility(
                    visible = recurrence == "CUSTOM_DAYS",
                    enter = expandVertically(LocketMotion.fluidSpring(animsOn)) + fadeIn(LocketMotion.smoothTween(160, animsOn)),
                    exit = shrinkVertically(LocketMotion.exitTween(130, animsOn)) + fadeOut(LocketMotion.exitTween(100, animsOn))
                ) {
                    LocketCodeField(
                        value = customDaysText,
                        onValueChange = { customDaysText = it },
                        label = "تکرار هر چند روز؟",
                        digitsOnly = true,
                        maxLength = 4
                    )
                }
                LocketCodeField(
                    value = advanceMinText,
                    onValueChange = { advanceMinText = it },
                    label = "اعلان زودتر (دقیقه قبل، اختیاری)",
                    digitsOnly = true,
                    maxLength = 5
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
                AnimatedVisibility(
                    visible = kind == ReminderKind.BIRTHDAY,
                    enter = expandVertically(LocketMotion.fluidSpring(animsOn)) + fadeIn(LocketMotion.smoothTween(160, animsOn)),
                    exit = shrinkVertically(LocketMotion.exitTween(130, animsOn)) + fadeOut(LocketMotion.exitTween(100, animsOn))
                ) {
                    LocketCodeField(
                        value = birthYearText,
                        onValueChange = { birthYearText = it },
                        label = "سال تولد جلالی (مثلاً ۱۳۷۲)",
                        digitsOnly = true,
                        maxLength = 4
                    )
                }
                AnimatedVisibility(
                    visible = kind == ReminderKind.BILL_RENT,
                    enter = expandVertically(LocketMotion.fluidSpring(animsOn)) + fadeIn(LocketMotion.smoothTween(160, animsOn)),
                    exit = shrinkVertically(LocketMotion.exitTween(130, animsOn)) + fadeOut(LocketMotion.exitTween(100, animsOn))
                ) {
                    LocketAmountField(
                        value = amountText,
                        onValueChange = { amountText = it },
                        label = "مبلغ"
                    )
                }
                LocketTextField(
                    value = notesText,
                    onValueChange = { notesText = it },
                    label = "توضیحات (اختیاری)",
                    singleLine = false,
                    minLines = 2,
                    maxLines = 4,
                    showClearButton = false
                )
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
internal fun AddDebtDialog(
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
                LocketTextField(value = person, onValueChange = { person = it }, label = "نام شخص یا طرف حساب", singleLine = true)
                LocketTextField(value = title, onValueChange = { title = it }, label = "عنوان", singleLine = true)
                LocketAmountField(value = amountText, onValueChange = { amountText = it }, label = "مبلغ کل")
                val animsOn = LocalAnimationsEnabled.current
                AnimatedVisibility(
                    visible = kind == "INSTALLMENT_PLAN",
                    enter = expandVertically(LocketMotion.fluidSpring(animsOn)) + fadeIn(LocketMotion.smoothTween(160, animsOn)),
                    exit = shrinkVertically(LocketMotion.exitTween(130, animsOn)) + fadeOut(LocketMotion.exitTween(100, animsOn))
                ) {
                    LocketCodeField(
                        value = instCountText,
                        onValueChange = { instCountText = it },
                        enabled = !hasPayments,
                        label = if (hasPayments) "تعداد اقساط (دارای پرداخت ثبت‌شده)" else "تعداد اقساط ماهانه جلالی",
                        digitsOnly = true,
                        maxLength = 3
                    )
                }
                AnimatedVisibility(
                    visible = kind == "CHECK",
                    enter = expandVertically(LocketMotion.fluidSpring(animsOn)) + fadeIn(LocketMotion.smoothTween(160, animsOn)),
                    exit = shrinkVertically(LocketMotion.exitTween(130, animsOn)) + fadeOut(LocketMotion.exitTween(100, animsOn))
                ) {
                    LocketCodeField(
                        value = checkTail,
                        onValueChange = { checkTail = it },
                        label = "۴ رقم آخر چک",
                        digitsOnly = true,
                        maxLength = 4
                    )
                }
                LocketDateField(label = "تاریخ سررسید", date = date, onClick = { showDatePicker = true })
                LocketTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = "یادداشت (اختیاری)",
                    singleLine = false,
                    minLines = 2,
                    maxLines = 4,
                    showClearButton = false
                )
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
internal fun CashSettlementDialog(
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
                LocketAmountField(
                    value = rawAmount,
                    onValueChange = { rawAmount = it; errorText = null },
                    label = "مبلغ پرداخت",
                    errorText = errorText,
                    quickPresetsToman = if (remaining > 0L && !hideAmounts) {
                        listOf("کل مانده" to Money.rialToToman(remaining))
                    } else {
                        emptyList()
                    }
                )
                LocketTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = "یادداشت (اختیاری)",
                    singleLine = true
                )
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
