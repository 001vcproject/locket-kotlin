package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.data.BankAccountEntity
import com.example.core.data.BankTransactionEntity
import com.example.core.data.CategoryEntity
import com.example.core.util.JalaliCalendar
import com.example.core.util.PersianFormat
import com.example.modules.accounting.AccountingRepository
import com.example.modules.accounting.IranianBanks
import com.example.ui.components.FilterMenuButton
import com.example.ui.components.rememberLocketDockBottomPadding
import com.example.ui.components.GlassSearchBar
import com.example.ui.components.GroupedListCard
import com.example.ui.components.GroupedListRowCard
import com.example.ui.components.GroupedRowPosition
import com.example.ui.components.InlineLedgerEmptyState
import com.example.ui.components.LocketBadgePill
import com.example.ui.components.LocketDialogShape
import com.example.ui.components.LocketListDivider
import com.example.ui.components.LocketListRow
import com.example.ui.components.LocketMonogramTile
import com.example.ui.components.PrivacyAmountText
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketMotion
import kotlin.math.roundToInt

/**
 * Pure helper computing portfolio share percentages for included visible accounts.
 * Returns empty map when total positive balance is zero.
 */
internal fun computeAccountShares(accounts: List<BankAccountEntity>): Map<String, Int> {
    val includedPositive = accounts.filter { !it.hidden && it.includeInTotal && it.latestBalanceRial > 0L }
    val totalPositive = includedPositive.fold(0L) { acc, a -> acc + a.latestBalanceRial }
    if (totalPositive <= 0L) return emptyMap()
    return includedPositive.associate { acc ->
        acc.id to ((acc.latestBalanceRial.toDouble() / totalPositive.toDouble()) * 100.0).roundToInt().coerceIn(1, 100)
    }
}

private data class DayTxGroup(
    val dayKey: String,
    val label: String,
    val netRial: Long,
    val transactions: List<BankTransactionEntity>
)

private fun buildDayTxGroups(transactions: List<BankTransactionEntity>): List<DayTxGroup> {
    if (transactions.isEmpty()) return emptyList()
    return transactions
        .groupBy { JalaliCalendar.fromEpochMillis(it.occurredAt).dayKey() }
        .map { (key, dayTxs) ->
            DayTxGroup(
                dayKey = key,
                label = JalaliCalendar.fromEpochMillis(dayTxs.first().occurredAt).formatLong(),
                netRial = dayTxs
                    .filter { !it.isInternalTransfer && !it.isAdjustment }
                    .sumOf { if (it.direction == "OUT") -it.amountRial else it.amountRial },
                transactions = dayTxs
            )
        }
}

/**
 * Unified "حساب‌های بانکی" section:
 * - Bank accounts appear in EXACTLY ONE place: the wallet stack.
 * - Zero duplicate ribbon, list, or mode switch.
 * - Directly beneath the deck: ALL transactions (grouped by Jalali day).
 * - Tapping a card opens [BankAccountDetailView] showing only that account and its transactions.
 */
@Composable
internal fun BankAccountsOverviewSection(
    accounts: List<BankAccountEntity>,
    transactions: List<BankTransactionEntity>,
    categories: List<CategoryEntity>,
    hideAmounts: Boolean,
    query: String,
    dirFilter: String,
    selectedAccountId: String?,
    onQueryChange: (String) -> Unit,
    onDirFilterChange: (String) -> Unit,
    onSelectAccountInDeck: (String) -> Unit,
    onOpenAccountDetail: (BankAccountEntity) -> Unit,
    onSelectTransaction: (BankTransactionEntity) -> Unit,
    onEditAccount: (BankAccountEntity) -> Unit,
    onOpenReview: (() -> Unit)? = null,
    onOpenImport: (() -> Unit)? = null
) {
    val glass = LocalLocketGlass.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val visibleAccounts = remember(accounts) {
        accounts.filter { !it.hidden }
            .sortedWith(compareByDescending<BankAccountEntity> { it.includeInTotal }.thenByDescending { it.latestBalanceRial })
    }
    val hiddenAccounts = remember(accounts) { accounts.filter { it.hidden } }
    val totalIncludedRial = remember(accounts) { AccountingRepository.totalBalanceRial(accounts) }
    val shares = remember(visibleAccounts) { computeAccountShares(visibleAccounts) }
    var showHiddenDialog by remember { mutableStateOf(false) }
    var searchExpanded by remember { mutableStateOf(query.isNotEmpty()) }
    LaunchedEffect(query) {
        if (query.isNotEmpty()) searchExpanded = true
    }

    val catMap = remember(categories) { categories.associateBy { it.id } }
    val filteredTxs = remember(transactions, query, dirFilter) {
        val q = PersianFormat.searchKey(query)
        transactions.filter { tx ->
            (dirFilter == "ALL" || tx.direction == dirFilter) &&
                (q.isEmpty() || PersianFormat.searchKey("${tx.merchantOrCounterparty} ${tx.reason} ${IranianBanks.byId(tx.bankId).nameFa}").contains(q))
        }
    }
    val dayGroups = remember(filteredTxs) {
        buildDayTxGroups(filteredTxs)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("bank_accounts_overview_list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = rememberLocketDockBottomPadding(36.dp)),
        verticalArrangement = Arrangement.spacedBy(0.dp)
    ) {
        // Total balance header + optional hidden-accounts trigger (never lists accounts twice)
        item(key = "bank_total_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "جمع موجودی حساب‌ها",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    PrivacyAmountText(
                        rial = totalIncludedRial,
                        hideAmounts = hideAmounts,
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.headlineLarge.copy(fontFeatureSettings = "pnum")
                    )
                }
                if (hiddenAccounts.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(glass.glassSurface)
                            .border(0.75.dp, glass.glassBorderSubtle, RoundedCornerShape(14.dp))
                            .clickable(role = Role.Button) { showHiddenDialog = true }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .testTag("open_hidden_accounts"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VisibilityOff,
                            contentDescription = "حساب‌های مخفی",
                            modifier = Modifier.size(15.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "${PersianFormat.formatInt(hiddenAccounts.size)} مخفی",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        // THE single place bank accounts appear: swipe-only card deck
        if (visibleAccounts.isEmpty()) {
            item(key = "accounts_empty") {
                val placeholderShape = RoundedCornerShape(26.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(placeholderShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .border(1.dp, glass.glassBorder, placeholderShape)
                        .padding(horizontal = 20.dp, vertical = 20.dp)
                        .testTag("accounts_empty_coaching"),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = 58.dp, height = 38.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = if (glass.isDark) 0.16f else 0.10f))
                                .border(0.75.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f), RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AccountBalance,
                                contentDescription = "حساب بانکی ثبت نشده است",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = "حساب بانکی ثبت نشده است",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "برای شروع، پیامک‌های ۳ ماه اخیر را وارد کنید و اولین فرستنده بانکی را تأیید نمایید.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (onOpenImport != null || onOpenReview != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (onOpenImport != null) {
                                Button(
                                    onClick = onOpenImport,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                ) {
                                    Text("ورود پیامک‌ها", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            if (onOpenReview != null) {
                                OutlinedButton(
                                    onClick = onOpenReview,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                ) {
                                    Text("بررسی فرستنده‌ها", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
            }
        } else {
            item(key = "spatial_bank_deck") {
                AccountWalletStack(
                    accounts = visibleAccounts,
                    shares = shares,
                    hideAmounts = hideAmounts,
                    onOpen = { acc ->
                        onSelectAccountInDeck(acc.id)
                        onOpenAccountDetail(acc)
                    },
                    modifier = Modifier.testTag("accounts_deck_section"),
                    travellingId = selectedAccountId
                )
                Spacer(Modifier.height(24.dp))
            }
        }

        // Directly under the deck: ALL transactions with compact financial toolbar
        item(key = "all_tx_header") {
            val dirOptions = listOf("ALL" to "همه", "IN" to "واریز", "OUT" to "برداشت")
            val activeDirLabel = dirOptions.firstOrNull { it.first == dirFilter }?.second ?: "همه"
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = "همه تراکنش‌ها",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (transactions.isNotEmpty()) {
                        LocketBadgePill(
                            text = PersianFormat.formatInt(transactions.size),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(
                        onClick = {
                            if (searchExpanded && query.isNotEmpty()) onQueryChange("")
                            searchExpanded = !searchExpanded
                        },
                        modifier = Modifier.testTag("toggle_tx_search")
                    ) {
                        androidx.compose.animation.AnimatedContent(
                            targetState = searchExpanded,
                            transitionSpec = {
                                androidx.compose.animation.ContentTransform(
                                    targetContentEnter = androidx.compose.animation.fadeIn(LocketMotion.smoothTween(150, animationsEnabled)) +
                                        androidx.compose.animation.scaleIn(initialScale = 0.8f, animationSpec = LocketMotion.snappySpring(animationsEnabled)),
                                    initialContentExit = androidx.compose.animation.fadeOut(LocketMotion.exitTween(100, animationsEnabled)) +
                                        androidx.compose.animation.scaleOut(targetScale = 0.8f, animationSpec = LocketMotion.exitTween(100, animationsEnabled))
                                )
                            },
                            label = "tx_search_icon"
                        ) { expanded ->
                            Icon(
                                imageVector = if (expanded) Icons.Rounded.Close else Icons.Rounded.Search,
                                contentDescription = if (expanded) "بستن جستجو" else "جستجو در تراکنش‌ها",
                                tint = if (expanded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    FilterMenuButton(
                        label = activeDirLabel,
                        options = dirOptions,
                        selectedId = dirFilter,
                        onSelect = onDirFilterChange,
                        isActiveFilter = dirFilter != "ALL",
                        leadingIcon = Icons.Rounded.FilterList,
                        testTag = "tx_direction_filter"
                    )
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = searchExpanded,
                enter = androidx.compose.animation.expandVertically(LocketMotion.fluidSpring(animationsEnabled)) +
                    androidx.compose.animation.fadeIn(LocketMotion.smoothTween(180, animationsEnabled)),
                exit = androidx.compose.animation.shrinkVertically(LocketMotion.exitTween(150, animationsEnabled)) +
                    androidx.compose.animation.fadeOut(LocketMotion.exitTween(110, animationsEnabled))
            ) {
                Column {
                    Spacer(Modifier.height(8.dp))
                    GlassSearchBar(
                        query = query,
                        onQueryChange = onQueryChange,
                        placeholder = "جستجو در پذیرنده، علت یا بانک..."
                    )
                }
            }
        }

        if (filteredTxs.isEmpty()) {
            item(key = "tx_empty") {
                Spacer(Modifier.height(10.dp))
                InlineLedgerEmptyState(
                    icon = Icons.AutoMirrored.Rounded.ReceiptLong,
                    title = if (query.isNotBlank() || dirFilter != "ALL") "تراکنشی با این فیلتر یافت نشد" else "تراکنشی ثبت نشده است",
                    description = if (query.isNotBlank() || dirFilter != "ALL") {
                        "فیلتر جهت یا عبارت جستجو را تغییر دهید."
                    } else {
                        "حسابداری فقط از روی پیامک‌های بانکی تأییدشده کار می‌کند و هیچ تراکنش دستی ندارد."
                    },
                    actionLabel = if (query.isNotBlank() || dirFilter != "ALL") "پاک کردن فیلتر" else null,
                    onAction = if (query.isNotBlank() || dirFilter != "ALL") {
                        {
                            onQueryChange("")
                            onDirFilterChange("ALL")
                            searchExpanded = false
                        }
                    } else null
                )
            }
        } else {
            dayGroups.forEach { group ->
                item(key = "day_header_${group.dayKey}") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp, end = 4.dp, top = 16.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = group.label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        PrivacyAmountText(
                            rial = group.netRial,
                            hideAmounts = hideAmounts,
                            showSign = true,
                            animateChanges = false,
                            color = if (group.netRial >= 0L) glass.depositColor else glass.withdrawColor,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }
                itemsIndexed(group.transactions, key = { _, tx -> tx.id }) { idx, tx ->
                    TransactionGroupedRow(
                        tx = tx,
                        catName = catMap[tx.categoryId]?.nameFa,
                        hideAmounts = hideAmounts,
                        position = GroupedRowPosition.forIndex(idx, group.transactions.size),
                        onClick = { onSelectTransaction(tx) },
                        modifier = Modifier.animateItem(
                            fadeInSpec = LocketMotion.smoothTween(190, animationsEnabled),
                            placementSpec = LocketMotion.listPlacementSpring(animationsEnabled),
                            fadeOutSpec = LocketMotion.exitTween(120, animationsEnabled)
                        )
                    )
                }
            }
        }
    }

    if (showHiddenDialog) {
        AlertDialog(
            onDismissRequest = { showHiddenDialog = false },
            shape = LocketDialogShape,
            title = { Text("حساب‌های مخفی", fontWeight = FontWeight.Bold) },
            text = {
                GroupedListCard {
                    hiddenAccounts.forEachIndexed { idx, acc ->
                        val bank = IranianBanks.byId(acc.bankId)
                        LocketListRow(
                            title = accountTitle(acc),
                            subtitle = PersianFormat.formatCardTail(acc.maskedTail, hideAmounts),
                            leading = { LocketMonogramTile(letter = bank.shortNameFa, tint = bank.color) },
                            trailing = {
                                TextButton(
                                    onClick = {
                                        showHiddenDialog = false
                                        onEditAccount(acc)
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("ویرایش")
                                }
                            }
                        )
                        if (idx < hiddenAccounts.lastIndex) LocketListDivider(insetStart = 64.dp)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showHiddenDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("بستن") }
            }
        )
    }
}

/**
 * Dedicated view for a single tapped bank card:
 * shows ONLY that account's info (with edit button) and ONLY its transactions.
 */
@Composable
internal fun BankAccountDetailView(
    account: BankAccountEntity,
    allAccounts: List<BankAccountEntity>,
    transactions: List<BankTransactionEntity>,
    categories: List<CategoryEntity>,
    hideAmounts: Boolean,
    onBack: () -> Unit,
    onEdit: (BankAccountEntity) -> Unit,
    onSelectTransaction: (BankTransactionEntity) -> Unit,
    onCopy: (label: String, value: String) -> Unit = { _, _ -> }
) {
    var flipped by remember(account.id) { mutableStateOf(false) }
    // Back first turns the card face up again.
    val goBack = { if (flipped) flipped = false else onBack() }
    BackHandler(onBack = goBack)

    val glass = LocalLocketGlass.current
    val shares = remember(allAccounts) { computeAccountShares(allAccounts) }
    val accountTxs = remember(transactions, account.id) {
        transactions.filter { it.bankAccountId == account.id && !it.deleted }
    }
    val catMap = remember(categories) { categories.associateBy { it.id } }
    val inTotal = remember(accountTxs) {
        accountTxs.filter { it.direction == "IN" && !it.isInternalTransfer && !it.isAdjustment }.sumOf { it.amountRial }
    }
    val outTotal = remember(accountTxs) {
        accountTxs.filter { it.direction == "OUT" && !it.isInternalTransfer && !it.isAdjustment }.sumOf { it.amountRial }
    }
    var dirFilter by remember(account.id) { mutableStateOf("ALL") }
    val filteredTxs = remember(accountTxs, dirFilter) {
        accountTxs.filter { dirFilter == "ALL" || it.direction == dirFilter }
    }
    val dayGroups = remember(filteredTxs) {
        buildDayTxGroups(filteredTxs)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("bank_account_detail_view"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = rememberLocketDockBottomPadding(36.dp)),
        verticalArrangement = Arrangement.spacedBy(0.dp)
    ) {
        item(key = "detail_top_bar") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconButton(onClick = goBack, modifier = Modifier.testTag("account_detail_back")) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack, // RTL: points right, back toward start
                        contentDescription = "بازگشت به کارت‌ها"
                    )
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { onEdit(account) }, modifier = Modifier.testTag("account_detail_edit")) {
                    Icon(Icons.Rounded.Edit, contentDescription = "ویرایش ${accountTitle(account)}")
                }
            }
        }

        item(key = "detail_card") {
            BankCard(
                account = account,
                sharePercent = shares[account.id],
                hideAmounts = hideAmounts,
                flipped = flipped,
                onClick = { flipped = !flipped },
                onCopy = onCopy,
                onAddDetails = { onEdit(account) },
                modifier = Modifier.testTag("account_detail_card")
            )
            Spacer(Modifier.height(12.dp))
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
                    Text("جمع واریزها", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    PrivacyAmountText(
                        rial = inTotal,
                        hideAmounts = hideAmounts,
                        color = glass.depositColor,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                }
                Box(
                    modifier = Modifier
                        .padding(horizontal = 12.dp)
                        .width(1.dp)
                        .heightIn(min = 34.dp)
                        .background(glass.glassBorderSubtle)
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("جمع برداشت‌ها", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    PrivacyAmountText(
                        rial = outTotal,
                        hideAmounts = hideAmounts,
                        color = glass.withdrawColor,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            val dirOptions = listOf("ALL" to "همه", "IN" to "واریز", "OUT" to "برداشت")
            val activeDirLabel = dirOptions.firstOrNull { it.first == dirFilter }?.second ?: "همه"
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "تراکنش‌های این حساب",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    LocketBadgePill(
                        text = PersianFormat.formatInt(accountTxs.size),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                FilterMenuButton(
                    label = activeDirLabel,
                    options = dirOptions,
                    selectedId = dirFilter,
                    onSelect = { dirFilter = it },
                    isActiveFilter = dirFilter != "ALL",
                    leadingIcon = Icons.Rounded.FilterList
                )
            }
        }

        if (filteredTxs.isEmpty()) {
            item(key = "detail_tx_empty") {
                Spacer(Modifier.height(10.dp))
                InlineLedgerEmptyState(
                    icon = Icons.AutoMirrored.Rounded.ReceiptLong,
                    title = "تراکنشی برای این حساب یافت نشد",
                    description = "پیامک‌های بانکی مرتبط با این کارت پس از تأیید اینجا نمایش داده می‌شوند."
                )
            }
        } else {
            dayGroups.forEach { group ->
                item(key = "detail_day_${group.dayKey}") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp, end = 4.dp, top = 16.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = group.label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        PrivacyAmountText(
                            rial = group.netRial,
                            hideAmounts = hideAmounts,
                            showSign = true,
                            animateChanges = false,
                            color = if (group.netRial >= 0L) glass.depositColor else glass.withdrawColor,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }
                itemsIndexed(group.transactions, key = { _, tx -> tx.id }) { idx, tx ->
                    TransactionGroupedRow(
                        tx = tx,
                        catName = catMap[tx.categoryId]?.nameFa,
                        hideAmounts = hideAmounts,
                        position = GroupedRowPosition.forIndex(idx, group.transactions.size),
                        onClick = { onSelectTransaction(tx) },
                        modifier = Modifier.animateItem()
                    )
                }
            }
        }
    }
}

@Composable
private fun TransactionGroupedRow(
    tx: BankTransactionEntity,
    catName: String?,
    hideAmounts: Boolean,
    position: GroupedRowPosition,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val glass = LocalLocketGlass.current
    val bank = IranianBanks.byId(tx.bankId)
    val sub = buildString {
        append(catName ?: if (tx.isInternalTransfer) "انتقال داخلی" else "بدون دسته‌بندی")
        if (tx.reason.isNotBlank()) append(" • ${tx.reason}")
        if (tx.linkedDebtId != null) append(" • متصل به دفترچه")
    }
    GroupedListRowCard(position = position, modifier = modifier) {
        LocketListRow(
            title = tx.merchantOrCounterparty.ifBlank { bank.nameFa },
            subtitle = "$sub • ${JalaliCalendar.formatTime(tx.occurredAt)}",
            badgeText = when {
                tx.isInternalTransfer -> "داخلی"
                tx.isAdjustment -> "تعدیل"
                else -> null
            },
            badgeTint = MaterialTheme.colorScheme.onSurfaceVariant,
            leading = { LocketMonogramTile(letter = bank.shortNameFa, tint = bank.color) },
            trailing = {
                PrivacyAmountText(
                    rial = if (tx.direction == "OUT") -tx.amountRial else tx.amountRial,
                    hideAmounts = hideAmounts,
                    showSign = true,
                    animateChanges = false,
                    color = when {
                        tx.isInternalTransfer || tx.isAdjustment -> MaterialTheme.colorScheme.onSurfaceVariant
                        tx.direction == "IN" -> glass.depositColor
                        else -> glass.withdrawColor
                    },
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                )
            },
            onClick = onClick
        )
    }
}
