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


@Composable
internal fun SetupAccountStep(vm: LocketViewModel, hasAnyAccount: Boolean) {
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
        val animationsEnabled = com.example.ui.theme.LocalAnimationsEnabled.current
        AnimatedContent(
            targetState = when {
                !hasAnyAccount && !isSignInMode -> "اولین حساب «مدیر اصلی» می‌شود. داده‌ها روی گوشی رمزنگاری می‌شوند و فقط نسخه رمزنگاری‌شده‌شان همگام‌سازی می‌شود."
                !isSignInMode -> "برای ساخت حساب جدید، کد دعوت یک‌بارمصرف ۳۰ روزه از مدیر اصلی لازم است."
                else -> "با ایمیل و رمز عبور حساب لاکت خود وارد شوید."
            },
            transitionSpec = {
                fadeIn(LocketMotion.smoothTween(160, animationsEnabled)) togetherWith
                    fadeOut(LocketMotion.exitTween(100, animationsEnabled))
            },
            label = "setup_account_hint"
        ) { hint ->
            Text(
                hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(14.dp))
        AnimatedVisibility(
            visible = !isSignInMode,
            enter = androidx.compose.animation.expandVertically(LocketMotion.fluidSpring(animationsEnabled)) +
                fadeIn(LocketMotion.smoothTween(170, animationsEnabled)),
            exit = androidx.compose.animation.shrinkVertically(LocketMotion.exitTween(130, animationsEnabled)) +
                fadeOut(LocketMotion.exitTween(100, animationsEnabled))
        ) {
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
        androidx.compose.runtime.CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            OutlinedTextField(
                value = email,
                onValueChange = { email = it; errorText = null },
                label = {
                    androidx.compose.runtime.CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                        Text("ایمیل")
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                colors = fieldColors,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth().testTag("setup_email")
            )
        }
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
        AnimatedVisibility(
            visible = !isSignInMode && hasAnyAccount,
            enter = androidx.compose.animation.expandVertically(LocketMotion.fluidSpring(animationsEnabled)) +
                fadeIn(LocketMotion.smoothTween(170, animationsEnabled)),
            exit = androidx.compose.animation.shrinkVertically(LocketMotion.exitTween(130, animationsEnabled)) +
                fadeOut(LocketMotion.exitTween(100, animationsEnabled))
        ) {
            Column {
                Spacer(Modifier.height(10.dp))
                androidx.compose.runtime.CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    OutlinedTextField(
                        value = inviteCode,
                        onValueChange = { inviteCode = it; errorText = null },
                        label = {
                            androidx.compose.runtime.CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                                Text("کد دعوت مدیر اصلی")
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        colors = fieldColors,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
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
                androidx.compose.runtime.CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    OutlinedTextField(
                        value = email,
                        onValueChange = { email = it; errorText = null },
                        label = {
                            androidx.compose.runtime.CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                                Text("ایمیل")
                            }
                        },
                        shape = com.example.ui.components.LocketFieldShape,
                        colors = locketTextFieldColors(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Email, autoCorrectEnabled = false
                        ),
                        modifier = Modifier.fillMaxWidth().testTag("forgot_email")
                    )
                }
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
                androidx.compose.runtime.CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = newPin,
                            onValueChange = {
                                newPin = PersianFormat.toLatinDigits(it).filter(Char::isDigit).take(6)
                                errorText = null
                            },
                            label = {
                                androidx.compose.runtime.CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                                    Text("پین جدید (۴ یا ۶ رقم)")
                                }
                            },
                            shape = com.example.ui.components.LocketFieldShape,
                            colors = locketTextFieldColors(),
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
                            label = {
                                androidx.compose.runtime.CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                                    Text("تکرار پین جدید")
                                }
                            },
                            shape = com.example.ui.components.LocketFieldShape,
                            colors = locketTextFieldColors(),
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.NumberPassword, autoCorrectEnabled = false
                            ),
                            modifier = Modifier.fillMaxWidth().testTag("forgot_confirm_pin")
                        )
                    }
                }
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
internal fun SetupRecoveryStep(vm: LocketViewModel, recoveryKey: String?) {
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
                onClick = { vm.copySecret("کلید بازیابی لاکت", recoveryKey) },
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
