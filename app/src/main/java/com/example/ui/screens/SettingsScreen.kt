package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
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
import com.example.ui.components.rememberLocketDockBottomPadding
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
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketColors
import com.example.ui.theme.LocketMotion
import com.example.ui.theme.VazirmatnFamily

@Composable
fun SettingsScreen(vm: LocketViewModel) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val profile by vm.profile.collectAsStateWithLifecycle()
    val syncStatus by vm.syncStatus.collectAsStateWithLifecycle()
    val invites by vm.invites.collectAsStateWithLifecycle()
    val devices by vm.devices.collectAsStateWithLifecycle()
    val categories by vm.categories.collectAsStateWithLifecycle()
    val pendingLink by vm.pendingDeepLink.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val animationsEnabled = LocalAnimationsEnabled.current

    // M-07: settings deep links land on the right section (categories
    // section header is LazyColumn item 12).
    LaunchedEffect(pendingLink) {
        when (pendingLink) {
            LocketDeepLink.SettingsCategories -> {
                listState.animateScrollToItem(12)
                vm.consumeDeepLink(LocketDeepLink.SettingsCategories)
            }
            LocketDeepLink.Settings -> {
                listState.animateScrollToItem(0)
                vm.consumeDeepLink(LocketDeepLink.Settings)
            }
            else -> Unit
        }
    }

    var showEditName by remember { mutableStateOf(false) }
    var showInviteDialog by remember { mutableStateOf(false) }
    var showDevicesDialog by remember { mutableStateOf(false) }
    var showChangePwDialog by remember { mutableStateOf(false) }
    var showChangePinDialog by remember { mutableStateOf(false) }
    var showBackupDialog by remember { mutableStateOf(false) }
    var showSyncDiagnostics by remember { mutableStateOf(false) }
    var showSignOutConfirm by remember { mutableStateOf(false) }
    var showWipeConfirmStep by remember { mutableStateOf(0) } // 0=hidden, 1=warn, 2=final
    var showPinGateForLock by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun enrollBiometric() {
        val activity = context as? FragmentActivity ?: return
        val cipher = vm.prepareBiometricEnrollCipher() ?: run {
            vm.emitToast("سخت‌افزار اثر انگشت در این دستگاه آماده نیست.")
            return
        }
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(context),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    result.cryptoObject?.cipher?.let { vm.enrollBiometricWithCipher(it) }
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("فعال‌سازی اثر انگشت لاکت")
            .setSubtitle("کلید محلی حساب با اثر انگشت محافظت می‌شود")
            .setNegativeButtonText("انصراف")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()
        // H-02: BiometricPrompt is NOT an external-activity exemption; the
        // old token exempted the next real backgrounding and kept vault
        // reveals visible.
        prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = rememberLocketDockBottomPadding(44.dp)),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            LocketHeaderBar(
                title = "تنظیمات و حساب",
                subtitle = "حریم خصوصی، ظاهر، همگام‌سازی و امنیت دستگاه"
            )
        }

        // 1: Calm Profile Header Row
        item {
            AnimatedEntrance(delayMs = 0) {
                GlassCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                profile?.avatarInitial.orEmpty(),
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 20.sp
                            )
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    profile?.displayName.orEmpty(),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                LocketBadgePill(
                                    text = if (profile?.role == AccountRole.MAIN_ADMIN) "مدیر اصلی" else "عضو",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                            LtrText(
                                profile?.email.orEmpty(),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = VazirmatnFamily, fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = { showEditName = true }) {
                            Icon(
                                Icons.Rounded.Edit,
                                contentDescription = "ویرایش نام",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // 2: Standard 3-way Appearance Card (System / Light / Dark)
        item {
            AnimatedEntrance(delayMs = 35) {
                val modes = AppThemeMode.entries
                val activeMode = settings.themeMode
                val modeIcon = when (activeMode) {
                    AppThemeMode.SYSTEM -> Icons.Rounded.BrightnessAuto
                    AppThemeMode.LIGHT -> Icons.Rounded.LightMode
                    AppThemeMode.DARK -> Icons.Rounded.DarkMode
                }
                val modeHint = when (activeMode) {
                    AppThemeMode.SYSTEM -> "هماهنگ با تنظیمات سیستم گوشی"
                    AppThemeMode.LIGHT -> "نمای روشن استاندارد"
                    AppThemeMode.DARK -> "نمای تیره استاندارد"
                }
                GlassCard {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        AnimatedContent(
                            targetState = modeIcon,
                            transitionSpec = {
                                (fadeIn(LocketMotion.smoothTween(180, animationsEnabled)) +
                                    scaleIn(initialScale = 0.88f, animationSpec = LocketMotion.snappySpring(animationsEnabled))) togetherWith
                                    (fadeOut(LocketMotion.exitTween(110, animationsEnabled)) +
                                        scaleOut(targetScale = 0.88f, animationSpec = LocketMotion.exitTween(110, animationsEnabled)))
                            },
                            label = "appearance_mode_icon"
                        ) { icon ->
                            LocketIconTile(
                                icon = icon,
                                tint = MaterialTheme.colorScheme.primary,
                                size = 38.dp,
                                iconSize = 19.dp,
                                cornerRadius = 12.dp
                            )
                        }
                        Column {
                            Text("ظاهر و پوسته", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            AnimatedContent(
                                targetState = modeHint,
                                transitionSpec = {
                                    fadeIn(LocketMotion.smoothTween(180, animationsEnabled)) togetherWith
                                        fadeOut(LocketMotion.exitTween(110, animationsEnabled))
                                },
                                label = "appearance_mode_hint"
                            ) { hint ->
                                Text(hint, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    LiquidSegmentedControl(
                        options = modes.map { it.labelFa },
                        selectedIndex = modes.indexOf(activeMode).coerceAtLeast(0),
                        onSelect = { idx ->
                            vm.updateSyncableSettings { s -> s.copy(themeMode = modes[idx]) }
                        }
                    )
                }
            }
        }

        // 3: Honest Sync Status Card
        item {
            AnimatedEntrance(delayMs = 65) {
                val syncIcon = when (syncStatus.kind) {
                    com.example.core.account.SyncStateKind.MOCK_UP_TO_DATE -> Icons.Rounded.CloudDone
                    com.example.core.account.SyncStateKind.SYNCING,
                    com.example.core.account.SyncStateKind.QUEUED_WAITING,
                    com.example.core.account.SyncStateKind.WAITING_WIFI -> Icons.Rounded.CloudQueue
                    else -> Icons.Rounded.CloudOff
                }
                GlassCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            LocketIconTile(
                                icon = syncIcon,
                                tint = MaterialTheme.colorScheme.primary,
                                size = 38.dp,
                                iconSize = 19.dp,
                                cornerRadius = 12.dp
                            )
                            Text("وضعیت همگام‌سازی", color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        }
                        LocketBadgePill(
                            text = if (SupabaseConfig.isConfigured) "پیکربندی‌شده" else "آزمایشی محلی",
                            tint = if (SupabaseConfig.isConfigured) LocalLocketGlass.current.depositColor else LocalLocketGlass.current.warningColor
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(SupabaseConfig.statusSummaryFa, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "صف محلی رمزنگاری‌شده: ${PersianFormat.formatInt(syncStatus.pendingOutboxCount)} بسته • قرنطینه: ${PersianFormat.formatInt(syncStatus.quarantinedCount)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!SupabaseConfig.isConfigured) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "کدهای دعوت، فهرست دستگاه‌ها و دکمه زیر فعلاً به‌صورت شبیه‌سازی محلی روی همین گوشی کار می‌کنند و هیچ داده‌ای به اینترنت ارسال نمی‌شود.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    LocketListDivider(insetStart = 0.dp)
                    SettingSwitchRow("همگام‌سازی خودکار پس از تغییر و بازگشایی", settings.autoSyncEnabled, horizontalPadding = 0.dp) {
                        vm.settingsStore.update { s -> s.copy(autoSyncEnabled = it) }
                    }
                    LocketListDivider(insetStart = 0.dp)
                    SettingSwitchRow("فقط روی وای‌فای (مختص دستگاه)", settings.wifiOnlySync, horizontalPadding = 0.dp) {
                        vm.settingsStore.update { s -> s.copy(wifiOnlySync = it) }
                    }
                    Spacer(Modifier.height(8.dp))
                    FilledTonalButton(onClick = { vm.runMockSyncCycle() }, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (SupabaseConfig.isConfigured) "همگام‌سازی فوری با سرور"
                            else "آزمایش تخلیه صف رمزنگاری‌شده محلی (آزمایشی)"
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = { showSyncDiagnostics = true },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("settings_open_sync_diagnostics")
                    ) {
                        Icon(Icons.Rounded.Troubleshoot, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("جزئیات همگام‌سازی و قرنطینه")
                    }
                }
            }
        }

        // Account Management: grouped modern card with colored icon tiles and counts
        item {
            LocketSectionHeader("حساب، دستگاه‌ها و پشتیبان", accentColor = LocalLocketGlass.current.violetText)
        }
        item {
            AnimatedEntrance(delayMs = 110) {
                GroupedListCard {
                    if (profile?.role == AccountRole.MAIN_ADMIN) {
                        LocketListRow(
                            title = "دعوت‌نامه‌های یک‌بارمصرف",
                            subtitle = "صدور و ابطال کدهای دعوت ۳۰ روزه",
                            badgeText = PersianFormat.formatInt(invites.size),
                            badgeTint = LocalLocketGlass.current.violetText,
                            leading = { LocketIconTile(Icons.Rounded.PersonAdd, LocalLocketGlass.current.violetText, size = 38.dp, iconSize = 18.dp, cornerRadius = 12.dp) },
                            showChevron = true,
                            onClick = { showInviteDialog = true }
                        )
                        LocketListDivider(insetStart = 64.dp)
                    }
                    LocketListRow(
                        title = "دستگاه‌ها و نشست‌ها",
                        subtitle = "مدیریت و لغو دسترسی دستگاه‌های فعال",
                        badgeText = PersianFormat.formatInt(devices.size),
                        badgeTint = MaterialTheme.colorScheme.primary,
                        leading = { LocketIconTile(Icons.Rounded.Devices, MaterialTheme.colorScheme.primary, size = 38.dp, iconSize = 18.dp, cornerRadius = 12.dp) },
                        showChevron = true,
                        onClick = { showDevicesDialog = true }
                    )
                    LocketListDivider(insetStart = 64.dp)
                    LocketListRow(
                        title = "تغییر رمز عبور حساب",
                        subtitle = "به‌روزرسانی رمز ورود محلی",
                        leading = { LocketIconTile(Icons.Rounded.Key, LocalLocketGlass.current.amberText, size = 38.dp, iconSize = 18.dp, cornerRadius = 12.dp) },
                        showChevron = true,
                        onClick = { showChangePwDialog = true }
                    )
                    LocketListDivider(insetStart = 64.dp)
                    LocketListRow(
                        title = "تغییر پین روزانه",
                        subtitle = "تغییر پین ۴ یا ۶ رقمی بدون تغییر داده‌ها",
                        leading = { LocketIconTile(Icons.Rounded.Pin, LocalLocketGlass.current.cyanText, size = 38.dp, iconSize = 18.dp, cornerRadius = 12.dp) },
                        showChevron = true,
                        onClick = { showChangePinDialog = true }
                    )
                    LocketListDivider(insetStart = 64.dp)
                    LocketListRow(
                        title = "پشتیبان‌گیری و بازیابی رمزنگاری‌شده",
                        subtitle = "ذخیره یا بازیابی فایل رمزنگاری‌شده با پیش‌نمایش",
                        leading = { LocketIconTile(Icons.Rounded.Backup, LocalLocketGlass.current.mintText, size = 38.dp, iconSize = 18.dp, cornerRadius = 12.dp) },
                        showChevron = true,
                        onClick = { showBackupDialog = true }
                    )
                }
            }
        }

        // 6: App Lock Header
        item {
            LocketSectionHeader("قفل برنامه و امنیت دستگاه", accentColor = LocalLocketGlass.current.amberText)
        }
        // 7: App Lock Settings (PIN-gated, calm grouped layout)
        item {
            GroupedListCard {
                SettingSwitchRow(
                    "بازگشایی با اثر انگشت",
                    settings.fingerprintEnabled,
                    horizontalPadding = 16.dp
                ) { wantOn ->
                    showPinGateForLock = {
                        if (wantOn) enrollBiometric() else vm.disableFingerprint()
                    }
                }
                LocketListDivider(insetStart = 16.dp)
                SettingSwitchRow(
                    "مسدودسازی اسکرین‌شات و ضبط صفحه",
                    settings.screenProtectionEnabled,
                    horizontalPadding = 16.dp
                ) { wantOn ->
                    if (!wantOn) {
                        showPinGateForLock = {
                            vm.settingsStore.update { it.copy(screenProtectionEnabled = false) }
                        }
                    } else {
                        vm.settingsStore.update { it.copy(screenProtectionEnabled = true) }
                    }
                }
                LocketListDivider(insetStart = 16.dp)
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text("قفل خودکار پس از:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    val lockMinutes = listOf(0, 1, 5, 15)
                    LiquidSegmentedControl(
                        options = listOf("فوری", "۱ د", "۵ د", "۱۵ د"),
                        selectedIndex = lockMinutes.indexOf(settings.autoLockMinutes).coerceAtLeast(0),
                        onSelect = { idx ->
                            val min = lockMinutes[idx]
                            showPinGateForLock = {
                                vm.pinLock.autoLockMinutes = min
                                vm.settingsStore.update { it.copy(autoLockMinutes = min) }
                            }
                        }
                    )
                }
                LocketListDivider(insetStart = 16.dp)
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text("پاک‌سازی خودکار حافظه کپی:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    val clipSecs = listOf(10, 30, 60)
                    LiquidSegmentedControl(
                        options = clipSecs.map { "${PersianFormat.formatInt(it)} ثانیه" },
                        selectedIndex = clipSecs.indexOf(settings.clipboardClearSeconds).coerceAtLeast(1),
                        onSelect = { idx ->
                            val sec = clipSecs[idx]
                            vm.settingsStore.update { it.copy(clipboardClearSeconds = sec) }
                        }
                    )
                }
            }
        }

        // 8: Permissions header
        // H-13: permissions can be (re)requested after setup, in context,
        // with denied-state UI and a system-settings fallback.
        item {
            LocketSectionHeader("مجوزهای دستگاه", accentColor = LocalLocketGlass.current.cyanText)
        }
        // 9: Permissions section
        item {
            PermissionsSection(vm)
        }

        // 10: General Preferences header
        item {
            LocketSectionHeader("تنظیمات عمومی (مختص این دستگاه)", accentColor = LocalLocketGlass.current.mintText)
        }
        // 11: General Preferences grouped switches with hairline dividers
        item {
            GroupedListCard {
                SettingSwitchRow("مخفی کردن مبالغ و شماره‌ها", settings.hideAmounts, horizontalPadding = 16.dp) {
                    vm.updateSyncableSettings { s -> s.copy(hideAmounts = it) }
                }
                LocketListDivider(insetStart = 16.dp)
                SettingSwitchRow("پیشنهاد هوشمند دسته‌بندی", settings.autoCategorySuggestions, horizontalPadding = 16.dp) {
                    vm.updateSyncableSettings { s -> s.copy(autoCategorySuggestions = it) }
                }
                LocketListDivider(insetStart = 16.dp)
                SettingSwitchRow("تشخیص انتقال داخلی", settings.detectInternalTransfers, horizontalPadding = 16.dp) {
                    vm.updateSyncableSettings { s -> s.copy(detectInternalTransfers = it) }
                }
                LocketListDivider(insetStart = 16.dp)
                SettingSwitchRow("ساعت سکوت یادآورها (دارو معاف است)", settings.quietHoursEnabled, horizontalPadding = 16.dp) {
                    vm.updateSyncableSettings { s -> s.copy(quietHoursEnabled = it) }
                }
                LocketListDivider(insetStart = 16.dp)
                SettingSwitchRow(
                    "ردیابی پیامک و اعلان «لاکت فعال است»",
                    settings.smsTrackingEnabled,
                    horizontalPadding = 16.dp
                ) {
                    vm.setSmsTrackingEnabled(it)
                }
                LocketListDivider(insetStart = 16.dp)
                var showNotifRatesPicker by remember { mutableStateOf(false) }
                NotificationRatesSettingRow(
                    rateKey1 = settings.notifRateKey1,
                    rateKey2 = settings.notifRateKey2,
                    enabled = settings.smsTrackingEnabled,
                    horizontalPadding = 16.dp,
                    onClick = { showNotifRatesPicker = true }
                )
                if (showNotifRatesPicker) {
                    NotificationRatesPickerDialog(
                        initialKey1 = settings.notifRateKey1,
                        initialKey2 = settings.notifRateKey2,
                        onConfirm = { k1, k2 ->
                            showNotifRatesPicker = false
                            vm.setNotificationRateKeys(k1, k2)
                        },
                        onDismiss = { showNotifRatesPicker = false }
                    )
                }
            }
        }

        // 12: Category management header (deep link lands here!)
        // M-09: category management (add / rename / hide) — the repository
        // supported it but there was no UI at all.
        item {
            LocketSectionHeader(
                "دسته‌بندی‌های تراکنش",
                accentColor = LocalLocketGlass.current.cyanText
            )
        }
        // 13: Category management card
        item {
            CategoryManagementSection(
                categories = categories,
                onAdd = { name, kind -> vm.addCategory(name, kind) },
                onRename = { cat, name -> vm.renameCategory(cat, name) },
                onToggleHidden = { cat -> vm.toggleCategoryHidden(cat) }
            )
        }
        item {
            CategoryRulesSection(
                categories = categories,
                rulesJson = settings.categoryRulesJson,
                onAdd = { kw, catId -> vm.addCategoryRule(kw, catId) },
                onToggle = { id -> vm.toggleCategoryRule(id) },
                onDelete = { id -> vm.deleteCategoryRule(id) }
            )
        }

        // 14: Safe Lock Action + honest email recovery notice
        item {
            GlassCard {
                Text(
                    if (SupabaseConfig.isConfigured && !SupabaseConfig.EMAIL_VERIFICATION_ENABLED) {
                        "تأیید و بازیابی ایمیلی هنوز فعال نیست؛ در صورت فراموشی رمز حساب، از «کلید بازیابی» استفاده کنید."
                    } else if (!SupabaseConfig.isConfigured) {
                        "ایمیل تأیید و بازیابی ایمیلی هنوز فعال نیست چون سرور متصل نشده است؛ در صورت فراموشی رمز حساب، از «کلید بازیابی» استفاده کنید."
                    } else {
                        "در صورت فراموشی رمز حساب، می‌توانید از «کلید بازیابی» نیز استفاده کنید."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { vm.lockNow() },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Lock, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("قفل کردن فوری برنامه")
                }
            }
        }

        // 15: Separated Destructive Actions Zone
        item {
            GroupedListCard {
                LocketListRow(
                    title = "خروج از حساب روی این دستگاه",
                    subtitle = "اطلاعات رمزنگاری‌شده حساب برای ورود دوباره حفظ می‌شود",
                    leading = {
                        LocketIconTile(
                            Icons.Rounded.Logout,
                            MaterialTheme.colorScheme.error,
                            size = 36.dp,
                            iconSize = 18.dp,
                            cornerRadius = 11.dp
                        )
                    },
                    showChevron = false,
                    onClick = { showSignOutConfirm = true }
                )
                LocketListDivider(insetStart = 64.dp)
                LocketListRow(
                    title = "پاک‌سازی کامل داده‌های این دستگاه",
                    subtitle = "حذف دائم پایگاه داده محلی و خروج از حساب",
                    leading = {
                        LocketIconTile(
                            Icons.Rounded.DeleteForever,
                            MaterialTheme.colorScheme.error,
                            size = 36.dp,
                            iconSize = 18.dp,
                            cornerRadius = 11.dp
                        )
                    },
                    showChevron = false,
                    onClick = { showWipeConfirmStep = 1 }
                )
            }
        }

        // 16: Minimal Version & Active Modules Footer
        item {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    "لاکت نسخه ${PersianFormat.toPersianDigits(BuildConfig.VERSION_NAME)} • ماژول‌های فعال: ${PersianFormat.formatInt(vm.container.moduleRegistry.allModules().size)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                vm.container.moduleRegistry.allModules().filter { it.settingsSummaryFa != null }.forEach { mod ->
                    Text(
                        "${mod.titleFa}: ${mod.settingsSummaryFa}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f)
                    )
                }
            }
        }
    }

    if (showEditName) {
        var newName by remember { mutableStateOf(profile?.displayName.orEmpty()) }
        AlertDialog(
            onDismissRequest = { showEditName = false },
            shape = LocketDialogShape,
            title = { Text("ویرایش نام نمایشی", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    singleLine = true,
                    shape = com.example.ui.components.LocketFieldShape,
                    colors = com.example.ui.components.locketTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = { Button(onClick = { vm.updateProfileName(newName); showEditName = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("ذخیره") } },
            dismissButton = { TextButton(onClick = { showEditName = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("انصراف") } }
        )
    }

    if (showInviteDialog) {
        var email by remember { mutableStateOf("") }
        var createdCode by remember { mutableStateOf<String?>(null) }
        var err by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showInviteDialog = false },
            shape = LocketDialogShape,
            title = { Text("مدیریت دعوت‌نامه‌ها", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("هر کد دعوت یک‌بارمصرف، مختص ایمیل دعوت‌شده و دارای اعتبار ۳۰ روزه است.", style = MaterialTheme.typography.bodySmall)
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr
                    ) {
                        OutlinedTextField(
                            value = email,
                            onValueChange = { email = it; err = null },
                            label = {
                                androidx.compose.runtime.CompositionLocalProvider(
                                    androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl
                                ) { Text("ایمیل فرد دعوت‌شده") }
                            },
                            singleLine = true,
                            shape = com.example.ui.components.LocketFieldShape,
                            colors = com.example.ui.components.locketTextFieldColors(),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Email, autoCorrectEnabled = false
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Button(onClick = { vm.createInvite(email) { code, e -> createdCode = code; err = e?.userMessageFa } }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text("صدور کد دعوت")
                    }
                    createdCode?.let { code ->
                        GlassCard(padding = 10.dp) {
                            Text("کد ساخته‌شده (فقط یک‌بار نمایش):", style = MaterialTheme.typography.labelSmall)
                            LtrText(
                                code,
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontFamily = VazirmatnFamily,
                                    fontFeatureSettings = "tnum",
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.8.sp
                                )
                            )
                            TextButton(onClick = { vm.copySecret("کد دعوت", code) }) { Text("کپی کد") }
                        }
                    }
                    err?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    invites.forEach { inv ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f).padding(end = 6.dp)
                            ) {
                                LtrText(
                                    inv.invitedEmail,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Text(
                                    "(${if (inv.usedAt != null) "استفاده‌شده" else if (inv.revokedAt != null) "باطل" else "فعال"})",
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1
                                )
                            }
                            if (inv.usedAt == null && inv.revokedAt == null) {
                                TextButton(onClick = { vm.revokeInvite(inv.id) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("ابطال") }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showInviteDialog = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("بستن") } }
        )
    }

    if (showDevicesDialog) {
        var confirmRevoke by remember { mutableStateOf<com.example.core.account.DeviceSession?>(null) }
        var confirmSignOutOthers by remember { mutableStateOf(false) }
        var confirmCleanupOld by remember { mutableStateOf(false) }
        var renameTarget by remember { mutableStateOf<com.example.core.account.DeviceSession?>(null) }
        LaunchedEffect(showDevicesDialog) { vm.refreshDevices() }
        val activeCount = devices.count { it.revokedAt == null }
        val revokedCount = devices.count { it.revokedAt != null }
        val sessionClass = remember(devices) {
            com.example.core.account.DeviceSessionCleanup.classify(devices, System.currentTimeMillis())
        }
        AlertDialog(
            onDismissRequest = { showDevicesDialog = false },
            shape = LocketDialogShape,
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("دستگاه‌ها و نشست‌ها", fontWeight = FontWeight.Bold)
                        Text(
                            "${PersianFormat.formatInt(activeCount)} فعال • ${PersianFormat.formatInt(revokedCount)} لغوشده" +
                                if (sessionClass.hasCleanupTargets) " • ${PersianFormat.formatInt(sessionClass.cleanupTargetIds.size)} قدیمی/تکراری" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = { vm.refreshDevices() },
                        modifier = Modifier.testTag("refresh_devices_button")
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "به‌روزرسانی نشست‌ها")
                    }
                }
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (devices.isEmpty()) {
                        Text(
                            "هیچ نشستی ثبت نشده است.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (sessionClass.hasCleanupTargets) {
                        Button(
                            onClick = { confirmCleanupOld = true },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("cleanup_old_devices_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = LocalLocketGlass.current.warningColor
                            )
                        ) {
                            Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "پاک‌سازی نشست‌های قدیمی و تکراری (${PersianFormat.formatInt(sessionClass.cleanupTargetIds.size)})"
                            )
                        }
                    }
                    devices.sortedWith(
                        compareByDescending<com.example.core.account.DeviceSession> { it.isCurrent }
                            .thenBy { it.revokedAt != null }
                            .thenByDescending { it.lastSeenAt }
                    ).forEach { d ->
                        val isRevoked = d.revokedAt != null
                        val isStale = d.id in sessionClass.staleIds
                        val isDuplicate = d.id in sessionClass.duplicateIds
                        val platformIcon = when (d.platform.lowercase()) {
                            "android" -> Icons.Rounded.PhoneAndroid
                            "windows" -> Icons.Rounded.LaptopWindows
                            else -> Icons.Rounded.Devices
                        }
                        val platformLabel = when (d.platform.lowercase()) {
                            "android" -> "اندروید"
                            "windows" -> "ویندوز"
                            else -> "سایر"
                        }
                        val firstSeenText = if (d.firstSeenAt > 0L) {
                            "${JalaliCalendar.fromEpochMillis(d.firstSeenAt).formatLong()} • ${JalaliCalendar.formatTime(d.firstSeenAt)}"
                        } else "—"
                        val lastSeenText = if (d.lastSeenAt > 0L) {
                            "${JalaliCalendar.relativeDayLabel(d.lastSeenAt)} • ${JalaliCalendar.formatTime(d.lastSeenAt)}"
                        } else "—"
                        GlassCard(padding = 12.dp) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                LocketIconTile(
                                    icon = platformIcon,
                                    tint = if (isRevoked) MaterialTheme.colorScheme.outline
                                    else if (d.isCurrent) LocalLocketGlass.current.depositColor
                                    else if (isStale || isDuplicate) LocalLocketGlass.current.warningColor
                                    else MaterialTheme.colorScheme.primary,
                                    size = 38.dp,
                                    iconSize = 19.dp,
                                    cornerRadius = 12.dp
                                )
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        d.deviceName,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            platformLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        if (d.isCurrent) {
                                            LocketBadgePill(
                                                text = "همین گوشی",
                                                tint = LocalLocketGlass.current.depositColor
                                            )
                                        }
                                        LocketBadgePill(
                                            text = if (isRevoked) "لغوشده" else "فعال",
                                            tint = if (isRevoked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    if (isStale || isDuplicate) {
                                        Spacer(Modifier.height(2.dp))
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            if (isDuplicate) {
                                                LocketBadgePill(
                                                    text = "تکراری",
                                                    tint = LocalLocketGlass.current.warningColor
                                                )
                                            }
                                            if (isStale) {
                                                LocketBadgePill(
                                                    text = "قدیمی (۳۰+ روز)",
                                                    tint = LocalLocketGlass.current.warningColor
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            LocketListDivider(insetStart = 0.dp)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "اولین ورود: $firstSeenText",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "آخرین فعالیت: $lastSeenText",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (!isRevoked) {
                                Spacer(Modifier.height(4.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)
                                ) {
                                    TextButton(
                                        onClick = { renameTarget = d },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text("تغییر نام")
                                    }
                                    TextButton(
                                        onClick = { confirmRevoke = d },
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("revoke_device_${d.id}")
                                    ) {
                                        Text(
                                            if (d.isCurrent) "لغو همین نشست" else "لغو دسترسی",
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (devices.any { !it.isCurrent && it.revokedAt == null }) {
                        OutlinedButton(
                            onClick = { confirmSignOutOthers = true },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("revoke_other_devices_button")
                        ) {
                            Text("خروج از سایر دستگاه‌ها", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showDevicesDialog = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("بستن") } }
        )
        confirmRevoke?.let { target ->
            AlertDialog(
                onDismissRequest = { confirmRevoke = null },
                shape = LocketDialogShape,
                title = {
                    Text(
                        if (target.isCurrent) "لغو دسترسی همین گوشی؟" else "لغو دسترسی دستگاه؟",
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    Text(
                        if (target.isCurrent)
                            "با لغو این نشست، برنامه بلافاصله قفل می‌شود و این گوشی دیگر نمی‌تواند با سرور همگام‌سازی کند."
                        else
                            "آیا مطمئن هستید که می‌خواهید دسترسی «${target.deviceName}» را لغو کنید؟ این دستگاه بلافاصله دسترسی همگام‌سازی را از دست می‌دهد."
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            vm.revokeDevice(target.id)
                            confirmRevoke = null
                            if (target.isCurrent) showDevicesDialog = false
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text("لغو دسترسی") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmRevoke = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text("انصراف") }
                }
            )
        }
        if (confirmCleanupOld) {
            AlertDialog(
                onDismissRequest = { confirmCleanupOld = false },
                shape = LocketDialogShape,
                title = { Text("پاک‌سازی نشست‌های قدیمی و تکراری؟", fontWeight = FontWeight.Bold) },
                text = {
                    Text(
                        "${PersianFormat.formatInt(sessionClass.cleanupTargetIds.size)} نشست قدیمی (بیش از ۳۰ روز بدون فعالیت) یا تکراری لغو می‌شوند. همین گوشی و نشست‌های تازه فعال حفظ خواهند شد."
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            vm.cleanupOldDevices(sessionClass.cleanupTargetIds.toList())
                            confirmCleanupOld = false
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = LocalLocketGlass.current.warningColor),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text("پاک‌سازی") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmCleanupOld = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("انصراف") }
                }
            )
        }
        if (confirmSignOutOthers) {
            AlertDialog(
                onDismissRequest = { confirmSignOutOthers = false },
                shape = LocketDialogShape,
                title = { Text("خروج از سایر دستگاه‌ها؟", fontWeight = FontWeight.Bold) },
                text = { Text("دسترسی همه دستگاه‌های فعال به‌جز همین گوشی بلافاصله لغو می‌شود.") },
                confirmButton = {
                    Button(
                        onClick = {
                            vm.signOutEverywhere()
                            confirmSignOutOthers = false
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text("لغو سایر دستگاه‌ها") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmSignOutOthers = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("انصراف") }
                }
            )
        }
        renameTarget?.let { target ->
            var newName by remember(target.id) { mutableStateOf(target.deviceName) }
            AlertDialog(
                onDismissRequest = { renameTarget = null },
                shape = LocketDialogShape,
                title = { Text("تغییر نام دستگاه", fontWeight = FontWeight.Bold) },
                text = {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("نام دستگاه") },
                        singleLine = true,
                        shape = com.example.ui.components.LocketFieldShape,
                        colors = com.example.ui.components.locketTextFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val trimmed = newName.trim()
                            if (trimmed.isNotEmpty()) {
                                vm.renameDevice(target.id, trimmed)
                                renameTarget = null
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text("ذخیره") }
                },
                dismissButton = {
                    TextButton(onClick = { renameTarget = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text("انصراف") }
                }
            )
        }
    }

    if (showChangePwDialog) {
        var cur by remember { mutableStateOf("") }
        var next by remember { mutableStateOf("") }
        var err by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showChangePwDialog = false },
            shape = LocketDialogShape,
            title = { Text("تغییر رمز عبور حساب", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SecretTextField(value = cur, onValueChange = { cur = it }, label = "رمز عبور فعلی", modifier = Modifier.fillMaxWidth())
                    SecretTextField(value = next, onValueChange = { next = it }, label = "رمز عبور جدید", modifier = Modifier.fillMaxWidth())
                    err?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                Button(onClick = { vm.changePassword(cur, next) { e -> if (e == null) showChangePwDialog = false else err = e.userMessageFa } }, modifier = Modifier.heightIn(min = 48.dp)) { Text("تغییر رمز") }
            },
            dismissButton = { TextButton(onClick = { showChangePwDialog = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("انصراف") } }
        )
    }

    if (showChangePinDialog) {
        var oldPin by remember { mutableStateOf("") }
        var newPin by remember { mutableStateOf("") }
        var confirmPin by remember { mutableStateOf("") }
        var err by remember { mutableStateOf<String?>(null) }
        var busy by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!busy) showChangePinDialog = false },
            shape = LocketDialogShape,
            title = { Text("تغییر پین روزانه", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = oldPin,
                                onValueChange = { oldPin = PersianFormat.toLatinDigits(it).filter(Char::isDigit).take(6); err = null },
                                label = {
                                    androidx.compose.runtime.CompositionLocalProvider(
                                        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl
                                    ) { Text("پین فعلی") }
                                },
                                shape = com.example.ui.components.LocketFieldShape,
                                colors = com.example.ui.components.locketTextFieldColors(),
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = newPin,
                                onValueChange = { newPin = PersianFormat.toLatinDigits(it).filter(Char::isDigit).take(6); err = null },
                                label = {
                                    androidx.compose.runtime.CompositionLocalProvider(
                                        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl
                                    ) { Text("پین جدید (۴ یا ۶ رقم)") }
                                },
                                shape = com.example.ui.components.LocketFieldShape,
                                colors = com.example.ui.components.locketTextFieldColors(),
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = confirmPin,
                                onValueChange = { confirmPin = PersianFormat.toLatinDigits(it).filter(Char::isDigit).take(6); err = null },
                                label = {
                                    androidx.compose.runtime.CompositionLocalProvider(
                                        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl
                                    ) { Text("تکرار پین جدید") }
                                },
                                shape = com.example.ui.components.LocketFieldShape,
                                colors = com.example.ui.components.locketTextFieldColors(),
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                    err?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                Button(
                    enabled = !busy,
                    onClick = {
                        if (newPin != confirmPin) {
                            err = "پین جدید و تکرار آن یکسان نیستند."
                        } else {
                            busy = true
                            vm.changePin(oldPin, newPin) { e ->
                                busy = false
                                if (e == null) showChangePinDialog = false else err = e.userMessageFa
                            }
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("ثبت پین جدید") }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { showChangePinDialog = false }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("انصراف")
                }
            }
        )
    }

    if (showSyncDiagnostics) {
        SyncDiagnosticsSheet(vm = vm, onDismiss = { showSyncDiagnostics = false })
    }

    if (showBackupDialog) {
        val scope = rememberCoroutineScope()
        var mode by remember { mutableIntStateOf(0) } // 0 = export, 1 = restore
        var pass by remember { mutableStateOf("") }
        var exportedText by remember { mutableStateOf<String?>(null) }
        var restoreInput by remember { mutableStateOf("") }
        var preview by remember { mutableStateOf<com.example.core.backup.BackupPreview?>(null) }
        var verifyReport by remember { mutableStateOf<com.example.core.backup.BackupVerifyReport?>(null) }
        var err by remember { mutableStateOf<String?>(null) }
        var busy by remember { mutableStateOf(false) }

        val createFileLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/octet-stream")
        ) { uri ->
            vm.clearExternalActivityExemption()
            val content = exportedText
            if (uri != null && content != null) {
                scope.launch(Dispatchers.IO) {
                    val ok = runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(content.toByteArray(Charsets.UTF_8))
                            out.flush()
                        } ?: error("Cannot open output stream")
                    }.isSuccess
                    withContext(Dispatchers.Main) {
                        if (ok) vm.emitToast("فایل پشتیبان رمزنگاری‌شده با موفقیت ذخیره شد.")
                        else err = "ذخیره فایل پشتیبان ناموفق بود."
                    }
                }
            }
        }

        val openFileLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            vm.clearExternalActivityExemption()
            if (uri != null) {
                scope.launch(Dispatchers.IO) {
                    // L-04: already on IO; add the hard size cap so a huge
                    // picked file cannot exhaust memory.
                    val result = runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            com.example.core.util.PickedFileReader.readTextLimited(
                                input,
                                com.example.core.util.PickedFileReader.MAX_BACKUP_BYTES
                            )
                        } ?: error("Cannot open input stream")
                    }
                    withContext(Dispatchers.Main) {
                        result.onSuccess { text ->
                            restoreInput = text
                            preview = null
                            err = null
                            vm.emitToast("فایل پشتیبان بارگذاری شد.")
                        }.onFailure { e ->
                            err = if (e is com.example.core.util.PickedFileReader.FileTooLargeException) {
                                "فایل پشتیبان بیش از حد بزرگ است."
                            } else {
                                "خواندن فایل پشتیبان ناموفق بود."
                            }
                        }
                    }
                }
            }
        }

        AlertDialog(
            onDismissRequest = { if (!busy) showBackupDialog = false },
            shape = LocketDialogShape,
            title = { Text("پشتیبان رمزنگاری‌شده", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LiquidSegmentedControl(
                        options = listOf("ساخت پشتیبان", "بازیابی"),
                        selectedIndex = mode,
                        onSelect = { mode = it; err = null; preview = null }
                    )
                    Text("فایل پشتیبان (نسخه ۲) با رمز جداگانه رمزنگاری می‌شود و شامل تمام حساب‌ها، تراکنش‌ها، یادداشت‌ها، یادآورها، بدهی‌ها، پرداخت‌ها و گاوصندوق است (بدون پین، کلید دستگاه یا پیامک خام).", style = MaterialTheme.typography.bodySmall)
                    val lastBackupLabel = if (settings.lastBackupAtMillis > 0L) {
                        formatRelativeOrJalali(settings.lastBackupAtMillis)
                    } else {
                        "هنوز پشتیبانی ساخته نشده است"
                    }
                    Text(
                        "آخرین پشتیبان محلی: $lastBackupLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SecretTextField(value = pass, onValueChange = { pass = it; err = null; verifyReport = null }, label = "رمز فایل پشتیبان (حداقل ۶ نویسه)", modifier = Modifier.fillMaxWidth())
                    AnimatedContent(
                        targetState = mode,
                        transitionSpec = {
                            (fadeIn(LocketMotion.smoothTween(190, animationsEnabled)) +
                                expandVertically(LocketMotion.fluidSpring(animationsEnabled))) togetherWith
                                (fadeOut(LocketMotion.exitTween(110, animationsEnabled)) +
                                    shrinkVertically(LocketMotion.exitTween(130, animationsEnabled))) using
                                SizeTransform(clip = false)
                        },
                        label = "backup_dialog_mode"
                    ) { activeMode ->
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (activeMode == 0) {
                                AnimatedVisibility(
                                    visible = exportedText != null,
                                    enter = expandVertically(LocketMotion.fluidSpring(animationsEnabled)) + fadeIn(LocketMotion.smoothTween(180, animationsEnabled)),
                                    exit = shrinkVertically(LocketMotion.exitTween(130, animationsEnabled)) + fadeOut(LocketMotion.exitTween(100, animationsEnabled))
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        val readyLen = exportedText?.length ?: 0
                                        Text("پشتیبان رمزنگاری‌شده آماده است (${PersianFormat.formatInt(readyLen)} نویسه).", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                                        Button(
                                            onClick = {
                                                val today = JalaliCalendar.today()
                                                vm.markExternalActivityLaunched(com.example.ui.ExternalActivityKind.FILE_PICKER)
                                                createFileLauncher.launch("locket-backup-${today.year}-${today.month}-${today.day}.locketbak")
                                            },
                                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                        ) {
                                            Icon(Icons.Rounded.Save, null, Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("ذخیره به‌عنوان فایل پشتیبان")
                                        }
                                        TextButton(onClick = { exportedText?.let { vm.copySecret("پشتیبان لاکت", it) } }, modifier = Modifier.heightIn(min = 48.dp)) { Text("کپی متن رمزنگاری‌شده (گزینه اضافی)") }
                                    }
                                }
                            } else {
                                OutlinedButton(
                                    onClick = {
                                        vm.markExternalActivityLaunched(com.example.ui.ExternalActivityKind.FILE_PICKER)
                                        openFileLauncher.launch(arrayOf("*/*"))
                                    },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Rounded.FileOpen, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("انتخاب فایل پشتیبان (.locketbak)")
                                }
                                OutlinedTextField(
                                    value = restoreInput,
                                    onValueChange = { restoreInput = it; preview = null; err = null },
                                    label = { Text("یا جای‌گذاری متن رمزنگاری‌شده") },
                                    shape = com.example.ui.components.LocketFieldShape,
                                    colors = com.example.ui.components.locketTextFieldColors(),
                                    minLines = 2,
                                    maxLines = 5,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedButton(
                                    enabled = !busy && restoreInput.isNotBlank() && pass.length >= 6,
                                    onClick = {
                                        busy = true
                                        err = null
                                        vm.verifyBackupIntegrityAsync(restoreInput, pass) { report ->
                                            busy = false
                                            verifyReport = report
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("backup_verify_integrity")
                                ) {
                                    Icon(Icons.Rounded.VerifiedUser, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("بررسی سلامت فایل (بدون تغییر داده)")
                                }
                                verifyReport?.let { rep ->
                                    val glass = LocalLocketGlass.current
                                    GlassCard(padding = 10.dp) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                if (rep.valid) Icons.Rounded.Verified else Icons.Rounded.ErrorOutline,
                                                contentDescription = null,
                                                tint = if (rep.valid) glass.depositColor else MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Text(
                                                if (rep.valid) "فایل پشتیبان سالم است (${PersianFormat.formatInt(rep.totalRecords)} رکورد، نسخه ${PersianFormat.formatInt(rep.formatVersion)})."
                                                else rep.issuesFa.joinToString("\n"),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (rep.valid) glass.depositColor else MaterialTheme.colorScheme.error
                                            )
                                        }
                                    }
                                }
                                AnimatedVisibility(
                                    visible = preview != null,
                                    enter = expandVertically(LocketMotion.fluidSpring(animationsEnabled)) + fadeIn(LocketMotion.smoothTween(190, animationsEnabled)),
                                    exit = shrinkVertically(LocketMotion.exitTween(130, animationsEnabled)) + fadeOut(LocketMotion.exitTween(100, animationsEnabled))
                                ) {
                                    preview?.let { p ->
                                        val totalItems = p.senderCount + p.bankAccountCount + p.categoryCount +
                                            p.transactionCount + p.noteCount + p.reminderCount + p.debtCount +
                                            p.debtPaymentCount + p.vaultCount + p.otherAssetCount
                                        GlassCard(padding = 10.dp) {
                                            Text("پیش‌نمایش پشتیبان (${p.accountDisplayName.ifBlank { "لاکت" }})", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                                            Text(
                                                "تعداد کل: ${PersianFormat.formatInt(totalItems)} مورد\n" +
                                                    "فرستنده: ${PersianFormat.formatInt(p.senderCount)} • حساب: ${PersianFormat.formatInt(p.bankAccountCount)} • دسته: ${PersianFormat.formatInt(p.categoryCount)}\n" +
                                                    "تراکنش: ${PersianFormat.formatInt(p.transactionCount)} • یادداشت: ${PersianFormat.formatInt(p.noteCount)} • یادآور: ${PersianFormat.formatInt(p.reminderCount)}\n" +
                                                    "بدهی/چک: ${PersianFormat.formatInt(p.debtCount)} • پرداخت: ${PersianFormat.formatInt(p.debtPaymentCount)} • گاوصندوق: ${PersianFormat.formatInt(p.vaultCount)} • سایر دارایی‌ها: ${PersianFormat.formatInt(p.otherAssetCount)}",
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    AnimatedVisibility(
                        visible = busy,
                        enter = expandVertically(LocketMotion.fluidSpring(animationsEnabled)) + fadeIn(LocketMotion.smoothTween(150, animationsEnabled)),
                        exit = shrinkVertically(LocketMotion.exitTween(120, animationsEnabled)) + fadeOut(LocketMotion.exitTween(100, animationsEnabled))
                    ) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    err?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                if (mode == 0) {
                    Button(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            err = null
                            vm.exportEncryptedBackup(pass) { txt, e ->
                                busy = false
                                exportedText = txt
                                err = e?.userMessageFa
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text("ساخت پشتیبان") }
                } else if (preview == null) {
                    Button(
                        enabled = !busy && restoreInput.isNotBlank() && pass.length >= 6,
                        onClick = {
                            busy = true
                            err = null
                            vm.previewBackupAsync(restoreInput, pass) { r ->
                                busy = false
                                when (r) {
                                    is com.example.core.util.AppResult.Ok -> { preview = r.value; err = null }
                                    is com.example.core.util.AppResult.Err -> err = r.error.userMessageFa
                                }
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text("بررسی پشتیبان") }
                } else {
                    Button(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            vm.restoreBackup(restoreInput, pass) { e ->
                                busy = false
                                if (e == null) showBackupDialog = false else err = e.userMessageFa
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text("تأیید بازیابی") }
                }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { showBackupDialog = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("بستن") } }
        )
    }

    showPinGateForLock?.let { onVerified ->
        var pin by remember { mutableStateOf("") }
        var err by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showPinGateForLock = null },
            shape = LocketDialogShape,
            title = { Text("تأیید پین", fontWeight = FontWeight.Bold) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr
                    ) {
                        OutlinedTextField(
                            value = pin,
                            onValueChange = { pin = PersianFormat.toLatinDigits(it).filter(Char::isDigit) },
                            label = {
                                androidx.compose.runtime.CompositionLocalProvider(
                                    androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl
                                ) { Text("پین فعلی") }
                            },
                            shape = com.example.ui.components.LocketFieldShape,
                            colors = com.example.ui.components.locketTextFieldColors(),
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.NumberPassword, autoCorrectEnabled = false
                            ),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    err?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        vm.verifyPinOnly(pin) { ok, e ->
                            if (ok) { onVerified(); showPinGateForLock = null } else err = e
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("تأیید") }
            },
            dismissButton = { TextButton(onClick = { showPinGateForLock = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text("انصراف") } }
        )
    }
    if (showSignOutConfirm) {
        AlertDialog(
            onDismissRequest = { showSignOutConfirm = false },
            shape = LocketDialogShape,
            title = { Text("خروج از حساب", fontWeight = FontWeight.Bold) },
            text = { Text("آیا مطمئن هستید که می‌خواهید از حساب روی این دستگاه خارج شوید؟ برای ورود مجدد به رمز عبور نیاز خواهید داشت.") },
            confirmButton = {
                Button(
                    onClick = {
                        showSignOutConfirm = false
                        vm.signOut()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("خروج") }
            },
            dismissButton = { TextButton(onClick = { showSignOutConfirm = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("انصراف") } }
        )
    }
    if (showWipeConfirmStep > 0) {
        AlertDialog(
            onDismissRequest = { showWipeConfirmStep = 0 },
            shape = LocketDialogShape,
            title = {
                AnimatedContent(
                    targetState = showWipeConfirmStep,
                    transitionSpec = {
                        fadeIn(LocketMotion.smoothTween(160, animationsEnabled)) togetherWith
                            fadeOut(LocketMotion.exitTween(100, animationsEnabled))
                    },
                    label = "wipe_step_title"
                ) { step ->
                    Text(
                        if (step == 1) "پاک‌سازی کامل داده‌ها" else "تأیید نهایی حذف",
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            text = {
                AnimatedContent(
                    targetState = showWipeConfirmStep,
                    transitionSpec = {
                        fadeIn(LocketMotion.smoothTween(180, animationsEnabled)) togetherWith
                            fadeOut(LocketMotion.exitTween(100, animationsEnabled)) using
                            SizeTransform(clip = false)
                    },
                    label = "wipe_step_body"
                ) { step ->
                    Text(
                        if (step == 1)
                            "این عملیات پایگاه‌داده رمزنگاری‌شده، پین و تمام کلیدهای این حساب روی این گوشی را پاک می‌کند. مطمئنید ابتدا پشتیبان گرفته‌اید؟"
                        else
                            "هشدار نهایی: این عمل غیرقابل بازگشت است و تمام داده‌های محلی پاک می‌شوند."
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (showWipeConfirmStep == 1) {
                            showWipeConfirmStep = 2
                        } else {
                            showWipeConfirmStep = 0
                            vm.wipeLocalAccountAndReset()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(if (showWipeConfirmStep == 1) "ادامه" else "حذف کامل") }
            },
            dismissButton = { TextButton(onClick = { showWipeConfirmStep = 0 }, modifier = Modifier.heightIn(min = 48.dp)) { Text("انصراف") } }
        )
    }
}
