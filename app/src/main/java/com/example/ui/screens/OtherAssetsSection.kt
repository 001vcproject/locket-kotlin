package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Diamond
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.data.MarketRateEntity
import com.example.core.data.OtherAssetEntity
import com.example.core.util.AppError
import com.example.core.util.JalaliCalendar
import com.example.core.util.Money
import com.example.core.util.PersianFormat
import com.example.modules.assets.AssetCatalog
import com.example.modules.assets.MarketRatesStatus
import com.example.modules.assets.OtherAssetsRepository
import com.example.ui.components.GlassCard
import com.example.ui.components.rememberLocketDockBottomPadding
import com.example.ui.components.GroupedListRowCard
import com.example.ui.components.GroupedRowPosition
import com.example.ui.components.InlineLedgerEmptyState
import com.example.ui.components.LocketAmountField
import com.example.ui.components.LocketBadgePill
import com.example.ui.components.LocketCodeField
import com.example.ui.components.LocketDialogShape
import com.example.ui.components.LocketFullScreenEditor
import com.example.ui.components.LocketTextField
import com.example.ui.components.PrivacyAmountText
import com.example.ui.components.accessibleTint
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketMotion

/**
 * Separate "سایر دارایی‌ها" section inside Accounting for non-bank holdings
 * (gold, coins, foreign currency, custom assets) valued automatically using
 * cached TGJU live rates in exact Rial and shown in integer Toman.
 */
@Composable
internal fun OtherAssetsSection(
    assets: List<OtherAssetEntity>,
    rates: Map<String, MarketRateEntity>,
    status: MarketRatesStatus,
    hideAmounts: Boolean,
    onRefreshRates: () -> Unit,
    onSaveAsset: (
        assetKey: String,
        customName: String,
        unitFa: String,
        quantity: Double,
        manualUnitPriceRial: Long?,
        note: String,
        existing: OtherAssetEntity?,
        onDone: (AppError?) -> Unit
    ) -> Unit,
    onDeleteAsset: (OtherAssetEntity) -> Unit
) {
    val glass = LocalLocketGlass.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val activeAssets = remember(assets) { assets.filter { !it.deleted } }
    val valuation = remember(activeAssets, rates) {
        OtherAssetsRepository.computePortfolioValuation(activeAssets, rates)
    }
    val lastFetched = remember(rates, status.lastFetchedAt) {
        status.lastFetchedAt ?: rates.values.maxOfOrNull { it.fetchedAt }
    }
    val isStale = remember(lastFetched, status.isRefreshing) {
        lastFetched != null && status.copy(lastFetchedAt = lastFetched).isStale()
    }
    val updatedLabel = remember(lastFetched, status.isOfflineOrError, isStale) {
        when {
            lastFetched == null -> "نرخ روز هنوز دریافت نشده است"
            status.isOfflineOrError -> "آخرین نرخ ذخیره‌شده: ${JalaliCalendar.relativeDayLabel(lastFetched)} • ${JalaliCalendar.formatTime(lastFetched)}"
            isStale -> "نرخ قدیمی: ${JalaliCalendar.relativeDayLabel(lastFetched)} • ${JalaliCalendar.formatTime(lastFetched)}"
            else -> "به‌روزرسانی ${JalaliCalendar.relativeDayLabel(lastFetched)} • ${JalaliCalendar.formatTime(lastFetched)}"
        }
    }

    var showEditor by rememberSaveable { mutableStateOf(false) }
    var editingAssetId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingAsset by remember { mutableStateOf<OtherAssetEntity?>(null) }
    val editingAsset = activeAssets.firstOrNull { it.id == editingAssetId }

    val spinAngle = if (status.isRefreshing && animationsEnabled) {
        val inf = rememberInfiniteTransition(label = "other_assets_spin")
        val deg by inf.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart),
            label = "other_assets_deg"
        )
        deg
    } else 0f

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("other_assets_section"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = rememberLocketDockBottomPadding(36.dp)),
        verticalArrangement = Arrangement.spacedBy(0.dp)
    ) {
        // Total valuation hero card using unified theme tokens
        item(key = "other_assets_hero") {
            val heroShape = RoundedCornerShape(28.dp)
            val heroStart = androidx.compose.ui.graphics.lerp(glass.heroStart, glass.amberText, 0.14f)
            val heroEnd = androidx.compose.ui.graphics.lerp(glass.heroEnd, Color.Black, 0.25f)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(heroShape)
                    .background(Brush.linearGradient(listOf(heroStart, heroEnd)))
                    .border(
                        0.75.dp,
                        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.06f))),
                        heroShape
                    )
                    .padding(20.dp)
                    .testTag("other_assets_total_card")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Rounded.Diamond,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Text(
                            text = "ارزش کل سایر دارایی‌ها",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.86f),
                            fontWeight = FontWeight.Medium
                        )
                    }
                    IconButton(
                        onClick = onRefreshRates,
                        enabled = !status.isRefreshing,
                        modifier = Modifier.testTag("refresh_asset_rates")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "به‌روزرسانی نرخ‌ها",
                            tint = Color.White,
                            modifier = Modifier.graphicsLayer { rotationZ = spinAngle }
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                if (activeAssets.isNotEmpty() && valuation.valuedCount == 0) {
                    Text(
                        text = "—",
                        color = Color.White,
                        style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "نرخ روز برای محاسبه ارزش در دسترس نیست",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.86f)
                    )
                } else {
                    PrivacyAmountText(
                        rial = valuation.totalRial,
                        hideAmounts = hideAmounts,
                        color = Color.White,
                        style = MaterialTheme.typography.displaySmall.copy(fontSize = 28.sp, fontWeight = FontWeight.Bold)
                    )
                    if (valuation.unpricedCount > 0) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "${PersianFormat.formatInt(valuation.unpricedCount)} دارایی هنوز نرخ ندارد و در جمع نیامده است.",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.86f)
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White.copy(alpha = 0.14f))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = if (status.isOfflineOrError) Icons.Rounded.CloudOff else Icons.Rounded.Schedule,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.88f),
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = updatedLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.88f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        // Section header + add button
        item(key = "other_assets_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .width(4.dp)
                            .height(16.dp)
                            .clip(CircleShape)
                            .background(glass.amberText)
                    )
                    Text(
                        text = "دارایی‌های ثبت‌شده",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    if (activeAssets.isNotEmpty()) {
                        LocketBadgePill(
                            text = PersianFormat.formatInt(activeAssets.size),
                            tint = glass.amberText
                        )
                    }
                }
                TextButton(
                    onClick = {
                        editingAssetId = null
                        showEditor = true
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("add_other_asset_button")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("ثبت دارایی", fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        if (activeAssets.isEmpty()) {
            item(key = "other_assets_empty") {
                InlineLedgerEmptyState(
                    icon = Icons.Rounded.Diamond,
                    title = "هنوز دارایی غیربانکی ثبت نشده است",
                    description = "طلا، سکه، دلار و سایر دارایی‌های خود را ثبت کنید تا ارزش آن‌ها بر اساس نرخ روز TGJU به‌صورت خودکار محاسبه شود.",
                    actionLabel = "ثبت اولین دارایی",
                    onAction = {
                        editingAssetId = null
                        showEditor = true
                    }
                )
            }
        } else {
            itemsIndexed(activeAssets, key = { _, a -> a.id }) { idx, asset ->
                val spec = AssetCatalog.byKey(asset.assetKey)
                val unitPrice = OtherAssetsRepository.unitPriceRial(asset, rates)
                val valueRial = OtherAssetsRepository.computeHoldingValueRial(asset.quantity, unitPrice)
                val title = AssetCatalog.displayTitle(asset.assetKey, asset.customName)
                val qtyLabel = AssetCatalog.formatQuantityFa(asset.quantity, asset.unitFa)

                GroupedListRowCard(
                    position = GroupedRowPosition.forIndex(idx, activeAssets.size),
                    modifier = Modifier
                        .animateItem()
                        .testTag("other_asset_row_${asset.id}")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) {
                                editingAssetId = asset.id
                                showEditor = true
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(spec.accentColor.copy(alpha = 0.18f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = spec.symbolBadge,
                                color = accessibleTint(spec.accentColor, com.example.ui.theme.LocalLocketGlass.current.isDark),
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = qtyLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (unitPrice != null) {
                                Text(
                                    text = "نرخ واحد: ${Money.formatTomanFromRial(unitPrice, hideAmounts = false)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            } else {
                                Text(
                                    text = "نرخ در دسترس نیست",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = glass.warningColor
                                )
                            }
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            if (valueRial != null) {
                                PrivacyAmountText(
                                    rial = valueRial,
                                    hideAmounts = hideAmounts,
                                    animateChanges = false,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                )
                            } else {
                                Text(
                                    text = "—",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row {
                                IconButton(
                                    onClick = {
                                        editingAssetId = asset.id
                                        showEditor = true
                                    }
                                ) {
                                    Icon(
                                        Icons.Rounded.Edit,
                                        contentDescription = "ویرایش $title",
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                                IconButton(
                                    onClick = { deletingAsset = asset }
                                ) {
                                    Icon(
                                        Icons.Rounded.Delete,
                                        contentDescription = "حذف $title",
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showEditor) {
        OtherAssetEditorDialog(
            existing = editingAsset,
            rates = rates,
            onDismiss = {
                showEditor = false
                editingAssetId = null
            },
            onSave = { key, name, unit, qty, manualRial, note, onError ->
                onSaveAsset(key, name, unit, qty, manualRial, note, editingAsset) { err ->
                    if (err == null) {
                        showEditor = false
                        editingAssetId = null
                    } else {
                        onError(err.userMessageFa)
                    }
                }
            }
        )
    }

    deletingAsset?.let { target ->
        val label = AssetCatalog.displayTitle(target.assetKey, target.customName)
        AlertDialog(
            onDismissRequest = { deletingAsset = null },
            shape = LocketDialogShape,
            title = { Text("حذف دارایی", fontWeight = FontWeight.Bold) },
            text = { Text("آیا «$label» از فهرست سایر دارایی‌ها حذف شود؟") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        onDeleteAsset(target)
                        deletingAsset = null
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("حذف") }
            },
            dismissButton = {
                TextButton(
                    onClick = { deletingAsset = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("انصراف") }
            }
        )
    }
}

@Composable
private fun OtherAssetEditorDialog(
    existing: OtherAssetEntity?,
    rates: Map<String, MarketRateEntity>,
    onDismiss: () -> Unit,
    onSave: (
        assetKey: String,
        customName: String,
        unitFa: String,
        quantity: Double,
        manualUnitPriceRial: Long?,
        note: String,
        onError: (String) -> Unit
    ) -> Unit
) {
    var selectedKey by rememberSaveable(existing?.id) {
        mutableStateOf(existing?.assetKey ?: AssetCatalog.GOLD_18K.key)
    }
    var customName by rememberSaveable(existing?.id) {
        mutableStateOf(existing?.customName.orEmpty())
    }
    var unitFa by rememberSaveable(existing?.id) {
        mutableStateOf(existing?.unitFa ?: AssetCatalog.byKey(selectedKey).unitFa)
    }
    var quantityText by rememberSaveable(existing?.id) {
        mutableStateOf(
            existing?.let {
                java.math.BigDecimal.valueOf(it.quantity).stripTrailingZeros().toPlainString()
            }.orEmpty()
        )
    }
    var manualPriceToman by rememberSaveable(existing?.id) {
        mutableStateOf(existing?.manualUnitPriceRial?.let { (it / 10L).toString() }.orEmpty())
    }
    var note by rememberSaveable(existing?.id) {
        mutableStateOf(existing?.note.orEmpty())
    }
    var errorText by remember { mutableStateOf<String?>(null) }

    val animationsEnabled = LocalAnimationsEnabled.current
    val spec = AssetCatalog.byKey(selectedKey)
    val liveRateRial = if (selectedKey == AssetCatalog.CUSTOM_KEY) {
        Money.parseTomanInput(manualPriceToman)?.times(10L)
    } else {
        rates[selectedKey]?.priceRial
    }
    val parsedQty = AssetCatalog.parseQuantityInput(quantityText)
    val previewValueRial = remember(parsedQty, liveRateRial) {
        if (parsedQty != null) OtherAssetsRepository.computeHoldingValueRial(parsedQty, liveRateRial) else null
    }

    LocketFullScreenEditor(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "ثبت دارایی جدید" else "ویرایش دارایی", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("نوع دارایی", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AssetCatalog.ALL_FOR_PICKER.forEach { option ->
                        FilterChip(
                            selected = selectedKey == option.key,
                            onClick = {
                                selectedKey = option.key
                                unitFa = option.unitFa
                                errorText = null
                            },
                            label = { Text(option.shortTitleFa) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }

                AnimatedContent(
                    targetState = selectedKey == AssetCatalog.CUSTOM_KEY,
                    transitionSpec = {
                        (fadeIn(LocketMotion.smoothTween(190, animationsEnabled)) +
                            expandVertically(LocketMotion.fluidSpring(animationsEnabled))) togetherWith
                            (fadeOut(LocketMotion.exitTween(110, animationsEnabled)) +
                                shrinkVertically(LocketMotion.exitTween(130, animationsEnabled))) using
                            SizeTransform(clip = false)
                    },
                    label = "asset_custom_fields"
                ) { isCustom ->
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (isCustom) {
                            LocketTextField(
                                value = customName,
                                onValueChange = { customName = it; errorText = null },
                                label = "نام دارایی",
                                placeholder = "مثلاً صندوق طلا یا شمش نقره",
                                singleLine = true,
                                testTag = "asset_custom_name_input"
                            )
                            LocketTextField(
                                value = unitFa,
                                onValueChange = { unitFa = it },
                                label = "واحد اندازه‌گیری",
                                placeholder = "گرم، عدد، سهم...",
                                singleLine = true
                            )
                            LocketAmountField(
                                value = manualPriceToman,
                                onValueChange = { manualPriceToman = it; errorText = null },
                                label = "قیمت هر واحد (اختیاری)"
                            )
                        } else {
                            LocketTextField(
                                value = customName,
                                onValueChange = { customName = it },
                                label = "برچسب دلخواه (اختیاری)",
                                placeholder = spec.titleFa,
                                singleLine = true
                            )
                        }
                    }
                }

                LocketCodeField(
                    value = quantityText,
                    onValueChange = { quantityText = it; errorText = null },
                    label = "مقدار (${unitFa.ifBlank { spec.unitFa }})",
                    placeholder = if (spec.decimalAllowed) "مثلاً 2.5" else "مثلاً 3",
                    keyboardType = KeyboardType.Decimal,
                    digitsOnly = false,
                    testTag = "asset_quantity_input"
                )

                val previewMode = when {
                    previewValueRial != null -> 1
                    selectedKey != AssetCatalog.CUSTOM_KEY && liveRateRial == null -> 2
                    else -> 0
                }
                AnimatedVisibility(
                    visible = previewMode != 0,
                    enter = expandVertically(LocketMotion.fluidSpring(animationsEnabled)) + fadeIn(LocketMotion.smoothTween(180, animationsEnabled)),
                    exit = shrinkVertically(LocketMotion.exitTween(130, animationsEnabled)) + fadeOut(LocketMotion.exitTween(100, animationsEnabled))
                ) {
                    AnimatedContent(
                        targetState = previewMode,
                        transitionSpec = {
                            fadeIn(LocketMotion.smoothTween(160, animationsEnabled)) togetherWith
                                fadeOut(LocketMotion.exitTween(100, animationsEnabled))
                        },
                        label = "asset_valuation_preview"
                    ) { mode ->
                        if (mode == 1 && previewValueRial != null) {
                            GlassCard(padding = 12.dp, accentTint = spec.accentColor) {
                                Text(
                                    text = "ارزش تقریبی بر اساس نرخ فعلی:",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = Money.formatTomanFromRial(previewValueRial, hideAmounts = false),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        } else if (mode == 2) {
                            Text(
                                text = "نرخ روز این دارایی هنوز دریافت نشده است؛ پس از اتصال اینترنت، ارزش آن به‌صورت خودکار محاسبه می‌شود.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                LocketTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = "یادداشت (اختیاری)",
                    singleLine = false,
                    minLines = 2,
                    maxLines = 4,
                    showClearButton = false
                )

                errorText?.let { err ->
                    Text(
                        text = err,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val qty = AssetCatalog.parseQuantityInput(quantityText)
                    if (qty == null) {
                        errorText = "مقدار دارایی را به‌صورت عدد معتبر بزرگ‌تر از صفر وارد کنید."
                        return@Button
                    }
                    val manualRial = if (selectedKey == AssetCatalog.CUSTOM_KEY && manualPriceToman.isNotBlank()) {
                        val t = Money.parseTomanInput(manualPriceToman)
                        if (t == null || t <= 0L) {
                            errorText = "قیمت واحد واردشده معتبر نیست."
                            return@Button
                        }
                        t * 10L
                    } else null
                    onSave(selectedKey, customName, unitFa, qty, manualRial, note) { msg ->
                        errorText = msg
                    }
                },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("save_other_asset_button")
            ) {
                Text("ذخیره")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("انصراف")
            }
        }
    )
}
