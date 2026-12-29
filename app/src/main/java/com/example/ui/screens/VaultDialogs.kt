package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.data.VaultItemEntity
import com.example.core.util.PersianFormat
import com.example.modules.vault.PasswordGenerator
import com.example.modules.vault.TotpAlgorithm
import com.example.modules.vault.TotpEngine
import com.example.ui.LocketViewModel
import com.example.ui.components.LocketFullScreenEditor
import com.example.ui.components.GlassCard
import com.example.ui.components.GlassSearchBar
import com.example.ui.components.LocketBadgePill
import com.example.ui.components.LocketDialogShape
import com.example.ui.components.LocketHeaderBar
import com.example.ui.components.LocketIconTile
import com.example.ui.components.LtrText
import com.example.ui.components.ScreenCaptureProtectionEffect
import com.example.ui.components.SecretTextField
import com.example.ui.components.SectionStatusView
import com.example.ui.components.locketTextFieldColors
import androidx.compose.ui.text.input.KeyboardType
import com.example.ui.components.LocketCodeField
import com.example.ui.components.LocketTextField
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketColors
import com.example.ui.theme.LocketMotion
import com.example.ui.theme.VazirmatnFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


@Composable
internal fun AddVaultItemDialog(
    existing: VaultItemEntity? = null,
    initialDecrypted: com.example.modules.vault.DecryptedVaultItem? = null,
    defaultKind: String = "LOGIN",
    fixedParentId: String? = null,
    availableParents: List<VaultItemEntity> = emptyList(),
    allowedKinds: List<Pair<String, String>> = listOf("LOGIN" to "ورود", "TOTP" to "TOTP", "TOKEN" to "توکن"),
    onDismiss: () -> Unit,
    onSave: (String, String, String, String, String, String, TotpAlgorithm, Int, Int, String?, (String) -> Unit) -> Unit
) {
    // H-07/M-06: secrets live in remember, never rememberSaveable (saved
    // state). Non-secret draft fields are saveable so rotation keeps them.
    var kind by androidx.compose.runtime.saveable.rememberSaveable(existing?.id) {
        mutableStateOf(existing?.itemKind?.takeIf { it != "EMAIL" } ?: defaultKind)
    }
    var selectedParentId by androidx.compose.runtime.saveable.rememberSaveable(existing?.id) {
        mutableStateOf(existing?.parentId ?: fixedParentId.orEmpty())
    }
    var title by androidx.compose.runtime.saveable.rememberSaveable(existing?.id) {
        mutableStateOf(existing?.title.orEmpty())
    }
    var user by androidx.compose.runtime.saveable.rememberSaveable(existing?.id) {
        mutableStateOf(existing?.usernameOrLabel.orEmpty())
    }
    var site by androidx.compose.runtime.saveable.rememberSaveable(existing?.id) {
        mutableStateOf(existing?.websiteOrApp.orEmpty())
    }
    var secret by remember(existing?.id) { mutableStateOf(initialDecrypted?.secret.orEmpty()) }
    var notes by remember(existing?.id) { mutableStateOf(initialDecrypted?.notes.orEmpty()) }
    var otpAuthUri by remember(existing?.id) { mutableStateOf("") }
    var algo by remember(existing?.id) {
        mutableStateOf(initialDecrypted?.totpConfig?.algorithm ?: TotpAlgorithm.SHA1)
    }
    var digits by remember(existing?.id) {
        mutableIntStateOf(initialDecrypted?.totpConfig?.digits ?: 6)
    }
    var period by remember(existing?.id) {
        mutableIntStateOf(initialDecrypted?.totpConfig?.periodSeconds ?: 30)
    }
    var errorText by remember { mutableStateOf<String?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }

    val dirty = if (existing == null) {
        title.isNotBlank() || user.isNotBlank() || site.isNotBlank() ||
            secret.isNotBlank() || notes.isNotBlank() || otpAuthUri.isNotBlank()
    } else {
        title != existing.title || user != existing.usernameOrLabel ||
            site != existing.websiteOrApp ||
            secret != initialDecrypted?.secret.orEmpty() ||
            notes != initialDecrypted?.notes.orEmpty() || otpAuthUri.isNotBlank() ||
            selectedParentId != existing.parentId
    }

    val dialogTitle = when {
        existing != null -> "ویرایش مورد گاوصندوق"
        kind == "LOGIN" -> "افزودن سایت"
        kind == "TOTP" -> "افزودن کد یک‌بارمصرف"
        else -> "افزودن توکن / فیلد امن"
    }

    LocketFullScreenEditor(
        onDismissRequest = { if (dirty) confirmDiscard = true else onDismiss() },
        title = { Text(dialogTitle, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (allowedKinds.size > 1) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        allowedKinds.forEach { (id, lbl) ->
                            FilterChip(selected = kind == id, onClick = { kind = id; errorText = null }, label = { Text(lbl) }, modifier = Modifier.heightIn(min = 48.dp))
                        }
                    }
                }
                val animsOn = LocalAnimationsEnabled.current
                AnimatedVisibility(
                    visible = kind == "TOTP",
                    enter = expandVertically(LocketMotion.fluidSpring(animsOn)) + fadeIn(LocketMotion.smoothTween(160, animsOn)),
                    exit = shrinkVertically(LocketMotion.exitTween(130, animsOn)) + fadeOut(LocketMotion.exitTween(100, animsOn))
                ) {
                    SecretTextField(
                        value = otpAuthUri,
                        onValueChange = {
                            otpAuthUri = it
                            val parsed = TotpEngine.parseOtpAuthUri(it).getOrNull()
                            if (parsed != null) {
                                secret = parsed.secretBase32
                                if (title.isBlank()) title = parsed.issuer.ifBlank { parsed.label }
                                if (user.isBlank()) user = parsed.label
                                algo = parsed.algorithm
                                digits = parsed.digits
                                period = parsed.periodSeconds
                                errorText = null
                            }
                        },
                        label = "لینک otpauth:// (اختیاری)",
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                LocketTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = "عنوان سرویس",
                    singleLine = true
                )
                LocketCodeField(
                    value = user,
                    onValueChange = { user = it },
                    label = if (kind == "TOKEN") "برچسب توکن" else "نام کاربری",
                    keyboardType = KeyboardType.Email
                )
                AnimatedVisibility(
                    visible = kind == "LOGIN",
                    enter = expandVertically(LocketMotion.fluidSpring(animsOn)) + fadeIn(LocketMotion.smoothTween(160, animsOn)),
                    exit = shrinkVertically(LocketMotion.exitTween(130, animsOn)) + fadeOut(LocketMotion.exitTween(100, animsOn))
                ) {
                    LocketCodeField(
                        value = site,
                        onValueChange = { site = it },
                        label = "وب‌سایت یا اپ",
                        placeholder = "example.com",
                        keyboardType = KeyboardType.Uri
                    )
                }
                // H-07: masked, password keyboard, reveal toggle.
                SecretTextField(
                    value = secret,
                    onValueChange = { secret = it; errorText = null },
                    label = if (kind == "TOTP") "کلید Base32" else "رمز / توکن",
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "vault_secret_input"
                )
                AnimatedVisibility(
                    visible = kind == "TOTP",
                    enter = expandVertically(LocketMotion.fluidSpring(animsOn)) + fadeIn(LocketMotion.smoothTween(160, animsOn)),
                    exit = shrinkVertically(LocketMotion.exitTween(130, animsOn)) + fadeOut(LocketMotion.exitTween(100, animsOn))
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(TotpAlgorithm.SHA1, TotpAlgorithm.SHA256, TotpAlgorithm.SHA512).forEach { a ->
                                FilterChip(selected = algo == a, onClick = { algo = a }, label = { Text(a.name) }, modifier = Modifier.heightIn(min = 48.dp))
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(6, 8).forEach { d ->
                                FilterChip(selected = digits == d, onClick = { digits = d }, label = { Text("${PersianFormat.formatInt(d)} رقم") }, modifier = Modifier.heightIn(min = 48.dp))
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val periodChoices = buildList {
                                add(15); add(30); add(60)
                                if (period !in this) add(period)
                            }
                            periodChoices.forEach { p ->
                                FilterChip(
                                    selected = period == p,
                                    onClick = { period = p },
                                    label = { Text("${PersianFormat.formatInt(p)} ثانیه") },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("totp_period_$p")
                                )
                            }
                        }
                    }
                }
                LocketTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = "یادداشت (اختیاری)",
                    singleLine = false,
                    minLines = 2,
                    maxLines = 4,
                    showClearButton = false
                )
                if (fixedParentId == null && availableParents.isNotEmpty()) {
                    Text(
                        "ایمیل مرتبط",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            // "" (legacy) and the detach sentinel both mean
                            // unassigned; choosing it stores the sentinel so
                            // the legacy migration never re-attaches the item.
                            selected = com.example.modules.vault.VaultHierarchyBuilder
                                .isUnassignedParent(selectedParentId),
                            onClick = {
                                selectedParentId =
                                    com.example.modules.vault.VaultHierarchyBuilder.UNASSIGNED_PARENT_ID
                            },
                            label = { Text("بدون ایمیل") },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        availableParents.forEach { parent ->
                            FilterChip(
                                selected = selectedParentId == parent.id,
                                onClick = { selectedParentId = parent.id },
                                label = {
                                    LtrText(
                                        parent.usernameOrLabel.ifBlank { parent.title },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }
                errorText?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val effectiveParent = fixedParentId ?: selectedParentId
                    onSave(kind, title, user, site, secret, notes, algo, digits, period, effectiveParent) { errorText = it }
                },
                modifier = Modifier.heightIn(min = 48.dp).testTag("vault_item_save_button")
            ) {
                Text("ذخیره امن")
            }
        },
        dismissButton = { TextButton(onClick = { if (dirty) confirmDiscard = true else onDismiss() }) { Text("انصراف") } }
    )

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            shape = LocketDialogShape,
            title = { Text("خروج بدون ذخیره؟", fontWeight = FontWeight.Bold) },
            text = { Text("اطلاعات واردشده هنوز در گاوصندوق ذخیره نشده است.") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; onDismiss() }) { Text("دور انداختن", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { Button(onClick = { confirmDiscard = false }) { Text("ادامه ویرایش") } }
        )
    }
}

@Composable
internal fun PasswordGeneratorDialog(onDismiss: () -> Unit, onCopy: (String) -> Unit) {
    var length by remember { mutableFloatStateOf(16f) }
    var useUpper by remember { mutableStateOf(true) }
    var useLower by remember { mutableStateOf(true) }
    var useDigits by remember { mutableStateOf(true) }
    var useSymbols by remember { mutableStateOf(true) }
    var excludeAmbig by remember { mutableStateOf(true) }
    var generated by remember {
        mutableStateOf(PasswordGenerator.generate(16, true, true, true, true, true))
    }
    val strength = remember(generated) { PasswordGenerator.evaluateStrength(generated) }

    fun regen() {
        generated = PasswordGenerator.generate(length.toInt(), useUpper, useLower, useDigits, useSymbols, excludeAmbig)
    }

    val strengthScore = (strength.score.coerceIn(0, 4) / 4f).coerceAtLeast(0.12f)
    val rawStrengthColor = when (strength.score) {
        4, 3 -> LocalLocketGlass.current.mintText
        2 -> LocalLocketGlass.current.amberText
        else -> MaterialTheme.colorScheme.error
    }
    val animationsEnabled = LocalAnimationsEnabled.current
    val strengthColor by animateColorAsState(
        targetValue = rawStrengthColor,
        animationSpec = LocketMotion.smoothTween(200, animationsEnabled),
        label = "pwd_strength_color"
    )
    val animStrength by animateFloatAsState(
        targetValue = strengthScore,
        animationSpec = LocketMotion.fluidSpring(animationsEnabled),
        label = "pwd_strength_bar"
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = LocketDialogShape,
        title = { Text("تولیدکننده رمز امن", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GlassCard(padding = 14.dp, accentTint = strengthColor) {
                    LtrText(
                        generated,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontFamily = VazirmatnFamily,
                            fontFeatureSettings = "tnum",
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.6.sp
                        )
                    )
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(
                        progress = { animStrength },
                        color = strengthColor,
                        trackColor = strengthColor.copy(alpha = 0.18f),
                        modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp))
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("قدرت رمز", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        AnimatedContent(
                            targetState = strength.labelFa,
                            transitionSpec = {
                                fadeIn(LocketMotion.smoothTween(150, animationsEnabled)) togetherWith
                                    fadeOut(LocketMotion.exitTween(100, animationsEnabled))
                            },
                            label = "pwd_strength_label"
                        ) { label ->
                            LocketBadgePill(label, strengthColor)
                        }
                    }
                }
                Text("طول رمز: ${PersianFormat.formatInt(length.toInt())}")
                Slider(value = length, onValueChange = { length = it; regen() }, valueRange = 8f..32f)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = useUpper, onClick = { useUpper = !useUpper; regen() }, label = { Text("A-Z") }, modifier = Modifier.heightIn(min = 48.dp))
                    FilterChip(selected = useLower, onClick = { useLower = !useLower; regen() }, label = { Text("a-z") }, modifier = Modifier.heightIn(min = 48.dp))
                    FilterChip(selected = useDigits, onClick = { useDigits = !useDigits; regen() }, label = { Text("0-9") }, modifier = Modifier.heightIn(min = 48.dp))
                    FilterChip(selected = useSymbols, onClick = { useSymbols = !useSymbols; regen() }, label = { Text("!@#") }, modifier = Modifier.heightIn(min = 48.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("حذف نویسه‌های مشابه (I, l, 1, O, 0)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).padding(end = 8.dp))
                    Switch(checked = excludeAmbig, onCheckedChange = { excludeAmbig = it; regen() })
                }
            }
        },
        confirmButton = { Button(onClick = { onCopy(generated); onDismiss() }) { Text("کپی رمز") } },
        dismissButton = { TextButton(onClick = { regen() }) { Text("ساخت مجدد") } }
    )
}


/**
 * H-09: vault item detail — notes are displayed here (they were stored but
 * never shown), username and secret are copyable, and edit opens the same
 * dialog used for adding, prefilled from the decrypted item.
 */
@Composable
internal fun VaultItemDetailDialog(
    title: String,
    username: String,
    website: String,
    notes: String,
    secret: String,
    decryptFailed: Boolean = false,
    onCopyUsername: () -> Unit,
    onCopySecret: () -> Unit,
    onEdit: () -> Unit,
    onDismiss: () -> Unit
) {
    var revealed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = LocketDialogShape,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (decryptFailed) {
                    Text(
                        "این مورد قابل رمزگشایی نیست؛ ویرایش غیرفعال است تا داده اصلی از بین نرود.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (username.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("نام کاربری", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            LtrText(username, style = MaterialTheme.typography.bodyMedium)
                        }
                        IconButton(onClick = onCopyUsername) {
                            Icon(Icons.Rounded.ContentCopy, "کپی نام کاربری")
                        }
                    }
                }
                if (website.isNotBlank()) {
                    Column {
                        Text("وب‌سایت یا اپ", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        LtrText(website, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (!decryptFailed) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val animsOn = LocalAnimationsEnabled.current
                        Column(modifier = Modifier.weight(1f)) {
                            Text("رمز / توکن", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            AnimatedContent(
                                targetState = if (revealed) secret else "••••••••••••",
                                transitionSpec = {
                                    fadeIn(LocketMotion.smoothTween(160, animsOn)) togetherWith
                                        fadeOut(LocketMotion.exitTween(100, animsOn))
                                },
                                label = "vault_detail_secret"
                            ) { shownText ->
                                LtrText(shownText, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        IconButton(onClick = { revealed = !revealed }) {
                            AnimatedContent(
                                targetState = revealed,
                                transitionSpec = {
                                    (fadeIn(LocketMotion.smoothTween(140, animsOn)) +
                                        scaleIn(initialScale = 0.8f, animationSpec = LocketMotion.snappySpring(animsOn))) togetherWith
                                        (fadeOut(LocketMotion.exitTween(90, animsOn)) +
                                            scaleOut(targetScale = 0.8f, animationSpec = LocketMotion.exitTween(90, animsOn)))
                                },
                                label = "vault_detail_eye"
                            ) { isShown ->
                                Icon(
                                    if (isShown) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    if (isShown) "مخفی کردن" else "نمایش"
                                )
                            }
                        }
                        IconButton(onClick = onCopySecret) {
                            Icon(Icons.Rounded.ContentCopy, "کپی رمز")
                        }
                    }
                }
                if (notes.isNotBlank()) {
                    Column {
                        Text("یادداشت", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(notes, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onEdit,
                enabled = !decryptFailed,
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text("ویرایش") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("بستن") }
        }
    )
}

@Composable
internal fun AddEditEmailDialog(
    existing: VaultItemEntity? = null,
    initialDecrypted: com.example.modules.vault.DecryptedVaultItem? = null,
    onDismiss: () -> Unit,
    onSave: (email: String, label: String, password: String, notes: String, onErr: (String) -> Unit) -> Unit
) {
    var email by androidx.compose.runtime.saveable.rememberSaveable(existing?.id) {
        mutableStateOf(existing?.usernameOrLabel.orEmpty())
    }
    var label by androidx.compose.runtime.saveable.rememberSaveable(existing?.id) {
        mutableStateOf(
            if (existing != null && existing.title != existing.usernameOrLabel) existing.title else ""
        )
    }
    // Secrets live strictly in remember (never rememberSaveable).
    var password by remember(existing?.id) { mutableStateOf(initialDecrypted?.secret.orEmpty()) }
    var notes by remember(existing?.id) { mutableStateOf(initialDecrypted?.notes.orEmpty()) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }

    val dirty = if (existing == null) {
        email.isNotBlank() || label.isNotBlank() || password.isNotBlank() || notes.isNotBlank()
    } else {
        email != existing.usernameOrLabel ||
            label != (if (existing.title != existing.usernameOrLabel) existing.title else "") ||
            password != initialDecrypted?.secret.orEmpty() ||
            notes != initialDecrypted?.notes.orEmpty()
    }

    LocketFullScreenEditor(
        onDismissRequest = { if (dirty) confirmDiscard = true else onDismiss() },
        title = {
            Text(
                if (existing != null) "ویرایش ایمیل" else "افزودن ایمیل جدید",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "هر ایمیل به‌عنوان یک صندوق اصلی نمایش داده می‌شود و رمز، توکن‌ها و سایت‌های متصل زیر آن قرار می‌گیرند.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LocketCodeField(
                    value = email,
                    onValueChange = { email = it; errorText = null },
                    label = "نشانی ایمیل",
                    placeholder = "name@example.com",
                    keyboardType = KeyboardType.Email,
                    modifier = Modifier.testTag("vault_email_input")
                )
                LocketTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = "برچسب دلخواه (اختیاری)",
                    placeholder = "مثلاً: ایمیل کاری یا شخصی",
                    singleLine = true
                )
                SecretTextField(
                    value = password,
                    onValueChange = { password = it; errorText = null },
                    label = "رمز ایمیل (اختیاری)",
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "vault_email_password_input"
                )
                LocketTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = "یادداشت (اختیاری)",
                    singleLine = false,
                    minLines = 2,
                    maxLines = 4,
                    showClearButton = false
                )
                errorText?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(email, label, password, notes) { errorText = it } },
                modifier = Modifier.heightIn(min = 48.dp).testTag("vault_email_save_button")
            ) {
                Text("ذخیره ایمیل")
            }
        },
        dismissButton = {
            TextButton(
                onClick = { if (dirty) confirmDiscard = true else onDismiss() },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("انصراف")
            }
        }
    )

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            shape = LocketDialogShape,
            title = { Text("خروج بدون ذخیره؟", fontWeight = FontWeight.Bold) },
            text = { Text("اطلاعات واردشده هنوز در گاوصندوق ذخیره نشده است.") },
            confirmButton = {
                TextButton(onClick = { confirmDiscard = false; onDismiss() }) {
                    Text("دور انداختن", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                Button(onClick = { confirmDiscard = false }) { Text("ادامه ویرایش") }
            }
        )
    }
}

@Composable
internal fun ReassignParentDialog(
    item: VaultItemEntity,
    emails: List<VaultItemEntity>,
    sites: List<VaultItemEntity>,
    onSelectParent: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val canAttachToSites = item.itemKind == "TOKEN" || item.itemKind == "TOTP"
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = LocketDialogShape,
        title = { Text("انتقال «${item.title}»", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "مقصد جدید را برای این مورد انتخاب کنید:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (emails.isNotEmpty()) {
                    Text("ایمیل‌ها", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    emails.forEach { email ->
                        val selected = item.parentId == email.id
                        GlassCard(
                            onClick = { onSelectParent(email.id) },
                            accentTint = if (selected) MaterialTheme.colorScheme.primary else null,
                            padding = 12.dp
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(Icons.Rounded.AlternateEmail, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                LtrText(
                                    email.usernameOrLabel.ifBlank { email.title },
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (selected) {
                                    Icon(Icons.Rounded.Check, "انتخاب‌شده", tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
                if (canAttachToSites && sites.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text("سایت‌های متصل", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    sites.forEach { site ->
                        val selected = item.parentId == site.id
                        GlassCard(
                            onClick = { onSelectParent(site.id) },
                            accentTint = if (selected) MaterialTheme.colorScheme.primary else null,
                            padding = 12.dp
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(Icons.Rounded.Language, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                Text(
                                    site.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (selected) {
                                    Icon(Icons.Rounded.Check, "انتخاب‌شده", tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                OutlinedButton(
                    onClick = { onSelectParent("") },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text("قرار دادن در «موارد بدون ایمیل»")
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("بستن") }
        }
    )
}

@Composable
internal fun VaultCascadeConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    isDestructive: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = LocketDialogShape,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = { Text(message, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = if (isDestructive) {
                    ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                } else {
                    ButtonDefaults.buttonColors()
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("انصراف") }
        }
    )
}
