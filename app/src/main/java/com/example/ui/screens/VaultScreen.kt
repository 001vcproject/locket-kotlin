package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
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
import com.example.ui.components.rememberLocketDockBottomPadding
import com.example.ui.components.GlassCard
import com.example.ui.components.GlassSearchBar
import com.example.ui.components.LocketBadgePill
import com.example.ui.components.LocketDialogShape
import com.example.ui.components.LocketHeaderBar
import com.example.ui.components.LocketIconTile
import com.example.ui.components.LocketSectionHeader
import com.example.ui.components.LtrText
import com.example.ui.components.ScreenCaptureProtectionEffect
import com.example.ui.components.SecretTextField
import com.example.ui.components.SecurityEmptyState
import com.example.ui.components.locketTextFieldColors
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

    val duplicateIds = remember(items) { vm.findDuplicateVaultIds(items) }
    val activeCount = remember(items) { items.count { !it.trashed } }
    val trashCount = remember(items) { items.count { it.trashed } }
    val isTrashView = filterTab == "TRASH"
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
    val favoriteItems = remember(filtered, filterTab) {
        if (filterTab == "ALL") filtered.filter { it.favorite } else emptyList()
    }
    val regularItems = remember(filtered, filterTab) {
        if (filterTab == "ALL" && favoriteItems.isNotEmpty()) filtered.filter { !it.favorite } else filtered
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
                    onClick = { vm.updateUiState { it.copy(vaultFilterTab = if (isTrashView) "ALL" else "TRASH") } },
                    modifier = Modifier.testTag("vault_toggle_trash")
                ) {
                    BadgedBox(badge = {
                        if (trashCount > 0 && !isTrashView) Badge { Text(PersianFormat.formatInt(trashCount)) }
                    }) {
                        Icon(
                            imageVector = if (isTrashView) Icons.Rounded.Inventory2 else Icons.Rounded.DeleteOutline,
                            contentDescription = if (isTrashView) "بازگشت به موارد فعال" else "سطل زباله",
                            tint = if (isTrashView) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(
                    onClick = { showGenerator = true },
                    modifier = Modifier.testTag("vault_open_generator")
                ) {
                    Icon(Icons.Rounded.Password, "ساخت رمز قوی")
                }
                FilledTonalIconButton(
                    onClick = { showAddDialog = true },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.size(48.dp).testTag("vault_add_item")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "افزودن مورد جدید")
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

        val headerAnimEnabled = LocalAnimationsEnabled.current
        AnimatedContent(
            targetState = isTrashView,
            transitionSpec = {
                (fadeIn(LocketMotion.smoothTween(180, headerAnimEnabled)) +
                    expandVertically(LocketMotion.fluidSpring(headerAnimEnabled))) togetherWith
                    (fadeOut(LocketMotion.exitTween(120, headerAnimEnabled)) +
                        shrinkVertically(LocketMotion.exitTween(120, headerAnimEnabled)))
            },
            label = "vault_header_mode"
        ) { trashMode ->
            if (trashMode) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "سطل زباله (${PersianFormat.formatInt(trashCount)})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error
                    )
                    TextButton(
                        onClick = { vm.updateUiState { it.copy(vaultFilterTab = "ALL") } },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("بازگشت")
                    }
                }
            } else {
                val primaryTabs = listOf(
                    "ALL" to "همه",
                    "LOGIN" to "ورود",
                    "TOTP" to "TOTP",
                    "TOKEN" to "توکن"
                )
                val selectedTabIndex = primaryTabs.indexOfFirst { it.first == filterTab }.coerceAtLeast(0)
                SecondaryTabRow(
                    selectedTabIndex = selectedTabIndex,
                    containerColor = androidx.compose.ui.graphics.Color.Transparent,
                    divider = { HorizontalDivider(color = LocalLocketGlass.current.glassBorderSubtle) },
                    modifier = Modifier.padding(horizontal = 16.dp)
                ) {
                    primaryTabs.forEachIndexed { idx, (id, lbl) ->
                        Tab(
                            selected = idx == selectedTabIndex,
                            onClick = { vm.updateUiState { it.copy(vaultFilterTab = id) } },
                            text = {
                                Text(
                                    text = lbl,
                                    fontWeight = if (idx == selectedTabIndex) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = rememberLocketDockBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (filtered.isEmpty()) {
                item(key = "vault_empty") {
                    SecurityEmptyState(
                        icon = if (isTrashView) Icons.Rounded.DeleteOutline else Icons.Rounded.Shield,
                        title = if (isTrashView) "سطل زباله گاوصندوق خالی است" else "موردی در گاوصندوق نیست",
                        description = if (isTrashView) {
                            "موارد حذف‌شده موقتی پیش از حذف دائمی اینجا قرار می‌گیرند."
                        } else {
                            "رمزها، کدهای TOTP و توکن‌ها با کلید اختصاصی حساب رمزنگاری می‌شوند و روی این گوشی ایمن می‌مانند."
                        },
                        actionLabel = if (!isTrashView && query.isBlank()) "افزودن اولین مورد" else null,
                        onAction = if (!isTrashView && query.isBlank()) { { showAddDialog = true } } else null
                    )
                }
            } else {
                if (favoriteItems.isNotEmpty()) {
                    item(key = "vault_favorites_header") {
                        LocketSectionHeader(
                            title = "علاقه‌مندی‌ها",
                            count = favoriteItems.size,
                            accentColor = LocalLocketGlass.current.amberText
                        )
                    }
                    items(favoriteItems, key = { it.id }) { item ->
                        VaultItemCard(
                            vm = vm,
                            item = item,
                            isDuplicate = item.id in duplicateIds,
                            revealEpoch = revealEpoch,
                            onOpenDetail = { detailItemId = item.id },
                            modifier = Modifier.animateItem()
                        )
                    }
                    if (regularItems.isNotEmpty()) {
                        item(key = "vault_all_header") {
                            LocketSectionHeader(
                                title = "سایر موارد",
                                count = regularItems.size,
                                accentColor = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
                items(regularItems, key = { it.id }) { item ->
                    VaultItemCard(
                        vm = vm,
                        item = item,
                        isDuplicate = item.id in duplicateIds,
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
            onCopy = { pwd -> vm.copySecret("رمز تولیدشده", pwd) }
        )
    }
}

@Composable
internal fun VaultItemCard(
    vm: LocketViewModel,
    item: VaultItemEntity,
    isDuplicate: Boolean,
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
    val animationsEnabled = LocalAnimationsEnabled.current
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
                if (item.usernameOrLabel.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        LtrText(
                            item.usernameOrLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        // H-09: username is copyable (keep full 48.dp touch target).
                        IconButton(
                            onClick = { vm.copySecret("نام کاربری", item.usernameOrLabel) }
                        ) {
                            Icon(
                                Icons.Rounded.ContentCopy,
                                "کپی نام کاربری",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    Text(
                        text = kindLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = kindTint
                    )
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
                        AnimatedContent(
                            targetState = item.favorite,
                            transitionSpec = {
                                (fadeIn(LocketMotion.smoothTween(140, animationsEnabled)) +
                                    scaleIn(initialScale = 0.7f, animationSpec = LocketMotion.snappySpring(animationsEnabled))) togetherWith
                                    (fadeOut(LocketMotion.exitTween(90, animationsEnabled)) +
                                        scaleOut(targetScale = 0.7f, animationSpec = LocketMotion.exitTween(90, animationsEnabled)))
                            },
                            label = "vault_fav_star"
                        ) { fav ->
                            Icon(
                                if (fav) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                                "علاقه‌مندی",
                                tint = if (fav) glass.amberText else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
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
                TotpCodeBanner(
                    itemId = item.id,
                    cfg = decrypted?.totpConfig,
                    kindTint = kindTint,
                    onCopy = { liveCode -> vm.copySecret("کد یک‌بارمصرف", liveCode) }
                )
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
                            transitionSpec = {
                                fadeIn(LocketMotion.smoothTween(180, animationsEnabled)) togetherWith
                                    fadeOut(LocketMotion.exitTween(120, animationsEnabled))
                            },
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
                        AnimatedVisibility(
                            visible = revealed,
                            enter = expandVertically(LocketMotion.fluidSpring(animationsEnabled)) +
                                fadeIn(LocketMotion.smoothTween(160, animationsEnabled)),
                            exit = shrinkVertically(LocketMotion.exitTween(120, animationsEnabled)) +
                                fadeOut(LocketMotion.exitTween(90, animationsEnabled))
                        ) {
                            Text(
                                "مخفی‌سازی خودکار: ${PersianFormat.formatInt(revealRemaining)} ثانیه",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    Row {
                        IconButton(onClick = { revealed = !revealed }) {
                            AnimatedContent(
                                targetState = revealed,
                                transitionSpec = {
                                    (fadeIn(LocketMotion.smoothTween(140, animationsEnabled)) +
                                        scaleIn(initialScale = 0.8f, animationSpec = LocketMotion.snappySpring(animationsEnabled))) togetherWith
                                        (fadeOut(LocketMotion.exitTween(90, animationsEnabled)) +
                                            scaleOut(targetScale = 0.8f, animationSpec = LocketMotion.exitTween(90, animationsEnabled)))
                                },
                                label = "vault_reveal_icon"
                            ) { shown ->
                                Icon(
                                    if (shown) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    if (shown) "مخفی کردن" else "نمایش"
                                )
                            }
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

/**
 * Isolated self-ticking TOTP banner so 1-second countdown ticks ONLY recompose
 * visible TOTP cards — never the VaultScreen header, search bar, or LOGIN/TOKEN items.
 */
@Composable
private fun TotpCodeBanner(
    itemId: String,
    cfg: com.example.modules.vault.TotpConfig?,
    kindTint: androidx.compose.ui.graphics.Color,
    onCopy: (String) -> Unit
) {
    val glass = LocalLocketGlass.current
    val animationsEnabled = LocalAnimationsEnabled.current
    var tickSec by remember { mutableLongStateOf(System.currentTimeMillis() / 1000L) }
    LaunchedEffect(itemId) {
        while (true) {
            delay(1000)
            tickSec = System.currentTimeMillis() / 1000L
        }
    }
    val period = cfg?.periodSeconds ?: 30
    val codeRes = remember(cfg, tickSec / period.coerceAtLeast(1)) {
        cfg?.let { TotpEngine.generateCode(it, tickSec) }
    }
    val rem = TotpEngine.secondsRemaining(period, tickSec)
    val progress = rem.toFloat() / period.coerceAtLeast(1).toFloat()
    val animatedProgressState = animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = if (animationsEnabled) tween(durationMillis = 850, easing = LinearEasing)
        else androidx.compose.animation.core.snap(),
        label = "totp_arc_$itemId"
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
                    drawArc(ringColor, -90f, 360f * animatedProgressState.value, false, style = Stroke(5.5f, cap = StrokeCap.Round))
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
                AnimatedContent(
                    targetState = codeText,
                    transitionSpec = {
                        fadeIn(LocketMotion.smoothTween(180, animationsEnabled)) togetherWith
                            fadeOut(LocketMotion.exitTween(120, animationsEnabled))
                    },
                    label = "totp_code_rollover"
                ) { displayedCode ->
                    LtrText(
                        displayedCode,
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontFamily = VazirmatnFamily,
                            fontFeatureSettings = "tnum",
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 2.sp
                        ),
                        color = ringColor
                    )
                }
            } else {
                Text("تنظیمات TOTP نامعتبر است", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
        codeRes?.getOrNull()?.let { liveCode ->
            FilledTonalButton(
                onClick = { onCopy(liveCode) },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.ContentCopy, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("کپی کد")
            }
        }
    }
}
