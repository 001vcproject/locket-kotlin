package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.core.account.AccountRole
import com.example.core.config.SupabaseConfig
import com.example.core.data.AppThemeMode
import com.example.core.util.JalaliCalendar
import com.example.core.util.PersianFormat
import com.example.ui.LocketDeepLink
import com.example.ui.LocketViewModel
import com.example.ui.components.AnimatedEntrance
import com.example.ui.components.GlassCard
import com.example.ui.components.GroupedListCard
import com.example.ui.components.LiquidSegmentedControl
import com.example.ui.components.LocketBadgePill
import com.example.ui.components.LocketDialogShape
import com.example.ui.components.LocketHeaderBar
import com.example.ui.components.LocketIconTile
import com.example.ui.components.LocketListDivider
import com.example.ui.components.LocketListRow
import com.example.ui.components.LocketSectionHeader
import com.example.ui.components.LtrText
import com.example.ui.components.SecretTextField
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketColors
import com.example.ui.theme.LocketMotion
import com.example.ui.theme.VazirmatnFamily


@Composable
internal fun SettingSwitchRow(
    label: String,
    checked: Boolean,
    badge: String? = null,
    badgeTint: Color = MaterialTheme.colorScheme.primary,
    horizontalPadding: androidx.compose.ui.unit.Dp = 4.dp,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = horizontalPadding, vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f).padding(end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (badge != null) {
                LocketBadgePill(text = badge, tint = badgeTint)
            }
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

/**
 * M-09: add / rename / hide transaction categories. Hidden categories keep
 * their history; they only disappear from pickers.
 */
@Composable
internal fun CategoryManagementSection(
    categories: List<com.example.core.data.CategoryEntity>,
    onAdd: (String, String) -> Unit,
    onRename: (com.example.core.data.CategoryEntity, String) -> Unit,
    onToggleHidden: (com.example.core.data.CategoryEntity) -> Unit
) {
    var newName by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf("")
    }
    var newKind by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf("EXPENSE")
    }
    var renamingId by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }

    val animationsEnabled = LocalAnimationsEnabled.current
    GlassCard(
        modifier = if (animationsEnabled) {
            Modifier.animateContentSize(animationSpec = LocketMotion.fluidSpring(true))
        } else {
            Modifier
        }
    ) {
        Text(
            "دسته‌بندی جدید",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = newName,
            onValueChange = { newName = it },
            label = { Text("نام دسته‌بندی") },
            shape = com.example.ui.components.LocketFieldShape,
            colors = com.example.ui.components.locketTextFieldColors(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("category_new_name")
        )
        Spacer(Modifier.height(8.dp))
        LiquidSegmentedControl(
            options = listOf("هزینه", "درآمد", "خنثی"),
            selectedIndex = listOf("EXPENSE", "INCOME", "NEUTRAL")
                .indexOf(newKind).coerceAtLeast(0),
            onSelect = { idx ->
                newKind = listOf("EXPENSE", "INCOME", "NEUTRAL")[idx]
            }
        )
        Spacer(Modifier.height(8.dp))
        FilledTonalButton(
            onClick = {
                if (newName.isNotBlank()) {
                    onAdd(newName.trim(), newKind)
                    newName = ""
                }
            },
            enabled = newName.isNotBlank(),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .testTag("category_add")
        ) { Text("افزودن دسته‌بندی") }

        if (categories.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = LocalLocketGlass.current.glassBorderSubtle)
            val sortedCategories = categories
                .sortedWith(compareBy({ it.kind }, { it.sortOrder }, { it.nameFa }))
            sortedCategories.forEachIndexed { index, cat ->
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            cat.nameFa,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (cat.hidden) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                        Text(
                            when (cat.kind) {
                                "INCOME" -> "درآمد"
                                "NEUTRAL" -> "خنثی"
                                else -> "هزینه"
                            } + if (cat.hidden) " • مخفی" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = {
                        renamingId = cat.id
                        renameText = cat.nameFa
                    }) {
                        Icon(
                            Icons.Rounded.Edit,
                            contentDescription = "تغییر نام ${cat.nameFa}"
                        )
                    }
                    TextButton(
                        onClick = { onToggleHidden(cat) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text(if (cat.hidden) "نمایش" else "مخفی") }
                }
                if (index < sortedCategories.lastIndex) {
                    LocketListDivider(insetStart = 0.dp)
                }
            }
        }
    }

    val renaming = categories.firstOrNull { it.id == renamingId }
    if (renaming != null) {
        AlertDialog(
            onDismissRequest = { renamingId = null },
            shape = LocketDialogShape,
            title = { Text("تغییر نام دسته‌بندی", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("نام جدید") },
                    shape = com.example.ui.components.LocketFieldShape,
                    colors = com.example.ui.components.locketTextFieldColors(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (renameText.isNotBlank()) onRename(renaming, renameText.trim())
                        renamingId = null
                    },
                    enabled = renameText.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("ذخیره") }
            },
            dismissButton = {
                TextButton(onClick = { renamingId = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text("انصراف") }
            }
        )
    }
}

/**
 * Zero-AI smart category rules stored locally on device.
 * Applied to future SMS imports before default keyword heuristics.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CategoryRulesSection(
    categories: List<com.example.core.data.CategoryEntity>,
    rulesJson: String,
    onAdd: (keyword: String, categoryId: String) -> Unit,
    onToggle: (ruleId: String) -> Unit,
    onDelete: (ruleId: String) -> Unit
) {
    val activeCats = remember(categories) { categories.filter { !it.deleted && !it.hidden } }
    val rules = remember(rulesJson) { com.example.modules.accounting.CategoryRuleStore.parse(rulesJson) }
    val catById = remember(categories) { categories.associateBy { it.id } }
    var keyword by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var selectedCategoryId by remember(activeCats) { mutableStateOf(activeCats.firstOrNull()?.id.orEmpty()) }
    var showCategoryPicker by remember { mutableStateOf(false) }
    val selectedCategoryName = catById[selectedCategoryId]?.nameFa ?: "انتخاب دسته‌بندی"

    GlassCard {
        Text(
            "قوانین هوشمند دسته‌بندی (آفلاین)",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold
        )
        Text(
            "اگر پیامک یا نام پذیرنده شامل کلیدواژه باشد، هنگام ورود پیامک جدید به‌صورت خودکار در دسته انتخابی قرار می‌گیرد.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = keyword,
            onValueChange = { keyword = it },
            label = { Text("کلیدواژه (مثلاً اسنپ یا دیجی‌کالا)") },
            shape = com.example.ui.components.LocketFieldShape,
            colors = com.example.ui.components.locketTextFieldColors(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("category_rule_keyword_input")
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(modifier = Modifier.weight(1f)) {
                OutlinedButton(
                    onClick = { if (activeCats.isNotEmpty()) showCategoryPicker = true },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text(
                        selectedCategoryName,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(Icons.Rounded.ArrowDropDown, null, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(
                    expanded = showCategoryPicker,
                    onDismissRequest = { showCategoryPicker = false }
                ) {
                    activeCats.forEach { cat ->
                        DropdownMenuItem(
                            text = { Text(cat.nameFa) },
                            onClick = {
                                selectedCategoryId = cat.id
                                showCategoryPicker = false
                            }
                        )
                    }
                }
            }
            Button(
                enabled = keyword.isNotBlank() && selectedCategoryId.isNotBlank(),
                onClick = {
                    onAdd(keyword.trim(), selectedCategoryId)
                    keyword = ""
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.heightIn(min = 48.dp).testTag("category_rule_add_button")
            ) {
                Icon(Icons.Rounded.Add, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("افزودن")
            }
        }
        if (rules.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            LocketListDivider(insetStart = 0.dp)
            rules.forEachIndexed { index, rule ->
                val catName = catById[rule.categoryId]?.nameFa ?: "حذف‌شده"
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            "«${rule.keyword}»",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "← $catName",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(
                            checked = rule.enabled,
                            onCheckedChange = { onToggle(rule.id) }
                        )
                        IconButton(onClick = { onDelete(rule.id) }) {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = "حذف قانون",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
                if (index < rules.lastIndex) LocketListDivider(insetStart = 0.dp)
            }
        }
    }
}

