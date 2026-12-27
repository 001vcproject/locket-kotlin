package com.example.core.di

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.*
import com.example.core.account.*
import com.example.core.config.SupabaseConfig
import com.example.core.crypto.AndroidKeystoreProvider
import com.example.core.crypto.PinLockManager
import com.example.core.data.AppSettingsStore
import com.example.core.data.LocketDatabase
import com.example.core.modules.LocketModuleDescriptor
import com.example.core.modules.ModuleRegistry
import com.example.core.sync.SyncEngine
import com.example.modules.accounting.AccountingRepository
import com.example.modules.accounting.CompliantUserProvidedSmsSource
import com.example.modules.notebook.NotebookRepository
import com.example.modules.vault.VaultRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Manual dependency-injection container (single source of truth).
 *
 * Switching from local mock mode to a real Supabase project later requires changing
 * ONLY the backend factory line below (after configuring `SupabaseConfig`).
 */
class AppContainer(val appContext: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val keystoreProvider = AndroidKeystoreProvider()
    val pinLockManager = PinLockManager(appContext, keystoreProvider)
    val settingsStore = AppSettingsStore(appContext)
    val database = LocketDatabase.getInstance(appContext)

    // Backend seam: LocalMockBackend runs fully offline today.
    // Replace with SupabaseBackendSkeleton once SupabaseConfig is populated and TODOs are wired.
    private val localMockBackend = LocalMockBackend(appContext)
    private val supabaseSkeleton = SupabaseBackendSkeleton()

    private val activeBackend = if (SupabaseConfig.isConfigured) supabaseSkeleton else localMockBackend
    val authPort: AuthPort = activeBackend as AuthPort
    val accountAdminPort: AccountAdminPort = activeBackend as AccountAdminPort
    val remoteStorePort: RemoteStorePort = activeBackend as RemoteStorePort
    val realtimePort: RealtimePort = activeBackend as RealtimePort
    val deviceSessionPort: DeviceSessionPort = activeBackend as DeviceSessionPort

    val syncEngine = SyncEngine(
        remoteStore = remoteStorePort,
        isCloudConfigured = SupabaseConfig.isConfigured
    )

    val accountingRepository = AccountingRepository(
        accountingDao = database.accountingDao(),
        alertsDao = database.alertsDao(),
        smsSource = CompliantUserProvidedSmsSource()
    )

    val notebookRepository = NotebookRepository(
        notebookDao = database.notebookDao(),
        accountingDao = database.accountingDao(),
        alertsDao = database.alertsDao()
    )

    val vaultRepository = VaultRepository(
        vaultDao = database.vaultDao(),
        appScope = appScope
    )

    /** Pluggable module registry — new modules can be added here without rewriting existing ones. */
    val moduleRegistry = ModuleRegistry(
        listOf(
            object : LocketModuleDescriptor {
                override val moduleId = "home"
                override val titleFa = "خانه"
                override val route = "home"
                override val icon = Icons.Rounded.Home
                override val order = 0
            },
            object : LocketModuleDescriptor {
                override val moduleId = "accounting"
                override val titleFa = "حسابداری"
                override val route = "accounting"
                override val icon = Icons.Rounded.AccountBalanceWallet
                override val order = 1
            },
            object : LocketModuleDescriptor {
                override val moduleId = "notebook"
                override val titleFa = "دفترچه"
                override val route = "notebook"
                override val icon = Icons.AutoMirrored.Rounded.MenuBook
                override val order = 2
            },
            object : LocketModuleDescriptor {
                override val moduleId = "vault"
                override val titleFa = "گاوصندوق"
                override val route = "vault"
                override val icon = Icons.Rounded.Shield
                override val order = 3
            },
            object : LocketModuleDescriptor {
                override val moduleId = "settings"
                override val titleFa = "تنظیمات"
                override val route = "settings"
                override val icon = Icons.Rounded.Settings
                override val order = 4
            }
        )
    )
}
