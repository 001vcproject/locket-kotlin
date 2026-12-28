package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.CreditCard
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.data.BankAccountEntity
import com.example.core.util.JalaliCalendar
import com.example.core.util.Money
import com.example.core.util.PersianFormat
import com.example.modules.accounting.AccountingRepository
import com.example.modules.accounting.IranianBanks
import com.example.ui.components.GlassCard
import com.example.ui.components.LocketBadgePill
import com.example.ui.components.LocketMonogramTile
import com.example.ui.components.LocketSectionHeader
import com.example.ui.components.LtrText
import com.example.ui.components.PrivacyAmountText
import com.example.ui.components.SectionStatusView
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketMotion
import com.example.ui.theme.VazirmatnFamily
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue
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

/**
 * Flagship signature presentation for bank accounts in Persian RTL:
 *  - Portfolio Spectrum Bar (total balance + interactive proportional bank allocation)
 *  - Spatial Swipeable Titanium-Glass Card Deck (HorizontalPager with depth/tilt/guilloché art)
 *  - Interactive Wallet Ribbon Stack (instant glance of every account + 1-tap jump to Deck)
 *  - Optional Compact Ledger View toggle persisted across rotations
 *  - Collapsible Hidden Accounts drawer
 */
@Composable
internal fun AccountsTab(
    accounts: List<BankAccountEntity>,
    hideAmounts: Boolean,
    viewMode: String = "DECK",
    selectedAccountId: String? = null,
    onViewModeChange: (String) -> Unit = {},
    onSelectAccount: (String) -> Unit = {},
    onEdit: (BankAccountEntity) -> Unit
) {
    val glass = LocalLocketGlass.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val scope = rememberCoroutineScope()

    val visibleAccounts = remember(accounts) {
        accounts.filter { !it.hidden }
            .sortedWith(compareByDescending<BankAccountEntity> { it.includeInTotal }.thenByDescending { it.latestBalanceRial })
    }
    val hiddenAccounts = remember(accounts) { accounts.filter { it.hidden } }
    val totalIncludedRial = remember(accounts) { AccountingRepository.totalBalanceRial(accounts) }
    val shares = remember(visibleAccounts) { computeAccountShares(visibleAccounts) }
    val includedCount = remember(visibleAccounts) { visibleAccounts.count { it.includeInTotal } }
    var hiddenExpanded by remember { mutableStateOf(false) }

    val initialPage = remember(visibleAccounts, selectedAccountId) {
        val idx = if (selectedAccountId != null) visibleAccounts.indexOfFirst { it.id == selectedAccountId } else -1
        if (idx >= 0) idx else 0
    }
    val pagerState = rememberPagerState(
        initialPage = initialPage.coerceIn(0, (visibleAccounts.size - 1).coerceAtLeast(0)),
        pageCount = { visibleAccounts.size.coerceAtLeast(1) }
    )

    // Keep ViewModel selection synced with swiped page
    LaunchedEffect(pagerState.currentPage, visibleAccounts) {
        visibleAccounts.getOrNull(pagerState.currentPage)?.let { active ->
            if (active.id != selectedAccountId) onSelectAccount(active.id)
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("accounts_tab_list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 124.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (accounts.isEmpty()) {
            item(key = "accounts_empty") {
                GlassCard(elevated = true) {
                    EmptyDeckSilhouette(modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                    SectionStatusView(
                        icon = Icons.Rounded.AccountBalance,
                        title = "حساب بانکی ثبت نشده است",
                        description = "پس از تأیید فرستنده بانکی، حساب‌ها به‌صورت خودکار با آخرین مانده اعلامی بانک ساخته می‌شوند."
                    )
                }
            }
        } else {
            // 1. Portfolio Spectrum Card (Total + interactive bank allocation strip)
            item(key = "portfolio_spectrum") {
                PortfolioSpectrumCard(
                    totalRial = totalIncludedRial,
                    visibleAccounts = visibleAccounts,
                    includedCount = includedCount,
                    hiddenCount = hiddenAccounts.size,
                    hideAmounts = hideAmounts,
                    activeAccountId = visibleAccounts.getOrNull(pagerState.currentPage)?.id,
                    onJumpToAccount = { accId ->
                        val targetIdx = visibleAccounts.indexOfFirst { it.id == accId }
                        if (targetIdx >= 0) {
                            onSelectAccount(accId)
                            if (viewMode == "DECK") {
                                scope.launch {
                                    if (animationsEnabled) {
                                        pagerState.animateScrollToPage(targetIdx, animationSpec = LocketMotion.deckSpring(true))
                                    } else {
                                        pagerState.scrollToPage(targetIdx)
                                    }
                                }
                            }
                        }
                    }
                )
            }

            // 2. Section header + sleek Deck / List mode switch
            if (visibleAccounts.isNotEmpty()) {
                item(key = "deck_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(4.dp)
                                    .height(16.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary)
                            )
                            Text(
                                text = if (viewMode == "DECK") "دسته‌کارت بانکی" else "فهرست سریع حساب‌ها",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            LocketBadgePill(
                                text = PersianFormat.formatInt(visibleAccounts.size),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        DeckViewModeToggle(
                            mode = viewMode,
                            onModeChange = onViewModeChange
                        )
                    }
                }
            }

            // 3. Signature Presentation: Spatial Card Deck OR Compact Ledger
            if (visibleAccounts.isNotEmpty()) {
                if (viewMode == "DECK") {
                    item(key = "spatial_bank_deck") {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (visibleAccounts.size == 1) {
                                val only = visibleAccounts.first()
                                SpatialBankCard(
                                    account = only,
                                    sharePercent = shares[only.id],
                                    hideAmounts = hideAmounts,
                                    isFocused = true,
                                    onEdit = { onEdit(only) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("bank_deck_card_${only.id}")
                                )
                            } else {
                                HorizontalPager(
                                    state = pagerState,
                                    contentPadding = PaddingValues(horizontal = 10.dp),
                                    pageSpacing = 12.dp,
                                    beyondViewportPageCount = 1,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("accounts_deck_pager")
                                ) { pageIdx ->
                                    val acc = visibleAccounts[pageIdx]
                                    val isFocused = pageIdx == pagerState.currentPage
                                    SpatialBankCard(
                                        account = acc,
                                        sharePercent = shares[acc.id],
                                        hideAmounts = hideAmounts,
                                        isFocused = isFocused,
                                        onEdit = { onEdit(acc) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .graphicsLayer {
                                                if (!animationsEnabled) return@graphicsLayer
                                                val pageOffset = ((pagerState.currentPage - pageIdx) +
                                                    pagerState.currentPageOffsetFraction).coerceIn(-1.5f, 1.5f)
                                                val absOff = pageOffset.absoluteValue.coerceIn(0f, 1f)
                                                val s = 1f - (0.075f * absOff)
                                                scaleX = s
                                                scaleY = s
                                                alpha = 1f - (0.28f * absOff)
                                                rotationY = (-pageOffset * 8f).coerceIn(-10f, 10f)
                                                cameraDistance = 14f * density
                                            }
                                            .testTag("bank_deck_card_${acc.id}")
                                    )
                                }

                                // Elongated iOS-style capsule page indicator
                                DeckCapsuleIndicator(
                                    count = visibleAccounts.size,
                                    currentIndex = pagerState.currentPage,
                                    colors = visibleAccounts.map { IranianBanks.byId(it.bankId).color },
                                    onSelect = { targetIdx ->
                                        scope.launch {
                                            if (animationsEnabled) {
                                                pagerState.animateScrollToPage(targetIdx, animationSpec = LocketMotion.deckSpring(true))
                                            } else {
                                                pagerState.scrollToPage(targetIdx)
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }

                    // 4. Interactive Wallet Ribbon Stack (instant scannability of ALL visible accounts)
                    if (visibleAccounts.size > 1) {
                        item(key = "wallet_ribbon_header") {
                            LocketSectionHeader(
                                title = "دسترسی سریع کارت‌ها",
                                count = visibleAccounts.size,
                                accentColor = glass.accentText
                            )
                        }
                        item(key = "wallet_ribbon_stack") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("wallet_ribbon_stack"),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                visibleAccounts.forEachIndexed { idx, acc ->
                                    val isFocused = idx == pagerState.currentPage
                                    WalletAccountRibbon(
                                        account = acc,
                                        sharePercent = shares[acc.id],
                                        hideAmounts = hideAmounts,
                                        isSelected = isFocused,
                                        onClick = {
                                            if (isFocused) {
                                                onEdit(acc)
                                            } else {
                                                onSelectAccount(acc.id)
                                                scope.launch {
                                                    if (animationsEnabled) {
                                                        pagerState.animateScrollToPage(idx, animationSpec = LocketMotion.deckSpring(true))
                                                    } else {
                                                        pagerState.scrollToPage(idx)
                                                    }
                                                }
                                            }
                                        },
                                        onEdit = { onEdit(acc) }
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // Compact Ledger mode
                    itemsIndexed(visibleAccounts, key = { _, acc -> "ledger_${acc.id}" }) { _, acc ->
                        WalletAccountRibbon(
                            account = acc,
                            sharePercent = shares[acc.id],
                            hideAmounts = hideAmounts,
                            isSelected = acc.id == selectedAccountId,
                            onClick = { onEdit(acc) },
                            onEdit = { onEdit(acc) },
                            modifier = Modifier.animateItem()
                        )
                    }
                }
            }

            // 5. Collapsible Hidden Accounts drawer
            if (hiddenAccounts.isNotEmpty()) {
                item(key = "hidden_accounts_drawer") {
                    GlassCard(
                        padding = 0.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 54.dp)
                                .clickable { hiddenExpanded = !hiddenExpanded }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                Icons.Rounded.VisibilityOff,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(19.dp)
                            )
                            Text(
                                text = "حساب‌های مخفی",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            LocketBadgePill(
                                text = PersianFormat.formatInt(hiddenAccounts.size),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Icon(
                                imageVector = if (hiddenExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = if (hiddenExpanded) "بستن حساب‌های مخفی" else "نمایش حساب‌های مخفی",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        AnimatedVisibility(
                            visible = hiddenExpanded,
                            enter = expandVertically(LocketMotion.fluidSpring(animationsEnabled)) + fadeIn(LocketMotion.smoothTween(180, animationsEnabled)),
                            exit = shrinkVertically(LocketMotion.fluidSpring(animationsEnabled)) + fadeOut(LocketMotion.exitTween(120, animationsEnabled))
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                hiddenAccounts.forEach { acc ->
                                    WalletAccountRibbon(
                                        account = acc,
                                        sharePercent = null,
                                        hideAmounts = hideAmounts,
                                        isSelected = false,
                                        onClick = { onEdit(acc) },
                                        onEdit = { onEdit(acc) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PortfolioSpectrumCard(
    totalRial: Long,
    visibleAccounts: List<BankAccountEntity>,
    includedCount: Int,
    hiddenCount: Int,
    hideAmounts: Boolean,
    activeAccountId: String?,
    onJumpToAccount: (String) -> Unit
) {
    val glass = LocalLocketGlass.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val includedPositive = remember(visibleAccounts) {
        visibleAccounts.filter { it.includeInTotal && it.latestBalanceRial > 0L }
    }
    val totalPositive = remember(includedPositive) {
        includedPositive.fold(0L) { acc, a -> acc + a.latestBalanceRial }
    }

    GlassCard(
        elevated = true,
        accentTint = MaterialTheme.colorScheme.primary,
        padding = 18.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("accounts_portfolio_card")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "جمع موجودی فعال",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Medium
            )
            val summaryText = buildString {
                append("${PersianFormat.formatInt(includedCount)} حساب در کل")
                if (hiddenCount > 0) append(" • ${PersianFormat.formatInt(hiddenCount)} مخفی")
            }
            LocketBadgePill(
                text = summaryText,
                tint = MaterialTheme.colorScheme.primary
            )
        }
        Spacer(Modifier.height(6.dp))
        PrivacyAmountText(
            rial = totalRial,
            hideAmounts = hideAmounts,
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.displaySmall.copy(
                fontSize = 27.sp,
                fontWeight = FontWeight.Bold
            )
        )
        Spacer(Modifier.height(14.dp))

        // Interactive bank-share proportional spectrum bar (hidden ratios when privacy toggle is active!)
        if (hideAmounts || totalPositive <= 0L) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = if (glass.isDark) 0.12f else 0.08f))
            )
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(12.dp)
                    .clip(CircleShape),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                includedPositive.forEach { acc ->
                    val bank = IranianBanks.byId(acc.bankId)
                    val targetWeight = (acc.latestBalanceRial.toFloat() / totalPositive.toFloat()).coerceAtLeast(0.04f)
                    val animatedWeight by animateFloatAsState(
                        targetValue = targetWeight,
                        animationSpec = LocketMotion.fluidSpring(animationsEnabled),
                        label = "spectrum_seg_${acc.id}"
                    )
                    val isCurrent = acc.id == activeAccountId
                    Box(
                        modifier = Modifier
                            .weight(animatedWeight)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .background(if (isCurrent) bank.color else bank.color.copy(alpha = 0.68f))
                            .border(
                                width = if (isCurrent) 1.5.dp else 0.dp,
                                color = if (isCurrent) Color.White.copy(alpha = 0.85f) else Color.Transparent,
                                shape = CircleShape
                            )
                            .semantics {
                                contentDescription = "رفتن به ${acc.displayName}"
                            }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { onJumpToAccount(acc.id) }
                            )
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                includedPositive.take(3).forEach { acc ->
                    val bank = IranianBanks.byId(acc.bankId)
                    val pct = ((acc.latestBalanceRial.toDouble() / totalPositive.toDouble()) * 100.0).roundToInt()
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onJumpToAccount(acc.id) }
                        )
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(bank.color)
                        )
                        Text(
                            text = "${bank.shortNameFa} ${PersianFormat.formatInt(pct)}٪",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (acc.id == activeAccountId) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = if (acc.id == activeAccountId) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1
                        )
                    }
                }
                if (includedPositive.size > 3) {
                    Text(
                        text = "+${PersianFormat.formatInt(includedPositive.size - 3)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun DeckViewModeToggle(
    mode: String,
    onModeChange: (String) -> Unit
) {
    val glass = LocalLocketGlass.current
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (glass.isDark) Color(0x18FFFFFF) else Color(0xFFE5ECF7))
            .border(1.dp, glass.glassBorderSubtle, RoundedCornerShape(14.dp))
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        listOf(
            "DECK" to (Icons.Rounded.Style to "نمای دسته‌کارت"),
            "LIST" to (Icons.Rounded.FormatListBulleted to "نمای فهرست")
        ).forEach { (id, pair) ->
            val selected = mode == id
            Box(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .widthIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .semantics {
                        this.selected = selected
                        contentDescription = pair.second
                    }
                    .clickable(onClick = { onModeChange(id) })
                    .testTag("accounts_mode_$id"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = pair.first,
                    contentDescription = pair.second,
                    tint = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

/**
 * Tactile obsidian-metallic physical glass bank card for the Hero Deck.
 * Always keeps crisp contrast on white text using deep tinted gradients derived from the bank brand hue.
 */
@Composable
private fun SpatialBankCard(
    account: BankAccountEntity,
    sharePercent: Int?,
    hideAmounts: Boolean,
    isFocused: Boolean,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bank = IranianBanks.byId(account.bankId)
    val cardShape = RoundedCornerShape(28.dp)

    // Deep luxury metallic tones derived from the bank brand color so text contrast stays >= 7:1.
    val deepStart = remember(bank.color) { lerp(bank.color, Color(0xFF0A1020), 0.44f) }
    val deepMid = remember(bank.color) { lerp(bank.color, Color(0xFF060A14), 0.68f) }
    val deepEnd = remember(bank.color) { lerp(bank.color, Color(0xFF0D1426), 0.80f) }
    val glowAccent = remember(bank.color) { lerp(bank.color, Color.White, 0.28f) }

    val statusText = when {
        account.hidden -> "مخفی"
        account.includeInTotal -> "در کل"
        else -> "جدا از کل"
    }
    val updatedLabel = remember(account.latestBalanceAt) {
        if (account.latestBalanceAt > 0L) JalaliCalendar.relativeDayLabel(account.latestBalanceAt) else "جدید"
    }

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val animationsEnabled = LocalAnimationsEnabled.current
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.982f else 1f,
        animationSpec = LocketMotion.pressSpring(animationsEnabled),
        label = "deck_card_press"
    )

    Box(
        modifier = modifier
            .heightIn(min = 212.dp)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(cardShape)
            .drawWithCache {
                val baseBrush = Brush.linearGradient(
                    colors = listOf(deepStart, deepMid, deepEnd),
                    start = Offset(0f, 0f),
                    end = Offset(size.width, size.height)
                )
                val sheenBrush = Brush.radialGradient(
                    colors = listOf(glowAccent.copy(alpha = 0.34f), Color.Transparent),
                    center = Offset(size.width * 0.16f, size.height * 0.12f),
                    radius = size.maxDimension * 0.72f
                )
                val diagonalSheen = Brush.linearGradient(
                    colors = listOf(
                        Color.Transparent,
                        Color.White.copy(alpha = 0.08f),
                        Color.Transparent
                    ),
                    start = Offset(size.width * 0.25f, 0f),
                    end = Offset(size.width * 0.78f, size.height)
                )
                val rimBrush = Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = if (isFocused) 0.48f else 0.26f),
                        glowAccent.copy(alpha = if (isFocused) 0.28f else 0.10f),
                        Color.White.copy(alpha = 0.08f)
                    )
                )
                val chipBrush = Brush.linearGradient(
                    colors = listOf(Color(0xFFF3DFA2), Color(0xFFC8A95B), Color(0xFFE7CE85)),
                    start = Offset.Zero,
                    end = Offset(34.dp.toPx(), 24.dp.toPx())
                )
                val strokeThin = Stroke(width = 1.dp.toPx())
                onDrawBehind {
                    drawRect(baseBrush)
                    drawRect(sheenBrush)
                    drawRect(diagonalSheen)
                    // Fine guilloché banknote-inspired concentric arcs
                    val arcCenter = Offset(size.width * 0.08f, size.height * 0.92f)
                    for (i in 1..4) {
                        drawCircle(
                            color = Color.White.copy(alpha = 0.055f - (i * 0.009f)),
                            radius = size.maxDimension * (0.18f + i * 0.095f),
                            center = arcCenter,
                            style = strokeThin
                        )
                    }
                    // Subtle brushed-gold EMV chip silhouette on physical left (trailing side in RTL)
                    val chipW = 34.dp.toPx()
                    val chipH = 24.dp.toPx()
                    val chipX = 22.dp.toPx()
                    val chipY = 68.dp.toPx()
                    drawRoundRect(
                        brush = chipBrush,
                        topLeft = Offset(chipX, chipY),
                        size = Size(chipW, chipH),
                        cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                        alpha = 0.82f
                    )
                    drawRoundRect(
                        color = Color(0x554E3B10),
                        topLeft = Offset(chipX + 9.dp.toPx(), chipY + 5.dp.toPx()),
                        size = Size(chipW - 18.dp.toPx(), chipH - 10.dp.toPx()),
                        cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                        style = Stroke(width = 1.dp.toPx())
                    )
                    // Specular outer rim
                    drawRoundRect(
                        brush = rimBrush,
                        cornerRadius = CornerRadius(28.dp.toPx(), 28.dp.toPx()),
                        style = Stroke(width = 1.2.dp.toPx())
                    )
                }
            }
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = Color.White.copy(alpha = 0.18f)),
                onClick = onEdit
            )
            .padding(20.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // Top Row: Bank emblem + display name + status badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.14f))
                        .border(1.dp, Color.White.copy(alpha = 0.30f), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = bank.shortNameFa.take(1).ifBlank { "ب" },
                        color = Color.White,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = account.displayName,
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = bank.nameFa,
                        color = Color.White.copy(alpha = 0.78f),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.16f))
                        .border(0.75.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = statusText,
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }

            // Middle: Commanding Balance + optional portfolio share
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "آخرین مانده اعلامی",
                        color = Color.White.copy(alpha = 0.72f),
                        style = MaterialTheme.typography.labelSmall
                    )
                    if (!hideAmounts && sharePercent != null) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(glowAccent.copy(alpha = 0.24f))
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "${PersianFormat.formatInt(sharePercent)}٪ از کل",
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
                PrivacyAmountText(
                    rial = account.latestBalanceRial,
                    hideAmounts = hideAmounts,
                    color = Color.White,
                    style = MaterialTheme.typography.displaySmall.copy(
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
            }

            // Bottom Row: Strictly-LTR masked tail + relative timestamp + edit button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    LtrText(
                        text = PersianFormat.formatMaskedCardTail(account.maskedTail),
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontFamily = VazirmatnFamily,
                            fontFeatureSettings = "tnum",
                            letterSpacing = 1.2.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = Color.White.copy(alpha = 0.92f)
                    )
                    Text(
                        text = "• $updatedLabel",
                        color = Color.White.copy(alpha = 0.68f),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                Row(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.14f))
                        .border(0.75.dp, Color.White.copy(alpha = 0.24f), RoundedCornerShape(14.dp))
                        .clickable(onClick = onEdit)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = "ویرایش ${account.displayName}",
                        tint = Color.White,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "ویرایش",
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun DeckCapsuleIndicator(
    count: Int,
    currentIndex: Int,
    colors: List<Color>,
    onSelect: (Int) -> Unit
) {
    val animationsEnabled = LocalAnimationsEnabled.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (i in 0 until count) {
            val active = i == currentIndex
            val width by animateDpAsState(
                targetValue = if (active) 26.dp else 7.dp,
                animationSpec = LocketMotion.pillSlideSpring(animationsEnabled),
                label = "deck_dot_w_$i"
            )
            val tint by animateColorAsState(
                targetValue = if (active) colors.getOrElse(i) { MaterialTheme.colorScheme.primary }
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.34f),
                animationSpec = LocketMotion.snappySpring(animationsEnabled),
                label = "deck_dot_c_$i"
            )
            Box(
                modifier = Modifier
                    .heightIn(min = 32.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { onSelect(i) }
                    )
                    .semantics {
                        selected = active
                        contentDescription = "کارت ${PersianFormat.formatInt(i + 1)}"
                    }
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .width(width)
                        .height(7.dp)
                        .clip(CircleShape)
                        .background(tint)
                )
            }
        }
    }
}

/**
 * Compact metallic-spined account ribbon used in the Wallet Fan stack and Ledger view.
 * Gives instant readability of bank, display name, masked tail, status, and balance.
 */
@Composable
private fun WalletAccountRibbon(
    account: BankAccountEntity,
    sharePercent: Int?,
    hideAmounts: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val glass = LocalLocketGlass.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val bank = IranianBanks.byId(account.bankId)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scaleState = animateFloatAsState(
        targetValue = if (pressed) 0.98f else 1f,
        animationSpec = LocketMotion.pressSpring(animationsEnabled),
        label = "ribbon_press"
    )
    val shape = RoundedCornerShape(20.dp)
    val bgColor = when {
        isSelected -> bank.color.copy(alpha = if (glass.isDark) 0.18f else 0.10f)
        else -> glass.glassSurface
    }
    val borderColor = when {
        isSelected -> bank.color.copy(alpha = if (glass.isDark) 0.62f else 0.45f)
        else -> glass.glassBorder
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .graphicsLayer {
                val s = scaleState.value
                scaleX = s
                scaleY = s
            }
            .clip(shape)
            .background(bgColor)
            .border(width = if (isSelected) 1.4.dp else 1.dp, color = borderColor, shape = shape)
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = bank.color.copy(alpha = 0.22f)),
                onClick = onClick
            )
            .testTag("wallet_ribbon_${account.id}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Bank-colored metallic spine accent on the RTL start (right) edge
        Box(
            modifier = Modifier
                .width(5.dp)
                .height(44.dp)
                .padding(vertical = 2.dp)
                .clip(RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp, topEnd = 4.dp, bottomEnd = 4.dp))
                .background(if (account.hidden) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f) else bank.color)
        )
        Spacer(Modifier.width(10.dp))
        LocketMonogramTile(
            letter = bank.shortNameFa,
            tint = if (account.hidden) MaterialTheme.colorScheme.onSurfaceVariant else bank.color,
            size = 42.dp,
            cornerRadius = 13.dp
        )
        Spacer(Modifier.width(11.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = account.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (!account.includeInTotal && !account.hidden) {
                    LocketBadgePill("جدا", MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = bank.shortNameFa,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
                Text(
                    text = "•",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                )
                LtrText(
                    text = PersianFormat.formatMaskedCardTail(account.maskedTail),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = VazirmatnFamily,
                        fontFeatureSettings = "tnum",
                        letterSpacing = 0.5.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.padding(start = 6.dp)
        ) {
            PrivacyAmountText(
                rial = account.latestBalanceRial,
                hideAmounts = hideAmounts,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
            )
            if (!hideAmounts && sharePercent != null) {
                Text(
                    text = "${PersianFormat.formatInt(sharePercent)}٪ از کل",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isSelected) bank.color else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        IconButton(onClick = onEdit) {
            Icon(
                imageVector = Icons.Rounded.Edit,
                contentDescription = "ویرایش ${account.displayName}",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

/** Artistic layered empty-card silhouette illustration for zero-account state. */
@Composable
private fun EmptyDeckSilhouette(modifier: Modifier = Modifier) {
    val primary = MaterialTheme.colorScheme.primary
    val glass = LocalLocketGlass.current
    Box(
        modifier = modifier.height(104.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.width(210.dp).height(96.dp)) {
            val w = size.width * 0.78f
            val h = size.height * 0.74f
            // Back tilted card
            drawRoundRect(
                color = primary.copy(alpha = if (glass.isDark) 0.14f else 0.08f),
                topLeft = Offset(size.width * 0.18f, 4.dp.toPx()),
                size = Size(w, h),
                cornerRadius = CornerRadius(18.dp.toPx(), 18.dp.toPx())
            )
            // Front frosted card silhouette
            drawRoundRect(
                brush = Brush.linearGradient(
                    listOf(
                        primary.copy(alpha = if (glass.isDark) 0.28f else 0.16f),
                        primary.copy(alpha = if (glass.isDark) 0.10f else 0.05f)
                    )
                ),
                topLeft = Offset(size.width * 0.06f, 16.dp.toPx()),
                size = Size(w, h),
                cornerRadius = CornerRadius(18.dp.toPx(), 18.dp.toPx())
            )
            drawRoundRect(
                color = primary.copy(alpha = 0.36f),
                topLeft = Offset(size.width * 0.06f, 16.dp.toPx()),
                size = Size(w, h),
                cornerRadius = CornerRadius(18.dp.toPx(), 18.dp.toPx()),
                style = Stroke(width = 1.2.dp.toPx())
            )
            // Minimal chip & masked line hints
            drawRoundRect(
                color = primary.copy(alpha = 0.35f),
                topLeft = Offset(size.width * 0.14f, 34.dp.toPx()),
                size = Size(22.dp.toPx(), 15.dp.toPx()),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
            )
            drawRoundRect(
                color = primary.copy(alpha = 0.24f),
                topLeft = Offset(size.width * 0.14f, 62.dp.toPx()),
                size = Size(w * 0.56f, 6.dp.toPx()),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
            )
        }
        Icon(
            imageVector = Icons.Rounded.CreditCard,
            contentDescription = null,
            tint = primary.copy(alpha = 0.72f),
            modifier = Modifier.align(Alignment.Center).size(26.dp)
        )
    }
}
