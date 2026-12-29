package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.core.data.BankAccountEntity
import com.example.core.util.JalaliCalendar
import com.example.core.util.PersianFormat
import com.example.modules.accounting.IranianBanks
import com.example.ui.components.LtrText
import com.example.ui.components.PrivacyAmountText
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocketMotion

/*
 * Bank accounts as a wallet: every card is visible at once, stacked so each one
 * shows its name and balance. The primary account sits in front, fully open.
 * Tapping a card carries that same card into the account view.
 */

@OptIn(ExperimentalSharedTransitionApi::class)
internal val LocalCardSharedScope = compositionLocalOf<SharedTransitionScope?> { null }
internal val LocalCardVisibilityScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

private val CardHeight = 184.dp
private val CardPeek = 68.dp
private val CardShape = RoundedCornerShape(22.dp)

/** Above this many accounts the stack is folded to [FoldedCount] cards. */
private const val FoldAbove = 4
private const val FoldedCount = 3

/** No-op outside a SharedTransitionLayout (previews, unit tests, reduced motion). */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun Modifier.sharedBankCard(accountId: String): Modifier {
    val shared = LocalCardSharedScope.current
    val visibility = LocalCardVisibilityScope.current
    if (shared == null || visibility == null || !LocalAnimationsEnabled.current) return this
    val base = this
    return with(shared) {
        base.sharedElement(
            rememberSharedContentState(key = "bank_card_$accountId"),
            animatedVisibilityScope = visibility,
            boundsTransform = { _, _ -> spring(dampingRatio = 0.86f, stiffness = 320f) }
        )
    }
}

/** Card heights grow with the user's font scale so large text is never cut off. */
@Composable
private fun cardScale(): Float = LocalDensity.current.fontScale.coerceIn(1f, 1.4f)

@Composable
internal fun AccountWalletStack(
    accounts: List<BankAccountEntity>,
    shares: Map<String, Int>,
    hideAmounts: Boolean,
    onOpen: (BankAccountEntity) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val foldable = accounts.size > FoldAbove
    val shown = if (foldable && !expanded) accounts.take(FoldedCount) else accounts
    // Drawn back to front: the primary (first) account ends up fully visible.
    val backToFront = shown.asReversed()

    val cardHeight = CardHeight * cardScale()
    val peek = CardPeek * cardScale()
    val stackHeight by animateDpAsState(
        targetValue = cardHeight + peek * (shown.size - 1),
        animationSpec = LocketMotion.fluidSpring(LocalAnimationsEnabled.current),
        label = "wallet_height"
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(stackHeight)
                .testTag("accounts_wallet_stack")
        ) {
            backToFront.forEachIndexed { index, account ->
                key(account.id) {
                    BankCard(
                        account = account,
                        sharePercent = shares[account.id],
                        hideAmounts = hideAmounts,
                        height = cardHeight,
                        onClick = { onOpen(account) },
                        modifier = Modifier
                            .offset(y = peek * index)
                            .testTag("bank_deck_card_${account.id}")
                    )
                }
            }
        }
        if (foldable) {
            TextButton(
                onClick = { expanded = !expanded },
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .heightIn(min = 48.dp)
                    .testTag("wallet_fold_toggle")
            ) {
                Text(
                    if (expanded) "نمایش کمتر"
                    else "نمایش هر ${PersianFormat.formatInt(accounts.size)} حساب"
                )
            }
        }
    }
}

/**
 * One flat, bank-coloured card. The top strip (name + balance) is what stays
 * visible inside the stack; the bottom line is secondary detail.
 */
@Composable
internal fun BankCard(
    account: BankAccountEntity,
    sharePercent: Int?,
    hideAmounts: Boolean,
    modifier: Modifier = Modifier,
    height: Dp = CardHeight * cardScale(),
    onClick: (() -> Unit)? = null
) {
    val bank = IranianBanks.byId(account.bankId)
    val face = remember(bank.color) { cardFace(bank.color) }
    val faceBrush = remember(face) {
        Brush.verticalGradient(listOf(face, lerp(face, Color.Black, 0.14f)))
    }
    val secondary = Color.White.copy(alpha = 0.76f)

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val lift by animateDpAsState(
        targetValue = if (pressed) (-6).dp else 0.dp,
        animationSpec = LocketMotion.pressSpring(LocalAnimationsEnabled.current),
        label = "card_lift"
    )

    Box(
        modifier = modifier
            .offset(y = lift)
            .sharedBankCard(account.id)
            .fillMaxWidth()
            .height(height)
            .shadow(elevation = 10.dp, shape = CardShape)
            .clip(CardShape)
            .background(faceBrush)
            .border(1.dp, Color.White.copy(alpha = 0.14f), CardShape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interaction,
                        indication = ripple(color = Color.White),
                        role = Role.Button,
                        onClick = onClick
                    )
                } else Modifier
            )
            .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = account.displayName,
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                PrivacyAmountText(
                    rial = account.latestBalanceRial,
                    hideAmounts = hideAmounts,
                    color = Color.White,
                    style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "pnum")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = bank.nameFa,
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = cardCaption(account, sharePercent, hideAmounts),
                        color = secondary,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                LtrText(
                    text = PersianFormat.formatMaskedCardTail(account.maskedTail),
                    style = MaterialTheme.typography.titleSmall,
                    color = secondary
                )
            }
        }
    }
}

/** Deepens the brand colour until white text reads clearly on it. */
private fun cardFace(brand: Color): Color {
    var face = lerp(brand, Color(0xFF14161C), 0.30f)
    while (face.luminance() > 0.13f) face = lerp(face, Color(0xFF14161C), 0.12f)
    return face
}

/** Only says what is worth saying: freshness, a partial share, or exclusion from the total. */
private fun cardCaption(account: BankAccountEntity, sharePercent: Int?, hideAmounts: Boolean): String {
    val parts = mutableListOf<String>()
    parts += if (account.latestBalanceAt > 0L) {
        "مانده‌ی ${JalaliCalendar.relativeDayLabel(account.latestBalanceAt)}"
    } else "بدون مانده‌ی اعلامی"
    if (account.hidden) parts += "مخفی"
    else if (!account.includeInTotal) parts += "خارج از جمع کل"
    else if (!hideAmounts && sharePercent != null && sharePercent < 100) {
        parts += "${PersianFormat.formatInt(sharePercent)}٪ از کل"
    }
    return parts.joinToString(" • ")
}
