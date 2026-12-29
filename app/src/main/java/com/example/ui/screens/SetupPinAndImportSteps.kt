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
internal fun SetupPinStep(vm: LocketViewModel) {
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

    val animationsEnabled = com.example.ui.theme.LocalAnimationsEnabled.current
    AnimatedContent(
        targetState = showBiometricOffer,
        transitionSpec = {
            (fadeIn(LocketMotion.smoothTween(200, animationsEnabled)) +
                scaleIn(initialScale = 0.96f, animationSpec = LocketMotion.fluidSpring(animationsEnabled))) togetherWith
                fadeOut(LocketMotion.exitTween(120, animationsEnabled))
        },
        label = "setup_pin_biometric_offer"
    ) { offeringBiometric ->
        if (offeringBiometric) {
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
        } else {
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
                        val scaleState = animateFloatAsState(
                            targetValue = if (filled) 1.20f else 1f,
                            animationSpec = LocketMotion.snappySpring(animationsEnabled),
                            label = "setup_pin_dot_$i"
                        )
                        val bg by animateColorAsState(
                            targetValue = if (filled) MaterialTheme.colorScheme.primary else Color.Transparent,
                            animationSpec = LocketMotion.snappySpring(animationsEnabled),
                            label = "setup_pin_dot_bg_$i"
                        )
                        Box(
                            modifier = Modifier
                                .size(16.dp)
                                .graphicsLayer {
                                    val s = scaleState.value
                                    scaleX = s
                                    scaleY = s
                                }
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
    }
}

@Composable
internal fun SetupImportStep(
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
            val animationsEnabled = com.example.ui.theme.LocalAnimationsEnabled.current
            val animatedImportProgress by animateFloatAsState(
                targetValue = (progress.percent / 100f).coerceIn(0f, 1f),
                animationSpec = LocketMotion.fluidSpring(animationsEnabled),
                label = "setup_import_progress"
            )
            AnimatedVisibility(
                visible = progress.active || progress.finished || progress.cancelled,
                enter = androidx.compose.animation.expandVertically(LocketMotion.fluidSpring(animationsEnabled)) +
                    fadeIn(LocketMotion.smoothTween(170, animationsEnabled)),
                exit = androidx.compose.animation.shrinkVertically(LocketMotion.exitTween(130, animationsEnabled)) +
                    fadeOut(LocketMotion.exitTween(100, animationsEnabled))
            ) {
                Column {
                    LinearProgressIndicator(
                        progress = { animatedImportProgress },
                        modifier = Modifier.fillMaxWidth().height(7.dp).clip(CircleShape)
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "پردازش‌شده: ${PersianFormat.formatInt(progress.processed)} از ${PersianFormat.formatInt(progress.total)} • تراکنش جدید: ${PersianFormat.formatInt(progress.addedTransactions)}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(6.dp))
                }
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
                            PersianFormat.formatCardTail(sender.maskedTail, false),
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
