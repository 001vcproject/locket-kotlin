package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.core.data.*
import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate
import com.example.core.util.Money
import com.example.core.util.PersianFormat
import com.example.modules.accounting.DefaultCategories
import com.example.modules.accounting.IranianBanks
import com.example.ui.LocketViewModel
import com.example.ui.components.LocketFullScreenEditor
import com.example.ui.components.rememberLocketDockBottomPadding
import com.example.ui.components.GlassCard
import com.example.ui.components.GlassSearchBar
import com.example.ui.components.GroupedListCard
import com.example.ui.components.LiquidSegmentedControl
import com.example.ui.components.LocketBadgePill
import com.example.ui.components.LocketDialogShape
import com.example.ui.components.LocketHeaderBar
import com.example.ui.components.LocketIconTile
import com.example.ui.components.LocketListDivider
import com.example.ui.components.LocketListRow
import com.example.ui.components.LtrText
import com.example.ui.components.LocketMonogramTile
import com.example.ui.components.LocketRatioBar
import com.example.ui.components.LocketSectionHeader
import com.example.ui.components.PrivacyAmountText
import com.example.ui.components.SecurityEmptyState
import com.example.ui.components.LocketAmountField
import com.example.ui.components.LocketTextField
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketMotion
import com.example.ui.theme.VazirmatnFamily


@Composable
internal fun SendersAndReviewTab(
    vm: LocketViewModel,
    senders: List<BankSenderEntity>,
    reviewQueue: List<ReviewQueueEntity>,
    discrepancies: List<DiscrepancyEntity>,
    hideAmounts: Boolean
) {
    val glass = LocalLocketGlass.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var pendingDeferredIds by remember { mutableStateOf(setOf<String>()) }
    val deferredCommits = remember { mutableMapOf<String, () -> Unit>() }

    DisposableEffect(Unit) {
        onDispose {
            val remaining = deferredCommits.values.toList()
            deferredCommits.clear()
            remaining.forEach { it() }
        }
    }

    fun scheduleSenderDecision(sender: BankSenderEntity, approve: Boolean) {
        if (sender.id in pendingDeferredIds) return
        val bankName = IranianBanks.byId(sender.bankId).nameFa
        val commit: () -> Unit = {
            if (approve) vm.approveSender(sender) else vm.rejectSender(sender)
        }
        pendingDeferredIds = pendingDeferredIds + sender.id
        deferredCommits[sender.id] = commit
        scope.launch {
            val res = snackbarHostState.showSnackbar(
                message = if (approve) "فرستنده «$bankName» تأیید می‌شود." else "فرستنده «$bankName» رد می‌شود.",
                actionLabel = "لغو",
                duration = SnackbarDuration.Short
            )
            if (res == SnackbarResult.ActionPerformed) {
                deferredCommits.remove(sender.id)
                pendingDeferredIds = pendingDeferredIds - sender.id
            } else {
                deferredCommits.remove(sender.id)?.invoke()
                pendingDeferredIds = pendingDeferredIds - sender.id
            }
        }
    }

    val pending = senders.filter { it.status == "PENDING" && it.id !in pendingDeferredIds }
    val approved = senders.filter { it.status == "APPROVED" }
    val rejected = senders.filter { it.status == "REJECTED" }

    Box(modifier = Modifier.fillMaxSize()) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = rememberLocketDockBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (discrepancies.isNotEmpty()) {
            item { LocketSectionHeader("اختلاف موجودی نیاز به تأیید", count = discrepancies.size, accentColor = glass.warningColor) }
            items(discrepancies, key = { it.id }) { d ->
                GlassCard(accentTint = glass.warningColor, modifier = Modifier.animateItem()) {
                    Text("اختلاف تراز بیش از ۵٬۰۰۰ تومان", fontWeight = FontWeight.Bold)
                    Text("انتظار زنجیره: ${Money.formatTomanFromRial(d.expectedBalanceRial, hideAmounts)}", style = MaterialTheme.typography.bodySmall)
                    Text("موجودی اعلامی بانک: ${Money.formatTomanFromRial(d.bankStatedBalanceRial, hideAmounts)}", style = MaterialTheme.typography.bodySmall)
                    Text("مقدار تعدیل: ${Money.formatTomanFromRial(d.differenceRial, hideAmounts, showSign = true)}", style = MaterialTheme.typography.bodySmall, color = glass.warningColor)
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { vm.confirmAdjustment(d) }, shape = RoundedCornerShape(14.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("تأیید ثبت تعدیل خنثی")
                    }
                }
            }
        }

        if (pending.isNotEmpty()) {
            item { LocketSectionHeader("فرستنده‌های منتظر تأیید", count = pending.size) }
            items(pending, key = { it.id }) { s ->
                val bank = IranianBanks.byId(s.bankId)
                val dismissState = rememberSwipeToDismissBoxState(
                    confirmValueChange = { value ->
                        when (value) {
                            SwipeToDismissBoxValue.StartToEnd -> {
                                scheduleSenderDecision(s, approve = true)
                                false
                            }
                            SwipeToDismissBoxValue.EndToStart -> {
                                scheduleSenderDecision(s, approve = false)
                                false
                            }
                            SwipeToDismissBoxValue.Settled -> false
                        }
                    }
                )
                SwipeToDismissBox(
                    state = dismissState,
                    modifier = Modifier.animateItem().testTag("pending_sender_swipe_${s.id}"),
                    backgroundContent = {
                        val direction = dismissState.dismissDirection
                        val isApprove = direction == SwipeToDismissBoxValue.StartToEnd
                        val isReject = direction == SwipeToDismissBoxValue.EndToStart
                        val bgColor = when {
                            isApprove -> glass.depositColor.copy(alpha = 0.22f)
                            isReject -> MaterialTheme.colorScheme.error.copy(alpha = 0.22f)
                            else -> MaterialTheme.colorScheme.surfaceContainerLow
                        }
                        val align = if (isReject) Alignment.CenterEnd else Alignment.CenterStart
                        val label = if (isReject) "رد" else "تأیید"
                        val tint = if (isReject) MaterialTheme.colorScheme.error else glass.depositColor
                        val icon = if (isReject) Icons.Rounded.Close else Icons.Rounded.Check
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(22.dp))
                                .background(bgColor)
                                .padding(horizontal = 20.dp),
                            contentAlignment = align
                        ) {
                            if (isApprove || isReject) {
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
                    GlassCard(accentTint = MaterialTheme.colorScheme.primary) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            LocketMonogramTile(letter = bank.shortNameFa, tint = bank.color)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(bank.nameFa, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text("فرستنده: ${s.senderAddress} • ${PersianFormat.formatInt(s.messageCount)} پیامک", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            LocketBadgePill("جدید", MaterialTheme.colorScheme.primary)
                        }
                        Spacer(Modifier.height(6.dp))
                        s.lastBalanceRial?.let { Text("آخرین مانده: ${Money.formatTomanFromRial(it, hideAmounts)}", style = MaterialTheme.typography.bodySmall) }
                        s.lastAmountRial?.let { Text("آخرین تراکنش: ${Money.formatTomanFromRial(it, hideAmounts)} (${if (s.lastDirection == "IN") "واریز" else "برداشت"})", style = MaterialTheme.typography.bodySmall) }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("کارت/حساب:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            LtrText(
                                PersianFormat.formatCardTail(s.maskedTail, hideAmounts),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = VazirmatnFamily, fontFeatureSettings = "tnum", letterSpacing = 0.4.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { scheduleSenderDecision(s, approve = true) }, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("تأیید") }
                            OutlinedButton(onClick = { scheduleSenderDecision(s, approve = false) }, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("رد") }
                        }
                    }
                }
            }
        }

        if (reviewQueue.isNotEmpty()) {
            item { LocketSectionHeader("صف بررسی پیامک‌های مبهم", count = reviewQueue.size, accentColor = glass.warningColor) }
            items(reviewQueue, key = { it.id }) { item ->
                var showResolve by remember { mutableStateOf(false) }
                GlassCard(accentTint = glass.warningColor, modifier = Modifier.animateItem()) {
                    Text("فرستنده: ${item.senderAddress}", fontWeight = FontWeight.Bold)
                    Text(item.reasonFa, style = MaterialTheme.typography.bodySmall, color = glass.warningColor)
                    item.extractedAmountRial?.let { Text("مبلغ احتمالی: ${Money.formatTomanFromRial(it, hideAmounts)}", style = MaterialTheme.typography.bodySmall) }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { showResolve = true },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        ) { Text("تأیید / اصلاح") }
                        OutlinedButton(
                            onClick = { vm.resolveReviewItem(item, approveAsTransaction = false) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        ) { Text("نادیده گرفتن") }
                    }
                }
                if (showResolve) {
                    var dir by remember { mutableStateOf("OUT") }
                    var amountTomanStr by remember {
                        mutableStateOf(item.extractedAmountRial?.let { (it / 10L).toString() }.orEmpty())
                    }
                    var merchant by remember { mutableStateOf("") }
                    var err by remember { mutableStateOf<String?>(null) }
                    AlertDialog(
                        onDismissRequest = { showResolve = false },
                        shape = LocketDialogShape,
                        title = { Text("تأیید و اصلاح پیامک مبهم", fontWeight = FontWeight.Bold) },
                        text = {
                            Column(
                                modifier = Modifier.verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("فرستنده: ${item.senderAddress}", style = MaterialTheme.typography.bodySmall)
                                LiquidSegmentedControl(
                                    options = listOf("برداشت", "واریز"),
                                    selectedIndex = if (dir == "IN") 1 else 0,
                                    onSelect = { dir = if (it == 1) "IN" else "OUT" }
                                )
                                LocketAmountField(
                                    value = amountTomanStr,
                                    onValueChange = { amountTomanStr = it; err = null },
                                    label = "مبلغ",
                                    errorText = err
                                )
                                LocketTextField(
                                    value = merchant,
                                    onValueChange = { merchant = it },
                                    label = "پذیرنده / شرح (اختیاری)",
                                    singleLine = true
                                )
                            }
                        },
                        confirmButton = {
                            Button(onClick = {
                                val amt = Money.parseTomanInput(amountTomanStr)
                                if (amt == null || amt <= 0L) {
                                    err = "لطفاً مبلغ معتبر (بیش از صفر) وارد کنید."
                                } else {
                                    vm.resolveReviewItem(item, approveAsTransaction = true, direction = dir, amountToman = amt, merchant = merchant)
                                    showResolve = false
                                }
                            }) { Text("ثبت تراکنش") }
                        },
                        dismissButton = { TextButton(onClick = { showResolve = false }) { Text("انصراف") } }
                    )
                }
            }
        }

        if (approved.isNotEmpty()) {
            item { LocketSectionHeader("فرستنده‌های تأییدشده", count = approved.size, accentColor = glass.depositColor) }
            item {
                GroupedListCard {
                    approved.forEachIndexed { idx, s ->
                        val bank = IranianBanks.byId(s.bankId)
                        LocketListRow(
                            title = bank.nameFa,
                            subtitle = s.senderAddress,
                            badgeText = if (s.autoApproved) "خودکار" else "دستی",
                            badgeTint = glass.depositColor,
                            leading = { LocketMonogramTile(letter = bank.shortNameFa, tint = bank.color, size = 38.dp, cornerRadius = 12.dp) },
                            trailing = {
                                TextButton(onClick = { vm.revokeSender(s) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Text("لغو", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        )
                        if (idx < approved.lastIndex) LocketListDivider(insetStart = 64.dp)
                    }
                }
            }
        }

        if (rejected.isNotEmpty()) {
            item { LocketSectionHeader("فرستنده‌های ردشده", count = rejected.size, accentColor = MaterialTheme.colorScheme.error) }
            item {
                GroupedListCard {
                    rejected.forEachIndexed { idx, s ->
                        val bank = IranianBanks.byId(s.bankId)
                        LocketListRow(
                            title = bank.nameFa,
                            subtitle = s.senderAddress,
                            leading = { LocketMonogramTile(letter = bank.shortNameFa, tint = MaterialTheme.colorScheme.onSurfaceVariant, size = 38.dp, cornerRadius = 12.dp) },
                            trailing = {
                                TextButton(onClick = { vm.approveSender(s) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Text("تأیید مجدد")
                                }
                            }
                        )
                        if (idx < rejected.lastIndex) LocketListDivider(insetStart = 64.dp)
                    }
                }
            }
        }

        if (senders.isEmpty() && reviewQueue.isEmpty() && discrepancies.isEmpty()) {
            item {
                SecurityEmptyState(
                    icon = Icons.Rounded.VerifiedUser,
                    title = "موردی برای بررسی نیست",
                    description = "فرستنده‌های بانکی شناسایی‌شده اینجا برای تأیید یا رد نمایش داده می‌شوند.",
                    accentTint = glass.depositColor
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
}
