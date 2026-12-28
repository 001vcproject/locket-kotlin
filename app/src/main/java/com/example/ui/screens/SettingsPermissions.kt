package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.core.account.AccountRole
import com.example.core.config.SupabaseConfig
import com.example.core.data.AppThemeMode
import com.example.core.util.JalaliCalendar
import com.example.core.util.PersianFormat
import com.example.ui.LocketDeepLink
import com.example.ui.LocketViewModel
import com.example.ui.components.AnimatedEntrance
import com.example.ui.components.GlassCard
import com.example.ui.components.GroupedListCard
import com.example.ui.components.LiquidSegmentedControl
import com.example.ui.components.LocketBadgePill
import com.example.ui.components.LocketDialogShape
import com.example.ui.components.LocketHeaderBar
import com.example.ui.components.LocketIconTile
import com.example.ui.components.LocketListDivider
import com.example.ui.components.LocketListRow
import com.example.ui.components.LocketSectionHeader
import com.example.ui.components.LtrText
import com.example.ui.components.SecretTextField
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketColors
import com.example.ui.theme.VazirmatnFamily


/**
 * H-13: SMS / notification / exact-alarm permissions after setup.
 * Requests go through ActivityResult launchers with the scoped auto-lock
 * exemption (H-02), denied states are shown explicitly, and permanent
 * denial falls back to the system app-settings page.
 */
@Composable
internal fun PermissionsSection(vm: LocketViewModel) {
    val context = LocalContext.current
    val activity = context as? android.app.Activity
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

    fun smsGranted(): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.RECEIVE_SMS
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
            androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.READ_SMS
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    fun notifGranted(): Boolean =
        android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU ||
            androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.POST_NOTIFICATIONS
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    fun exactAlarmGranted(): Boolean =
        android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S ||
            runCatching {
                context.getSystemService(android.app.AlarmManager::class.java)
                    ?.canScheduleExactAlarms() == true
            }.getOrDefault(false)

    var smsOk by remember { mutableStateOf(smsGranted()) }
    var notifOk by remember { mutableStateOf(notifGranted()) }
    var exactOk by remember { mutableStateOf(exactAlarmGranted()) }
    var smsRequested by remember { mutableStateOf(false) }
    var notifRequested by remember { mutableStateOf(false) }

    // Returning from system settings refreshes state and ends any exemption.
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                smsOk = smsGranted()
                notifOk = notifGranted()
                val wasExactOk = exactOk
                exactOk = exactAlarmGranted()
                // M-14: exact-alarm permission just granted in system
                // settings — re-arm every reminder exactly right away.
                if (exactOk && !wasExactOk) vm.rescheduleAllAlarms()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val smsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        vm.clearExternalActivityExemption()
        smsRequested = true
        smsOk = results[android.Manifest.permission.RECEIVE_SMS] == true &&
            results[android.Manifest.permission.READ_SMS] == true
    }
    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        vm.clearExternalActivityExemption()
        notifRequested = true
        notifOk = granted || notifGranted()
    }

    fun openAppSettings() {
        runCatching {
            context.startActivity(
                android.content.Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:${context.packageName}")
                )
            )
        }
    }

    val smsState = com.example.ui.permissionUiState(
        granted = smsOk,
        hasRequested = smsRequested,
        shouldShowRationale = activity?.shouldShowRequestPermissionRationale(
            android.Manifest.permission.READ_SMS
        ) == true
    )
    val notifState = com.example.ui.permissionUiState(
        granted = notifOk,
        hasRequested = notifRequested,
        shouldShowRationale = activity?.shouldShowRequestPermissionRationale(
            android.Manifest.permission.POST_NOTIFICATIONS
        ) == true
    )

    GlassCard {
        PermissionSettingsRow(
            title = "پیامک‌های بانکی",
            state = smsState,
            grantedText = "دریافت غیرفعال و بدون تأخیر پیامک فعال است",
            deniedText = "مجوز پیامک رد شده است؛ تراکنش‌ها خودکار ثبت نمی‌شوند",
            onRequest = {
                vm.markExternalActivityLaunched(
                    com.example.ui.ExternalActivityKind.PERMISSION_REQUEST
                )
                smsLauncher.launch(
                    arrayOf(
                        android.Manifest.permission.RECEIVE_SMS,
                        android.Manifest.permission.READ_SMS
                    )
                )
            },
            onOpenSettings = { openAppSettings() },
            testTag = "settings_sms_permission"
        )
        LocketListDivider(insetStart = 4.dp)
        PermissionSettingsRow(
            title = "اعلان‌ها و یادآورها",
            state = notifState,
            grantedText = "مجوز اعلان فعال است",
            deniedText = "مجوز اعلان رد شده است؛ یادآورها نمایش داده نمی‌شوند",
            onRequest = {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    vm.markExternalActivityLaunched(
                        com.example.ui.ExternalActivityKind.PERMISSION_REQUEST
                    )
                    notifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    notifOk = true
                }
            },
            onOpenSettings = { openAppSettings() },
            testTag = "settings_notif_permission"
        )
        LocketListDivider(insetStart = 4.dp)
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("زنگ دقیق یادآور", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    if (exactOk) "مجوز هشدار دقیق فعال است" else "هشدار دقیق فعال نیست؛ یادآور ممکن است با تأخیر برسد",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (exactOk) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.error
                )
            }
            if (exactOk) {
                LocketBadgePill("فعال ✓", LocalLocketGlass.current.mintText)
            } else {
                FilledTonalButton(
                    onClick = {
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                            runCatching {
                                context.startActivity(
                                    android.content.Intent(
                                        android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM
                                    ).apply {
                                        data = android.net.Uri.parse("package:${context.packageName}")
                                    }
                                )
                            }.onFailure { openAppSettings() }
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("تنظیم در سیستم") }
            }
        }
    }
}

@Composable
internal fun PermissionSettingsRow(
    title: String,
    state: com.example.ui.PermissionUiState,
    grantedText: String,
    deniedText: String,
    onRequest: () -> Unit,
    onOpenSettings: () -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(
                when (state) {
                    com.example.ui.PermissionUiState.GRANTED -> grantedText
                    com.example.ui.PermissionUiState.NOT_REQUESTED -> "هنوز درخواست نشده است"
                    else -> deniedText
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (state == com.example.ui.PermissionUiState.DENIED ||
                    state == com.example.ui.PermissionUiState.PERMANENTLY_DENIED
                ) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        when (state) {
            com.example.ui.PermissionUiState.GRANTED ->
                LocketBadgePill("فعال ✓", LocalLocketGlass.current.mintText)
            com.example.ui.PermissionUiState.PERMANENTLY_DENIED ->
                FilledTonalButton(
                    onClick = onOpenSettings,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.heightIn(min = 48.dp).testTag(testTag)
                ) { Text("تنظیمات سیستم") }
            else ->
                FilledTonalButton(
                    onClick = onRequest,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.heightIn(min = 48.dp).testTag(testTag)
                ) { Text("درخواست مجوز") }
        }
    }
}
