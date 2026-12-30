package com.example.ui.screens

import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.graphicsLayer
import com.example.modules.accounting.BankCardInfo
import com.example.modules.accounting.IranianBank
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

/**
 * The one place an account's name is written: the user's own name if they set one,
 * otherwise the bank's name. The generated "(1234)" suffix is never shown.
 */
internal fun accountTitle(account: BankAccountEntity): String {
    val bank = IranianBanks.byId(account.bankId)
    val name = account.displayName.removeSuffix("(${account.maskedTail})").trim()
    return if (name.isEmpty() || name == bank.shortNameFa) bank.nameFa else name
}

/** No-op outside a SharedTransitionLayout (previews, unit tests, reduced motion). */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun Modifier.sharedBankCard(accountId: String, zIndex: Float): Modifier {
    val shared = LocalCardSharedScope.current
    val visibility = LocalCardVisibilityScope.current
    if (shared == null || visibility == null || !LocalAnimationsEnabled.current) return this
    val base = this
    return with(shared) {
        base.sharedElement(
            rememberSharedContentState(key = "bank_card_$accountId"),
            animatedVisibilityScope = visibility,
            zIndexInOverlay = zIndex,
            boundsTransform = { _, _ -> LocketMotion.deckSpring(true) }
        )
    }
}

/**
 * The travelling card is drawn in the transition overlay, above everything else. Cards
 * that sit in front of it in the stack must join the overlay too, or it flies over
 * them and then jumps behind when the transition ends.
 */
@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalAnimationApi::class)
@Composable
private fun Modifier.aboveTravellingCard(zIndex: Float): Modifier {
    val shared = LocalCardSharedScope.current
    val visibility = LocalCardVisibilityScope.current
    if (shared == null || visibility == null || !LocalAnimationsEnabled.current) return this
    val base = this
    return with(shared) {
        with(visibility) {
            base
                .renderInSharedTransitionScopeOverlay(zIndexInOverlay = zIndex)
                .animateEnterExit(enter = fadeIn(tween(160)), exit = fadeOut(tween(110)))
        }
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
    modifier: Modifier = Modifier,
    travellingId: String? = null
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
        val travellingIndex = backToFront.indexOfFirst { it.id == travellingId }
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
                        zIndex = index.toFloat(),
                        modifier = Modifier
                            .then(
                                if (travellingIndex >= 0 && index > travellingIndex) {
                                    Modifier.aboveTravellingCard(index.toFloat())
                                } else Modifier
                            )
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
 * visible inside the stack. With [flipped] it turns over to show the card details.
 */
@Composable
internal fun BankCard(
    account: BankAccountEntity,
    sharePercent: Int?,
    hideAmounts: Boolean,
    modifier: Modifier = Modifier,
    height: Dp = CardHeight * cardScale(),
    onClick: (() -> Unit)? = null,
    zIndex: Float = 0f,
    flipped: Boolean = false,
    onCopy: (label: String, value: String) -> Unit = { _, _ -> },
    onAddDetails: () -> Unit = {}
) {
    val bank = IranianBanks.byId(account.bankId)
    val face = remember(bank.color) { cardFace(bank.color) }
    val faceBrush = remember(face) {
        Brush.verticalGradient(listOf(face, lerp(face, Color.Black, 0.14f)))
    }
    val animations = LocalAnimationsEnabled.current

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressLiftPx by animateFloatAsState(
        targetValue = if (pressed) -14f else 0f,
        animationSpec = LocketMotion.pressSpring(animations),
        label = "card_lift_px"
    )
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.985f else 1f,
        animationSpec = LocketMotion.pressSpring(animations),
        label = "card_scale"
    )
    val rotation by animateFloatAsState(
        targetValue = if (flipped) 180f else 0f,
        animationSpec = if (animations) spring(dampingRatio = 0.84f, stiffness = 280f) else snap(),
        label = "card_flip"
    )
    // The faces swap while the card is edge-on.
    val showBack = rotation > 90f
    val density = LocalDensity.current.density

    Box(
        modifier = modifier
            .sharedBankCard(account.id, zIndex)
            .fillMaxWidth()
            .graphicsLayer {
                translationY = pressLiftPx * (density / 2.75f).coerceIn(0.6f, 1.5f)
                scaleX = pressScale
                scaleY = pressScale
                rotationY = rotation
                cameraDistance = 14f * density
            }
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
            .then(if (animations) Modifier.animateContentSize() else Modifier)
    ) {
        if (showBack) {
            CardBack(
                account = account,
                hide = hideAmounts,
                minHeight = height,
                onCopy = onCopy,
                onAddDetails = onAddDetails,
                // Counter-rotate so the back does not read mirrored.
                modifier = Modifier.graphicsLayer { rotationY = 180f }
            )
        } else {
            CardFront(account, bank, sharePercent, hideAmounts, height)
        }
    }
}

@Composable
private fun CardFront(
    account: BankAccountEntity,
    bank: IranianBank,
    sharePercent: Int?,
    hideAmounts: Boolean,
    height: Dp
) {
    val secondary = Color.White.copy(alpha = 0.76f)
    val title = accountTitle(account)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = title,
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
                // Only when the user's own name hides which bank this is.
                if (title != bank.nameFa && !title.contains(bank.shortNameFa)) {
                    Text(
                        text = bank.nameFa,
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = cardCaption(account, sharePercent, hideAmounts),
                    color = secondary,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            val number = when {
                account.cardNumber.isNotEmpty() -> PersianFormat.formatMaskedCardTail(account.cardNumber)
                account.maskedTail != "0000" -> PersianFormat.formatCardTail(account.maskedTail, hideAmounts)
                else -> ""
            }
            if (number.isNotEmpty()) {
                LtrText(text = number, style = MaterialTheme.typography.titleSmall, color = secondary)
            }
        }
    }
}

@Composable
private fun CardBack(
    account: BankAccountEntity,
    hide: Boolean,
    minHeight: Dp,
    onCopy: (String, String) -> Unit,
    onAddDetails: () -> Unit,
    modifier: Modifier = Modifier
) {
    val empty = listOf(account.cardNumber, account.iban, account.accountNumber, account.expiry, account.cvv2)
        .all { it.isEmpty() }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = minHeight)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("bank_card_back"),
        verticalArrangement = Arrangement.Center
    ) {
        if (empty) {
            Text(
                text = "مشخصات این کارت هنوز ثبت نشده",
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
            TextButton(
                onClick = onAddDetails,
                modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = Color.White)
            ) { Text("افزودن مشخصات", fontWeight = FontWeight.Bold) }
            return@Column
        }
        // Tapping here (anywhere but a field) turns the card back over.
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 32.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = accountTitle(account),
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "برگرداندن کارت",
                color = Color.White.copy(alpha = 0.72f),
                style = MaterialTheme.typography.labelSmall
            )
        }
        val mask = "••••"
        CardField(
            label = "شماره کارت",
            shown = if (hide) PersianFormat.formatMaskedCardTail(account.cardNumber)
            else BankCardInfo.groupCard(account.cardNumber),
            value = account.cardNumber,
            onCopy = if (hide) ({ _, _ -> }) else onCopy
        )
        CardField(
            label = "شبا",
            shown = if (hide) "IR $mask" else BankCardInfo.groupIban(account.iban),
            value = BankCardInfo.fullIban(account.iban),
            onCopy = if (hide) ({ _, _ -> }) else onCopy
        )
        CardField(
            label = "شماره حساب",
            shown = if (hide) mask else account.accountNumber,
            value = account.accountNumber,
            onCopy = if (hide) ({ _, _ -> }) else onCopy
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CardField(
                label = "انقضا",
                shown = if (hide) mask else BankCardInfo.formatExpiry(account.expiry),
                value = BankCardInfo.formatExpiry(account.expiry),
                onCopy = if (hide) ({ _, _ -> }) else onCopy,
                modifier = Modifier.weight(1f)
            )
            CardField(
                label = "CVV2",
                shown = if (hide) mask else account.cvv2,
                value = account.cvv2,
                onCopy = if (hide) ({ _, _ -> }) else onCopy,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/** A labelled value; the whole row copies it. Empty fields are left out. */
@Composable
private fun CardField(
    label: String,
    shown: String,
    value: String,
    onCopy: (String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (value.isEmpty()) return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClickLabel = "کپی $label") { onCopy(label, value) }
            .padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, color = Color.White.copy(alpha = 0.72f), style = MaterialTheme.typography.labelSmall)
            LtrText(text = shown, style = MaterialTheme.typography.titleSmall, color = Color.White)
        }
        Icon(
            imageVector = Icons.Rounded.ContentCopy,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.72f),
            modifier = Modifier.size(16.dp)
        )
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
