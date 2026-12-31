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


/** Secure App Lock Screen with crisp circular glass keypad, shake feedback, haptics, and biometric unlock. */
@Composable
fun LockScreen(vm: LocketViewModel) {
    ScreenCaptureProtectionEffect(true)
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val isUnlocking by vm.isUnlocking.collectAsStateWithLifecycle()
    val pinLen = vm.pinLock.pinLength
    var entered by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var showForgotDialog by remember { mutableStateOf(false) }
    var shakeTrigger by remember { mutableIntStateOf(0) }
    val shakeOffset = remember { Animatable(0f) }
    var lockoutSecs by remember { mutableIntStateOf(((vm.pinLock.remainingLockoutMs() + 999L) / 1000L).toInt()) }

    val animationsEnabled = com.example.ui.theme.LocalAnimationsEnabled.current
    LaunchedEffect(shakeTrigger, animationsEnabled) {
        if (shakeTrigger > 0 && animationsEnabled) {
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
        } else {
            shakeOffset.snapTo(0f)
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val secs = ((vm.pinLock.remainingLockoutMs() + 999L) / 1000L).toInt()
                lockoutSecs = secs
                if (secs == 0 && errorMsg?.startsWith("قفل موقت") == true) {
                    errorMsg = null
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(lockoutSecs) {
        if (lockoutSecs > 0) {
            delay(1000)
            val next = ((vm.pinLock.remainingLockoutMs() + 999L) / 1000L).toInt()
            lockoutSecs = next
            if (next == 0) errorMsg = null
        }
    }

    fun submitDigit(digit: String) {
        if (isUnlocking || lockoutSecs > 0 || entered.length >= pinLen) return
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
        if (isUnlocking) return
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
                        val dotScaleState = animateFloatAsState(
                            targetValue = if (filled) 1.20f else 1f,
                            animationSpec = LocketMotion.snappySpring(animationsEnabled),
                            label = "pin_dot_$i"
                        )
                        val dotColor by animateColorAsState(
                            targetValue = when {
                                errorMsg != null && entered.isEmpty() -> MaterialTheme.colorScheme.error
                                filled -> MaterialTheme.colorScheme.primary
                                else -> Color.Transparent
                            },
                            animationSpec = LocketMotion.snappySpring(animationsEnabled),
                            label = "pin_dot_color_$i"
                        )
                        val borderColor by animateColorAsState(
                            targetValue = if (errorMsg != null && entered.isEmpty())
                                MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
                            else
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f),
                            animationSpec = LocketMotion.snappySpring(animationsEnabled),
                            label = "pin_dot_border_$i"
                        )
                        Box(
                            modifier = Modifier
                                .size(15.dp)
                                .graphicsLayer {
                                    val s = dotScaleState.value
                                    scaleX = s
                                    scaleY = s
                                }
                                .clip(CircleShape)
                                .background(dotColor)
                                .border(1.5.dp, borderColor, CircleShape)
                        )
                    }
                }
                Box(modifier = Modifier.heightIn(min = 28.dp), contentAlignment = Alignment.Center) {
                    if (isUnlocking) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            Text(
                                text = "در حال بازگشایی امن...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        androidx.compose.animation.AnimatedVisibility(
                            visible = lockoutSecs > 0 || errorMsg != null,
                            enter = fadeIn(LocketMotion.smoothTween(150, animationsEnabled)) +
                                androidx.compose.animation.slideInVertically(LocketMotion.smoothTween(170, animationsEnabled)) { it / 3 },
                            exit = fadeOut(LocketMotion.exitTween(110, animationsEnabled))
                        ) {
                            val countdownText = remember(lockoutSecs) {
                                if (lockoutSecs >= 60) {
                                    val m = lockoutSecs / 60
                                    val s = lockoutSecs % 60
                                    val mm = PersianFormat.toPersianDigits(m.toString().padStart(2, '0'))
                                    val ss = PersianFormat.toPersianDigits(s.toString().padStart(2, '0'))
                                    "قفل موقت: $mm:$ss دیگر"
                                } else {
                                    "قفل موقت: ${PersianFormat.formatInt(lockoutSecs)} ثانیه دیگر"
                                }
                            }
                            Text(
                                text = if (lockoutSecs > 0) countdownText else errorMsg.orEmpty(),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.testTag("lockout_status_text")
                            )
                        }
                    }
                }
            }

            // H-11: keypad is always LTR (1-2-3), even in forced RTL.
            PinKeypad(
                canShowBiometric = canShowBiometric && !isUnlocking && lockoutSecs == 0,
                enabled = !isUnlocking && lockoutSecs == 0,
                onDigit = { submitDigit(it) },
                onBackspace = {
                    if (!isUnlocking && lockoutSecs == 0 && entered.isNotEmpty()) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        entered = entered.dropLast(1)
                    }
                },
                onBiometric = { if (lockoutSecs == 0) launchBiometric() }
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
                    AnimatedContent(
                        targetState = mode,
                        transitionSpec = {
                            fadeIn(LocketMotion.smoothTween(160, animationsEnabled)) togetherWith
                                fadeOut(LocketMotion.exitTween(100, animationsEnabled))
                        },
                        label = "lock_forgot_mode"
                    ) { activeMode ->
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (activeMode == 0) {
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
                                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                            OutlinedTextField(
                                                value = newPin,
                                                onValueChange = { newPin = PersianFormat.toLatinDigits(it).filter(Char::isDigit).take(6); err = null },
                                                label = {
                                                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                                                        Text("پین جدید (۴ یا ۶ رقم)")
                                                    }
                                                },
                                                shape = com.example.ui.components.LocketFieldShape,
                                                colors = locketTextFieldColors(),
                                                singleLine = true,
                                                visualTransformation = PasswordVisualTransformation(),
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                            OutlinedTextField(
                                                value = confirmNewPin,
                                                onValueChange = { confirmNewPin = PersianFormat.toLatinDigits(it).filter(Char::isDigit).take(6); err = null },
                                                label = {
                                                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                                                        Text("تکرار پین جدید")
                                                    }
                                                },
                                                shape = com.example.ui.components.LocketFieldShape,
                                                colors = locketTextFieldColors(),
                                                singleLine = true,
                                                visualTransformation = PasswordVisualTransformation(),
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                    }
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
                        }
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
    enabled: Boolean = true,
    onDigit: (String) -> Unit,
    onBackspace: () -> Unit,
    onBiometric: () -> Unit
) {
    val keypadAlpha by animateFloatAsState(
        targetValue = if (enabled) 1f else 0.42f,
        label = "keypad_enabled_alpha"
    )
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(
            modifier = Modifier.graphicsLayer { alpha = keypadAlpha },
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"))
            rows.forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                    row.forEach { digit ->
                        KeypadCircleButton(
                            label = PersianFormat.toPersianDigits(digit),
                            enabled = enabled,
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
                        IconButton(onClick = onBiometric, enabled = enabled, modifier = Modifier.size(64.dp)) {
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
                    enabled = enabled,
                    testTag = "pin_key_0",
                    onClick = { onDigit("0") }
                )
                Box(modifier = Modifier.size(74.dp), contentAlignment = Alignment.Center) {
                    IconButton(onClick = onBackspace, enabled = enabled, modifier = Modifier.size(64.dp)) {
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
internal fun KeypadCircleButton(
    label: String,
    enabled: Boolean = true,
    testTag: String? = null,
    onClick: () -> Unit
) {
    val glass = LocalLocketGlass.current
    val animationsEnabled = com.example.ui.theme.LocalAnimationsEnabled.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scaleState = animateFloatAsState(
        targetValue = if (pressed && enabled) 0.92f else 1f,
        animationSpec = LocketMotion.pressSpring(animationsEnabled),
        label = "keypad_circle_scale"
    )
    val keyBg by animateColorAsState(
        targetValue = if (pressed && enabled) {
            MaterialTheme.colorScheme.primary.copy(alpha = if (glass.isDark) 0.24f else 0.14f)
        } else {
            if (glass.isDark) Color(0xFF1A2232) else Color.White
        },
        animationSpec = LocketMotion.snappySpring(animationsEnabled),
        label = "keypad_circle_bg"
    )
    Box(
        modifier = Modifier
            .size(74.dp)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .graphicsLayer {
                val s = scaleState.value
                scaleX = s
                scaleY = s
            }
            .clip(CircleShape)
            .background(keyBg)
            .border(
                width = 0.75.dp,
                color = glass.glassBorderSubtle,
                shape = CircleShape
            )
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = ripple(color = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f)),
                role = Role.Button,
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
