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
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketColors
import com.example.ui.theme.LocketMotion
import com.example.ui.theme.VazirmatnFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun VaultScreen(vm: LocketViewModel) {
    // Strictly block screenshots and screen recording across the entire Vault
    ScreenCaptureProtectionEffect(true)

    val items by vm.vaultItems.collectAsStateWithLifecycle()
    val revealEpoch by vm.vaultRevealEpoch.collectAsStateWithLifecycle()
    // M-06: filter/search in the ViewModel; open-item state saveable by id.
    // Secrets are never part of either (see AddVaultItemDialog).
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val filterTab = uiState.vaultFilterTab
    val query = uiState.vaultQuery
    var showAddDialog by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf(false)
    }
    var detailItemId by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf<String?>(null)
    }
    val detailItem = items.firstOrNull { it.id == detailItemId }
    var editingItemId by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf<String?>(null)
    }
    val editingItem = items.firstOrNull { it.id == editingItemId }

    // M-07: a search hit / deep link opens the specific vault item.
    val pendingLink by vm.pendingDeepLink.collectAsStateWithLifecycle()
    LaunchedEffect(pendingLink, items) {
        val link = pendingLink
        if (link is com.example.ui.LocketDeepLink.Vault) {
            if (link.itemId != null) detailItemId = link.itemId
            vm.consumeDeepLink(link)
        }
    }
    var showGenerator by remember { mutableStateOf(false) }
    var tickSec by remember { mutableLongStateOf(System.currentTimeMillis() / 1000L) }

    // Single lightweight 1s tick ONLY while Vault is visible for live TOTP countdown
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            tickSec = System.currentTimeMillis() / 1000L
        }
    }

    val duplicateIds = remember(items) { vm.findDuplicateVaultIds(items) }
    val activeCount = remember(items) { items.count { !it.trashed } }
    val filtered = remember(items, filterTab, query) {
        val byTab = items.filter { item ->
            when (filterTab) {
                "TRASH" -> item.trashed
                "ALL" -> !item.trashed
                else -> !item.trashed && item.itemKind == filterTab
            }
        }
        // Strictly searches ONLY title/username/website — NEVER secrets!
        vm.searchVaultSafe(byTab, query)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        LocketHeaderBar(
            title = "گاوصندوق",
            subtitle = "${PersianFormat.formatInt(activeCount)} مورد فعال • محافظت در برابر اسکرین‌شات",
            leadingContent = {
                LocketIconTile(
                    icon = Icons.Rounded.Shield,
                    tint = MaterialTheme.colorScheme.primary,
                    size = 42.dp,
                    iconSize = 22.dp,
                    cornerRadius = 14.dp
                )
            },
            trailingContent = {
                IconButton(
                    onClick = { showGenerator = true },
                    modifier = Modifier.testTag("vault_open_generator")
                ) {
                    Icon(Icons.Rounded.Password, "ساخت رمز قوی")
                }
                FilledTonalButton(
                    onClick = { showAddDialog = true },
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("vault_add_item")
                ) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("افزودن")
                }
            }
        )

        GlassSearchBar(
            query = query,
            onQueryChange = { q -> vm.updateUiState { it.copy(vaultQuery = q) } },
            placeholder = "جستجو در عنوان، نام کاربری یا سایت (نه رمز)...",
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        Spacer(Modifier.height(8.dp))
        // M-11: FlowRow wraps instead of scrolling chips off-screen.
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("ALL" to "همه", "LOGIN" to "ورود", "TOTP" to "کد یک‌بارمصرف", "TOKEN" to "توکن", "TRASH" to "سطل زباله").forEach { (id, lbl) ->
                FilterChip(
                    selected = filterTab == id,
                    onClick = { vm.updateUiState { it.copy(vaultFilterTab = id) } },
                    label = { Text(lbl) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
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
                        onOpenDetail = { detailItemId = item.id },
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

    // H-09: detail view (notes displayed, username copyable) + edit flow.
    detailItem?.let { item ->
        val decrypted by produceState<com.example.modules.vault.DecryptedVaultItem?>(
            initialValue = null, item.id, item.updatedAt
        ) {
            value = withContext(Dispatchers.Default) { vm.decryptVaultItemSafe(item) }
        }
        VaultItemDetailDialog(
            title = item.title,
            username = item.usernameOrLabel,
            website = item.websiteOrApp,
            notes = decrypted?.notes.orEmpty(),
            secret = decrypted?.secret.orEmpty(),
            decryptFailed = decrypted == null,
            onCopyUsername = { vm.copySecret("نام کاربری", item.usernameOrLabel) },
            onCopySecret = {
                decrypted?.secret?.let { vm.copySecret(item.title, it) }
            },
            onEdit = {
                editingItemId = item.id
                detailItemId = null
            },
            onDismiss = { detailItemId = null }
        )
    }

    editingItem?.let { item ->
        val decrypted by produceState<com.example.modules.vault.DecryptedVaultItem?>(
            initialValue = null, item.id, item.updatedAt
        ) {
            value = withContext(Dispatchers.Default) { vm.decryptVaultItemSafe(item) }
        }
        if (decrypted != null) {
            AddVaultItemDialog(
                existing = item,
                initialDecrypted = decrypted,
                onDismiss = { editingItemId = null },
                onSave = { kind, title, user, site, secret, notes, algo, digits, period, onErr ->
                    vm.saveVaultItem(
                        kind, title, user, site, secret, notes, algo, digits, period,
                        existing = item
                    ) { err ->
                        if (err == null) editingItemId = null else onErr(err.userMessageFa)
                    }
                }
            )
        }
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
    onOpenDetail: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var revealed by remember(revealEpoch) { mutableStateOf(false) }
    var revealRemaining by remember(revealEpoch) { mutableIntStateOf(0) }
    var confirmDeleteForever by remember { mutableStateOf(false) }
    // U12: Decrypt off the main thread and NEVER key decryption by tickSec (which previously decrypted every 1s!).
    val decrypted by produceState<com.example.modules.vault.DecryptedVaultItem?>(
        initialValue = null,
        item.id,
        item.updatedAt,
        revealed
    ) {
        value = if (revealed || item.itemKind == "TOTP") {
            withContext(Dispatchers.Default) { vm.decryptVaultItemSafe(item) }
        } else {
            null
        }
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

    val glass = LocalLocketGlass.current
    val kindIcon = when (item.itemKind) {
        "TOTP" -> Icons.Rounded.Timer
        "TOKEN" -> Icons.Rounded.VpnKey
        else -> Icons.Rounded.Key
    }
    val kindLabel = when (item.itemKind) {
        "TOTP" -> "کد یک‌بارمصرف"
        "TOKEN" -> "توکن"
        else -> "ورود"
    }
    val kindTint = when (item.itemKind) {
        "TOTP" -> glass.violetText
        "TOKEN" -> glass.mintText
        else -> MaterialTheme.colorScheme.primary
    }

    GlassCard(
        elevated = item.favorite,
        accentTint = if (item.favorite) MaterialTheme.colorScheme.primary else null,
        onClick = if (item.trashed) null else onOpenDetail,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LocketIconTile(
                icon = kindIcon,
                tint = kindTint,
                size = 42.dp,
                iconSize = 20.dp,
                cornerRadius = 13.dp
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                        LocketBadgePill("تکراری", MaterialTheme.colorScheme.error)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LocketBadgePill(kindLabel, kindTint)
                    if (item.usernameOrLabel.isNotBlank()) {
                        LtrText(
                            item.usernameOrLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        // H-09: username is copyable.
                        IconButton(
                            onClick = { vm.copySecret("نام کاربری", item.usernameOrLabel) },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                Icons.Rounded.ContentCopy,
                                "کپی نام کاربری",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (item.websiteOrApp.isNotBlank()) {
                    LtrText(
                        item.websiteOrApp,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = VazirmatnFamily,
                            fontFeatureSettings = "tnum"
                        ),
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
                            tint = if (item.favorite) glass.amberText else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { vm.trashVaultItem(item) }) {
                        Icon(Icons.Rounded.DeleteOutline, "انتقال به سطل زباله", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        if (!item.trashed) {
            Spacer(Modifier.height(10.dp))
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
                val ringColor = if (rem <= 5) MaterialTheme.colorScheme.error else kindTint
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(ringColor.copy(alpha = if (glass.isDark) 0.14f else 0.08f))
                        .border(1.dp, ringColor.copy(alpha = if (glass.isDark) 0.28f else 0.18f), RoundedCornerShape(16.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                drawArc(ringColor.copy(alpha = 0.22f), -90f, 360f, false, style = Stroke(5.5f))
                                drawArc(ringColor, -90f, 360f * animatedProgress, false, style = Stroke(5.5f, cap = StrokeCap.Round))
                            }
                            Text(
                                PersianFormat.formatInt(rem),
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.Bold,
                                color = ringColor
                            )
                        }
                        val codeText = codeRes?.getOrNull()?.let { PersianFormat.formatSecretCodeLatin(it) }
                        if (codeText != null) {
                            LtrText(
                                codeText,
                                style = MaterialTheme.typography.headlineSmall.copy(
                                    fontFamily = VazirmatnFamily,
                                    fontFeatureSettings = "tnum",
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 2.sp
                                ),
                                color = ringColor
                            )
                        } else {
                            Text("تنظیمات TOTP نامعتبر است", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                    codeRes?.getOrNull()?.let { liveCode ->
                        FilledTonalButton(
                            onClick = { vm.copySecret("TOTP", liveCode) },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.ContentCopy, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("کپی کد")
                        }
                    }
                }
            } else {
                // Login / Service Token: sleek frosted reveal box (auto-hides in 30s)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = if (glass.isDark) 0.08f else 0.05f))
                        .border(1.dp, glass.glassBorderSubtle, RoundedCornerShape(16.dp))
                        .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        AnimatedContent(
                            targetState = if (revealed) decrypted?.secret ?: "••••••••••••" else "••••••••••••",
                            transitionSpec = { fadeIn(LocketMotion.smoothTween(180)) togetherWith fadeOut(LocketMotion.smoothTween(120)) },
                            label = "vault_secret_reveal"
                        ) { displayed ->
                            LtrText(
                                text = displayed,
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontFamily = VazirmatnFamily,
                                    fontFeatureSettings = "tnum",
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = if (revealed) 0.4.sp else 1.5.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (revealed) {
                            Text(
                                "مخفی‌سازی خودکار: ${PersianFormat.formatInt(revealRemaining)} ثانیه",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    Row {
                        IconButton(onClick = { revealed = !revealed }) {
                            Icon(if (revealed) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (revealed) "مخفی کردن" else "نمایش")
                        }
                        IconButton(onClick = {
                            scope.launch(Dispatchers.Default) {
                                vm.decryptVaultItemSafe(item)?.secret?.let { sec ->
                                    withContext(Dispatchers.Main) {
                                        vm.copySecret(item.title, sec)
                                    }
                                }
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
            shape = LocketDialogShape,
            title = { Text("حذف دائمی از گاوصندوق", fontWeight = FontWeight.Bold) },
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
internal fun AddVaultItemDialog(
    existing: VaultItemEntity? = null,
    initialDecrypted: com.example.modules.vault.DecryptedVaultItem? = null,
    onDismiss: () -> Unit,
    onSave: (String, String, String, String, String, String, TotpAlgorithm, Int, Int, (String) -> Unit) -> Unit
) {
    // H-07/M-06: secrets live in remember, never rememberSaveable (saved
    // state). Non-secret draft fields are saveable so rotation keeps them.
    var kind by androidx.compose.runtime.saveable.rememberSaveable(existing?.id) {
        mutableStateOf(existing?.itemKind ?: "LOGIN")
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
    var errorText by remember { mutableStateOf<String?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }

    val dirty = if (existing == null) {
        title.isNotBlank() || user.isNotBlank() || site.isNotBlank() ||
            secret.isNotBlank() || notes.isNotBlank() || otpAuthUri.isNotBlank()
    } else {
        title != existing.title || user != existing.usernameOrLabel ||
            site != existing.websiteOrApp ||
            secret != initialDecrypted?.secret.orEmpty() ||
            notes != initialDecrypted?.notes.orEmpty() || otpAuthUri.isNotBlank()
    }

    LocketFullScreenEditor(
        onDismissRequest = { if (dirty) confirmDiscard = true else onDismiss() },
        title = { Text(if (existing != null) "ویرایش مورد گاوصندوق" else "افزودن به گاوصندوق", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("LOGIN" to "ورود", "TOTP" to "TOTP", "TOKEN" to "توکن").forEach { (id, lbl) ->
                        FilterChip(selected = kind == id, onClick = { kind = id; errorText = null }, label = { Text(lbl) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                if (kind == "TOTP") {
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
                                errorText = null
                            }
                        },
                        label = "لینک otpauth:// (اختیاری)",
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("عنوان سرویس") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = user, onValueChange = { user = it }, label = { Text(if (kind == "TOKEN") "برچسب توکن" else "نام کاربری") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (kind == "LOGIN") {
                    OutlinedTextField(value = site, onValueChange = { site = it }, label = { Text("وب‌سایت یا اپ") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                // H-07: masked, password keyboard, reveal toggle.
                SecretTextField(
                    value = secret,
                    onValueChange = { secret = it; errorText = null },
                    label = if (kind == "TOTP") "کلید Base32" else "رمز / توکن",
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "vault_secret_input"
                )
                if (kind == "TOTP") {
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
                }
                OutlinedTextField(value = notes, onValueChange = { notes = it }, label = { Text("یادداشت (اختیاری)") }, modifier = Modifier.fillMaxWidth())
                errorText?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(kind, title, user, site, secret, notes, algo, digits, initialDecrypted?.totpConfig?.periodSeconds ?: 30) { errorText = it } }) {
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

    val strengthScore = (strength.score.coerceIn(0, 4) / 4f).coerceAtLeast(0.12f)
    val strengthColor = when (strength.score) {
        4, 3 -> LocalLocketGlass.current.mintText
        2 -> LocalLocketGlass.current.amberText
        else -> MaterialTheme.colorScheme.error
    }
    val animStrength by animateFloatAsState(
        targetValue = strengthScore,
        animationSpec = LocketMotion.fluidSpring(),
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
                        LocketBadgePill(strength.labelFa, strengthColor)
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
                        Column(modifier = Modifier.weight(1f)) {
                            Text("رمز / توکن", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            LtrText(
                                if (revealed) secret else "••••••••••••",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                        IconButton(onClick = { revealed = !revealed }) {
                            Icon(
                                if (revealed) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                if (revealed) "مخفی کردن" else "نمایش"
                            )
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
