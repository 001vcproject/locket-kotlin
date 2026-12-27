package com.example.core.modules

import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Pluggable module contract so future Locket sections (e.g., Health, Vehicle, Documents)
 * can register navigation, search, attention items, and backup sections without rewriting
 * existing modules.
 */
interface LocketModuleDescriptor {
    val moduleId: String
    val titleFa: String
    val route: String
    val icon: ImageVector
    val order: Int
}

class ModuleRegistry(initialModules: List<LocketModuleDescriptor>) {
    private val modules = initialModules.sortedBy { it.order }.toMutableList()

    fun allModules(): List<LocketModuleDescriptor> = modules.toList()

    fun register(module: LocketModuleDescriptor) {
        if (modules.none { it.moduleId == module.moduleId }) {
            modules.add(module)
            modules.sortBy { it.order }
        }
    }
}
