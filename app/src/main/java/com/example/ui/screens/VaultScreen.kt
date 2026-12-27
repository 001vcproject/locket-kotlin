package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import com.example.ui.components.GlassCard
import com.example.ui.components.GlassSearchBar
import com.example.ui.components.ScreenCaptureProtectionEffect
import com.example.ui.components.SectionStatusView
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.LocketMotion
import kotlinx.coroutines.delay

@Composable
fun VaultScreen(vm: LocketViewModel) {
    // Strictly block screenshots and screen recording across the entire Vault
    ScreenCaptureProtectionEffect(true)

    val items by vm.vaultItems.collectAsStateWithLifecycle()
    val revealEpoch by vm.vaultRevealEpoch.collectAsStateWithLifecycle()
    var filterTab by remember { mutableStateOf("ALL") } // ALL, LOGIN, TOTP, TOKEN, TRASH
    var query by remember { mutableStateOf("") }
    var showAddDialog by remember { mutableStateOf(false) }
    var showGenerator by remember { mutableStateOf(false) }
    var tickSec by remember { mutableLongStateOf(System.currentTimeMillis() / 1000L) }

    // Single lightweight 1s tick ONLY while Vault is visible for live TOTP countdown
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            tickSec = System.currentTimeMillis() / 1000L
        }
    }

    val duplicateIds = remember(items) { vm.container.vaultRepository.findDuplicateIds(items) }
    val filtered = remember(items, filterTab, query) {
        val byTab = items.filter { item ->
            when (filterTab) {
                "TRASH" -> item.trashed
                "ALL" -> !item.trashed
                else -> !item.trashed && item.itemKind == filterTab
            }
        }
        // Strictly searches ONLY title/username/website — NEVER secrets!
        vm.container.vaultRepository.searchSafe(byTab, query)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f).padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f))
                        .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.32f), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "گاوصندوق",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "اسکرین‌شات در این بخش مسدود است",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { showGenerator = true }, modifier = Modifier.testTag("vault_open_generator")) {
                    Icon(Icons.Rounded.Password, "ساخت رمز قوی")
                }
                FilledTonalButton(onClick = { showAddDialog = true }, shape = RoundedCornerShape(16.dp), modifier = Modifier.heightIn(min = 48.dp).testTag("vault_add_item")) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("افزودن")
                }
            }
        }

        GlassSearchBar(
            query = query,
            onQueryChange = { query = it },
            placeholder = "جستجو در عنوان، نام کاربری یا سایت (نه رمز)...",
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("ALL" to "همه", "LOGIN" to "ورود", "TOTP" to "کد یک‌بارمصرف", "TOKEN" to "توکن", "TRASH" to "سطل زباله").forEach { (id, lbl) ->
                FilterChip(selected = filterTab == id, onClick = { filterTab = id }, label = { Text(lbl) }, modifier = Modifier.heightIn(min = 48.dp))
            }
        }
        Spacer(Modifier.height(8.dp))

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (filtered.isEmpty()) {
                item {
                    GlassCard {
                        SectionStatusView(
                            icon = Icons.Rounded.Shield,
                            title = "موردی در گاوصندوق نیست",
                            description = "رمزها، کدهای TOTP و توکن‌ها با کلید اختصاصی حساب رمزنگاری می‌شوند و روی این گوشی ایمن می‌مانند."
                        )
                    }
                }
            } else {
                items(filtered, key = { it.id }) { item ->
                    VaultItemCard(
                        vm = vm,
                        item = item,
                        isDuplicate = item.id in duplicateIds,
                        tickSec = tickSec,
                        revealEpoch = revealEpoch,
                        modifier = Modifier.animateItem()
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        AddVaultItemDialog(
            onDismiss = { showAddDialog = false },
            onSave = { kind, title, user, site, secret, notes, algo, digits, period, onErr ->
                vm.saveVaultItem(kind, title, user, site, secret, notes, algo, digits, period) { err ->
                    if (err == null) showAddDialog = false else onErr(err.userMessageFa)
                }
            }
        )
    }

    if (showGenerator) {
        PasswordGeneratorDialog(
            onDismiss = { showGenerator = false },
            onCopy = { pwd -> vm.copySecret("Generated Password", pwd) }
        )
    }
}

@Composable
private fun VaultItemCard(
    vm: LocketViewModel,
    item: VaultItemEntity,
    isDuplicate: Boolean,
    tickSec: Long,
    revealEpoch: Long,
    modifier: Modifier = Modifier
) {
    var revealed by remember(revealEpoch) { mutableStateOf(false) }
    var revealRemaining by remember(revealEpoch) { mutableIntStateOf(0) }
    var confirmDeleteForever by remember { mutableStateOf(false) }
    val decrypted = remember(item, revealed, tickSec) {
        if (revealed || item.itemKind == "TOTP") vm.decryptVaultItemSafe(item) else null
    }

    // Auto-hide revealed secret after 30 seconds
    LaunchedEffect(revealed) {
        if (revealed) {
            revealRemaining = 30
            while (revealRemaining > 0 && revealed) {
                delay(1000)
                revealRemaining--
            }
            revealed = false
        }
    }

    GlassCard(
        elevated = item.favorite,
        accentTint = if (item.favorite) MaterialTheme.colorScheme.primary else null,
        modifier = modifier
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        item.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isDuplicate) {
                        Text("تکراری", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                }
                if (item.usernameOrLabel.isNotBlank()) {
                    Text(
                        item.usernameOrLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (item.websiteOrApp.isNotBlank()) {
                    Text(
                        item.websiteOrApp,
                        fontFamily = JetBrainsMonoFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row {
                if (item.trashed) {
                    TextButton(onClick = { vm.restoreVaultItem(item) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("بازیابی") }
                    TextButton(onClick = { confirmDeleteForever = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text("حذف دائم", color = MaterialTheme.colorScheme.error) }
                } else {
                    IconButton(onClick = { vm.toggleVaultFav(item) }) {
                        Icon(
                            if (item.favorite) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                            "علاقه‌مندی",
                            tint = if (item.favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { vm.trashVaultItem(item) }) {
                        Icon(Icons.Rounded.DeleteOutline, "انتقال به سطل زباله")
                    }
                }
            }
        }

        if (!item.trashed) {
            Spacer(Modifier.height(8.dp))
            if (item.itemKind == "TOTP") {
                val cfg = decrypted?.totpConfig
                val codeRes = cfg?.let { TotpEngine.generateCode(it, tickSec) }
                val rem = TotpEngine.secondsRemaining(cfg?.periodSeconds ?: 30, tickSec)
                val progress = rem.toFloat() / (cfg?.periodSeconds ?: 30).toFloat()
                val animatedProgress by animateFloatAsState(
                    targetValue = progress.coerceIn(0f, 1f),
                    animationSpec = tween(durationMillis = 850, easing = LinearEasing),
                    label = "totp_arc_${item.id}"
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(modifier = Modifier.size(38.dp), contentAlignment = Alignment.Center) {
                            val ringColor = if (rem <= 5) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                drawArc(ringColor.copy(alpha = 0.2f), -90f, 360f, false, style = Stroke(5f))
                                drawArc(ringColor, -90f, 360f * animatedProgress, false, style = Stroke(5f, cap = StrokeCap.Round))
                            }
                            Text(PersianFormat.formatInt(rem), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                        }
                        val codeText = codeRes?.getOrNull()?.let { PersianFormat.formatSecretCodeLatin(it) }
                        if (codeText != null) {
                            Text(codeText, fontFamily = JetBrainsMonoFamily, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        } else {
                            Text("تنظیمات TOTP نامعتبر است", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                    codeRes?.getOrNull()?.let { liveCode ->
                        FilledTonalButton(onClick = { vm.copySecret("TOTP", liveCode) }, shape = RoundedCornerShape(14.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Rounded.ContentCopy, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("کپی کد")
                        }
                    }
                }
            } else {
                // Login / Service Token: fixed dots unless revealed (auto-hides in 30s)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        AnimatedContent(
                            targetState = if (revealed && decrypted != null) decrypted.secret else "••••••••••••",
                            transitionSpec = { fadeIn(LocketMotion.smoothTween(180)) togetherWith fadeOut(LocketMotion.smoothTween(120)) },
                            label = "vault_secret_reveal"
                        ) { displayed ->
                            Text(
                                text = displayed,
                                fontFamily = JetBrainsMonoFamily,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        if (revealed) {
                            Text("مخفی‌سازی خودکار: ${PersianFormat.formatInt(revealRemaining)} ثانیه", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    Row {
                        IconButton(onClick = { revealed = !revealed }) {
                            Icon(if (revealed) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (revealed) "مخفی کردن" else "نمایش")
                        }
                        IconButton(onClick = {
                            vm.decryptVaultItemSafe(item)?.secret?.let { sec ->
                                vm.copySecret(item.title, sec)
                            }
                        }) {
                            Icon(Icons.Rounded.ContentCopy, "کپی امن")
                        }
                    }
                }
            }
        }
    }

    if (confirmDeleteForever) {
        AlertDialog(
            onDismissRequest = { confirmDeleteForever = false },
            title = { Text("حذف دائمی از گاوصندوق") },
            text = { Text("آیا «${item.title}» برای همیشه حذف شود؟ این عمل قابل بازگشت نیست.") },
            confirmButton = {
                Button(
                    onClick = { confirmDeleteForever = false; vm.deleteVaultForever(item) },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("حذف دائم") }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteForever = false }) { Text("انصراف") } }
        )
    }
}

@Composable
private fun AddVaultItemDialog(
    onDismiss: () -> Unit,
    onSave: (String, String, String, String, String, String, TotpAlgorithm, Int, Int, (String) -> Unit) -> Unit
) {
    var kind by remember { mutableStateOf("LOGIN") }
    var title by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var site by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var otpAuthUri by remember { mutableStateOf("") }
    var algo by remember { mutableStateOf(TotpAlgorithm.SHA1) }
    var digits by remember { mutableIntStateOf(6) }
    var errorText by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("افزودن به گاوصندوق") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("LOGIN" to "ورود", "TOTP" to "TOTP", "TOKEN" to "توکن").forEach { (id, lbl) ->
                        FilterChip(selected = kind == id, onClick = { kind = id; errorText = null }, label = { Text(lbl) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                if (kind == "TOTP") {
                    OutlinedTextField(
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
                                errorText = null
                            }
                        },
                        label = { Text("لینک otpauth:// (اختیاری)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("عنوان سرویس") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = user, onValueChange = { user = it }, label = { Text(if (kind == "TOKEN") "برچسب توکن" else "نام کاربری") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (kind == "LOGIN") {
                    OutlinedTextField(value = site, onValueChange = { site = it }, label = { Text("وب‌سایت یا اپ") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                OutlinedTextField(value = secret, onValueChange = { secret = it; errorText = null }, label = { Text(if (kind == "TOTP") "کلید Base32" else "رمز / توکن") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (kind == "TOTP") {
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(TotpAlgorithm.SHA1, TotpAlgorithm.SHA256, TotpAlgorithm.SHA512).forEach { a ->
                            FilterChip(selected = algo == a, onClick = { algo = a }, label = { Text(a.name) }, modifier = Modifier.heightIn(min = 48.dp))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(6, 8).forEach { d ->
                            FilterChip(selected = digits == d, onClick = { digits = d }, label = { Text("${PersianFormat.formatInt(d)} رقم") }, modifier = Modifier.heightIn(min = 48.dp))
                        }
                    }
                }
                OutlinedTextField(value = notes, onValueChange = { notes = it }, label = { Text("یادداشت (اختیاری)") }, modifier = Modifier.fillMaxWidth())
                errorText?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(kind, title, user, site, secret, notes, algo, digits, 30) { errorText = it } }) {
                Text("ذخیره امن")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("انصراف") } }
    )
}

@Composable
private fun PasswordGeneratorDialog(onDismiss: () -> Unit, onCopy: (String) -> Unit) {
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

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("تولیدکننده رمز امن") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GlassCard(padding = 12.dp) {
                    Text(generated, fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Spacer(Modifier.height(4.dp))
                    Text("قدرت رمز: ${strength.labelFa}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
                Text("طول رمز: ${PersianFormat.formatInt(length.toInt())}")
                Slider(value = length, onValueChange = { length = it; regen() }, valueRange = 8f..32f)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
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
