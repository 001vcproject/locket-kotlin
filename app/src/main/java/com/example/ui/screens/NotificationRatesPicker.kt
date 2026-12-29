package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.AutoGraph
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.notifications.PersistentNotificationFormatter
import com.example.modules.assets.AssetCatalog
import com.example.modules.assets.TrackedAssetSpec
import com.example.ui.components.GlassCard
import com.example.ui.components.LocketDialogShape
import com.example.ui.components.LocketIconTile
import com.example.ui.components.accessibleTint
import com.example.ui.theme.LocalLocketGlass

/**
 * Settings row that opens [NotificationRatesPickerDialog] to choose which two
 * public TGJU market rates appear in Locket's shade-only persistent notification.
 */
@Composable
internal fun NotificationRatesSettingRow(
    rateKey1: String,
    rateKey2: String,
    enabled: Boolean,
    horizontalPadding: androidx.compose.ui.unit.Dp = 16.dp,
    onClick: () -> Unit
) {
    val (k1, k2) = remember(rateKey1, rateKey2) {
        PersistentNotificationFormatter.resolveRateKeys(rateKey1, rateKey2)
    }
    val spec1 = remember(k1) { AssetCatalog.byKey(k1) }
    val spec2 = remember(k2) { AssetCatalog.byKey(k2) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = horizontalPadding, vertical = 10.dp)
            .testTag("settings_notif_rates_picker"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        LocketIconTile(
            icon = Icons.Rounded.AutoGraph,
            tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            size = 36.dp,
            iconSize = 18.dp,
            cornerRadius = 11.dp
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "نرخ‌های اعلان دائمی",
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${spec1.titleFa} و ${spec2.titleFa}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
            contentDescription = "انتخاب نرخ‌ها",
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun NotificationRatesPickerDialog(
    initialKey1: String,
    initialKey2: String,
    onConfirm: (String, String) -> Unit,
    onDismiss: () -> Unit
) {
    val resolved = remember(initialKey1, initialKey2) {
        PersistentNotificationFormatter.resolveRateKeys(initialKey1, initialKey2)
    }
    var selected1 by remember { mutableStateOf(resolved.first) }
    var selected2 by remember { mutableStateOf(resolved.second) }
    var activeSlot by remember { mutableIntStateOf(0) } // 0 = first slot, 1 = second slot
    val glass = LocalLocketGlass.current

    val spec1 = AssetCatalog.byKey(selected1)
    val spec2 = AssetCatalog.byKey(selected2)

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = LocketDialogShape,
        title = {
            Text("نرخ‌های اعلان دائمی", fontWeight = FontWeight.Bold)
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "دو نرخ عمومی بازار را برای نمایش در کارت اعلان بالای صفحه انتخاب کنید. این اعلان فقط در سایه اعلان دیده می‌شود و هیچ موجودی شخصی نمایش نمی‌دهد.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // Slot selector (two interactive tiles mirroring the notification card)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SlotPreviewChip(
                        label = "نرخ اول",
                        spec = spec1,
                        active = activeSlot == 0,
                        modifier = Modifier.weight(1f).testTag("notif_rate_slot_1"),
                        onClick = { activeSlot = 0 }
                    )
                    SlotPreviewChip(
                        label = "نرخ دوم",
                        spec = spec2,
                        active = activeSlot == 1,
                        modifier = Modifier.weight(1f).testTag("notif_rate_slot_2"),
                        onClick = { activeSlot = 1 }
                    )
                }

                HorizontalDivider(color = glass.glassBorderSubtle)

                Text(
                    text = if (activeSlot == 0) "انتخاب دارایی برای نرخ اول:" else "انتخاب دارایی برای نرخ دوم:",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    AssetCatalog.TRACKED.forEach { spec ->
                        val isCurrentSlot = (activeSlot == 0 && selected1 == spec.key) ||
                            (activeSlot == 1 && selected2 == spec.key)
                        val isOtherSlot = (activeSlot == 0 && selected2 == spec.key) ||
                            (activeSlot == 1 && selected1 == spec.key)

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (isCurrentSlot) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = if (glass.isDark) 0.22f else 0.12f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerLow
                                    }
                                )
                                .border(
                                    width = if (isCurrentSlot) 1.2.dp else 0.75.dp,
                                    color = if (isCurrentSlot) MaterialTheme.colorScheme.primary else glass.glassBorderSubtle,
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .clickable {
                                    if (activeSlot == 0) {
                                        if (spec.key == selected2) {
                                            selected2 = selected1
                                        }
                                        selected1 = spec.key
                                    } else {
                                        if (spec.key == selected1) {
                                            selected1 = selected2
                                        }
                                        selected2 = spec.key
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .testTag("notif_rate_option_${spec.key}"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(spec.accentColor.copy(alpha = 0.20f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = spec.symbolBadge,
                                    color = accessibleTint(spec.accentColor, glass.isDark),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = spec.titleFa,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isCurrentSlot) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (isOtherSlot) "انتخاب‌شده در جایگاه دیگر (جابه‌جا می‌شود)" else spec.category.labelFa,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (isCurrentSlot) {
                                Icon(
                                    Icons.Rounded.Check,
                                    contentDescription = "انتخاب‌شده",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(selected1, selected2) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("notif_rate_picker_save")
            ) {
                Text("ذخیره")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = {
                        selected1 = AssetCatalog.USD.key
                        selected2 = AssetCatalog.GOLD_18K.key
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("پیش‌فرض")
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("انصراف")
                }
            }
        }
    )
}

@Composable
private fun SlotPreviewChip(
    label: String,
    spec: TrackedAssetSpec,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val glass = LocalLocketGlass.current
    GlassCard(
        elevated = active,
        accentTint = if (active) MaterialTheme.colorScheme.primary else null,
        onClick = onClick,
        padding = 10.dp,
        modifier = modifier
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = spec.titleFa,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (glass.isDark || !active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary
            )
        }
    }
}
