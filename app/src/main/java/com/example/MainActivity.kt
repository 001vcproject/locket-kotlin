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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.data.AppThemeMode
import com.example.core.notifications.LocketNotifications
import com.example.ui.AppGateState
import com.example.ui.LocketViewModel
import com.example.ui.components.GlassCard
import com.example.ui.components.rememberLocketDockBottomPadding
import com.example.ui.components.GlassSearchBar
import com.example.ui.components.GroupedListCard
import com.example.ui.components.LiquidNavItem
import com.example.ui.components.LiquidPillNavBar
import com.example.ui.components.LocketAmbientBackground
import com.example.ui.components.LocketBadgePill
import com.example.ui.components.LocketDialogShape
import com.example.ui.components.LocketIconTile
import com.example.ui.components.LocketListDivider
import com.example.ui.components.LocketListRow
import com.example.ui.components.SectionStatusView
import com.example.ui.screens.*
import com.example.ui.theme.LocketMotion
import com.example.ui.theme.LocketTheme

class MainActivity : FragmentActivity() {
    private val vm: LocketViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // L-04: only a fresh launch consumes the incoming intent. On
        // recreate (rotation / process restore) the same intent is still
        // attached and must not re-import shared SMS or re-navigate.
        if (savedInstanceState == null) {
            handleIncomingIntent(intent)
            consumeIncomingIntent()
        }

        setContent {
            val settings by vm.settings.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val useDarkTheme = when (settings.themeMode) {
                AppThemeMode.SYSTEM -> systemDark
                AppThemeMode.DARK -> true
                AppThemeMode.LIGHT -> false
            }
            LocketTheme(darkTheme = useDarkTheme) {
                com.example.ui.components.ScreenCaptureProtectionEffect(enabled = settings.screenProtectionEnabled)
                // H-01: explicit exit locks and closes the DB before finishing.
                LocketRootApp(vm, onExitApp = { vm.lockForExit(); finish() })
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // H-01/H-02: auto-lock is process-scoped (ProcessLifecycleOwner in
        // the ViewModel); rotation (isChangingConfigurations) never locks.
        // Only a real finish locks here as a belt-and-braces explicit exit.
        if (isFinishing) vm.lockForExit()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
        consumeIncomingIntent()
    }

    /** L-04: strip handled extras so no later recreate can replay them. */
    private fun consumeIncomingIntent() {
        val current = intent ?: return
        current.removeExtra(Intent.EXTRA_TEXT)
        current.removeExtra(LocketNotifications.EXTRA_NAV_TARGET)
        current.removeExtra(LocketNotifications.EXTRA_TX_ID)
        current.removeExtra(LocketNotifications.EXTRA_REMINDER_ID)
        if (current.action == Intent.ACTION_SEND) current.action = Intent.ACTION_MAIN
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
        // M-07: notification taps carry their item target, not just a tab.
        val navTarget = intent.getStringExtra(LocketNotifications.EXTRA_NAV_TARGET)
        if (navTarget != null) {
            vm.navigate(
                navTarget,
                intent.getStringExtra(LocketNotifications.EXTRA_TX_ID)
                    ?: intent.getStringExtra(LocketNotifications.EXTRA_REMINDER_ID)
            )
        }
    }
}

@Composable
private fun LocketRootApp(vm: LocketViewModel, onExitApp: () -> Unit) {
    val gate by vm.gate.collectAsStateWithLifecycle()
    val currentTab by vm.currentTab.collectAsStateWithLifecycle()
    val alerts by vm.alerts.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var lastBackPressMs by remember { mutableLongStateOf(0L) }
    var showSearchDialog by remember { mutableStateOf(false) }
    var showAlertsDialog by remember { mutableStateOf(false) }

    // H-01: foreground/background auto-lock is handled at process scope
    // by the ViewModel (ProcessLifecycleOwner + delayed job), not here.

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

    val animationsEnabled = com.example.ui.theme.LocalAnimationsEnabled.current
    AnimatedContent(
        targetState = gate,
        transitionSpec = {
            if (!animationsEnabled) {
                fadeIn(androidx.compose.animation.core.snap()) togetherWith fadeOut(androidx.compose.animation.core.snap())
            } else {
                (fadeIn(LocketMotion.smoothTween(260, true)) + scaleIn(initialScale = 0.965f, animationSpec = LocketMotion.fluidSpring(true))) togetherWith
                    fadeOut(LocketMotion.exitTween(160, true))
            }
        },
        label = "app_gate_transition"
    ) { activeGate ->
    when (activeGate) {
        AppGateState.SETUP_REQUIRED -> SetupWizardScreen(vm)
        AppGateState.LOCKED -> LockScreen(vm)
        AppGateState.UNLOCKED -> {
            val saveableStateHolder = rememberSaveableStateHolder()
            remember(vm) {
                val reg = vm.container.moduleRegistry
                reg.registerScreen("home") { HomeScreen(vm, { showSearchDialog = true }, { showAlertsDialog = true }) }
                reg.registerScreen("accounting") { AccountingScreen(vm) }
                reg.registerScreen("notebook") { NotebookScreen(vm) }
                reg.registerScreen("vault") { VaultScreen(vm) }
                reg.registerScreen("settings") { SettingsScreen(vm) }
                true
            }
            val moduleOrder = remember(vm) {
                vm.container.moduleRegistry.allModules().mapIndexed { i, m -> m.moduleId to i }.toMap()
            }
            LocketAmbientBackground {
                Scaffold(
                    containerColor = androidx.compose.ui.graphics.Color.Transparent,
                    contentColor = MaterialTheme.colorScheme.onBackground,
                    snackbarHost = { SnackbarHost(snackbarHostState, modifier = Modifier.padding(bottom = rememberLocketDockBottomPadding(16.dp))) },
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
                                if (!animationsEnabled) {
                                    fadeIn(androidx.compose.animation.core.snap()) togetherWith fadeOut(androidx.compose.animation.core.snap())
                                } else {
                                    val fromIdx = moduleOrder[initialState] ?: 0
                                    val toIdx = moduleOrder[targetState] ?: 0
                                    // In RTL, moving to a later tab slides in from the left
                                    val dir = if (toIdx >= fromIdx) -1 else 1
                                    (fadeIn(LocketMotion.smoothTween(200, true)) +
                                        slideInHorizontally(LocketMotion.slideOffsetSpring(true)) { dir * it / 8 } +
                                        scaleIn(initialScale = 0.992f, animationSpec = LocketMotion.fluidSpring(true))) togetherWith
                                        (fadeOut(LocketMotion.exitTween(115, true)) +
                                            slideOutHorizontally(LocketMotion.slideOffsetSpring(true)) { -dir * it / 12 })
                                }
                            },
                            label = "main_tab_transition"
                        ) { tab ->
                            // M-06: hoisted SaveableStateHolder keeps scroll
                            // positions, drafts, and filters alive across tab switches.
                            saveableStateHolder.SaveableStateProvider(tab) {
                                val renderer = vm.container.moduleRegistry.screenFor(tab)
                                if (renderer != null) {
                                    renderer()
                                } else {
                                    HomeScreen(vm, { showSearchDialog = true }, { showAlertsDialog = true })
                                }
                            }
                        }

                        LocketBottomNavHost(
                            vm = vm,
                            selectedId = currentTab,
                            onSelect = { vm.selectTab(it) },
                            modifier = Modifier.align(Alignment.BottomCenter)
                        )
                    }
                }
            }

            if (showSearchDialog) {
                // M-06: the query lives in the ViewModel, so rotation or
                // closing/reopening search does not lose it.
                val uiState by vm.uiState.collectAsStateWithLifecycle()
                val query = uiState.globalSearchQuery
                var hits by remember { mutableStateOf<List<com.example.ui.SearchHit>>(emptyList()) }
                // C-06: search hits come from DAO queries (suspend), not from
                // tab-collected StateFlows, so unvisited tabs still match.
                LaunchedEffect(query) {
                    hits = if (query.isBlank()) emptyList() else vm.globalSearch(query)
                }
                AlertDialog(
                    onDismissRequest = { showSearchDialog = false },
                    shape = LocketDialogShape,
                    title = { Text("جستجوی سراسری", fontWeight = FontWeight.Bold) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            GlassSearchBar(
                                query = query,
                                onQueryChange = { q ->
                                    vm.updateUiState { it.copy(globalSearchQuery = q) }
                                },
                                placeholder = "تراکنش، یادداشت، یادآور یا عنوان گاوصندوق..."
                            )
                            if (query.isBlank()) {
                                Text(
                                    text = "برای جستجو در حسابداری، دفترچه و عناوین گاوصندوق، عبارت مورد نظر را تایپ کنید.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 10.dp)
                                )
                            } else if (hits.isEmpty()) {
                                SectionStatusView(
                                    icon = Icons.Rounded.Search,
                                    title = "نتیجه‌ای یافت نشد",
                                    description = "موردی برای «$query» پیدا نشد."
                                )
                            } else {
                                GroupedListCard(modifier = Modifier.heightIn(max = 300.dp)) {
                                    LazyColumn(modifier = Modifier.heightIn(max = 300.dp)) {
                                        itemsIndexed(
                                            items = hits,
                                            key = { idx, hit -> "${hit.deepLink}_${hit.moduleLabel}_$idx" }
                                        ) { idx, hit ->
                                            LocketListRow(
                                                title = hit.title,
                                                subtitle = hit.subtitle,
                                                badgeText = hit.moduleLabel,
                                                badgeTint = MaterialTheme.colorScheme.primary,
                                                showChevron = true,
                                                onClick = {
                                                    // M-07: open the item, not just its tab.
                                                    vm.navigate(hit.deepLink)
                                                    showSearchDialog = false
                                                }
                                            )
                                            if (idx < hits.lastIndex) LocketListDivider(insetStart = 14.dp)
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
                    shape = LocketDialogShape,
                    title = {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("مرکز اعلان‌ها", fontWeight = FontWeight.Bold)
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
                            GroupedListCard(modifier = Modifier.heightIn(max = 320.dp)) {
                                LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                                    itemsIndexed(
                                        items = alerts,
                                        key = { _, a -> a.id }
                                    ) { idx, a ->
                                        LocketListRow(
                                            title = a.title,
                                            subtitle = a.message,
                                            badgeText = if (!a.read) "جدید" else null,
                                            badgeTint = MaterialTheme.colorScheme.primary,
                                            showChevron = true,
                                            onClick = {
                                                // M-07: alert target route + item id.
                                                vm.navigate(a.targetRoute, a.targetId)
                                                showAlertsDialog = false
                                            }
                                        )
                                        if (idx < alerts.lastIndex) LocketListDivider(insetStart = 14.dp)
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

/**
 * Isolated bottom-nav collector so badge updates (alerts, reminders, senders,
 * discrepancies, review queue) only recompose the dock instead of the active tab.
 */
@Composable
private fun LocketBottomNavHost(
    vm: LocketViewModel,
    selectedId: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val alerts by vm.alerts.collectAsStateWithLifecycle()
    val senders by vm.senders.collectAsStateWithLifecycle()
    val discrepancies by vm.discrepancies.collectAsStateWithLifecycle()
    val reviewQueue by vm.reviewQueue.collectAsStateWithLifecycle()
    val reminders by vm.reminders.collectAsStateWithLifecycle()
    val linkSuggestions by vm.linkSuggestions.collectAsStateWithLifecycle()

    val navItems = remember(vm, alerts, senders, discrepancies, reviewQueue, reminders, linkSuggestions) {
        vm.container.moduleRegistry.allModules().map { mod ->
            LiquidNavItem(
                id = mod.moduleId,
                label = mod.titleFa,
                icon = mod.icon,
                badgeCount = vm.container.moduleRegistry.badgeCountFor(mod.moduleId)
            )
        }
    }
    LiquidPillNavBar(
        items = navItems,
        selectedId = selectedId,
        onSelect = onSelect,
        modifier = modifier
    )
}
