package com.Fusion.Btremix.ui.shell

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.Fusion.Btremix.BtRemixApplication
import com.Fusion.Btremix.core.hook.ScopeRestarter
import com.Fusion.Btremix.core.hook.api.HookGatewayState
import com.Fusion.Btremix.core.permissions.BatteryOptimizationHelper
import com.Fusion.Btremix.core.settings.AppSettings
import com.Fusion.Btremix.core.settings.ThemeMode
import com.Fusion.Btremix.ui.definitions.DefinitionsScreen
import com.Fusion.Btremix.ui.definitions.DefinitionsViewModel
import com.Fusion.Btremix.ui.definitions.PackageDetailScreen
import com.Fusion.Btremix.ui.definitions.PackageRepoScreen
import com.Fusion.Btremix.ui.definitions.PackageRepoViewModel
import com.Fusion.Btremix.ui.devices.DeviceSessionScreen
import com.Fusion.Btremix.ui.devices.DevicesScreen
import com.Fusion.Btremix.ui.devices.DevicesViewModel
import com.Fusion.Btremix.ui.devices.SessionViewModel
import com.Fusion.Btremix.ui.devtools.ExplorerScreen
import com.Fusion.Btremix.ui.devtools.MelodyDiagnosticsRoute
import com.Fusion.Btremix.ui.devtools.StudioScreen
import com.Fusion.Btremix.ui.explorer.ExplorerViewModel
import com.Fusion.Btremix.ui.home.HomeScreen
import com.Fusion.Btremix.ui.home.HomeViewModel
import com.Fusion.Btremix.ui.settings.AboutScreen
import com.Fusion.Btremix.ui.settings.DeveloperScreen
import com.Fusion.Btremix.ui.settings.LogsScreen
import com.Fusion.Btremix.ui.onboarding.OnboardingScreen
import com.Fusion.Btremix.ui.onboarding.OnboardingViewModel
import com.Fusion.Btremix.ui.onboarding.shouldAutoOpenOnboarding
import com.Fusion.Btremix.ui.settings.SettingsScreen
import com.Fusion.Btremix.ui.settings.SettingsViewModel
import com.Fusion.Btremix.ui.studio.StudioViewModel
import com.Fusion.Btremix.ui.theme.BtRemixTheme
import com.Fusion.Btremix.ui.theme.DcMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Root of the product UI (DEVICE_CENTER_UI_PLAN §6/§7).
 *
 * One [NavHost] with four tab roots plus their detail routes, synced with the sibling native
 * `LiquidGlassTabBar` via [navBarController], and themed from persisted settings so the Settings
 * page can change appearance live.
 */
@Composable
fun DeviceCenterApp(
    initialRoute: String? = null,
    onInitialRouteConsumed: () -> Unit = {},
    navBarController: LiquidGlassNavBarController? = null,
) {
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as BtRemixApplication }
    val loadedSettings by app.settings.settings.collectAsState(initial = null)
    val settings = loadedSettings ?: return

    val darkTheme = when (settings.themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    BtRemixTheme(darkTheme = darkTheme, dynamicColor = settings.dynamicColor) {
        DeviceCenterShell(
            app = app,
            settings = settings,
            darkTheme = darkTheme,
            initialRoute = initialRoute,
            onInitialRouteConsumed = onInitialRouteConsumed,
            navBarController = navBarController,
        )
    }
}

private val TOP_LEVEL_ROUTES = setOf(Routes.HOME, Routes.DEVICES, Routes.DEFINITIONS, Routes.SETTINGS)

@Composable
private fun DeviceCenterShell(
    app: BtRemixApplication,
    settings: AppSettings,
    darkTheme: Boolean,
    initialRoute: String?,
    onInitialRouteConsumed: () -> Unit,
    navBarController: LiquidGlassNavBarController?,
) {
    val context = LocalContext.current
    val activityOwner = LocalViewModelStoreOwner.current ?: (context as? ViewModelStoreOwner)
    val navController = rememberNavController()
    val stateHolder = rememberSaveableStateHolder()
    val actionScope = rememberCoroutineScope()
    val restartDialog = remember { androidx.compose.runtime.mutableStateOf(false) }
    if (restartDialog.value) {
        RestartDialog({ restartDialog.value = false }) { selected ->
            restartDialog.value = false
            actionScope.launch {
                val ok = withContext(Dispatchers.IO) { ScopeRestarter.restart(selected) }
                Toast.makeText(context, if (ok) "作用域已重启" else "重启失败，请检查 root 权限", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val hookState by app.hookGateway.state.collectAsState()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val onboardingChecked = rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val autoOpen = shouldAutoOpenOnboarding(settings.onboardingCompleted, initialRoute, onboardingChecked.value)
    LaunchedEffect(Unit) {
        onboardingChecked.value = true
        if (autoOpen) navController.navigate(Routes.ONBOARDING)
    }
    val inSetup = autoOpen || currentRoute == Routes.ONBOARDING ||
        navController.previousBackStackEntry?.destination?.route == Routes.ONBOARDING
    if (!inSetup) ConfigurationNotice(app) { restartDialog.value = true }
    val currentTab = AppTab.of(currentRoute)

    val lowRam = remember {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        manager?.isLowRamDevice == true
    }
    val glassEnabled = !settings.reduceTransparency && !lowRam
    // D-UI-2 keeps the bar on second-level pages, while full-screen control/debug surfaces hide it.
    val showNavBar = !inSetup && currentRoute !in setOf(Routes.DEVICE_SESSION, Routes.EXPLORER, Routes.STUDIO, Routes.LOGS)

    fun selectTab(tab: AppTab) {
        navController.navigate(tab.route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    val primaryArgb = MaterialTheme.colorScheme.primary.toArgb()
    val surfaceTintArgb = MaterialTheme.colorScheme.surfaceContainer.toArgb()

    DisposableEffect(navBarController, navController) {
        navBarController?.onTabSelected = ::selectTab
        onDispose {
            navBarController?.onTabSelected = null
        }
    }

    LaunchedEffect(navBarController, currentTab, showNavBar, glassEnabled, darkTheme, primaryArgb, surfaceTintArgb) {
        navBarController?.syncState(
            selectedTab = currentTab,
            visible = showNavBar,
            glassEnabled = glassEnabled,
            darkTheme = darkTheme,
            selectedColorArgb = primaryArgb,
            glassTintArgb = surfaceTintArgb,
        )
    }

    LaunchedEffect(navBarController, currentRoute) {
        navBarController?.notifyTransition()
    }

    val backdropScrollConnection = remember(navBarController) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (consumed != Offset.Zero || available != Offset.Zero) {
                    navBarController?.notifyContentMoved()
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                navBarController?.notifyScrollSettling()
                return Velocity.Zero
            }
        }
    }

    LaunchedEffect(initialRoute) {
        when {
            initialRoute == Routes.MELODY_PAGE -> {
                navController.navigate(Routes.MELODY_DIAGNOSTICS)
                onInitialRouteConsumed()
            }
            initialRoute != null && initialRoute.startsWith("devices/session/") -> {
                val top = navController.currentBackStackEntry
                val mac = initialRoute.substringBefore('?').substringAfterLast('/')
                if (top?.destination?.route == Routes.DEVICE_SESSION &&
                    top.arguments?.getString(Routes.DEVICE_SESSION_ARG) == mac
                ) {
                    top.savedStateHandle[Routes.SESSION_TAB] =
                        initialRoute.substringAfter("?tab=", DevicePanelDeepLink.DEFAULT_TAB)
                } else {
                    navController.navigate(initialRoute)
                }
                onInitialRouteConsumed()
            }
        }
    }

    Surface(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Box(Modifier.fillMaxSize().nestedScroll(backdropScrollConnection)) {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                AnimatedVisibility(
                    visible = !inSetup && hookState.updateDetected,
                    enter = fadeIn(DcMotion.defaultEffects) + expandVertically(DcMotion.spatialIntSize),
                    exit = fadeOut(DcMotion.defaultEffects) + shrinkVertically(DcMotion.spatialIntSize),
                ) {
                    HostUpdateBanner(
                        state = hookState,
                        onOpen = {
                            // Acknowledge first so the yellow banner clears the moment 查看 is tapped.
                            app.moduleStatus.acknowledgeUpdate()
                            navController.navigate(Routes.MELODY_DIAGNOSTICS)
                        },
                    )
                }
                NavHost(
                    navController = navController,
                    startDestination = Routes.HOME,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (showNavBar || currentRoute == Routes.ONBOARDING) Modifier else Modifier.navigationBarsPadding()),
                    enterTransition = {
                        val from = initialState.destination.route
                        val to = targetState.destination.route
                        val isTabSwitch = from in TOP_LEVEL_ROUTES && to in TOP_LEVEL_ROUTES
                        when {
                            isTabSwitch -> {
                                val fromIdx = AppTab.of(from)?.ordinal ?: 0
                                val toIdx = AppTab.of(to)?.ordinal ?: 0
                                val forward = toIdx >= fromIdx
                                slideInHorizontally(tween(260, easing = DcMotion.fastOutSlowIn)) {
                                    if (forward) it / 16 else -it / 16
                                } + fadeIn(tween(220, easing = DcMotion.fastOutSlowIn)) +
                                    scaleIn(
                                        initialScale = 0.97f,
                                        animationSpec = tween(260, easing = DcMotion.fastOutSlowIn),
                                    )
                            }
                            to == Routes.ONBOARDING && from in TOP_LEVEL_ROUTES -> {
                                slideInVertically(tween(DcMotion.PAGE_TRANSITION_MS, easing = DcMotion.fastOutSlowIn)) {
                                    it / 14
                                } + fadeIn(tween(DcMotion.PAGE_TRANSITION_MS)) +
                                    scaleIn(
                                        initialScale = 0.96f,
                                        animationSpec = tween(DcMotion.PAGE_TRANSITION_MS, easing = DcMotion.fastOutSlowIn),
                                    )
                            }
                            else -> {
                                slideIntoContainer(
                                    AnimatedContentTransitionScope.SlideDirection.Left,
                                    tween(DcMotion.PAGE_TRANSITION_MS, easing = DcMotion.fastOutSlowIn),
                                ) + fadeIn(tween(DcMotion.PAGE_TRANSITION_MS)) +
                                    scaleIn(
                                        initialScale = 0.96f,
                                        animationSpec = tween(DcMotion.PAGE_TRANSITION_MS, easing = DcMotion.fastOutSlowIn),
                                    )
                            }
                        }
                    },
                    exitTransition = {
                        val from = initialState.destination.route
                        val to = targetState.destination.route
                        val isTabSwitch = from in TOP_LEVEL_ROUTES && to in TOP_LEVEL_ROUTES
                        when {
                            isTabSwitch -> {
                                val fromIdx = AppTab.of(from)?.ordinal ?: 0
                                val toIdx = AppTab.of(to)?.ordinal ?: 0
                                val forward = toIdx >= fromIdx
                                slideOutHorizontally(tween(220, easing = DcMotion.fastOutSlowIn)) {
                                    if (forward) -it / 16 else it / 16
                                } + fadeOut(tween(180, easing = DcMotion.fastOutSlowIn)) +
                                    scaleOut(
                                        targetScale = 0.98f,
                                        animationSpec = tween(220, easing = DcMotion.fastOutSlowIn),
                                    )
                            }
                            to == Routes.ONBOARDING && from in TOP_LEVEL_ROUTES -> {
                                fadeOut(tween(200, easing = DcMotion.fastOutSlowIn)) +
                                    scaleOut(
                                        targetScale = 0.96f,
                                        animationSpec = tween(DcMotion.PAGE_TRANSITION_MS, easing = DcMotion.fastOutSlowIn),
                                    )
                            }
                            else -> {
                                slideOutOfContainer(
                                    AnimatedContentTransitionScope.SlideDirection.Left,
                                    tween(DcMotion.PAGE_TRANSITION_MS, easing = DcMotion.fastOutSlowIn),
                                ) + fadeOut(tween(DcMotion.PAGE_TRANSITION_MS)) +
                                    scaleOut(
                                        targetScale = 0.96f,
                                        animationSpec = tween(DcMotion.PAGE_TRANSITION_MS, easing = DcMotion.fastOutSlowIn),
                                    )
                            }
                        }
                    },
                    popEnterTransition = {
                        val from = initialState.destination.route
                        val to = targetState.destination.route
                        val isTabSwitch = from in TOP_LEVEL_ROUTES && to in TOP_LEVEL_ROUTES
                        when {
                            isTabSwitch -> {
                                val fromIdx = AppTab.of(from)?.ordinal ?: 0
                                val toIdx = AppTab.of(to)?.ordinal ?: 0
                                val forward = toIdx >= fromIdx
                                slideInHorizontally(tween(260, easing = DcMotion.fastOutSlowIn)) {
                                    if (forward) it / 16 else -it / 16
                                } + fadeIn(tween(220, easing = DcMotion.fastOutSlowIn)) +
                                    scaleIn(
                                        initialScale = 0.97f,
                                        animationSpec = tween(260, easing = DcMotion.fastOutSlowIn),
                                    )
                            }
                            from == Routes.ONBOARDING && to in TOP_LEVEL_ROUTES -> {
                                fadeIn(tween(240, easing = DcMotion.fastOutSlowIn)) +
                                    scaleIn(
                                        initialScale = 0.96f,
                                        animationSpec = tween(DcMotion.PAGE_TRANSITION_MS, easing = DcMotion.fastOutSlowIn),
                                    )
                            }
                            else -> {
                                slideIntoContainer(
                                    AnimatedContentTransitionScope.SlideDirection.Right,
                                    tween(DcMotion.PAGE_TRANSITION_MS, easing = DcMotion.fastOutSlowIn),
                                ) + fadeIn(tween(DcMotion.PAGE_TRANSITION_MS)) +
                                    scaleIn(
                                        initialScale = 0.96f,
                                        animationSpec = tween(DcMotion.PAGE_TRANSITION_MS, easing = DcMotion.fastOutSlowIn),
                                    )
                            }
                        }
                    },
                    popExitTransition = {
                        val from = initialState.destination.route
                        val to = targetState.destination.route
                        val isTabSwitch = from in TOP_LEVEL_ROUTES && to in TOP_LEVEL_ROUTES
                        when {
                            isTabSwitch -> {
                                val fromIdx = AppTab.of(from)?.ordinal ?: 0
                                val toIdx = AppTab.of(to)?.ordinal ?: 0
                                val forward = toIdx >= fromIdx
                                slideOutHorizontally(tween(220, easing = DcMotion.fastOutSlowIn)) {
                                    if (forward) -it / 16 else it / 16
                                } + fadeOut(tween(180, easing = DcMotion.fastOutSlowIn)) +
                                    scaleOut(
                                        targetScale = 0.98f,
                                        animationSpec = tween(220, easing = DcMotion.fastOutSlowIn),
                                    )
                            }
                            from == Routes.ONBOARDING && to in TOP_LEVEL_ROUTES -> {
                                slideOutVertically(tween(DcMotion.PAGE_TRANSITION_MS, easing = DcMotion.fastOutSlowIn)) {
                                    it / 14
                                } + fadeOut(tween(220, easing = DcMotion.fastOutSlowIn)) +
                                    scaleOut(
                                        targetScale = 0.96f,
                                        animationSpec = tween(DcMotion.PAGE_TRANSITION_MS, easing = DcMotion.fastOutSlowIn),
                                    )
                            }
                            else -> {
                                slideOutOfContainer(
                                    AnimatedContentTransitionScope.SlideDirection.Right,
                                    tween(DcMotion.PAGE_TRANSITION_MS, easing = DcMotion.fastOutSlowIn),
                                ) + fadeOut(tween(DcMotion.PAGE_TRANSITION_MS)) +
                                    scaleOut(
                                        targetScale = 0.96f,
                                        animationSpec = tween(DcMotion.PAGE_TRANSITION_MS, easing = DcMotion.fastOutSlowIn),
                                    )
                            }
                        }
                    },
                ) {
                    composable(Routes.ONBOARDING) { entry ->
                        val wizard: OnboardingViewModel = viewModel()
                        OnboardingScreen(
                            wizard, viewModel(), settings,
                            onRepo = { navController.navigate(Routes.PACKAGE_REPO) },
                            onDiagnostics = { navController.navigate(Routes.MELODY_DIAGNOSTICS) },
                            onFinish = {
                                actionScope.launch {
                                    try {
                                        app.settings.setOnboardingCompleted(true)
                                    } catch (error: java.io.IOException) {
                                        Toast.makeText(context, "无法保存引导进度，下次启动可能再次显示", Toast.LENGTH_SHORT).show()
                                    }
                                    if (navController.currentBackStackEntry == entry) {
                                        navController.popBackStack(Routes.HOME, false)
                                    }
                                }
                            },
                        )
                        if (wizard.showRestart) {
                            RestartDialog({ wizard.showRestart = false }) { selected ->
                                wizard.showRestart = false
                                actionScope.launch {
                                    if (withContext(Dispatchers.IO) { ScopeRestarter.restart(selected) }) {
                                        wizard.cacheRefreshed = true
                                        wizard.refresh()
                                    } else {
                                        Toast.makeText(context, "重启失败，请检查 Root 权限", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        }
                    }
                    composable(Routes.HOME) {
                        stateHolder.SaveableStateProvider(Routes.HOME) {
                            val homeViewModel: HomeViewModel = viewModel()
                            val homeState by homeViewModel.state.collectAsState()
                            HomeScreen(
                                state = homeState,
                                onRefresh = homeViewModel::refresh,
                                onQuickRestartScope = { restartDialog.value = true },
                                onDexAdapt = {
                                    app.moduleStatus.requestDexRescan()
                                    Toast.makeText(
                                        context,
                                        "已清除锚点缓存，重启宿主后重新定位",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                },
                                onOpenDiagnostics = { navController.navigate(Routes.MELODY_DIAGNOSTICS) },
                                onOpenDevices = { selectTab(AppTab.DEVICES) },
                                onOpenDefinitions = { selectTab(AppTab.DEFINITIONS) },
                            )
                        }
                    }

                    composable(Routes.DEVICES) {
                        stateHolder.SaveableStateProvider(Routes.DEVICES) {
                            val devicesViewModel: DevicesViewModel = viewModel()
                            val devicesState by devicesViewModel.state.collectAsState()
                            val lifecycleOwner = LocalLifecycleOwner.current
                            val permissionLauncher = rememberLauncherForActivityResult(
                                ActivityResultContracts.RequestMultiplePermissions(),
                            ) { result ->
                                devicesViewModel.updatePermission(result.values.all { it })
                            }
                            DisposableEffect(lifecycleOwner) {
                                val observer = LifecycleEventObserver { _, event ->
                                    if (event == Lifecycle.Event.ON_RESUME) {
                                        devicesViewModel.updatePermission(
                                            devicesViewModel.requiredPermissions().all {
                                                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
                                            },
                                        )
                                    }
                                }
                                lifecycleOwner.lifecycle.addObserver(observer)
                                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                            }
                            LaunchedEffect(devicesState.pendingRoute) {
                                val mac = devicesState.pendingRoute
                                if (mac != null) {
                                    devicesViewModel.consumeRoute()
                                    navController.navigate(Routes.deviceSession(mac))
                                }
                            }
                            DevicesScreen(
                                state = devicesState,
                                artworkFor = app.artwork::artworkFor,
                                onFilter = devicesViewModel::setFilter,
                                onRefresh = devicesViewModel::refresh,
                                onToggleScan = devicesViewModel::toggleScan,
                                onConnect = devicesViewModel::connect,
                                onRequestPermission = { permissionLauncher.launch(devicesViewModel.requiredPermissions()) },
                                onDismissError = devicesViewModel::dismissError,
                            )
                        }
                    }

                    composable(
                        route = Routes.DEVICE_SESSION,
                        arguments = listOf(
                            navArgument(Routes.DEVICE_SESSION_ARG) { type = NavType.StringType },
                            navArgument(Routes.SESSION_TAB) {
                                type = NavType.StringType
                                nullable = true
                                defaultValue = null
                            },
                        ),
                    ) { entry ->
                        val mac = entry.arguments?.getString(Routes.DEVICE_SESSION_ARG).orEmpty()
                        val pendingTab by entry.savedStateHandle.getStateFlow<String?>(
                            Routes.SESSION_TAB,
                            entry.arguments?.getString(Routes.SESSION_TAB),
                        ).collectAsState()
                        val sessionViewModel: SessionViewModel = viewModel()
                        val sessionState by sessionViewModel.state.collectAsState()
                        LaunchedEffect(mac) { if (mac.isNotBlank()) sessionViewModel.open(mac) }
                        val leave: () -> Unit = {
                            sessionViewModel.leave(settings.backgroundRun)
                            navController.popBackStack()
                        }
                        BackHandler(enabled = true, onBack = leave)
                        DeviceSessionScreen(
                            state = sessionState,
                            pendingTab = pendingTab,
                            onTabRequest = { tab -> entry.savedStateHandle[Routes.SESSION_TAB] = tab },
                            developerMode = settings.developerMode,
                            onBack = leave,
                            onAction = sessionViewModel::execute,
                            onClearActionError = sessionViewModel::clearActionError,
                            onRetry = sessionViewModel::retry,
                            onReleaseSession = {
                                sessionViewModel.releaseSession {
                                    Toast.makeText(context, "已释放会话", Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                    }

                    composable(Routes.DEFINITIONS) {
                        stateHolder.SaveableStateProvider(Routes.DEFINITIONS) {
                            val definitionsViewModel: DefinitionsViewModel = viewModel()
                            val definitionsState by definitionsViewModel.state.collectAsState()
                            val repoViewModel: PackageRepoViewModel = if (activityOwner != null) {
                                viewModel(viewModelStoreOwner = activityOwner)
                            } else {
                                viewModel()
                            }
                            val repoUpdateCount by remember(repoViewModel) {
                                repoViewModel.state.map { it.updates.size }.distinctUntilChanged()
                            }.collectAsState(initial = repoViewModel.state.value.updates.size)
                            DefinitionsScreen(
                                state = definitionsState,
                                onOpenRepo = { navController.navigate(Routes.PACKAGE_REPO) },
                                repoUpdateCount = repoUpdateCount,
                                onImport = definitionsViewModel::pick,
                                onToggle = definitionsViewModel::setEnabled,
                                onOpenDetail = { packageId -> navController.navigate(Routes.packageDetail(packageId)) },
                                onUninstall = definitionsViewModel::uninstall,
                                onConfirmInstall = definitionsViewModel::confirmInstall,
                                onConfirmReplace = definitionsViewModel::confirmReplace,
                                onDismissMessage = definitionsViewModel::dismissMessage,
                                onDismissError = definitionsViewModel::dismissError,
                                onSelectTab = definitionsViewModel::selectTab,
                                onUninstallDriver = definitionsViewModel::uninstallDriver,
                                onCancelInstall = definitionsViewModel::cancelInstall,
                            )
                        }
                    }

                    composable(Routes.PACKAGE_REPO) {
                        val repoViewModel: PackageRepoViewModel = if (activityOwner != null) {
                            viewModel(viewModelStoreOwner = activityOwner)
                        } else {
                            viewModel()
                        }
                        PackageRepoScreen(repoViewModel, onBack = { navController.popBackStack() })
                    }

                    composable(
                        route = Routes.PACKAGE_DETAIL,
                        arguments = listOf(navArgument(Routes.PACKAGE_DETAIL_ARG) { type = NavType.StringType }),
                    ) { entry ->
                        val packageId = entry.arguments?.getString(Routes.PACKAGE_DETAIL_ARG).orEmpty()
                        val definitionsViewModel: DefinitionsViewModel = viewModel()
                        val definitionsState by definitionsViewModel.state.collectAsState()
                        PackageDetailScreen(
                            packageId = packageId,
                            packages = definitionsState.packages,
                            onBack = { navController.popBackStack() },
                            onToggle = { definitionsViewModel.setEnabled(packageId, it) },
                            onToggleDevice = { id, enabled -> definitionsViewModel.setDeviceEnabled(packageId, id, enabled) },
                            artworkFor = app.artwork::artworkFor,
                            onUninstall = {
                                definitionsViewModel.uninstall(packageId)
                                navController.popBackStack()
                            },
                            drivers = definitionsState.drivers,
                        )
                    }

                    composable(Routes.SETTINGS) {
                        stateHolder.SaveableStateProvider(Routes.SETTINGS) {
                            val settingsViewModel: SettingsViewModel = viewModel()
                            val current by settingsViewModel.settings.collectAsState()
                            val ignoringBatteryOptimizations by settingsViewModel.ignoringBatteryOptimizations.collectAsState()
                            val permissionRequested by settingsViewModel.autoSessionPermissionRequest.collectAsState()
                            val permissionDenied by settingsViewModel.autoSessionPermissionDenied.collectAsState()
                            val lifecycleOwner = LocalLifecycleOwner.current
                            DisposableEffect(lifecycleOwner) {
                                val observer = LifecycleEventObserver { _, event ->
                                    if (event == Lifecycle.Event.ON_RESUME) {
                                        settingsViewModel.refreshBatteryOptimization()
                                    }
                                }
                                lifecycleOwner.lifecycle.addObserver(observer)
                                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                            }
                            val autoSessionPermissionLauncher = rememberLauncherForActivityResult(
                                ActivityResultContracts.RequestMultiplePermissions(),
                            ) { result ->
                                settingsViewModel.onAutoSessionPermissionResult(result.values.all { it })
                            }
                            LaunchedEffect(permissionRequested) {
                                if (permissionRequested) {
                                    settingsViewModel.consumeAutoSessionPermissionRequest()
                                    autoSessionPermissionLauncher.launch(settingsViewModel.requiredPermissions())
                                }
                            }
                            LaunchedEffect(permissionDenied) {
                                if (permissionDenied) {
                                    settingsViewModel.consumeAutoSessionPermissionDenied()
                                    Toast.makeText(
                                        context,
                                        "需要蓝牙权限才能自动建立会话",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }
                            SettingsScreen(
                                settings = current,
                                version = com.Fusion.Btremix.BuildConfig.VERSION_NAME,
                                keepAliveBound = settingsViewModel.keepAliveStatus.collectAsState().value.bound,
                                onExcludeFromRecents = settingsViewModel::setExcludeFromRecents,
                                onAppDetails = { BatteryOptimizationHelper.openAppDetails(context) },
                                ignoringBatteryOptimizations = ignoringBatteryOptimizations,
                                onStartOnBoot = settingsViewModel::setStartOnBoot,
                                onFluidCloudCapsule = settingsViewModel::setFluidCloudCapsule,
                                onMelodyConnectedPopup = settingsViewModel::setMelodyConnectedPopup,
                                onAutoSessionOnBluetoothConnect =
                                    settingsViewModel::setAutoSessionOnBluetoothConnect,
                                onBackgroundRun = settingsViewModel::setBackgroundRun,
                                onRequestBatteryOptimization = {
                                    BatteryOptimizationHelper.openBatteryOptimizationSettings(context)
                                },
                                onDynamicColor = settingsViewModel::setDynamicColor,
                                onReduceTransparency = settingsViewModel::setReduceTransparency,
                                onThemeMode = settingsViewModel::setThemeMode,
                                onOpenOnboarding = { navController.navigate(Routes.ONBOARDING) },
                                onAbout = { navController.navigate(Routes.ABOUT) },
                                onDeveloper = { navController.navigate(Routes.DEVELOPER) },
                            )
                        }
                    }

                    composable(Routes.LOGS) {
                        val settingsViewModel: SettingsViewModel = viewModel()
                        val logs by settingsViewModel.logs.collectAsState()
                        val current by settingsViewModel.settings.collectAsState()
                        LogsScreen(
                            logs = logs,
                            settings = current,
                            onToggleLogging = settingsViewModel::setLoggingEnabled,
                            onLogLevel = settingsViewModel::setLogLevel,
                            onLogRetention = settingsViewModel::setLogRetention,
                            onClear = settingsViewModel::clearLogs,
                            onBack = { navController.popBackStack() },
                        )
                    }

                    composable(Routes.ABOUT) {
                        val settingsViewModel: SettingsViewModel = viewModel()
                        val moduleStatus by settingsViewModel.moduleStatus.collectAsState()
                        val counts by settingsViewModel.aboutResourceCounts.collectAsState()
                        AboutScreen(
                            versionName = com.Fusion.Btremix.BuildConfig.VERSION_NAME,
                            versionCode = com.Fusion.Btremix.BuildConfig.VERSION_CODE,
                            applicationId = com.Fusion.Btremix.BuildConfig.APPLICATION_ID,
                            buildType = com.Fusion.Btremix.BuildConfig.BUILD_TYPE,
                            moduleStatus = moduleStatus,
                            installedPackageCount = counts.packageCount,
                            installedDriverCount = counts.driverCount,
                            onOpenRepo = { navController.navigate(Routes.PACKAGE_REPO) },
                            onOpenDiagnostics = { navController.navigate(Routes.MELODY_DIAGNOSTICS) },
                            onBack = { navController.popBackStack() },
                        )
                    }

                    composable(Routes.DEVELOPER) {
                        val settingsViewModel: SettingsViewModel = viewModel()
                        val current by settingsViewModel.settings.collectAsState()
                        DeveloperScreen(
                            developerMode = current.developerMode,
                            onToggleDeveloperMode = settingsViewModel::setDeveloperMode,
                            onOpenMelodyDiagnostics = { navController.navigate(Routes.MELODY_DIAGNOSTICS) },
                            onOpenExplorer = { navController.navigate(Routes.EXPLORER) },
                            onOpenStudio = { navController.navigate(Routes.STUDIO) },
                            onBack = { navController.popBackStack() },
                        )
                    }

                    composable(Routes.EXPLORER) {
                        val explorerViewModel: ExplorerViewModel = viewModel()
                        Column(Modifier.fillMaxSize()) {
                            BackBar(
                                title = "BLE Explorer",
                                onBack = { navController.popBackStack() },
                                actions = {
                                    TextButton(onClick = { navController.navigate(Routes.LOGS) }) {
                                        Icon(
                                            Icons.Rounded.ReceiptLong,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text("原始日志")
                                    }
                                },
                            )
                            ExplorerScreen(
                                viewModel = explorerViewModel,
                                onOpenInStudio = { json ->
                                    app.pendingStudioSeedJson.value = json
                                    navController.navigate(Routes.STUDIO)
                                },
                                onOpenLogSettings = { navController.navigate(Routes.LOGS) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    composable(Routes.STUDIO) {
                        val studioViewModel: StudioViewModel = viewModel()
                        val pendingSeed by app.pendingStudioSeedJson.collectAsState()
                        LaunchedEffect(pendingSeed) {
                            val seed = pendingSeed
                            if (seed != null) {
                                studioViewModel.loadSeedJson(seed)
                                app.pendingStudioSeedJson.value = null
                            }
                        }
                        Column(Modifier.fillMaxSize()) {
                            BackBar(title = "定义 Studio", onBack = { navController.popBackStack() })
                            StudioScreen(studioViewModel, Modifier.weight(1f))
                        }
                    }

                    composable(Routes.MELODY_DIAGNOSTICS) {
                        Column(Modifier.fillMaxSize()) {
                            BackBar(title = "Melody 诊断", onBack = { navController.popBackStack() })
                            MelodyDiagnosticsRoute(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BackBar(
    title: String,
    onBack: () -> Unit,
    actions: @Composable () -> Unit = {},
) {
    com.Fusion.Btremix.ui.components.DcTopBar(
        title = title,
        onBack = onBack,
        actions = actions,
    )
}

/**
 * Kept from the developer-tools era: a slim banner shown while a Melody update has not been
 * acknowledged, opening the anchor report.
 */
@Composable
private fun HostUpdateBanner(state: HookGatewayState, onOpen: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.tertiaryContainer,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Melody 已更新" + (state.version?.let { "  $it" } ?: ""),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
                Text(
                    if (state.awaitingHost) {
                        "宿主启动后自动用 DexKit 重新定位锚点"
                    } else {
                        "已重新定位锚点 ${state.coverage.hits}/${state.coverage.total}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
            TextButton(onClick = onOpen) { Text("查看") }
        }
    }
}
