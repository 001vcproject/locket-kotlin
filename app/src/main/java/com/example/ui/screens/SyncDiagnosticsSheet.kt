package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.sync.QuarantinedRecord
import com.example.core.sync.SyncRecordSerializer
import com.example.core.config.SupabaseConfig
import com.example.core.util.JalaliCalendar
import com.example.core.util.PersianFormat
import com.example.ui.LocketViewModel
import com.example.ui.components.GlassCard
import com.example.ui.components.LocketBadgePill
import com.example.ui.components.LocketIconTile
import com.example.ui.components.LocketListDivider
import com.example.ui.theme.LocalLocketGlass

/**
 * Calm, transparent diagnostics sheet for E2E ciphertext sync:
 * shows mode, last push/pull timestamps, pending outbox count,
 * quarantined records with Persian reasons, and one-tap Retry All.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncDiagnosticsSheet(
    vm: LocketViewModel,
    onDismiss: () -> Unit
) {
    val syncStatus by vm.syncStatus.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val glass = LocalLocketGlass.current
    var quarantined by remember { mutableStateOf<List<QuarantinedRecord>>(emptyList()) }
    var loadingQuar by remember { mutableStateOf(true) }
    var retrying by remember { mutableStateOf(false) }

    fun reload() {
        loadingQuar = true
        vm.loadQuarantinedRecords { list ->
            quarantined = list
            loadingQuar = false
        }
    }

    LaunchedEffect(syncStatus.quarantinedCount, syncStatus.pendingOutboxCount) {
        reload()
    }

    val lastPushAt = syncStatus.lastPushAt ?: settings.lastSyncPushAtMillis.takeIf { it > 0L }
    val lastPullAt = syncStatus.lastPullAt ?: settings.lastSyncPullAtMillis.takeIf { it > 0L }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    LocketIconTile(
                        Icons.Rounded.CloudSync,
                        MaterialTheme.colorScheme.primary,
                        size = 40.dp,
                        iconSize = 20.dp,
                        cornerRadius = 12.dp
                    )
                    Column {
                        Text(
                            "جزئیات همگام‌سازی",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            syncStatus.labelFa,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                LocketBadgePill(
                    text = if (SupabaseConfig.isConfigured) "ابری رمزنگاری‌شده" else "محلی",
                    tint = if (SupabaseConfig.isConfigured) glass.depositColor else glass.warningColor
                )
            }

            GlassCard(padding = 14.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SyncDiagRow("آخرین ارسال موفق", formatRelativeOrJalali(lastPushAt))
                    LocketListDivider(insetStart = 0.dp)
                    SyncDiagRow("آخرین دریافت موفق", formatRelativeOrJalali(lastPullAt))
                    LocketListDivider(insetStart = 0.dp)
                    SyncDiagRow(
                        "بسته‌های منتظر در صف ارسال",
                        PersianFormat.formatInt(syncStatus.pendingOutboxCount)
                    )
                    LocketListDivider(insetStart = 0.dp)
                    SyncDiagRow(
                        "موارد قرنطینه‌شده",
                        PersianFormat.formatInt(syncStatus.quarantinedCount)
                    )
                    syncStatus.lastErrorFa?.takeIf { it.isNotBlank() }?.let { errText ->
                        LocketListDivider(insetStart = 0.dp)
                        Text(
                            "آخرین خطا: $errText",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = { vm.runMockSyncCycle() },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("sync_diag_run_now")
                ) {
                    Icon(Icons.Rounded.Sync, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("همگام‌سازی فوری", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            Text(
                "موارد قرنطینه‌شده",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            when {
                loadingQuar -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    }
                }
                quarantined.isEmpty() -> {
                    GlassCard(padding = 14.dp) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = glass.depositColor,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                "هیچ موردی در قرنطینه نیست.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                else -> {
                    Button(
                        enabled = !retrying,
                        onClick = {
                            retrying = true
                            vm.retryAllQuarantined {
                                retrying = false
                                reload()
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("sync_diag_retry_quarantined")
                    ) {
                        Icon(Icons.Rounded.RestartAlt, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "تلاش مجدد برای همه موارد قرنطینه (${PersianFormat.formatInt(quarantined.size)})",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    quarantined.forEach { item ->
                        GlassCard(padding = 12.dp) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        syncRecordTypeLabelFa(item.recordType),
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        formatRelativeOrJalali(item.timestamp),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    item.reasonFa,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncDiagRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f).padding(end = 8.dp)
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

internal fun formatRelativeOrJalali(timestampMillis: Long?): String {
    if (timestampMillis == null || timestampMillis <= 0L) return "هنوز انجام نشده"
    val diffMs = (System.currentTimeMillis() - timestampMillis).coerceAtLeast(0L)
    val diffMin = diffMs / 60_000L
    return when {
        diffMin < 1L -> "لحظاتی پیش"
        diffMin < 60L -> "${PersianFormat.formatInt(diffMin.toInt())} دقیقه پیش"
        diffMin < 24 * 60L -> "${PersianFormat.formatInt((diffMin / 60L).toInt())} ساعت پیش"
        else -> {
            val d = JalaliCalendar.fromEpochMillis(timestampMillis)
            d.formatShort()
        }
    }
}

private fun syncRecordTypeLabelFa(recordType: String): String = when (recordType) {
    SyncRecordSerializer.TYPE_BANK_SENDER -> "فرستنده بانکی"
    SyncRecordSerializer.TYPE_BANK_ACCOUNT -> "حساب بانکی"
    SyncRecordSerializer.TYPE_CATEGORY -> "دسته‌بندی"
    SyncRecordSerializer.TYPE_BANK_TRANSACTION -> "تراکنش"
    SyncRecordSerializer.TYPE_NOTE -> "یادداشت"
    SyncRecordSerializer.TYPE_REMINDER -> "یادآور"
    SyncRecordSerializer.TYPE_DEBT -> "بدهی / چک"
    SyncRecordSerializer.TYPE_DEBT_PAYMENT -> "پرداخت بدهی"
    SyncRecordSerializer.TYPE_VAULT_ITEM -> "مورد گاوصندوق"
    SyncRecordSerializer.TYPE_OTHER_ASSET -> "سایر دارایی‌ها"
    SyncRecordSerializer.TYPE_SETTINGS -> "تنظیمات"
    SyncRecordSerializer.TYPE_CATEGORY_RULE -> "قانون دسته‌بندی"
    else -> recordType
}
