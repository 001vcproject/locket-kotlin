package com.example

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.data.AppThemeMode
import com.example.core.notifications.LocketNotifications
import com.example.ui.AppGateState
import com.example.ui.LocketViewModel
import com.example.ui.components.GlassCard
import com.example.ui.components.GlassSearchBar
import com.example.ui.components.LiquidNavItem
import com.example.ui.components.LiquidPillNavBar
import com.example.ui.components.LocketAmbientBackground
import com.example.ui.screens.*
import com.example.ui.theme.LocketMotion
import com.example.ui.theme.LocketTheme

class MainActivity : FragmentActivity() {
    private val vm: LocketViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingIntent(intent)

        setContent {
            val settings by vm.settings.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val useDarkTheme = when (settings.themeMode) {
                AppThemeMode.SYSTEM -> systemDark
                AppThemeMode.DARK -> true
                AppThemeMode.LIGHT -> false
            }
            LocketTheme(darkTheme = useDarkTheme) {
                LocketRootApp(vm, onExitApp = { finish() })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!sharedText.isNullOrBlank()) {
                vm.setIncomingSharedSms(sharedText)
                vm.selectTab("accounting")
            }
        }
        when (intent.getStringExtra(LocketNotifications.EXTRA_NAV_TARGET)) {
            "tx_detail" -> vm.selectTab("accounting")
            "notebook_reminders" -> vm.selectTab("notebook")
        }
    }
}

@Composable
private fun LocketRootApp(vm: LocketViewModel, onExitApp: () -> Unit) {
    val gate by vm.gate.collectAsStateWithLifecycle()
    val currentTab by vm.currentTab.collectAsStateWithLifecycle()
    val alerts by vm.alerts.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }
    var lastBackPressMs by remember { mutableLongStateOf(0L) }
    var showSearchDialog by remember { mutableStateOf(false) }
    var showAlertsDialog by remember { mutableStateOf(false) }

    // Track foreground/background for auto-lock and immediate Vault secret hiding
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> vm.onAppBackgrounded()
                Lifecycle.Event.ON_START -> vm.onAppForegrounded()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Collect toast/snackbar feedback
    LaunchedEffect(Unit) {
        vm.toastMessage.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    val exitConfirmToast = stringResource(R.string.exit_confirm_toast)

    // Strict back navigation:
    // - On non-home main tab -> return to home
    // - On home -> first press shows «برای خروج دوباره برگشت را بزنید», second within 2s exits
    BackHandler(enabled = gate == AppGateState.UNLOCKED) {
        if (currentTab != "home") {
            vm.selectTab("home")
        } else {
            val now = System.currentTimeMillis()
            if (now - lastBackPressMs <= 2000L) {
                onExitApp()
            } else {
                lastBackPressMs = now
                Toast.makeText(context, exitConfirmToast, Toast.LENGTH_SHORT).show()
            }
        }
    }

    AnimatedContent(
        targetState = gate,
        transitionSpec = {
            (fadeIn(tween(260)) + scaleIn(initialScale = 0.96f, animationSpec = LocketMotion.fluidSpring())) togetherWith
                fadeOut(tween(180))
        },
        label = "app_gate_transition"
    ) { activeGate ->
    when (activeGate) {
        AppGateState.SETUP_REQUIRED -> SetupWizardScreen(vm)
        AppGateState.LOCKED -> LockScreen(vm)
        AppGateState.UNLOCKED -> {
            val senders by vm.senders.collectAsStateWithLifecycle()
            val discrepancies by vm.discrepancies.collectAsStateWithLifecycle()
            val reviewQueue by vm.reviewQueue.collectAsStateWithLifecycle()
            val reminders by vm.reminders.collectAsStateWithLifecycle()
            val linkSuggestions by vm.linkSuggestions.collectAsStateWithLifecycle()

            remember(vm) {
                val reg = vm.container.moduleRegistry
                reg.registerScreen("home") { HomeScreen(vm, { showSearchDialog = true }, { showAlertsDialog = true }) }
                reg.registerScreen("accounting") { AccountingScreen(vm) }
                reg.registerScreen("notebook") { NotebookScreen(vm) }
                reg.registerScreen("vault") { VaultScreen(vm) }
                reg.registerScreen("settings") { SettingsScreen(vm) }
                true
            }
            val moduleOrder = remember {
                vm.container.moduleRegistry.allModules().mapIndexed { i, m -> m.moduleId to i }.toMap()
            }
            val navItems = remember(alerts, senders, discrepancies, reviewQueue, reminders, linkSuggestions) {
                vm.container.moduleRegistry.allModules().map { mod ->
                    LiquidNavItem(
                        id = mod.moduleId,
                        label = mod.titleFa,
                        icon = mod.icon,
                        badgeCount = vm.container.moduleRegistry.badgeCountFor(mod.moduleId)
                    )
                }
            }
            LocketAmbientBackground {
                Scaffold(
                    containerColor = androidx.compose.ui.graphics.Color.Transparent,
                    contentColor = MaterialTheme.colorScheme.onBackground,
                    snackbarHost = { SnackbarHost(snackbarHostState, modifier = Modifier.padding(bottom = 104.dp)) },
                    contentWindowInsets = WindowInsets.safeDrawing
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = innerPadding.calculateTopPadding())
                    ) {
                        AnimatedContent(
                            targetState = currentTab,
                            transitionSpec = {
                                val fromIdx = moduleOrder[initialState] ?: 0
                                val toIdx = moduleOrder[targetState] ?: 0
                                // In RTL, moving to a later tab slides in from the left
                                val dir = if (toIdx >= fromIdx) -1 else 1
                                (fadeIn(tween(220)) +
                                    slideInHorizontally(LocketMotion.slideOffsetSpring()) { dir * it / 5 } +
                                    scaleIn(initialScale = 0.985f, animationSpec = LocketMotion.fluidSpring())) togetherWith
                                    (fadeOut(tween(150)) +
                                        slideOutHorizontally(LocketMotion.slideOffsetSpring()) { -dir * it / 8 })
                            },
                            label = "main_tab_transition"
                        ) { tab ->
                            val renderer = vm.container.moduleRegistry.screenFor(tab)
                            if (renderer != null) {
                                renderer()
                            } else {
                                HomeScreen(vm, { showSearchDialog = true }, { showAlertsDialog = true })
                            }
                        }

                        LiquidPillNavBar(
                            items = navItems,
                            selectedId = currentTab,
                            onSelect = { vm.selectTab(it) },
                            modifier = Modifier.align(Alignment.BottomCenter)
                        )
                    }
                }
            }

            if (showSearchDialog) {
                var query by remember { mutableStateOf("") }
                val hits = remember(query) { vm.globalSearch(query) }
                AlertDialog(
                    onDismissRequest = { showSearchDialog = false },
                    title = { Text("جستجوی سراسری") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassSearchBar(
                                query = query,
                                onQueryChange = { query = it },
                                placeholder = "تراکنش، یادداشت، یادآور یا عنوان گاوصندوق..."
                            )
                            if (query.isBlank()) {
                                Text(
                                    text = "برای جستجو در حسابداری، دفترچه و عناوین گاوصندوق، عبارت مورد نظر را تایپ کنید.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 12.dp)
                                )
                            } else if (hits.isEmpty()) {
                                Text(
                                    text = "نتیجه‌ای برای «$query» یافت نشد.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 12.dp)
                                )
                            } else {
                                LazyColumn(modifier = Modifier.heightIn(max = 260.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(hits) { hit ->
                                        GlassCard(padding = 10.dp, onClick = {
                                            vm.selectTab(hit.targetRoute)
                                            showSearchDialog = false
                                        }) {
                                            Text(
                                                "${hit.title} (${hit.moduleLabel})",
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                hit.subtitle,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = { TextButton(onClick = { showSearchDialog = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("بستن") } }
                )
            }

            if (showAlertsDialog) {
                val hasUnread = alerts.any { !it.read }
                AlertDialog(
                    onDismissRequest = { showAlertsDialog = false },
                    title = {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("مرکز اعلان‌ها")
                            IconButton(
                                onClick = { vm.markAllAlertsRead() },
                                enabled = hasUnread
                            ) {
                                Icon(
                                    Icons.Rounded.DoneAll,
                                    contentDescription = "خواندن همه",
                                    tint = if (hasUnread) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                )
                            }
                        }
                    },
                    text = {
                        if (alerts.isEmpty()) {
                            Text("اعلان جدیدی وجود ندارد.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            LazyColumn(modifier = Modifier.heightIn(max = 280.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(alerts, key = { it.id }) { a ->
                                    GlassCard(
                                        padding = 10.dp,
                                        accentTint = if (!a.read) MaterialTheme.colorScheme.primary else null,
                                        onClick = {
                                            when {
                                                a.targetRoute.startsWith("accounting") -> vm.selectTab("accounting")
                                                a.targetRoute.startsWith("notebook") -> vm.selectTab("notebook")
                                            }
                                            showAlertsDialog = false
                                        }
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            if (!a.read) {
                                                Surface(
                                                    modifier = Modifier.size(8.dp),
                                                    shape = androidx.compose.foundation.shape.CircleShape,
                                                    color = MaterialTheme.colorScheme.primary
                                                ) {}
                                            }
                                            Text(
                                                a.title,
                                                fontWeight = if (!a.read) FontWeight.Bold else FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                        Text(
                                            a.message,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = { TextButton(onClick = { showAlertsDialog = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("بستن") } }
                )
            }
        }
    }
    }
}
