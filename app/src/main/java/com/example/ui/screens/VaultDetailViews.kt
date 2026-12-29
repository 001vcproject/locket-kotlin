package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.data.VaultItemEntity
import com.example.core.util.PersianFormat
import com.example.modules.vault.DecryptedVaultItem
import com.example.modules.vault.TotpConfig
import com.example.modules.vault.TotpEngine
import com.example.modules.vault.VaultInboxGroup
import com.example.modules.vault.VaultItemKind
import com.example.modules.vault.VaultSiteGroup
import com.example.ui.LocketViewModel
import com.example.ui.components.GlassCard
import com.example.ui.components.LocketBadgePill
import com.example.ui.components.LocketHeaderBar
import com.example.ui.components.LocketIconTile
import com.example.ui.components.LocketSectionHeader
import com.example.ui.components.LtrText
import com.example.ui.components.rememberLocketDockBottomPadding
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketMotion
import com.example.ui.theme.VazirmatnFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun VaultEmailDetailView(
    vm: LocketViewModel,
    inbox: VaultInboxGroup,
    duplicateIds: Set<String>,
    revealEpoch: Long,
    onBack: () -> Unit,
    onEditEmail: () -> Unit,
    onTrashEmail: () -> Unit,
    onAddToken: () -> Unit,
    onAddSite: () -> Unit,
    onOpenSite: (String) -> Unit,
    onEditField: (VaultItemEntity) -> Unit,
    onMoveField: (VaultItemEntity) -> Unit,
    onTrashField: (VaultItemEntity) -> Unit
) {
    val email = inbox.email
    val glass = LocalLocketGlass.current
    val decrypted by produceState<DecryptedVaultItem?>(
        initialValue = null,
        email.id,
        email.updatedAt
    ) {
        value = withContext(Dispatchers.Default) { vm.decryptVaultItemSafe(email) }
    }
    var passwordRevealed by remember(revealEpoch, email.id) { mutableStateOf(false) }
    var revealRemaining by remember(revealEpoch, email.id) { mutableIntStateOf(0) }

    LaunchedEffect(passwordRevealed) {
        if (passwordRevealed) {
            revealRemaining = 30
            while (revealRemaining > 0 && passwordRevealed) {
                delay(1000)
                revealRemaining--
            }
            passwordRevealed = false
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        LocketHeaderBar(
            title = if (email.title != inbox.displayEmail && email.title.isNotBlank()) email.title else "جزئیات ایمیل",
            subtitle = "${PersianFormat.formatInt(inbox.siteCount)} سایت • ${PersianFormat.formatInt(inbox.extraFields.size)} توکن",
            leadingContent = {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("vault_email_back")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = "بازگشت"
                    )
                }
            },
            trailingContent = {
                IconButton(onClick = { vm.toggleVaultFav(email) }) {
                    Icon(
                        imageVector = if (email.favorite) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                        contentDescription = "علاقه‌مندی",
                        tint = if (email.favorite) glass.amberText else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onEditEmail,
                    modifier = Modifier.testTag("vault_email_edit")
                ) {
                    Icon(Icons.Rounded.Edit, contentDescription = "ویرایش ایمیل")
                }
                IconButton(
                    onClick = onTrashEmail,
                    modifier = Modifier.testTag("vault_email_trash")
                ) {
                    Icon(
                        Icons.Rounded.DeleteOutline,
                        contentDescription = "انتقال به سطل زباله",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = rememberLocketDockBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "email_credentials_card") {
                GlassCard(elevated = true, accentTint = MaterialTheme.colorScheme.primary) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    "نشانی ایمیل",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                LtrText(
                                    text = inbox.displayEmail,
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("vault_email_address_text")
                                )
                            }
                            IconButton(
                                onClick = { vm.copySecret("ایمیل", inbox.displayEmail) },
                                modifier = Modifier.testTag("vault_email_copy_address")
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = "کپی ایمیل")
                            }
                        }

                        HorizontalDivider(color = glass.glassBorderSubtle)

                        val hasPassword = decrypted?.secret?.isNotEmpty() == true
                        if (decrypted == null) {
                            Text(
                                "در حال بارگذاری رمز...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else if (!hasPassword) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "رمز عبور ایمیل هنوز ثبت نشده است.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    onClick = onEditEmail,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("افزودن رمز")
                                }
                            }
                        } else {
                            SecretRevealRow(
                                label = "رمز ایمیل",
                                secret = decrypted?.secret.orEmpty(),
                                revealed = passwordRevealed,
                                remainingSeconds = revealRemaining,
                                onToggleReveal = { passwordRevealed = !passwordRevealed },
                                onCopy = { vm.copySecret("رمز ${inbox.displayEmail}", decrypted?.secret.orEmpty()) },
                                copyTestTag = "vault_email_copy_password"
                            )
                        }

                        val notes = decrypted?.notes.orEmpty()
                        if (notes.isNotBlank()) {
                            HorizontalDivider(color = glass.glassBorderSubtle)
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    "یادداشت",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    notes,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }

            // Extra secret fields / tokens belonging directly to this email
            item(key = "email_tokens_header") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LocketSectionHeader(
                        title = "توکن‌ها و فیلدهای امن",
                        count = inbox.extraFields.size,
                        accentColor = glass.mintText,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = onAddToken,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("vault_email_add_token")
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("افزودن توکن")
                    }
                }
            }

            if (inbox.extraFields.isEmpty()) {
                item(key = "email_tokens_empty") {
                    GlassCard(padding = 14.dp) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                Icons.Rounded.VpnKey,
                                contentDescription = null,
                                tint = glass.mintText.copy(alpha = 0.75f),
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                "توکن‌هایی مثل GitHub یا Supabase متعلق به این ایمیل را اینجا نگه دارید.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(inbox.extraFields, key = { it.id }) { field ->
                    VaultSecretFieldRow(
                        vm = vm,
                        item = field,
                        revealEpoch = revealEpoch,
                        onEdit = { onEditField(field) },
                        onMove = { onMoveField(field) },
                        onTrash = { onTrashField(field) },
                        modifier = Modifier.animateItem()
                    )
                }
            }

            // Linked Sites section
            item(key = "email_sites_header") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LocketSectionHeader(
                        title = "سایت‌های متصل",
                        count = inbox.sites.size,
                        accentColor = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        onClick = onAddSite,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("vault_email_add_site")
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("افزودن سایت")
                    }
                }
            }

            if (inbox.sites.isEmpty()) {
                item(key = "email_sites_empty") {
                    GlassCard(padding = 16.dp) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Language,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                "هنوز سایتی با این ایمیل ثبت نشده است. با دکمه «افزودن سایت» شروع کنید.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(inbox.sites, key = { it.site.id }) { siteGroup ->
                    VaultLinkedSiteRow(
                        siteGroup = siteGroup,
                        isDuplicate = siteGroup.site.id in duplicateIds,
                        onClick = { onOpenSite(siteGroup.site.id) },
                        modifier = Modifier.animateItem()
                    )
                }
            }
        }
    }
}

@Composable
internal fun VaultSiteDetailView(
    vm: LocketViewModel,
    siteGroup: VaultSiteGroup,
    parentEmail: VaultItemEntity?,
    revealEpoch: Long,
    onBack: () -> Unit,
    onEditSite: () -> Unit,
    onMoveSite: () -> Unit,
    onTrashSite: () -> Unit,
    onAddExtraField: () -> Unit,
    onEditField: (VaultItemEntity) -> Unit,
    onMoveField: (VaultItemEntity) -> Unit,
    onTrashField: (VaultItemEntity) -> Unit
) {
    val site = siteGroup.site
    val glass = LocalLocketGlass.current
    val decrypted by produceState<DecryptedVaultItem?>(
        initialValue = null,
        site.id,
        site.updatedAt
    ) {
        value = withContext(Dispatchers.Default) { vm.decryptVaultItemSafe(site) }
    }
    var passwordRevealed by remember(revealEpoch, site.id) { mutableStateOf(false) }
    var revealRemaining by remember(revealEpoch, site.id) { mutableIntStateOf(0) }

    LaunchedEffect(passwordRevealed) {
        if (passwordRevealed) {
            revealRemaining = 30
            while (revealRemaining > 0 && passwordRevealed) {
                delay(1000)
                revealRemaining--
            }
            passwordRevealed = false
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        LocketHeaderBar(
            title = site.title,
            subtitle = parentEmail?.usernameOrLabel?.ifBlank { parentEmail.title } ?: "سایت متصل",
            leadingContent = {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("vault_site_back")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = "بازگشت"
                    )
                }
            },
            trailingContent = {
                IconButton(onClick = { vm.toggleVaultFav(site) }) {
                    Icon(
                        imageVector = if (site.favorite) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                        contentDescription = "علاقه‌مندی",
                        tint = if (site.favorite) glass.amberText else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onMoveSite,
                    modifier = Modifier.testTag("vault_site_move")
                ) {
                    Icon(Icons.AutoMirrored.Rounded.DriveFileMove, contentDescription = "انتقال به ایمیل دیگر")
                }
                IconButton(
                    onClick = onEditSite,
                    modifier = Modifier.testTag("vault_site_edit")
                ) {
                    Icon(Icons.Rounded.Edit, contentDescription = "ویرایش سایت")
                }
                IconButton(
                    onClick = onTrashSite,
                    modifier = Modifier.testTag("vault_site_trash")
                ) {
                    Icon(
                        Icons.Rounded.DeleteOutline,
                        contentDescription = "انتقال به سطل زباله",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = rememberLocketDockBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "site_credentials_card") {
                GlassCard(elevated = true, accentTint = MaterialTheme.colorScheme.primary) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (site.websiteOrApp.isNotBlank()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        "وب‌سایت یا اپ",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    LtrText(
                                        text = site.websiteOrApp,
                                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(onClick = { vm.copySecret("وب‌سایت", site.websiteOrApp) }) {
                                    Icon(Icons.Rounded.ContentCopy, contentDescription = "کپی وب‌سایت")
                                }
                            }
                            HorizontalDivider(color = glass.glassBorderSubtle)
                        }

                        if (site.usernameOrLabel.isNotBlank()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        "نام کاربری",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    LtrText(
                                        text = site.usernameOrLabel,
                                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(
                                    onClick = { vm.copySecret("نام کاربری", site.usernameOrLabel) },
                                    modifier = Modifier.testTag("vault_site_copy_username")
                                ) {
                                    Icon(Icons.Rounded.ContentCopy, contentDescription = "کپی نام کاربری")
                                }
                            }
                            HorizontalDivider(color = glass.glassBorderSubtle)
                        }

                        if (decrypted != null) {
                            SecretRevealRow(
                                label = "رمز عبور",
                                secret = decrypted?.secret.orEmpty(),
                                revealed = passwordRevealed,
                                remainingSeconds = revealRemaining,
                                onToggleReveal = { passwordRevealed = !passwordRevealed },
                                onCopy = { vm.copySecret(site.title, decrypted?.secret.orEmpty()) },
                                copyTestTag = "vault_site_copy_password"
                            )
                        } else {
                            Text(
                                "در حال بارگذاری رمز...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        val notes = decrypted?.notes.orEmpty()
                        if (notes.isNotBlank()) {
                            HorizontalDivider(color = glass.glassBorderSubtle)
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    "یادداشت",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(notes, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }

            item(key = "site_fields_header") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LocketSectionHeader(
                        title = "توکن‌ها و کدهای یک‌بارمصرف",
                        count = siteGroup.extraFields.size,
                        accentColor = glass.violetText,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = onAddExtraField,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("vault_site_add_field")
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("افزودن فیلد")
                    }
                }
            }

            if (siteGroup.extraFields.isEmpty()) {
                item(key = "site_fields_empty") {
                    GlassCard(padding = 14.dp) {
                        Text(
                            "کد TOTP یا کلید API مخصوص این سایت را اینجا ذخیره کنید.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(siteGroup.extraFields, key = { it.id }) { field ->
                    VaultSecretFieldRow(
                        vm = vm,
                        item = field,
                        revealEpoch = revealEpoch,
                        onEdit = { onEditField(field) },
                        onMove = { onMoveField(field) },
                        onTrash = { onTrashField(field) },
                        modifier = Modifier.animateItem()
                    )
                }
            }
        }
    }
}

@Composable
internal fun VaultLinkedSiteRow(
    siteGroup: VaultSiteGroup,
    isDuplicate: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val site = siteGroup.site
    val glass = LocalLocketGlass.current
    GlassCard(
        elevated = site.favorite,
        accentTint = if (site.favorite) MaterialTheme.colorScheme.primary else null,
        onClick = onClick,
        padding = 14.dp,
        modifier = modifier.testTag("vault_site_row_${site.id}")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            LocketIconTile(
                icon = Icons.Rounded.Language,
                tint = MaterialTheme.colorScheme.primary,
                size = 42.dp,
                iconSize = 20.dp,
                cornerRadius = 13.dp
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        site.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isDuplicate) {
                        LocketBadgePill("تکراری", MaterialTheme.colorScheme.error)
                    }
                    if (site.favorite) {
                        Icon(
                            Icons.Rounded.Star,
                            contentDescription = "علاقه‌مندی",
                            tint = glass.amberText,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
                if (site.usernameOrLabel.isNotBlank()) {
                    LtrText(
                        site.usernameOrLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (site.websiteOrApp.isNotBlank()) {
                        LtrText(
                            site.websiteOrApp,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                    if (siteGroup.extraFields.isNotEmpty()) {
                        LocketBadgePill(
                            "${PersianFormat.formatInt(siteGroup.extraFields.size)} فیلد",
                            glass.violetText
                        )
                    }
                }
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                contentDescription = "باز کردن سایت",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun VaultSecretFieldRow(
    vm: LocketViewModel,
    item: VaultItemEntity,
    revealEpoch: Long,
    onEdit: () -> Unit,
    onMove: (() -> Unit)? = null,
    onTrash: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val glass = LocalLocketGlass.current
    var revealed by remember(revealEpoch, item.id) { mutableStateOf(false) }
    var revealRemaining by remember(revealEpoch, item.id) { mutableIntStateOf(0) }

    val decrypted by produceState<DecryptedVaultItem?>(
        initialValue = null,
        item.id,
        item.updatedAt,
        revealed
    ) {
        value = if (revealed || item.itemKind == VaultItemKind.TOTP) {
            withContext(Dispatchers.Default) { vm.decryptVaultItemSafe(item) }
        } else null
    }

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

    val isTotp = item.itemKind == VaultItemKind.TOTP
    val tint = when (item.itemKind) {
        VaultItemKind.TOTP -> glass.violetText
        VaultItemKind.TOKEN -> glass.mintText
        else -> MaterialTheme.colorScheme.primary
    }
    val icon = when (item.itemKind) {
        VaultItemKind.TOTP -> Icons.Rounded.Timer
        VaultItemKind.TOKEN -> Icons.Rounded.VpnKey
        else -> Icons.Rounded.Key
    }

    GlassCard(
        padding = 14.dp,
        accentTint = if (item.favorite) tint else null,
        modifier = modifier
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                LocketIconTile(
                    icon = icon,
                    tint = tint,
                    size = 38.dp,
                    iconSize = 18.dp,
                    cornerRadius = 12.dp
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        item.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (item.usernameOrLabel.isNotBlank()) {
                        LtrText(
                            item.usernameOrLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else {
                        Text(
                            VaultItemKind.labelFa(item.itemKind),
                            style = MaterialTheme.typography.labelSmall,
                            color = tint
                        )
                    }
                }
                Row {
                    if (onMove != null) {
                        IconButton(onClick = onMove) {
                            Icon(
                                Icons.AutoMirrored.Rounded.DriveFileMove,
                                contentDescription = "انتقال",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    IconButton(onClick = onEdit) {
                        Icon(
                            Icons.Rounded.Edit,
                            contentDescription = "ویرایش",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onTrash) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = "انتقال به سطل زباله",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (isTotp) {
                TotpCodeBanner(
                    itemId = item.id,
                    cfg = decrypted?.totpConfig,
                    kindTint = tint,
                    onCopy = { liveCode -> vm.copySecret("کد یک‌بارمصرف", liveCode) }
                )
            } else {
                SecretRevealRow(
                    label = null,
                    secret = decrypted?.secret ?: "••••••••••••",
                    revealed = revealed,
                    remainingSeconds = revealRemaining,
                    onToggleReveal = { revealed = !revealed },
                    onCopy = {
                        scope.launch(Dispatchers.Default) {
                            vm.decryptVaultItemSafe(item)?.secret?.let { sec ->
                                withContext(Dispatchers.Main) {
                                    vm.copySecret(item.title, sec)
                                }
                            }
                        }
                    }
                )
            }
        }
    }
}

@Composable
internal fun SecretRevealRow(
    label: String?,
    secret: String,
    revealed: Boolean,
    remainingSeconds: Int,
    onToggleReveal: () -> Unit,
    onCopy: () -> Unit,
    copyTestTag: String? = null
) {
    val glass = LocalLocketGlass.current
    val animationsEnabled = LocalAnimationsEnabled.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (label != null) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = if (glass.isDark) 0.08f else 0.05f))
                .border(1.dp, glass.glassBorderSubtle, RoundedCornerShape(14.dp))
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                AnimatedContent(
                    targetState = if (revealed) secret else "••••••••••••",
                    transitionSpec = {
                        fadeIn(LocketMotion.smoothTween(160, animationsEnabled)) togetherWith
                            fadeOut(LocketMotion.exitTween(110, animationsEnabled))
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
                    visible = revealed && remainingSeconds > 0,
                    enter = expandVertically(LocketMotion.fluidSpring(animationsEnabled)) +
                        fadeIn(LocketMotion.smoothTween(140, animationsEnabled)),
                    exit = shrinkVertically(LocketMotion.exitTween(110, animationsEnabled)) +
                        fadeOut(LocketMotion.exitTween(90, animationsEnabled))
                ) {
                    Text(
                        "مخفی‌سازی خودکار: ${PersianFormat.formatInt(remainingSeconds)} ثانیه",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Row {
                IconButton(onClick = onToggleReveal) {
                    AnimatedContent(
                        targetState = revealed,
                        transitionSpec = {
                            (fadeIn(LocketMotion.smoothTween(130, animationsEnabled)) +
                                scaleIn(initialScale = 0.8f, animationSpec = LocketMotion.snappySpring(animationsEnabled))) togetherWith
                                (fadeOut(LocketMotion.exitTween(90, animationsEnabled)) +
                                    scaleOut(targetScale = 0.8f, animationSpec = LocketMotion.exitTween(90, animationsEnabled)))
                        },
                        label = "vault_reveal_icon"
                    ) { shown ->
                        Icon(
                            if (shown) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = if (shown) "مخفی کردن" else "نمایش"
                        )
                    }
                }
                IconButton(
                    onClick = onCopy,
                    modifier = if (copyTestTag != null) Modifier.testTag(copyTestTag) else Modifier
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = "کپی امن")
                }
            }
        }
    }
}

/**
 * Isolated self-ticking TOTP banner so 1-second countdown ticks ONLY recompose
 * visible TOTP cards — never the VaultScreen header, search bar, or other items.
 */
@Composable
internal fun TotpCodeBanner(
    itemId: String,
    cfg: TotpConfig?,
    kindTint: Color,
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
        animationSpec = if (animationsEnabled) tween(durationMillis = 850, easing = LinearEasing) else snap(),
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
