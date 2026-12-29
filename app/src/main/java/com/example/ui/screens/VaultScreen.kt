package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.data.VaultItemEntity
import com.example.core.util.PersianFormat
import com.example.modules.vault.DecryptedVaultItem
import com.example.modules.vault.VaultHierarchyBuilder
import com.example.modules.vault.VaultInboxGroup
import com.example.modules.vault.VaultItemKind
import com.example.ui.LocketDeepLink
import com.example.ui.LocketViewModel
import com.example.ui.components.GlassCard
import com.example.ui.components.GlassSearchBar
import com.example.ui.components.LocketBadgePill
import com.example.ui.components.LocketHeaderBar
import com.example.ui.components.LocketIconTile
import com.example.ui.components.LocketSectionHeader
import com.example.ui.components.LtrText
import com.example.ui.components.ScreenCaptureProtectionEffect
import com.example.ui.components.SecurityEmptyState
import com.example.ui.components.rememberLocketDockBottomPadding
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun VaultScreen(vm: LocketViewModel) {
    // Strictly block screenshots and screen recording across the entire Vault
    ScreenCaptureProtectionEffect(true)

    val items by vm.vaultItems.collectAsStateWithLifecycle()
    val revealEpoch by vm.vaultRevealEpoch.collectAsStateWithLifecycle()
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val query = uiState.vaultQuery

    var selectedEmailId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedSiteId by rememberSaveable { mutableStateOf<String?>(null) }
    var showTrash by rememberSaveable { mutableStateOf(false) }

    var showAddEmail by rememberSaveable { mutableStateOf(false) }
    var editingEmailId by rememberSaveable { mutableStateOf<String?>(null) }

    var showAddItem by rememberSaveable { mutableStateOf(false) }
    var addItemDefaultKind by rememberSaveable { mutableStateOf(VaultItemKind.LOGIN) }
    var addItemParentId by rememberSaveable { mutableStateOf<String?>(null) }
    var addItemRestrictToFields by rememberSaveable { mutableStateOf(false) }

    var editingItemId by rememberSaveable { mutableStateOf<String?>(null) }
    var reassignItemId by rememberSaveable { mutableStateOf<String?>(null) }
    var trashConfirmTargetId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteForeverTargetId by rememberSaveable { mutableStateOf<String?>(null) }
    var showGenerator by remember { mutableStateOf(false) }

    val hierarchy = remember(items) { VaultHierarchyBuilder.build(items) }
    val filteredHierarchy = remember(hierarchy, query) { VaultHierarchyBuilder.search(hierarchy, query) }
    val duplicateIds = remember(items) { vm.findDuplicateVaultIds(items) }

    val selectedInbox = remember(hierarchy, selectedEmailId) {
        selectedEmailId?.let { id -> hierarchy.inboxes.firstOrNull { it.email.id == id } }
    }
    val selectedSiteGroup = remember(selectedInbox, selectedSiteId) {
        val siteId = selectedSiteId ?: return@remember null
        selectedInbox?.sites?.firstOrNull { it.site.id == siteId }
    }

    // Clear stale selection if the open email/site was deleted or trashed.
    LaunchedEffect(selectedEmailId, selectedInbox) {
        if (selectedEmailId != null && selectedInbox == null) {
            selectedEmailId = null
            selectedSiteId = null
        }
    }
    LaunchedEffect(selectedSiteId, selectedSiteGroup) {
        if (selectedSiteId != null && selectedSiteGroup == null) {
            selectedSiteId = null
        }
    }

    // Deep links from Home GlobalSearch jump directly to the owning email / linked site.
    val pendingLink by vm.pendingDeepLink.collectAsStateWithLifecycle()
    LaunchedEffect(pendingLink, items) {
        val link = pendingLink
        if (link is LocketDeepLink.Vault) {
            val targetId = link.itemId
            if (targetId != null) {
                val ownerEmailId = VaultHierarchyBuilder.findOwningEmailId(items, targetId)
                val ownerSiteId = VaultHierarchyBuilder.findOwningSiteId(items, targetId)
                showTrash = false
                if (ownerEmailId != null) {
                    selectedEmailId = ownerEmailId
                    selectedSiteId = ownerSiteId
                } else {
                    selectedEmailId = null
                    selectedSiteId = null
                    val target = items.firstOrNull { it.id == targetId }
                    if (target != null) {
                        vm.updateUiState { it.copy(vaultQuery = target.title) }
                    }
                }
            }
            vm.consumeDeepLink(link)
        }
    }

    // In-screen navigation back handling
    BackHandler(enabled = selectedSiteId != null || selectedEmailId != null || showTrash) {
        when {
            selectedSiteId != null -> selectedSiteId = null
            selectedEmailId != null -> selectedEmailId = null
            showTrash -> showTrash = false
        }
    }

    val activeScreenKey = when {
        selectedSiteGroup != null && selectedInbox != null -> "site:${selectedSiteGroup.site.id}"
        selectedInbox != null -> "email:${selectedInbox.email.id}"
        showTrash -> "trash"
        else -> "home"
    }
    val animsEnabled = LocalAnimationsEnabled.current

    AnimatedContent(
        targetState = activeScreenKey,
        transitionSpec = {
            fadeIn(LocketMotion.smoothTween(180, animsEnabled)) togetherWith
                fadeOut(LocketMotion.exitTween(120, animsEnabled))
        },
        label = "vault_navigation"
    ) { key ->
        when {
            key.startsWith("site:") && selectedInbox != null && selectedSiteGroup != null -> {
                VaultSiteDetailView(
                    vm = vm,
                    siteGroup = selectedSiteGroup,
                    parentEmail = selectedInbox.email,
                    revealEpoch = revealEpoch,
                    onBack = { selectedSiteId = null },
                    onEditSite = { editingItemId = selectedSiteGroup.site.id },
                    onMoveSite = { reassignItemId = selectedSiteGroup.site.id },
                    onTrashSite = { trashConfirmTargetId = selectedSiteGroup.site.id },
                    onAddExtraField = {
                        addItemDefaultKind = VaultItemKind.TOKEN
                        addItemParentId = selectedSiteGroup.site.id
                        addItemRestrictToFields = true
                        showAddItem = true
                    },
                    onEditField = { editingItemId = it.id },
                    onMoveField = { reassignItemId = it.id },
                    onTrashField = { vm.trashVaultItem(it) }
                )
            }
            key.startsWith("email:") && selectedInbox != null -> {
                VaultEmailDetailView(
                    vm = vm,
                    inbox = selectedInbox,
                    duplicateIds = duplicateIds,
                    revealEpoch = revealEpoch,
                    onBack = { selectedEmailId = null },
                    onEditEmail = { editingEmailId = selectedInbox.email.id },
                    onTrashEmail = { trashConfirmTargetId = selectedInbox.email.id },
                    onAddToken = {
                        addItemDefaultKind = VaultItemKind.TOKEN
                        addItemParentId = selectedInbox.email.id
                        addItemRestrictToFields = true
                        showAddItem = true
                    },
                    onAddSite = {
                        addItemDefaultKind = VaultItemKind.LOGIN
                        addItemParentId = selectedInbox.email.id
                        addItemRestrictToFields = false
                        showAddItem = true
                    },
                    onOpenSite = { selectedSiteId = it },
                    onEditField = { editingItemId = it.id },
                    onMoveField = { reassignItemId = it.id },
                    onTrashField = { vm.trashVaultItem(it) }
                )
            }
            key == "trash" -> {
                VaultTrashView(
                    items = items,
                    trashed = filteredHierarchy.trashedItems,
                    query = query,
                    onQueryChange = { q -> vm.updateUiState { it.copy(vaultQuery = q) } },
                    onBack = { showTrash = false },
                    onRestore = { vm.restoreVaultItem(it) },
                    onDeleteForever = { deleteForeverTargetId = it.id }
                )
            }
            else -> {
                VaultHomeView(
                    vm = vm,
                    totalEmails = hierarchy.totalEmailCount,
                    totalSites = hierarchy.totalSiteCount,
                    trashCount = hierarchy.trashedItems.size,
                    query = query,
                    inboxes = filteredHierarchy.inboxes,
                    unassigned = filteredHierarchy.unassignedItems,
                    revealEpoch = revealEpoch,
                    onQueryChange = { q -> vm.updateUiState { it.copy(vaultQuery = q) } },
                    onOpenTrash = { showTrash = true },
                    onOpenGenerator = { showGenerator = true },
                    onAddEmail = { showAddEmail = true },
                    onOpenEmail = { selectedEmailId = it },
                    onEditUnassigned = { editingItemId = it.id },
                    onMoveUnassigned = { reassignItemId = it.id },
                    onTrashUnassigned = { vm.trashVaultItem(it) }
                )
            }
        }
    }

    // ---- Dialogs ----

    if (showAddEmail) {
        AddEditEmailDialog(
            onDismiss = { showAddEmail = false },
            onSave = { email, label, pwd, notes, onErr ->
                vm.saveVaultEmail(email, label, pwd, notes) { created, err ->
                    if (err == null) {
                        showAddEmail = false
                        if (created != null) selectedEmailId = created.id
                    } else {
                        onErr(err.userMessageFa)
                    }
                }
            }
        )
    }

    editingEmailId?.let { id ->
        val emailEntity = items.firstOrNull { it.id == id }
        if (emailEntity != null) {
            val decrypted by produceState<DecryptedVaultItem?>(null, emailEntity.id, emailEntity.updatedAt) {
                value = withContext(Dispatchers.Default) { vm.decryptVaultItemSafe(emailEntity) }
            }
            if (decrypted != null) {
                AddEditEmailDialog(
                    existing = emailEntity,
                    initialDecrypted = decrypted,
                    onDismiss = { editingEmailId = null },
                    onSave = { email, label, pwd, notes, onErr ->
                        vm.saveVaultEmail(email, label, pwd, notes, existing = emailEntity) { _, err ->
                            if (err == null) editingEmailId = null else onErr(err.userMessageFa)
                        }
                    }
                )
            }
        }
    }

    if (showAddItem) {
        val allowedKinds = if (addItemRestrictToFields) {
            listOf(VaultItemKind.TOKEN to "توکن", VaultItemKind.TOTP to "کد TOTP")
        } else {
            listOf(VaultItemKind.LOGIN to "سایت / ورود", VaultItemKind.TOKEN to "توکن", VaultItemKind.TOTP to "کد TOTP")
        }
        AddVaultItemDialog(
            defaultKind = addItemDefaultKind,
            fixedParentId = addItemParentId,
            availableParents = hierarchy.inboxes.map { it.email },
            allowedKinds = allowedKinds,
            onDismiss = {
                showAddItem = false
                addItemParentId = null
                addItemRestrictToFields = false
            },
            onSave = { kind, title, user, site, secret, notes, algo, digits, period, parentId, onErr ->
                vm.saveVaultItem(
                    itemKind = kind,
                    title = title,
                    usernameOrLabel = user,
                    websiteOrApp = site,
                    secret = secret,
                    notes = notes,
                    algorithm = algo,
                    digits = digits,
                    period = period,
                    parentId = parentId
                ) { err ->
                    if (err == null) {
                        showAddItem = false
                        addItemParentId = null
                        addItemRestrictToFields = false
                    } else {
                        onErr(err.userMessageFa)
                    }
                }
            }
        )
    }

    editingItemId?.let { id ->
        val itemEntity = items.firstOrNull { it.id == id }
        if (itemEntity != null) {
            val decrypted by produceState<DecryptedVaultItem?>(null, itemEntity.id, itemEntity.updatedAt) {
                value = withContext(Dispatchers.Default) { vm.decryptVaultItemSafe(itemEntity) }
            }
            if (decrypted != null) {
                AddVaultItemDialog(
                    existing = itemEntity,
                    initialDecrypted = decrypted,
                    availableParents = hierarchy.inboxes.map { it.email },
                    onDismiss = { editingItemId = null },
                    onSave = { kind, title, user, site, secret, notes, algo, digits, period, parentId, onErr ->
                        vm.saveVaultItem(
                            itemKind = kind,
                            title = title,
                            usernameOrLabel = user,
                            websiteOrApp = site,
                            secret = secret,
                            notes = notes,
                            algorithm = algo,
                            digits = digits,
                            period = period,
                            existing = itemEntity,
                            parentId = parentId
                        ) { err ->
                            if (err == null) editingItemId = null else onErr(err.userMessageFa)
                        }
                    }
                )
            }
        }
    }

    reassignItemId?.let { id ->
        val target = items.firstOrNull { it.id == id }
        if (target != null) {
            val allEmails = hierarchy.inboxes.map { it.email }
            val allSites = hierarchy.inboxes.flatMap { inbox -> inbox.sites.map { it.site } }
            ReassignParentDialog(
                item = target,
                emails = allEmails,
                sites = allSites,
                onSelectParent = { newParentId ->
                    vm.reassignVaultItemParent(target, newParentId)
                    reassignItemId = null
                },
                onDismiss = { reassignItemId = null }
            )
        }
    }

    trashConfirmTargetId?.let { id ->
        val target = items.firstOrNull { it.id == id }
        if (target != null) {
            val counts = VaultHierarchyBuilder.countDescendants(items, target)
            val msg = if (counts.totalDescendants > 0) {
                "«${target.title}» همراه با ${PersianFormat.formatInt(counts.siteCount)} سایت و ${PersianFormat.formatInt(counts.fieldCount)} توکن/فیلد مرتبط به سطل زباله منتقل می‌شود و بعداً قابل بازیابی است."
            } else {
                "آیا «${target.title}» به سطل زباله منتقل شود؟"
            }
            VaultCascadeConfirmDialog(
                title = "انتقال به سطل زباله",
                message = msg,
                confirmLabel = "انتقال به زباله",
                isDestructive = false,
                onConfirm = {
                    trashConfirmTargetId = null
                    vm.trashVaultItem(target)
                    if (selectedSiteId == target.id) selectedSiteId = null
                    if (selectedEmailId == target.id) {
                        selectedEmailId = null
                        selectedSiteId = null
                    }
                },
                onDismiss = { trashConfirmTargetId = null }
            )
        }
    }

    deleteForeverTargetId?.let { id ->
        val target = items.firstOrNull { it.id == id }
        if (target != null) {
            val counts = VaultHierarchyBuilder.countDescendants(items, target)
            val msg = if (counts.totalDescendants > 0) {
                "«${target.title}» همراه با ${PersianFormat.formatInt(counts.siteCount)} سایت و ${PersianFormat.formatInt(counts.fieldCount)} توکن/فیلد برای همیشه حذف می‌شود. این عمل قابل بازگشت نیست."
            } else {
                "آیا «${target.title}» برای همیشه حذف شود؟ این عمل قابل بازگشت نیست."
            }
            VaultCascadeConfirmDialog(
                title = "حذف دائمی از گاوصندوق",
                message = msg,
                confirmLabel = "حذف دائم",
                isDestructive = true,
                onConfirm = {
                    deleteForeverTargetId = null
                    vm.deleteVaultForever(target)
                },
                onDismiss = { deleteForeverTargetId = null }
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
private fun VaultHomeView(
    vm: LocketViewModel,
    totalEmails: Int,
    totalSites: Int,
    trashCount: Int,
    query: String,
    inboxes: List<VaultInboxGroup>,
    unassigned: List<VaultItemEntity>,
    revealEpoch: Long,
    onQueryChange: (String) -> Unit,
    onOpenTrash: () -> Unit,
    onOpenGenerator: () -> Unit,
    onAddEmail: () -> Unit,
    onOpenEmail: (String) -> Unit,
    onEditUnassigned: (VaultItemEntity) -> Unit,
    onMoveUnassigned: (VaultItemEntity) -> Unit,
    onTrashUnassigned: (VaultItemEntity) -> Unit
) {
    val glass = LocalLocketGlass.current
    Column(modifier = Modifier.fillMaxSize()) {
        LocketHeaderBar(
            title = "گاوصندوق",
            subtitle = "${PersianFormat.formatInt(totalEmails)} ایمیل • ${PersianFormat.formatInt(totalSites)} سایت متصل",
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
                    onClick = onOpenTrash,
                    modifier = Modifier.testTag("vault_toggle_trash")
                ) {
                    BadgedBox(badge = {
                        if (trashCount > 0) Badge { Text(PersianFormat.formatInt(trashCount)) }
                    }) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "سطل زباله",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(
                    onClick = onOpenGenerator,
                    modifier = Modifier.testTag("vault_open_generator")
                ) {
                    Icon(Icons.Rounded.Password, contentDescription = "ساخت رمز قوی")
                }
                FilledTonalIconButton(
                    onClick = onAddEmail,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.size(48.dp).testTag("vault_add_email")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "افزودن ایمیل")
                }
            }
        )

        GlassSearchBar(
            query = query,
            onQueryChange = onQueryChange,
            placeholder = "جستجو در ایمیل‌ها، سایت‌ها یا توکن‌ها (نه رمز)...",
            modifier = Modifier.padding(horizontal = 16.dp).testTag("vault_search_bar")
        )
        Spacer(Modifier.height(10.dp))

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = rememberLocketDockBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (inboxes.isEmpty() && unassigned.isEmpty()) {
                item(key = "vault_empty") {
                    SecurityEmptyState(
                        icon = Icons.Rounded.AlternateEmail,
                        title = if (query.isBlank()) "هنوز ایمیلی در گاوصندوق نیست" else "نتیجه‌ای پیدا نشد",
                        description = if (query.isBlank()) {
                            "با افزودن ایمیل‌های خود شروع کنید؛ رمز هر ایمیل، توکن‌ها و سایت‌های متصل مرتب زیر همان ایمیل ذخیره و رمزنگاری می‌شوند."
                        } else {
                            "عبارت دیگری را جستجو کنید. برای امنیت، جستجو روی رمزها انجام نمی‌شود."
                        },
                        actionLabel = if (query.isBlank()) "افزودن اولین ایمیل" else null,
                        onAction = if (query.isBlank()) onAddEmail else null
                    )
                }
            } else {
                if (inboxes.isNotEmpty()) {
                    item(key = "inboxes_header") {
                        LocketSectionHeader(
                            title = "ایمیل‌ها",
                            count = inboxes.size,
                            accentColor = MaterialTheme.colorScheme.primary
                        )
                    }
                    items(inboxes, key = { it.email.id }) { inbox ->
                        VaultInboxRow(
                            inbox = inbox,
                            onClick = { onOpenEmail(inbox.email.id) },
                            onCopyEmail = { vm.copySecret("ایمیل", inbox.displayEmail) },
                            modifier = Modifier.animateItem()
                        )
                    }
                }

                if (unassigned.isNotEmpty()) {
                    item(key = "unassigned_header") {
                        Spacer(Modifier.height(6.dp))
                        LocketSectionHeader(
                            title = "موارد بدون ایمیل",
                            count = unassigned.size,
                            accentColor = glass.amberText
                        )
                        Text(
                            "موارد قدیمی یا مواردی که ایمیل مرتبطشان حذف شده اینجا قابل دسترسی هستند. می‌توانید آن‌ها را به یک ایمیل منتقل کنید.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp, bottom = 4.dp)
                        )
                    }
                    items(unassigned, key = { it.id }) { item ->
                        VaultSecretFieldRow(
                            vm = vm,
                            item = item,
                            revealEpoch = revealEpoch,
                            onEdit = { onEditUnassigned(item) },
                            onMove = { onMoveUnassigned(item) },
                            onTrash = { onTrashUnassigned(item) },
                            modifier = Modifier.animateItem()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultInboxRow(
    inbox: VaultInboxGroup,
    onClick: () -> Unit,
    onCopyEmail: () -> Unit,
    modifier: Modifier = Modifier
) {
    val glass = LocalLocketGlass.current
    val customLabel = inbox.email.title.takeIf { it.isNotBlank() && it != inbox.displayEmail }
    GlassCard(
        elevated = inbox.email.favorite,
        accentTint = if (inbox.email.favorite) MaterialTheme.colorScheme.primary else null,
        onClick = onClick,
        padding = 14.dp,
        modifier = modifier.testTag("vault_inbox_row_${inbox.email.id}")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            LocketIconTile(
                icon = Icons.Rounded.AlternateEmail,
                tint = MaterialTheme.colorScheme.primary,
                size = 44.dp,
                iconSize = 22.dp,
                cornerRadius = 14.dp
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LtrText(
                        text = inbox.displayEmail,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (inbox.email.favorite) {
                        Icon(
                            Icons.Rounded.Star,
                            contentDescription = "علاقه‌مندی",
                            tint = glass.amberText,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
                if (customLabel != null) {
                    Text(
                        customLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LocketBadgePill(
                        text = "${PersianFormat.formatInt(inbox.siteCount)} سایت",
                        tint = MaterialTheme.colorScheme.primary
                    )
                    if (inbox.totalFieldCount > 0) {
                        LocketBadgePill(
                            text = "${PersianFormat.formatInt(inbox.totalFieldCount)} توکن",
                            tint = glass.mintText
                        )
                    }
                }
            }
            IconButton(onClick = onCopyEmail) {
                Icon(
                    Icons.Rounded.ContentCopy,
                    contentDescription = "کپی ایمیل",
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                contentDescription = "باز کردن ایمیل",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun VaultTrashView(
    items: List<VaultItemEntity>,
    trashed: List<VaultItemEntity>,
    query: String,
    onQueryChange: (String) -> Unit,
    onBack: () -> Unit,
    onRestore: (VaultItemEntity) -> Unit,
    onDeleteForever: (VaultItemEntity) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        LocketHeaderBar(
            title = "سطل زباله گاوصندوق",
            subtitle = "${PersianFormat.formatInt(trashed.size)} مورد",
            leadingContent = {
                IconButton(onClick = onBack, modifier = Modifier.testTag("vault_trash_back")) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "بازگشت"
                    )
                }
            }
        )

        GlassSearchBar(
            query = query,
            onQueryChange = onQueryChange,
            placeholder = "جستجو در سطل زباله...",
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        Spacer(Modifier.height(10.dp))

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = rememberLocketDockBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (trashed.isEmpty()) {
                item(key = "trash_empty") {
                    SecurityEmptyState(
                        icon = Icons.Rounded.DeleteOutline,
                        title = "سطل زباله خالی است",
                        description = "ایمیل‌ها، سایت‌ها و توکن‌های حذف‌شده موقتی پیش از حذف دائمی اینجا نمایش داده می‌شوند."
                    )
                }
            } else {
                items(trashed, key = { it.id }) { item ->
                    val counts = remember(items, item) { VaultHierarchyBuilder.countDescendants(items, item) }
                    GlassCard(padding = 14.dp, modifier = Modifier.animateItem()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                LocketIconTile(
                                    icon = when (item.itemKind) {
                                        VaultItemKind.EMAIL -> Icons.Rounded.AlternateEmail
                                        VaultItemKind.LOGIN -> Icons.Rounded.Language
                                        VaultItemKind.TOTP -> Icons.Rounded.Timer
                                        else -> Icons.Rounded.VpnKey
                                    },
                                    tint = MaterialTheme.colorScheme.error,
                                    size = 40.dp,
                                    iconSize = 18.dp,
                                    cornerRadius = 12.dp
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    if (item.itemKind == VaultItemKind.EMAIL) {
                                        LtrText(
                                            item.usernameOrLabel.ifBlank { item.title },
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    } else {
                                        Text(
                                            item.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Text(
                                        buildString {
                                            append(VaultItemKind.labelFa(item.itemKind))
                                            if (counts.totalDescendants > 0) {
                                                append(" • همراه با ${PersianFormat.formatInt(counts.totalDescendants)} زیرمجموعه")
                                            }
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(
                                    onClick = { onRestore(item) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("بازیابی")
                                }
                                TextButton(
                                    onClick = { onDeleteForever(item) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("حذف دائم", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
