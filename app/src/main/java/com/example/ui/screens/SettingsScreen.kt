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

    // M-07: settings deep links land on the right section (categories
    // section is LazyColumn item 11, right after the accounting toggles).
    LaunchedEffect(pendingLink) {
        when (pendingLink) {
            LocketDeepLink.SettingsCategories -> {
                listState.animateScrollToItem(11)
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
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 132.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            LocketHeaderBar(
                title = "تنظیمات و حساب",
                subtitle = "حریم خصوصی، ظاهر، همگام‌سازی و امنیت دستگاه"
            )
        }

        // Real Profile Card
        item {
            AnimatedEntrance(delayMs = 0) {
                GlassCard(elevated = true, accentTint = MaterialTheme.colorScheme.primary) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.linearGradient(
                                        listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary)
                                    )
                                )
                                .border(2.dp, Color.White.copy(alpha = 0.45f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(profile?.avatarInitial.orEmpty(), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 22.sp)
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                profile?.displayName.orEmpty(),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            LtrText(
                                profile?.email.orEmpty(),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = VazirmatnFamily, fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(2.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f))
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    if (profile?.role == AccountRole.MAIN_ADMIN) "مدیر اصلی (محلی)" else "عضو دعوت‌شده",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        IconButton(onClick = { showEditName = true }) { Icon(Icons.Rounded.Edit, "ویرایش نام") }
                    }
                }
            }
        }

        // Standard 3-way Appearance Card (System / Light / Dark)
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
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(modeIcon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        }
                        Column {
                            Text("ظاهر و پوسته", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text(modeHint, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    LiquidSegmentedControl(
                        options = modes.map { it.labelFa },
                        selectedIndex = modes.indexOf(activeMode).coerceAtLeast(0),
                        onSelect = { idx ->
                            vm.settingsStore.update { s -> s.copy(themeMode = modes[idx]) }
                        }
                    )
                }
            }
        }

        // Honest Sync Status Card
        item {
            AnimatedEntrance(delayMs = 65) {
                GlassCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.CloudOff, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            }
                            Text("وضعیت همگام‌سازی", color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        }
                        LocketBadgePill(
                            text = if (SupabaseConfig.isConfigured) "پیکربندی‌شده" else "آزمایشی محلی",
                            tint = if (SupabaseConfig.isConfigured) LocalLocketGlass.current.depositColor else LocalLocketGlass.current.warningColor
                        )
                    }
                    Spacer(Modifier.height(8.dp))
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
                    Spacer(Modifier.height(8.dp))
                    SettingSwitchRow("پردازش خودکار صف محلی پس از بازگشایی", settings.autoSyncEnabled) {
                        vm.settingsStore.update { s -> s.copy(autoSyncEnabled = it) }
                    }
                    SettingSwitchRow("فقط روی وای‌فای (مختص دستگاه)", settings.wifiOnlySync) {
                        vm.settingsStore.update { s -> s.copy(wifiOnlySync = it) }
                    }
                    Spacer(Modifier.height(6.dp))
                    FilledTonalButton(onClick = { vm.runMockSyncCycle() }, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text("آزمایش تخلیه صف رمزنگاری‌شده محلی (آزمایشی)")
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

        // App Lock Settings (PIN-gated!)
        item {
            GlassCard {
                Text("قفل برنامه (مختص همین دستگاه)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                SettingSwitchRow("بازگشایی با اثر انگشت", settings.fingerprintEnabled) { wantOn ->
                    showPinGateForLock = {
                        if (wantOn) enrollBiometric() else vm.disableFingerprint()
                    }
                }
                SettingSwitchRow("مسدودسازی اسکرین‌شات و ضبط صفحه", settings.screenProtectionEnabled, badge = "دستگاه", badgeTint = LocketColors.WarningAmberLight) { wantOn ->
                    vm.settingsStore.update { it.copy(screenProtectionEnabled = wantOn) }
                }
                Spacer(Modifier.height(6.dp))
                Text("قفل خودکار پس از:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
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
                Spacer(Modifier.height(10.dp))
                Text("پاک‌سازی خودکار حافظه کپی:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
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


        // H-13: permissions can be (re)requested after setup, in context,
        // with denied-state UI and a system-settings fallback.
        item {
            LocketSectionHeader("مجوزهای دستگاه", accentColor = LocalLocketGlass.current.cyanText)
        }
        item {
            PermissionsSection(vm)
        }

        // Synced vs Device-local Preferences with crisp badge pills
        item {
            LocketSectionHeader("تنظیمات عمومی", accentColor = LocalLocketGlass.current.mintText)
        }
        item {
            GlassCard {
                SettingSwitchRow("مخفی کردن مبالغ", settings.hideAmounts, badge = "محلی", badgeTint = LocalLocketGlass.current.amberText) {
                    vm.settingsStore.update { s -> s.copy(hideAmounts = it) }
                }
                SettingSwitchRow("پیشنهاد هوشمند دسته‌بندی", settings.autoCategorySuggestions, badge = "محلی", badgeTint = LocalLocketGlass.current.amberText) {
                    vm.settingsStore.update { s -> s.copy(autoCategorySuggestions = it) }
                }
                SettingSwitchRow("تشخیص انتقال داخلی", settings.detectInternalTransfers, badge = "محلی", badgeTint = LocalLocketGlass.current.amberText) {
                    vm.settingsStore.update { s -> s.copy(detectInternalTransfers = it) }
                }
                SettingSwitchRow("اعلان بی‌صدای تراکنش", settings.silentTransactionNotifications, badge = "محلی", badgeTint = LocalLocketGlass.current.amberText) {
                    vm.settingsStore.update { s -> s.copy(silentTransactionNotifications = it) }
                }
                SettingSwitchRow("ساعت سکوت یادآورها (دارو معاف است)", settings.quietHoursEnabled, badge = "محلی", badgeTint = LocalLocketGlass.current.amberText) {
                    vm.settingsStore.update { s -> s.copy(quietHoursEnabled = it) }
                }
                SettingSwitchRow("ردیابی پیامک و اعلان «لاکت فعال است»", settings.smsTrackingEnabled, badge = "دستگاه", badgeTint = LocalLocketGlass.current.amberText) {
                    vm.setSmsTrackingEnabled(it)
                }
            }
        }

        // M-09: category management (add / rename / hide) — the repository
        // supported it but there was no UI at all.
        item {
            LocketSectionHeader(
                "دسته‌بندی‌های تراکنش",
                accentColor = LocalLocketGlass.current.cyanText
            )
        }
        item {
            CategoryManagementSection(
                categories = categories,
                onAdd = { name, kind -> vm.addCategory(name, kind) },
                onRename = { cat, name -> vm.renameCategory(cat, name) },
                onToggleHidden = { cat -> vm.toggleCategoryHidden(cat) }
            )
        }

        // Honest Email Flow Info + Sign Out + Real Version Number
        item {
            GlassCard {
                Text(
                    "ایمیل تأیید و بازیابی ایمیلی هنوز فعال نیست چون سرور متصل نشده است؛ در صورت فراموشی رمز حساب، از «کلید بازیابی» استفاده کنید.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(onClick = { vm.lockNow() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Lock, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("قفل کردن فوری برنامه")
                }
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = { showSignOutConfirm = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("خروج از حساب روی این دستگاه", color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = { showWipeConfirmStep = 1 }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("پاک‌سازی کامل داده‌های این دستگاه", color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "لاکت نسخه ${PersianFormat.toPersianDigits(BuildConfig.VERSION_NAME)} • ماژول‌های فعال: ${PersianFormat.formatInt(vm.container.moduleRegistry.allModules().size)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                )
                Spacer(Modifier.height(6.dp))
                vm.container.moduleRegistry.allModules().filter { it.settingsSummaryFa != null }.forEach { mod ->
                    Text(
                        "• ${mod.titleFa}: ${mod.settingsSummaryFa}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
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
            text = { OutlinedTextField(value = newName, onValueChange = { newName = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { Button(onClick = { vm.updateProfileName(newName); showEditName = false }) { Text("ذخیره") } },
            dismissButton = { TextButton(onClick = { showEditName = false }) { Text("انصراف") } }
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
                    OutlinedTextField(
                        value = email, onValueChange = { email = it; err = null },
                        label = { Text("ایمیل فرد دعوت‌شده") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Email, autoCorrectEnabled = false
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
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
                            TextButton(onClick = { vm.copySecret("Invite", code) }) { Text("کپی کد") }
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
            confirmButton = { TextButton(onClick = { showInviteDialog = false }) { Text("بستن") } }
        )
    }

    if (showDevicesDialog) {
        AlertDialog(
            onDismissRequest = { showDevicesDialog = false },
            shape = LocketDialogShape,
            title = { Text("دستگاه‌ها و نشست‌ها", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    devices.forEach { d ->
                        GlassCard(padding = 10.dp) {
                            Text(d.deviceName + if (d.isCurrent) " (همین گوشی)" else "", fontWeight = FontWeight.Bold)
                            Text("آخرین فعالیت: ${JalaliCalendar.relativeDayLabel(d.lastSeenAt)} • ${if (d.revokedAt != null) "لغوشده" else "فعال"}", style = MaterialTheme.typography.labelSmall)
                            if (!d.isCurrent && d.revokedAt == null) {
                                TextButton(onClick = { vm.revokeDevice(d.id) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("لغو دسترسی", color = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                    OutlinedButton(onClick = { vm.signOutEverywhere() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text("خروج از سایر دستگاه‌ها")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showDevicesDialog = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("بستن") } }
        )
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
                    OutlinedTextField(
                        value = oldPin,
                        onValueChange = { oldPin = PersianFormat.toLatinDigits(it).filter(Char::isDigit).take(6); err = null },
                        label = { Text("پین فعلی") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = newPin,
                        onValueChange = { newPin = PersianFormat.toLatinDigits(it).filter(Char::isDigit).take(6); err = null },
                        label = { Text("پین جدید (۴ یا ۶ رقم)") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = confirmPin,
                        onValueChange = { confirmPin = PersianFormat.toLatinDigits(it).filter(Char::isDigit).take(6); err = null },
                        label = { Text("تکرار پین جدید") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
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

    if (showBackupDialog) {
        val scope = rememberCoroutineScope()
        var mode by remember { mutableIntStateOf(0) } // 0 = export, 1 = restore
        var pass by remember { mutableStateOf("") }
        var exportedText by remember { mutableStateOf<String?>(null) }
        var restoreInput by remember { mutableStateOf("") }
        var preview by remember { mutableStateOf<com.example.core.backup.BackupPreview?>(null) }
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
                    SecretTextField(value = pass, onValueChange = { pass = it; err = null }, label = "رمز فایل پشتیبان (حداقل ۶ نویسه)", modifier = Modifier.fillMaxWidth())
                    if (mode == 0) {
                        if (exportedText != null) {
                            Text("پشتیبان رمزنگاری‌شده آماده است (${PersianFormat.formatInt(exportedText!!.length)} نویسه).", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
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
                            TextButton(onClick = { vm.copySecret("Locket Backup", exportedText!!) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("کپی متن رمزنگاری‌شده (گزینه اضافی)") }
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
                            minLines = 2,
                            maxLines = 5,
                            modifier = Modifier.fillMaxWidth()
                        )
                        preview?.let { p ->
                            val totalItems = p.senderCount + p.bankAccountCount + p.categoryCount +
                                p.transactionCount + p.noteCount + p.reminderCount + p.debtCount + p.debtPaymentCount + p.vaultCount
                            GlassCard(padding = 10.dp) {
                                Text("پیش‌نمایش پشتیبان (${p.accountDisplayName.ifBlank { "لاکت" }})", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                                Text(
                                    "تعداد کل: ${PersianFormat.formatInt(totalItems)} مورد\n" +
                                        "فرستنده: ${PersianFormat.formatInt(p.senderCount)} • حساب: ${PersianFormat.formatInt(p.bankAccountCount)} • دسته: ${PersianFormat.formatInt(p.categoryCount)}\n" +
                                        "تراکنش: ${PersianFormat.formatInt(p.transactionCount)} • یادداشت: ${PersianFormat.formatInt(p.noteCount)} • یادآور: ${PersianFormat.formatInt(p.reminderCount)}\n" +
                                        "بدهی/چک: ${PersianFormat.formatInt(p.debtCount)} • پرداخت: ${PersianFormat.formatInt(p.debtPaymentCount)} • گاوصندوق: ${PersianFormat.formatInt(p.vaultCount)}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                    if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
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
                    OutlinedTextField(
                        value = pin,
                        onValueChange = { pin = PersianFormat.toLatinDigits(it).filter(Char::isDigit) },
                        label = { Text("پین فعلی") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.NumberPassword, autoCorrectEnabled = false
                        ),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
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
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("خروج") }
            },
            dismissButton = { TextButton(onClick = { showSignOutConfirm = false }) { Text("انصراف") } }
        )
    }
    if (showWipeConfirmStep > 0) {
        AlertDialog(
            onDismissRequest = { showWipeConfirmStep = 0 },
            shape = LocketDialogShape,
            title = {
                Text(
                    if (showWipeConfirmStep == 1) "پاک‌سازی کامل داده‌ها" else "تأیید نهایی حذف",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    if (showWipeConfirmStep == 1)
                        "این عملیات پایگاه‌داده رمزنگاری‌شده، پین و تمام کلیدهای این حساب روی این گوشی را پاک می‌کند. مطمئنید ابتدا پشتیبان گرفته‌اید؟"
                    else
                        "هشدار نهایی: این عمل غیرقابل بازگشت است و تمام داده‌های محلی پاک می‌شوند."
                )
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
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text(if (showWipeConfirmStep == 1) "ادامه" else "حذف کامل") }
            },
            dismissButton = { TextButton(onClick = { showWipeConfirmStep = 0 }) { Text("انصراف") } }
        )
    }
}

@Composable
private fun SettingSwitchRow(
    label: String,
    checked: Boolean,
    badge: String? = null,
    badgeTint: Color = MaterialTheme.colorScheme.primary,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clip(RoundedCornerShape(12.dp))
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f).padding(end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (badge != null) {
                LocketBadgePill(text = badge, tint = badgeTint)
            }
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}



/**
 * H-13: SMS / notification / exact-alarm permissions after setup.
 * Requests go through ActivityResult launchers with the scoped auto-lock
 * exemption (H-02), denied states are shown explicitly, and permanent
 * denial falls back to the system app-settings page.
 */
@Composable
private fun PermissionsSection(vm: LocketViewModel) {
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


/**
 * M-09: add / rename / hide transaction categories. Hidden categories keep
 * their history; they only disappear from pickers.
 */
@Composable
private fun CategoryManagementSection(
    categories: List<com.example.core.data.CategoryEntity>,
    onAdd: (String, String) -> Unit,
    onRename: (com.example.core.data.CategoryEntity, String) -> Unit,
    onToggleHidden: (com.example.core.data.CategoryEntity) -> Unit
) {
    var newName by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf("")
    }
    var newKind by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf("EXPENSE")
    }
    var renamingId by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }

    GlassCard {
        Text(
            "دسته‌بندی جدید",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = newName,
            onValueChange = { newName = it },
            label = { Text("نام دسته‌بندی") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("category_new_name")
        )
        Spacer(Modifier.height(8.dp))
        LiquidSegmentedControl(
            options = listOf("هزینه", "درآمد", "خنثی"),
            selectedIndex = listOf("EXPENSE", "INCOME", "NEUTRAL")
                .indexOf(newKind).coerceAtLeast(0),
            onSelect = { idx ->
                newKind = listOf("EXPENSE", "INCOME", "NEUTRAL")[idx]
            }
        )
        Spacer(Modifier.height(8.dp))
        FilledTonalButton(
            onClick = {
                if (newName.isNotBlank()) {
                    onAdd(newName.trim(), newKind)
                    newName = ""
                }
            },
            enabled = newName.isNotBlank(),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .testTag("category_add")
        ) { Text("افزودن دسته‌بندی") }

        if (categories.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = LocalLocketGlass.current.glassBorderSubtle)
            categories
                .sortedWith(compareBy({ it.kind }, { it.sortOrder }, { it.nameFa }))
                .forEach { cat ->
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                cat.nameFa,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (cat.hidden) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            )
                            Text(
                                when (cat.kind) {
                                    "INCOME" -> "درآمد"
                                    "NEUTRAL" -> "خنثی"
                                    else -> "هزینه"
                                } + if (cat.hidden) " • مخفی" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = {
                            renamingId = cat.id
                            renameText = cat.nameFa
                        }) {
                            Icon(
                                Icons.Rounded.Edit,
                                contentDescription = "تغییر نام ${cat.nameFa}"
                            )
                        }
                        TextButton(
                            onClick = { onToggleHidden(cat) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text(if (cat.hidden) "نمایش" else "مخفی") }
                    }
                }
        }
    }

    val renaming = categories.firstOrNull { it.id == renamingId }
    if (renaming != null) {
        AlertDialog(
            onDismissRequest = { renamingId = null },
            shape = LocketDialogShape,
            title = { Text("تغییر نام دسته‌بندی", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("نام جدید") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (renameText.isNotBlank()) onRename(renaming, renameText.trim())
                        renamingId = null
                    },
                    enabled = renameText.isNotBlank()
                ) { Text("ذخیره") }
            },
            dismissButton = {
                TextButton(onClick = { renamingId = null }) { Text("انصراف") }
            }
        )
    }
}
