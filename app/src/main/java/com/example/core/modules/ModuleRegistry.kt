package com.example.core.modules

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector

/** Generic search hit contributed dynamically by any registered module. */
data class ModuleSearchHit(
    val title: String,
    val subtitle: String,
    val moduleLabel: String,
    val targetRoute: String
)

/** Generic attention item contributed dynamically by any registered module. */
data class ModuleAttentionItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val targetRoute: String,
    val isUrgent: Boolean = false
)

/**
 * Pluggable module contract so future Locket sections (e.g., Health, Vehicle, Documents)
 * can plug into navigation, search, attention list, notifications, settings, backup, and
 * sync record types without rewriting existing modules.
 */
interface LocketModuleDescriptor {
    val moduleId: String
    val titleFa: String
    val route: String
    val icon: ImageVector
    val order: Int
    val syncRecordTypes: List<String> get() = emptyList()
    val backupSectionKeys: List<String> get() = emptyList()
    val settingsSummaryFa: String? get() = null
}

/**
 * Registry holding all active Locket modules dynamically.
 * Nothing in navigation, search, settings, or backup assumes a fixed number of modules.
 */
class ModuleRegistry(initialModules: List<LocketModuleDescriptor>) {
    private val modules = initialModules.sortedBy { it.order }.toMutableList()
    private val searchProviders = linkedMapOf<String, (String) -> List<ModuleSearchHit>>()
    private val attentionProviders = linkedMapOf<String, () -> List<ModuleAttentionItem>>()
    private val badgeProviders = linkedMapOf<String, () -> Int>()
    private val screenRenderers = linkedMapOf<String, @Composable () -> Unit>()

    fun allModules(): List<LocketModuleDescriptor> = modules.toList()

    fun findById(moduleId: String): LocketModuleDescriptor? = modules.firstOrNull { it.moduleId == moduleId }

    fun allSyncRecordTypes(): Set<String> = modules.flatMap { it.syncRecordTypes }.toSet()

    fun allBackupSectionKeys(): List<String> = modules.flatMap { it.backupSectionKeys }.distinct()

    fun register(module: LocketModuleDescriptor) {
        val idx = modules.indexOfFirst { it.moduleId == module.moduleId }
        if (idx >= 0) {
            modules[idx] = module
        } else {
            modules.add(module)
        }
        modules.sortBy { it.order }
    }

    fun registerSearchProvider(moduleId: String, provider: (String) -> List<ModuleSearchHit>) {
        searchProviders[moduleId] = provider
    }

    fun registerAttentionProvider(moduleId: String, provider: () -> List<ModuleAttentionItem>) {
        attentionProviders[moduleId] = provider
    }

    fun registerBadgeProvider(moduleId: String, provider: () -> Int) {
        badgeProviders[moduleId] = provider
    }

    fun registerScreen(moduleId: String, content: @Composable () -> Unit) {
        screenRenderers[moduleId] = content
    }

    fun screenFor(moduleId: String): (@Composable () -> Unit)? = screenRenderers[moduleId]

    fun badgeCountFor(moduleId: String): Int = badgeProviders[moduleId]?.invoke() ?: 0

    fun searchAll(query: String): List<ModuleSearchHit> =
        modules.flatMap { m -> searchProviders[m.moduleId]?.invoke(query).orEmpty() }

    fun collectAttentionItems(): List<ModuleAttentionItem> =
        modules.flatMap { m -> attentionProviders[m.moduleId]?.invoke().orEmpty() }
}
