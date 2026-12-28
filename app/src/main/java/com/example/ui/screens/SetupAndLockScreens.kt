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
            val animationsEnabled = com.example.ui.theme.LocalAnimationsEnabled.current
            AnimatedContent(
                targetState = "گام ${PersianFormat.formatInt(step + 1)} از ۵ • ${stepTitles[step]}",
                transitionSpec = {
                    fadeIn(LocketMotion.smoothTween(160, animationsEnabled)) togetherWith
                        fadeOut(LocketMotion.exitTween(100, animationsEnabled))
                },
                label = "setup_step_subtitle"
            ) { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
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
                        animationSpec = LocketMotion.pillSlideSpring(animationsEnabled),
                        label = "step_weight_$i"
                    )
                    val color by animateColorAsState(
                        targetValue = if (completed) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f),
                        animationSpec = LocketMotion.snappySpring(animationsEnabled),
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
                    if (!animationsEnabled) {
                        fadeIn(LocketMotion.smoothTween(enabled = false)) togetherWith fadeOut(LocketMotion.exitTween(enabled = false))
                    } else {
                        val forward = targetState > initialState
                        val slideIn = slideInHorizontally(LocketMotion.slideOffsetSpring(true)) {
                            if (forward) -it / 5 else it / 5
                        }
                        val slideOut = slideOutHorizontally(LocketMotion.slideOffsetSpring(true)) {
                            if (forward) it / 5 else -it / 5
                        }
                        (fadeIn(LocketMotion.smoothTween(220, true)) + slideIn + scaleIn(initialScale = 0.98f, animationSpec = LocketMotion.fluidSpring(true)))
                            .togetherWith(fadeOut(LocketMotion.exitTween(130, true)) + slideOut + scaleOut(targetScale = 0.98f, animationSpec = LocketMotion.exitTween(130, true)))
                    }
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
internal fun SetupPermissionsStep(vm: LocketViewModel, batteryOk: Boolean, xiaomiOk: Boolean) {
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
                    com.example.ui.components.LocketIconTile(
                        icon = Icons.Rounded.VerifiedUser,
                        tint = MaterialTheme.colorScheme.primary,
                        size = 34.dp,
                        iconSize = 18.dp,
                        cornerRadius = 10.dp
                    )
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
