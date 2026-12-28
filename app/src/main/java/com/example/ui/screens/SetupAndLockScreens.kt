package com.example.ui.screens

import android.Manifest
import android.app.AlarmManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.util.Money
import com.example.core.util.PersianFormat
import com.example.modules.accounting.IranianBanks
import com.example.ui.LocketViewModel
import com.example.ui.effectiveSetupStep
import com.example.ui.components.AnimatedEntrance
import com.example.ui.components.GlassCard
import com.example.ui.components.LiquidSegmentedControl
import com.example.ui.components.LocketAmbientBackground
import com.example.ui.components.LocketMarkBadge
import com.example.ui.components.LocketPrimaryButton
import com.example.ui.components.LtrText
import com.example.ui.components.ScreenCaptureProtectionEffect
import com.example.ui.components.SecretTextField
import com.example.ui.components.locketTextFieldColors
import com.example.ui.theme.VazirmatnFamily
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketColors
import com.example.ui.theme.LocketMotion
import kotlinx.coroutines.delay

/** Clean, spacious, Apple-grade 5-step onboarding wizard. */
@Composable
fun SetupWizardScreen(vm: LocketViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val hasAnyAccount by vm.hasAnyAccount.collectAsStateWithLifecycle()
    val pendingRecovery by vm.pendingRecoveryKey.collectAsStateWithLifecycle()
    val importProgress by vm.importProgress.collectAsStateWithLifecycle()
    val senders by vm.senders.collectAsStateWithLifecycle()
    val activeDek by vm.activeDek.collectAsStateWithLifecycle()
    // C-01: never render recovery/PIN/import steps without the in-memory
    // DEK (process death) — fall back to the account step for sign-in.
    val step = effectiveSetupStep(
        settings.setupStepIndex,
        settings.setupCompleted,
        hasDekInMemory = activeDek != null
    )

    val stepTitles = listOf(
        "دسترسی‌های پایه",
        "ساخت حساب",
        "کلید بازیابی امن",
        "تنظیم پین روزانه",
        "ورود پیامک بانکی"
    )

    LocketAmbientBackground {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(8.dp))
            LocketMarkBadge(size = 56.dp, animate = true)
            Spacer(Modifier.height(14.dp))
            Text(
                text = "راه‌اندازی لاکت",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "گام ${PersianFormat.formatInt(step + 1)} از ۵ • ${stepTitles[step]}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(18.dp))

            // Sleek centered pill step tracker
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.widthIn(max = 220.dp).fillMaxWidth()
            ) {
                for (i in 0..4) {
                    val active = i == step
                    val completed = i <= step
                    val weight by animateFloatAsState(
                        targetValue = if (active) 2.2f else 1f,
                        animationSpec = LocketMotion.pillSlideSpring(),
                        label = "step_weight_$i"
                    )
                    val color by animateColorAsState(
                        targetValue = if (completed) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f),
                        animationSpec = LocketMotion.snappySpring(),
                        label = "step_color_$i"
                    )
                    Box(
                        modifier = Modifier
                            .weight(weight)
                            .height(5.dp)
                            .clip(CircleShape)
                            .background(color)
                    )
                }
            }

            Spacer(Modifier.height(26.dp))

            AnimatedContent(
                targetState = step,
                transitionSpec = {
                    val forward = targetState > initialState
                    val slideIn = slideInHorizontally(LocketMotion.slideOffsetSpring()) {
                        if (forward) -it / 5 else it / 5
                    }
                    val slideOut = slideOutHorizontally(LocketMotion.slideOffsetSpring()) {
                        if (forward) it / 5 else -it / 5
                    }
                    (fadeIn(LocketMotion.smoothTween(220)) + slideIn + scaleIn(initialScale = 0.98f, animationSpec = LocketMotion.fluidSpring()))
                        .togetherWith(fadeOut(LocketMotion.smoothTween(150)) + slideOut + scaleOut(targetScale = 0.98f))
                },
                label = "setup_step",
                modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth()
            ) { currentStep ->
                when (currentStep) {
                    0 -> SetupPermissionsStep(vm, settings.batteryGuideConfirmed, settings.xiaomiAutostartConfirmed)
                    1 -> SetupAccountStep(vm, hasAnyAccount)
                    2 -> SetupRecoveryStep(vm, pendingRecovery)
                    3 -> SetupPinStep(vm)
                    else -> SetupImportStep(vm, importProgress, senders, settings.hideAmounts)
                }
            }
            // C-01: back navigation through the wizard (previously none, so
            // a dead-end step could not be escaped).
            if (step > 0) {
                Spacer(Modifier.height(12.dp))
                TextButton(
                    onClick = { vm.advanceSetupStep(step - 1) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("setup_back_button")
                ) {
                    Text("بازگشت به گام قبل", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SetupPermissionsStep(vm: LocketViewModel, batteryOk: Boolean, xiaomiOk: Boolean) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    fun checkSms(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    fun checkNotif(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun checkExactAlarm(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            runCatching { context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true }.getOrDefault(false)

    fun checkBatteryExempt(): Boolean =
        runCatching { context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true }.getOrDefault(false)

    var smsGranted by remember { mutableStateOf(checkSms()) }
    var notifGranted by remember { mutableStateOf(checkNotif()) }
    var exactAlarmGranted by remember { mutableStateOf(checkExactAlarm()) }
    var batteryExempt by remember { mutableStateOf(checkBatteryExempt()) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                smsGranted = checkSms()
                notifGranted = checkNotif()
                exactAlarmGranted = checkExactAlarm()
                val exemptNow = checkBatteryExempt()
                batteryExempt = exemptNow
                if (exemptNow && !batteryOk) {
                    vm.confirmBatteryGuide()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val smsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        smsGranted = results[Manifest.permission.RECEIVE_SMS] == true &&
            results[Manifest.permission.READ_SMS] == true
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notifGranted = granted || checkNotif()
    }
    val isXiaomi = remember {
        Build.MANUFACTURER.contains("xiaomi", true) ||
            Build.MANUFACTURER.contains("redmi", true) ||
            Build.MANUFACTURER.contains("poco", true)
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        AnimatedEntrance(delayMs = 0) {
            GlassCard(elevated = true, padding = 10.dp) {
                PermissionTile(
                    icon = Icons.Rounded.Sms,
                    tint = LocalLocketGlass.current.cyanText,
                    title = "پیامک‌های بانکی",
                    subtitle = if (smsGranted) "دسترسی غیرتهاجمی پیامک فعال شد" else "دریافت خودکار تراکنش‌ها بدون تأخیر پیامک",
                    actionLabel = if (smsGranted) "تأیید شد ✓" else "اجازه پیامک",
                    onAction = {
                        smsLauncher.launch(
                            arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)
                        )
                    }
                )
                HorizontalDivider(
                    color = LocalLocketGlass.current.glassBorderSubtle,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
                PermissionTile(
                    icon = Icons.Rounded.NotificationsActive,
                    tint = MaterialTheme.colorScheme.primary,
                    title = "اعلان‌ها و یادآورها",
                    subtitle = if (notifGranted) "مجوز اعلان توسط سیستم فعال است" else "نمایش بی‌صدای تراکنش و یادآور دارو",
                    actionLabel = if (notifGranted) "تأیید شد ✓" else "اجازه اعلان",
                    onAction = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            notifGranted = true
                        }
                    }
                )
                HorizontalDivider(
                    color = LocalLocketGlass.current.glassBorderSubtle,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
                PermissionTile(
                    icon = Icons.Rounded.Alarm,
                    tint = LocalLocketGlass.current.violetText,
                    title = "زنگ دقیق یادآور",
                    subtitle = if (exactAlarmGranted) "مجوز هشدار دقیق فعال است" else "هشدار به‌موقع در ساعت تنظیم‌شده",
                    actionLabel = if (exactAlarmGranted) "تأیید شد ✓" else "تنظیم",
                    onAction = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                    data = Uri.parse("package:${context.packageName}")
                                })
                            }
                        } else {
                            exactAlarmGranted = true
                        }
                    }
                )
                HorizontalDivider(
                    color = LocalLocketGlass.current.glassBorderSubtle,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
                PermissionTile(
                    icon = Icons.Rounded.BatteryChargingFull,
                    tint = LocalLocketGlass.current.mintText,
                    title = "اجرای پایدار پس‌زمینه",
                    subtitle = if (batteryExempt) "خارج از محدودیت باتری (تأیید سیستم)" else "در تنظیمات باتری، حالت بدون محدودیت را بزنید",
                    actionLabel = if (batteryExempt) "تأیید شد ✓" else "تنظیم",
                    onAction = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                data = Uri.parse("package:${context.packageName}")
                            })
                        }.onFailure {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                            }
                        }
                    }
                )
                if (isXiaomi) {
                    HorizontalDivider(
                        color = LocalLocketGlass.current.glassBorderSubtle,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                    PermissionTile(
                        icon = Icons.Rounded.Bolt,
                        tint = LocalLocketGlass.current.amberText,
                        title = "شروع خودکار شیائومی",
                        subtitle = if (xiaomiOk) "تأیید دستی کاربر (اندروید وضعیت را گزارش نمی‌دهد)" else "برای گوشی‌های Xiaomi / Redmi / POCO",
                        actionLabel = if (xiaomiOk) "تأیید دستی ✓" else "باز کردن",
                        onAction = {
                            runCatching {
                                context.startActivity(Intent().setClassName(
                                    "com.miui.securitycenter",
                                    "com.miui.permcenter.autostart.AutoStartManagementActivity"
                                ))
                            }.onFailure {
                                runCatching {
                                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                                }
                            }
                            vm.confirmXiaomiAutostart()
                        }
                    )
                }
            }
        }

        AnimatedEntrance(delayMs = 60) {
            GlassCard(padding = 14.dp) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.VerifiedUser,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Text(
                        text = "نسخه نصب مستقیم: گیرنده پیامک کاملاً غیرفعال (بدون توقف یا تأخیر برای برنامه پیامک گوشی) عمل می‌کند. در حالت قفل، پیامک‌ها به‌صورت رمزنگاری‌شده صف می‌شوند و کدهای OTP هرگز ذخیره نمی‌گردند. اشتراک‌گذاری و چسباندن متن نیز همچنان در دسترس است.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        AnimatedEntrance(delayMs = 110) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                LocketPrimaryButton(
                    text = "ادامه به ساخت حساب",
                    onClick = { vm.advanceSetupStep(1) },
                    modifier = Modifier.testTag("setup_next_permissions")
                )
                Spacer(Modifier.height(4.dp))
                TextButton(
                    onClick = { vm.deferPermissions() },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        "بعداً تنظیم می‌کنم",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }
}

@Composable
internal fun PermissionTile(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    actionLabel: String,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(tint.copy(alpha = 0.16f))
                .border(1.dp, tint.copy(alpha = 0.28f), RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(21.dp))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            // M-11: permission explanations wrap fully — maxLines=1 hid
            // exactly the text the user needs at large font scales.
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        FilledTonalButton(
            onClick = onAction,
            shape = RoundedCornerShape(14.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = tint.copy(alpha = 0.16f),
                // M-10: tint is now an AA text token in both themes.
                contentColor = tint
            ),
            modifier = Modifier.heightIn(min = 48.dp)
        ) {
            Text(actionLabel, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun SetupAccountStep(vm: LocketViewModel, hasAnyAccount: Boolean) {
    var isSignInMode by remember { mutableStateOf(false) }
    var displayName by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var inviteCode by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var showForgotPassword by remember { mutableStateOf(false) }
    val fieldColors = locketTextFieldColors()

    GlassCard(elevated = true, padding = 20.dp, modifier = Modifier.fillMaxWidth()) {
        LiquidSegmentedControl(
            options = listOf("ساخت حساب جدید", "ورود به حساب قبلی"),
            selectedIndex = if (isSignInMode) 1 else 0,
            onSelect = { idx ->
                isSignInMode = idx == 1
                errorText = null
            }
        )
        Spacer(Modifier.height(12.dp))
        Text(
            if (!hasAnyAccount && !isSignInMode)
                "اولین حساب «مدیر اصلی» می‌شود. داده‌ها روی گوشی رمزنگاری می‌شوند و فقط نسخه رمزنگاری‌شده‌شان همگام‌سازی می‌شود."
            else if (!isSignInMode)
                "برای ساخت حساب جدید، کد دعوت یک‌بارمصرف ۳۰ روزه از مدیر اصلی لازم است."
            else
                "با ایمیل و رمز عبور حساب لاکت خود وارد شوید.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(14.dp))
        AnimatedVisibility(visible = !isSignInMode) {
            Column {
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it; errorText = null },
                    label = { Text("نام نمایشی") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth().testTag("setup_display_name")
                )
                Spacer(Modifier.height(10.dp))
            }
        }
        OutlinedTextField(
            value = email,
            onValueChange = { email = it; errorText = null },
            label = { Text("ایمیل") },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            colors = fieldColors,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            modifier = Modifier.fillMaxWidth().testTag("setup_email")
        )
        Spacer(Modifier.height(10.dp))
        // H-07: password keyboard, autocorrect off, masked with reveal toggle.
        SecretTextField(
            value = password,
            onValueChange = { password = it; errorText = null },
            label = "رمز عبور (حداقل ۸ نویسه)",
            colors = fieldColors,
            modifier = Modifier.fillMaxWidth(),
            testTag = "setup_password"
        )
        AnimatedVisibility(visible = !isSignInMode && hasAnyAccount) {
            Column {
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = inviteCode,
                    onValueChange = { inviteCode = it; errorText = null },
                    label = { Text("کد دعوت مدیر اصلی") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    colors = fieldColors,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        if (errorText != null) {
            Spacer(Modifier.height(10.dp))
            Text(errorText.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(18.dp))
        LocketPrimaryButton(
            text = if (isSignInMode) "ورود" else "ساخت حساب و تولید کلید",
            enabled = !busy,
            busy = busy,
            onClick = {
                busy = true
                errorText = null
                if (isSignInMode) {
                    vm.signInLocalAccount(email, password) { err ->
                        busy = false
                        errorText = err?.userMessageFa
                    }
                } else {
                    vm.registerLocalAccount(displayName, email, password, inviteCode.takeIf { it.isNotBlank() }) { err ->
                        busy = false
                        errorText = err?.userMessageFa
                    }
                }
            },
            modifier = Modifier.testTag("setup_account_submit")
        )
        // H-10: forgot-password flow on the sign-in step (recovery key ->
        // new password -> new PIN -> DB access).
        if (isSignInMode) {
            Spacer(Modifier.height(4.dp))
            TextButton(
                onClick = { showForgotPassword = true },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .testTag("setup_forgot_password")
            ) {
                Text("رمز عبور را فراموش کرده‌ام", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (showForgotPassword) {
        ForgotPasswordDialog(
            initialEmail = email,
            onDismiss = { showForgotPassword = false },
            onSubmit = { forgotEmail, recoveryKey, newPassword, newPin, onErr ->
                vm.resetPasswordWithRecoveryKeyAndSetPin(
                    forgotEmail, recoveryKey, newPassword, newPin
                ) { err ->
                    if (err == null) showForgotPassword = false else onErr(err.userMessageFa)
                }
            }
        )
    }
}

/**
 * H-10: recovery-key password reset ending with a new PIN. Secrets are
 * held in remember (never saveable) and entered via [SecretTextField].
 */
@Composable
internal fun ForgotPasswordDialog(
    initialEmail: String,
    onDismiss: () -> Unit,
    onSubmit: (String, String, String, String, (String) -> Unit) -> Unit
) {
    var email by remember { mutableStateOf(initialEmail) }
    var recoveryKey by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        shape = com.example.ui.components.LocketDialogShape,
        title = { Text("بازیابی رمز عبور با کلید بازیابی", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "کلید بازیابی یک‌بارنمایش را وارد کنید، رمز عبور جدید بسازید و یک پین ۴ یا ۶ رقمی جدید انتخاب کنید. داده‌های رمزنگاری‌شده حفظ و پایگاه‌داده باز می‌شود.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it; errorText = null },
                    label = { Text("ایمیل") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Email, autoCorrectEnabled = false
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("forgot_email")
                )
                SecretTextField(
                    value = recoveryKey,
                    onValueChange = { recoveryKey = it; errorText = null },
                    label = "کلید بازیابی",
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "forgot_recovery_key"
                )
                SecretTextField(
                    value = newPassword,
                    onValueChange = { newPassword = it; errorText = null },
                    label = "رمز عبور جدید (حداقل ۸ نویسه)",
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "forgot_new_password"
                )
                SecretTextField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it; errorText = null },
                    label = "تکرار رمز عبور جدید",
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "forgot_confirm_password"
                )
                OutlinedTextField(
                    value = newPin,
                    onValueChange = {
                        newPin = PersianFormat.toLatinDigits(it).filter(Char::isDigit).take(6)
                        errorText = null
                    },
                    label = { Text("پین جدید (۴ یا ۶ رقم)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.NumberPassword, autoCorrectEnabled = false
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("forgot_new_pin")
                )
                OutlinedTextField(
                    value = confirmPin,
                    onValueChange = {
                        confirmPin = PersianFormat.toLatinDigits(it).filter(Char::isDigit).take(6)
                        errorText = null
                    },
                    label = { Text("تکرار پین جدید") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.NumberPassword, autoCorrectEnabled = false
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("forgot_confirm_pin")
                )
                errorText?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy,
                onClick = {
                    when {
                        email.isBlank() || recoveryKey.isBlank() ->
                            errorText = "ایمیل و کلید بازیابی را وارد کنید."
                        newPassword.length < 8 ->
                            errorText = "رمز عبور جدید باید حداقل ۸ نویسه باشد."
                        newPassword != confirmPassword ->
                            errorText = "رمز عبور جدید و تکرار آن یکسان نیستند."
                        newPin.length != 4 && newPin.length != 6 ->
                            errorText = "پین جدید باید دقیقاً ۴ یا ۶ رقم باشد."
                        newPin != confirmPin ->
                            errorText = "پین جدید و تکرار آن یکسان نیستند."
                        else -> {
                            busy = true
                            errorText = null
                            onSubmit(email, recoveryKey, newPassword, newPin) { err ->
                                busy = false
                                errorText = err
                            }
                        }
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp).testTag("forgot_submit")
            ) { Text("ثبت رمز و پین جدید") }
        },
        dismissButton = {
            TextButton(
                enabled = !busy,
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text("انصراف") }
        }
    )
}

@Composable
private fun SetupRecoveryStep(vm: LocketViewModel, recoveryKey: String?) {
    ScreenCaptureProtectionEffect(true)
    var savedChecked by remember { mutableStateOf(false) }

    GlassCard(elevated = true, padding = 20.dp, modifier = Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Key, null, tint = MaterialTheme.colorScheme.primary)
            }
            Column {
                Text("کلید بازیابی یک‌بارنمایش", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("اسکرین‌شات در این صفحه مسدود است", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "تمام اطلاعات سه ماژول با کلید اختصاصی حساب رمزنگاری می‌شوند. در صورت فراموشی رمز عبور، این کلید تنها راه بازگشایی داده‌هاست.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(14.dp))
        if (recoveryKey != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f))
                    .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                    .padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                LtrText(
                    text = recoveryKey,
                    fontFamily = VazirmatnFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    letterSpacing = 0.8.sp,
                    style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = { vm.copySecret("Locket Recovery Key", recoveryKey) },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.ContentCopy, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("کپی کلید بازیابی")
            }
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .toggleable(value = savedChecked, role = Role.Checkbox, onValueChange = { savedChecked = it })
                    .padding(horizontal = 4.dp, vertical = 6.dp)
            ) {
                Checkbox(checked = savedChecked, onCheckedChange = null)
                Spacer(Modifier.width(8.dp))
                Text("کلید بازیابی را در جای امن ذخیره کردم", style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(14.dp))
            LocketPrimaryButton(
                text = "ادامه به تنظیم پین",
                enabled = savedChecked,
                onClick = { vm.confirmRecoveryKeySaved() },
                modifier = Modifier.testTag("setup_recovery_confirm")
            )
        } else {
            Text(
                "کلید بازیابی در نشست قبلی نمایش داده شده یا برنامه از همین مرحله بازیابی شده است. می‌توانید به تنظیم پین و رمزنگاری پایگاه‌داده ادامه دهید.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(14.dp))
            LocketPrimaryButton(
                text = "ادامه به تنظیم پین",
                onClick = { vm.advanceSetupStep(3) }
            )
        }
    }
}

@Composable
private fun SetupPinStep(vm: LocketViewModel) {
    val context = LocalContext.current
    var pinLen by remember { mutableIntStateOf(4) }
    var firstPin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var isConfirming by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var showBiometricOffer by remember { mutableStateOf(false) }
    val currentValue = if (isConfirming) confirmPin else firstPin

    val biometricAvailable = remember(context) {
        BiometricManager.from(context).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }

    fun launchBiometricEnroll() {
        val activity = context as? FragmentActivity ?: run {
            vm.advanceSetupStep(4)
            return
        }
        val cipher = vm.prepareBiometricEnrollCipher() ?: run {
            vm.emitToast("سخت‌افزار اثر انگشت آماده نیست؛ می‌توانید بعداً از تنظیمات فعال کنید.")
            vm.advanceSetupStep(4)
            return
        }
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(context),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    result.cryptoObject?.cipher?.let { vm.enrollBiometricWithCipher(it) }
                    vm.advanceSetupStep(4)
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    vm.advanceSetupStep(4)
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("فعال‌سازی اثر انگشت لاکت")
            .setSubtitle("برای بازگشایی سریع‌تر و امن‌تر حساب")
            .setNegativeButtonText("بعداً")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()
        prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }

    if (showBiometricOffer) {
        GlassCard(elevated = true, padding = 20.dp, modifier = Modifier.fillMaxWidth()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    Icons.Rounded.Fingerprint,
                    contentDescription = "اثر انگشت",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(56.dp)
                )
                Text("ورود با اثر انگشت؟", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    "کلید رمزنگاری پایگاه‌داده با اثر انگشت سخت‌افزاری دستگاه محافظت می‌شود تا سریع‌تر وارد شوید.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                LocketPrimaryButton(
                    text = "فعال‌سازی اثر انگشت",
                    onClick = { launchBiometricEnroll() },
                    modifier = Modifier.testTag("setup_biometric_enroll")
                )
                TextButton(
                    onClick = { vm.advanceSetupStep(4) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text("فعلاً با پین ادامه می‌دهم", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        return
    }

    GlassCard(elevated = true, padding = 20.dp, modifier = Modifier.fillMaxWidth()) {
        Text("تنظیم پین ورود روزانه", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            "برای ورود سریع روزانه یک پین ۴ یا ۶ رقمی انتخاب کنید.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(14.dp))
        LiquidSegmentedControl(
            options = listOf("پین ۴ رقمی", "پین ۶ رقمی"),
            selectedIndex = if (pinLen == 6) 1 else 0,
            onSelect = { idx ->
                pinLen = if (idx == 1) 6 else 4
                firstPin = ""
                confirmPin = ""
                isConfirming = false
                errorText = null
            }
        )
        Spacer(Modifier.height(22.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
            modifier = Modifier.fillMaxWidth()
        ) {
            for (i in 0 until pinLen) {
                val filled = i < currentValue.length
                val scale by animateFloatAsState(
                    targetValue = if (filled) 1.25f else 1f,
                    animationSpec = LocketMotion.bouncySpring(),
                    label = "setup_pin_dot_$i"
                )
                val bg by animateColorAsState(
                    targetValue = if (filled) MaterialTheme.colorScheme.primary else Color.Transparent,
                    animationSpec = LocketMotion.snappySpring(),
                    label = "setup_pin_dot_bg_$i"
                )
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .scale(scale)
                        .clip(CircleShape)
                        .background(bg)
                        .border(2.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f), CircleShape)
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = currentValue,
            onValueChange = { v ->
                val digits = PersianFormat.toLatinDigits(v).filter(Char::isDigit).take(pinLen)
                if (isConfirming) confirmPin = digits else firstPin = digits
                errorText = null
            },
            label = { Text(if (isConfirming) "تکرار پین" else "پین جدید (${PersianFormat.formatInt(pinLen)} رقم)") },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            colors = locketTextFieldColors(),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.fillMaxWidth().testTag("setup_pin_input")
        )
        if (errorText != null) {
            Spacer(Modifier.height(8.dp))
            Text(errorText.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(18.dp))
        LocketPrimaryButton(
            text = if (isConfirming) "ثبت پین و ادامه" else "مرحله بعد (تکرار پین)",
            onClick = {
                if (!isConfirming) {
                    if (firstPin.length != pinLen) {
                        errorText = "پین باید دقیقاً ${PersianFormat.formatInt(pinLen)} رقم باشد."
                    } else {
                        isConfirming = true
                    }
                } else {
                    if (confirmPin != firstPin) {
                        errorText = "پین و تکرار آن یکسان نیستند."
                        confirmPin = ""
                    } else {
                        vm.setupPin(firstPin, advanceStep = !biometricAvailable) { err ->
                            if (err != null) {
                                errorText = err.userMessageFa
                            } else if (biometricAvailable) {
                                showBiometricOffer = true
                            }
                        }
                    }
                }
            },
            modifier = Modifier.testTag("setup_pin_submit")
        )
    }
}

@Composable
private fun SetupImportStep(
    vm: LocketViewModel,
    progress: com.example.modules.accounting.ImportProgress,
    senders: List<com.example.core.data.BankSenderEntity>,
    hideAmounts: Boolean
) {
    var senderName by remember { mutableStateOf("") }
    var rawText by remember { mutableStateOf("") }
    val pending = senders.filter { it.status == "PENDING" }
    val fieldColors = locketTextFieldColors()

    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        GlassCard(elevated = true, padding = 20.dp) {
            Text("کشف و ورود پیامک‌های بانکی", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(
                "پیامک‌های بانکی ۳ ماه اخیر را مستقیم از صندوق ورودی بخوانید یا متن پیامک جای‌گذاری کنید.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            FilledTonalButton(
                enabled = !progress.active,
                shape = RoundedCornerShape(14.dp),
                onClick = { vm.importLastThreeMonthsSms() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("setup_import_3m")
            ) {
                Icon(Icons.Rounded.Inbox, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("دریافت پیامک‌های ۳ ماه اخیر")
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = LocalLocketGlass.current.glassBorderSubtle)
            Spacer(Modifier.height(10.dp))
            Text(
                "یا جای‌گذاری دستی (گزینه اضافی):",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = senderName,
                onValueChange = { senderName = it },
                label = { Text("نام یا سرشماره فرستنده") },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = rawText,
                onValueChange = { rawText = it },
                label = { Text("متن پیامک‌ها (جدا شده با یک خط خالی)") },
                minLines = 3,
                maxLines = 5,
                shape = RoundedCornerShape(16.dp),
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            if (progress.active || progress.finished || progress.cancelled) {
                LinearProgressIndicator(
                    progress = { progress.percent / 100f },
                    modifier = Modifier.fillMaxWidth().height(7.dp).clip(CircleShape)
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "پردازش‌شده: ${PersianFormat.formatInt(progress.processed)} از ${PersianFormat.formatInt(progress.total)} • تراکنش جدید: ${PersianFormat.formatInt(progress.addedTransactions)}",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(6.dp))
            }
            if (progress.active) {
                OutlinedButton(
                    onClick = { vm.cancelSmsImport() },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text("لغو") }
            } else {
                OutlinedButton(
                    enabled = rawText.isNotBlank(),
                    shape = RoundedCornerShape(14.dp),
                    onClick = { vm.importSmsTextBlock(senderName, rawText) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text("بررسی متن جای‌گذاری‌شده") }
            }
        }

        pending.forEach { sender ->
            val bank = IranianBanks.byId(sender.bankId)
            GlassCard {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(bank.nameFa, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("فرستنده: ${sender.senderAddress} • ${PersianFormat.formatInt(sender.messageCount)} پیامک", style = MaterialTheme.typography.bodySmall)
                    sender.lastBalanceRial?.let { bal ->
                        Text("آخرین مانده: ${Money.formatTomanFromRial(bal, hideAmounts)}", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("کارت/حساب:", style = MaterialTheme.typography.labelSmall)
                        LtrText(
                            PersianFormat.formatMaskedCardTail(sender.maskedTail),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = VazirmatnFamily, fontFeatureSettings = "tnum", letterSpacing = 0.4.sp)
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        FilledTonalButton(onClick = { vm.approveSender(sender) }, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("تأیید") }
                        OutlinedButton(onClick = { vm.rejectSender(sender) }, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("رد") }
                    }
                }
            }
        }

        LocketPrimaryButton(
            text = "ورود به لاکت",
            onClick = { vm.finishSetup() },
            modifier = Modifier.testTag("setup_finish_button")
        )
    }
}

/** Secure App Lock Screen with crisp circular glass keypad, shake feedback, haptics, and biometric unlock. */
@Composable
fun LockScreen(vm: LocketViewModel) {
    ScreenCaptureProtectionEffect(true)
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val pinLen = vm.pinLock.pinLength
    var entered by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var showForgotDialog by remember { mutableStateOf(false) }
    var shakeTrigger by remember { mutableIntStateOf(0) }
    val shakeOffset = remember { Animatable(0f) }
    var lockoutSecs by remember { mutableIntStateOf(((vm.pinLock.remainingLockoutMs() + 999L) / 1000L).toInt()) }

    LaunchedEffect(shakeTrigger) {
        if (shakeTrigger > 0) {
            shakeOffset.snapTo(0f)
            shakeOffset.animateTo(
                targetValue = 0f,
                animationSpec = keyframes {
                    durationMillis = 340
                    -18f at 45
                    18f at 100
                    -14f at 160
                    12f at 220
                    -6f at 280
                    0f at 340
                }
            )
        }
    }

    LaunchedEffect(lockoutSecs) {
        if (lockoutSecs > 0) {
            delay(1000)
            lockoutSecs = ((vm.pinLock.remainingLockoutMs() + 999L) / 1000L).toInt()
        }
    }

    fun submitDigit(digit: String) {
        if (lockoutSecs > 0 || entered.length >= pinLen) return
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        errorMsg = null
        entered += digit
        if (entered.length == pinLen) {
            val attempt = entered
            vm.unlockWithPin(attempt) { ok, err ->
                if (!ok) {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    entered = ""
                    errorMsg = err
                    shakeTrigger++
                    lockoutSecs = ((vm.pinLock.remainingLockoutMs() + 999L) / 1000L).toInt()
                }
            }
        }
    }

    fun launchBiometric() {
        val activity = context as? FragmentActivity ?: return
        val accId = settings.activeAccountId ?: return
        val cipher = vm.prepareBiometricUnlockCipher(accId) ?: run {
            errorMsg = "اثر انگشت آماده نیست؛ لطفاً با پین وارد شوید."
            return
        }
        val executor = ContextCompat.getMainExecutor(context)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val authCipher = result.cryptoObject?.cipher
                    if (authCipher != null) {
                        vm.unlockWithBiometricCipher(authCipher) { ok, err ->
                            if (!ok) errorMsg = err
                        }
                    }
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    // Fallback gracefully to PIN
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("بازگشایی لاکت")
            .setSubtitle("با اثر انگشت کلید محلی دستگاه باز می‌شود")
            .setNegativeButtonText("ورود با پین")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()
        prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }

    val canShowBiometric = remember(settings.fingerprintEnabled) {
        settings.fingerprintEnabled &&
            BiometricManager.from(context).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }
    var autoPromptedBiometric by remember { mutableStateOf(false) }
    LaunchedEffect(canShowBiometric) {
        if (canShowBiometric && !autoPromptedBiometric && lockoutSecs == 0) {
            autoPromptedBiometric = true
            delay(250)
            launchBiometric()
        }
    }

    LocketAmbientBackground {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Spacer(Modifier.height(20.dp))
                LocketMarkBadge(size = 68.dp, animate = true)
                Text("لاکت قفل است", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text(
                    "پین ${PersianFormat.formatInt(pinLen)} رقمی خود را وارد کنید",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    modifier = Modifier.graphicsLayer { translationX = shakeOffset.value }
                ) {
                    for (i in 0 until pinLen) {
                        val filled = i < entered.length
                        val scale by animateFloatAsState(
                            targetValue = if (filled) 1.24f else 1f,
                            animationSpec = LocketMotion.bouncySpring(),
                            label = "pin_dot_$i"
                        )
                        val dotColor by animateColorAsState(
                            targetValue = when {
                                errorMsg != null && entered.isEmpty() -> MaterialTheme.colorScheme.error
                                filled -> MaterialTheme.colorScheme.primary
                                else -> Color.Transparent
                            },
                            animationSpec = LocketMotion.snappySpring(),
                            label = "pin_dot_color_$i"
                        )
                        val borderColor = if (errorMsg != null && entered.isEmpty())
                            MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
                        else
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
                        Box(
                            modifier = Modifier
                                .size(15.dp)
                                .scale(scale)
                                .clip(CircleShape)
                                .background(dotColor)
                                .border(1.5.dp, borderColor, CircleShape)
                        )
                    }
                }
                Box(modifier = Modifier.height(24.dp), contentAlignment = Alignment.Center) {
                    if (lockoutSecs > 0 || errorMsg != null) {
                        Text(
                            text = if (lockoutSecs > 0)
                                "قفل موقت: ${PersianFormat.formatInt(lockoutSecs)} ثانیه دیگر"
                            else errorMsg.orEmpty(),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            // H-11: keypad is always LTR (1-2-3), even in forced RTL.
            PinKeypad(
                canShowBiometric = canShowBiometric,
                onDigit = { submitDigit(it) },
                onBackspace = {
                    if (entered.isNotEmpty()) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        entered = entered.dropLast(1)
                    }
                },
                onBiometric = { launchBiometric() }
            )

            TextButton(
                onClick = { showForgotDialog = true },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("پین را فراموش کرده‌ام", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    if (showForgotDialog) {
        val accId = settings.activeAccountId
        val hasRecovery = accId != null && vm.pinLock.hasRecoveryWrappedKeys(accId)
        var mode by remember { mutableIntStateOf(if (hasRecovery) 0 else 1) } // 0=recover, 1=wipe
        var recoveryInput by remember { mutableStateOf("") }
        var newPin by remember { mutableStateOf("") }
        var confirmNewPin by remember { mutableStateOf("") }
        var wipeStepConfirm by remember { mutableStateOf(false) }
        var err by remember { mutableStateOf<String?>(null) }
        var busy by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { if (!busy) showForgotDialog = false },
            title = { Text("بازیابی یا پاک‌سازی قفل", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    LiquidSegmentedControl(
                        options = listOf("کلید بازیابی", "پاک‌سازی کامل"),
                        selectedIndex = mode,
                        onSelect = { mode = it; err = null; wipeStepConfirm = false }
                    )
                    if (mode == 0) {
                        Text(
                            if (hasRecovery)
                                "کلید بازیابی یک‌بارنمایش را وارد کنید و یک پین ۴ یا ۶ رقمی جدید بسازید. تمام داده‌های رمزنگاری‌شده حفظ می‌شوند."
                            else
                                "برای این حساب کلید بازیابی محلی ذخیره نشده است؛ برای حفظ اطلاعات می‌توانید پس از نصب مجدد از پشتیبان رمزنگاری‌شده استفاده کنید.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (hasRecovery) {
                            SecretTextField(
                                value = recoveryInput,
                                onValueChange = { recoveryInput = it; err = null },
                                label = "کلید بازیابی",
                                modifier = Modifier.fillMaxWidth(),
                                testTag = "lock_recovery_key_input"
                            )
                            OutlinedTextField(
                                value = newPin,
                                onValueChange = { newPin = PersianFormat.toLatinDigits(it).filter(Char::isDigit).take(6); err = null },
                                label = { Text("پین جدید (۴ یا ۶ رقم)") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = confirmNewPin,
                                onValueChange = { confirmNewPin = PersianFormat.toLatinDigits(it).filter(Char::isDigit).take(6); err = null },
                                label = { Text("تکرار پین جدید") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    } else {
                        Text(
                            if (!wipeStepConfirm)
                                "اگر هم پین و هم کلید بازیابی را فراموش کرده‌اید، تنها راه استفاده مجدد پاک‌سازی کامل داده‌های محلی این دستگاه است. این عمل قابل بازگشت نیست."
                            else
                                "تأیید نهایی: تمام تراکنش‌ها، یادداشت‌ها، یادآورها و کلیدهای این گوشی برای همیشه حذف می‌شوند.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    err?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                if (mode == 0 && hasRecovery) {
                    Button(
                        enabled = !busy && recoveryInput.isNotBlank() && (newPin.length == 4 || newPin.length == 6),
                        onClick = {
                            if (newPin != confirmNewPin) {
                                err = "پین جدید و تکرار آن یکسان نیستند."
                            } else {
                                busy = true
                                err = null
                                vm.recoverWithKeyAndSetNewPin(recoveryInput, newPin) { e ->
                                    busy = false
                                    if (e == null) showForgotDialog = false else err = e.userMessageFa
                                }
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text("بازگشایی و ثبت پین") }
                } else if (mode == 1) {
                    Button(
                        onClick = {
                            if (!wipeStepConfirm) {
                                wipeStepConfirm = true
                            } else {
                                showForgotDialog = false
                                vm.wipeLocalAccountAndReset()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text(if (!wipeStepConfirm) "ادامه پاک‌سازی" else "تأیید حذف کامل") }
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { showForgotDialog = false }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("بستن")
                }
            }
        )
    }
}

/**
 * H-11: numeric PIN keypad forced to LayoutDirection.Ltr so rows render
 * 1-2-3 / 4-5-6 / 7-8-9 left-to-right inside the RTL lock screen.
 */
@Composable
internal fun PinKeypad(
    canShowBiometric: Boolean,
    onDigit: (String) -> Unit,
    onBackspace: () -> Unit,
    onBiometric: () -> Unit
) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"))
            rows.forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                    row.forEach { digit ->
                        KeypadCircleButton(
                            label = PersianFormat.toPersianDigits(digit),
                            testTag = "pin_key_$digit",
                            onClick = { onDigit(digit) }
                        )
                    }
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(22.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(modifier = Modifier.size(74.dp), contentAlignment = Alignment.Center) {
                    if (canShowBiometric) {
                        IconButton(onClick = onBiometric, modifier = Modifier.size(64.dp)) {
                            Icon(
                                Icons.Rounded.Fingerprint,
                                "ورود با اثر انگشت",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(34.dp)
                            )
                        }
                    }
                }
                KeypadCircleButton(
                    label = "۰",
                    testTag = "pin_key_0",
                    onClick = { onDigit("0") }
                )
                Box(modifier = Modifier.size(74.dp), contentAlignment = Alignment.Center) {
                    IconButton(onClick = onBackspace, modifier = Modifier.size(64.dp)) {
                        Icon(
                            Icons.AutoMirrored.Rounded.Backspace,
                            "پاک کردن رقم آخر",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun KeypadCircleButton(label: String, testTag: String? = null, onClick: () -> Unit) {
    val glass = LocalLocketGlass.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.90f else 1f,
        animationSpec = LocketMotion.bouncySpring(),
        label = "keypad_circle_scale"
    )
    Box(
        modifier = Modifier
            .size(74.dp)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(
                Brush.verticalGradient(
                    if (pressed) {
                        listOf(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.34f),
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.20f)
                        )
                    } else {
                        listOf(glass.glassElevated, glass.glassSurface)
                    }
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(listOf(glass.specularHighlight, glass.glassBorderSubtle)),
                shape = CircleShape
            )
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 26.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
