package com.example

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Garage
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Garage
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Navigation
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Whatshot
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.auto.CarHardwareSnoopLogger
import com.example.phone.AboutScreen
import com.example.phone.CockpitScreen
import com.example.phone.CopilotScreen
import com.example.phone.DevicesScreen
import com.example.phone.DiagnosticsScreen
import com.example.phone.GarageVehiclesScreen
import com.example.phone.HeatmapScreen
import com.example.phone.InstantMuteHudFab
import com.example.phone.NavigateScreen
import com.example.phone.PerformanceScreen
import com.example.phone.RadarHudViewModel
import com.example.phone.SettingsScreen
import com.example.phone.buildRequiredPhoneStartupPermissions
import com.example.phone.isCompactSlabCoverWidth
import com.example.service.NavigatorHolder
import com.example.state.DriverModeSilo
import com.example.state.RadarAppState
import com.example.ui.theme.RadarHudTheme
import com.example.ui.theme.RadarTheme
import com.example.ui.theme.resolveDarkTheme

/**
 * Streamlined 5-tab primary navigation for glare-free, uncluttered phone driving ergonomics.
 * Secondary tools (AI Co-Pilot, About, & BLE Diagnostics) open cleanly as sub-routes and unwind
 * automatically whenever any primary tab is selected.
 */
internal enum class HudTab(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
) {
    COCKPIT(
        route = "cockpit",
        labelRes = R.string.nav_cockpit,
        selectedIcon = Icons.Filled.Radar,
        unselectedIcon = Icons.Outlined.Radar,
        testTag = "tab_cockpit"
    ),
    NAVIGATE(
        route = "navigate",
        labelRes = R.string.nav_route,
        selectedIcon = Icons.Filled.Navigation,
        unselectedIcon = Icons.Outlined.Navigation,
        testTag = "tab_navigate"
    ),
    HEATMAP(
        route = "heatmap",
        labelRes = R.string.nav_heatmap,
        selectedIcon = Icons.Filled.Whatshot,
        unselectedIcon = Icons.Outlined.Whatshot,
        testTag = "tab_heatmap"
    ),
    PERFORMANCE(
        route = "performance",
        labelRes = R.string.nav_performance,
        selectedIcon = Icons.Filled.Speed,
        unselectedIcon = Icons.Outlined.Speed,
        testTag = "tab_performance"
    ),
    GARAGE(
        route = ROUTE_GARAGE,
        labelRes = R.string.nav_garage_short,
        selectedIcon = Icons.Filled.Garage,
        unselectedIcon = Icons.Outlined.Garage,
        testTag = "tab_garage"
    ),
    DEVICES(
        route = "devices",
        labelRes = R.string.nav_devices,
        selectedIcon = Icons.Filled.Bluetooth,
        unselectedIcon = Icons.Outlined.Bluetooth,
        testTag = "tab_devices"
    ),
    SETTINGS(
        route = "settings",
        labelRes = R.string.nav_settings,
        selectedIcon = Icons.Filled.Settings,
        unselectedIcon = Icons.Outlined.Settings,
        testTag = "tab_settings"
    )
}

const val ROUTE_DIAGNOSTICS = "diagnostics"
const val ROUTE_COPILOT = "copilot"
const val ROUTE_GARAGE = "garage"
const val ROUTE_ABOUT = "about"

private val postRestoreCarDataCheckLaunchedInProcess = AtomicBoolean(false)
private val postRestoreCarDataCheckCompletedInProcess = MutableStateFlow(false)

internal fun resetPostRestoreCarDataPromptStateForTest() {
    postRestoreCarDataCheckLaunchedInProcess.set(false)
    postRestoreCarDataCheckCompletedInProcess.value = false
}

internal fun shouldTriggerPostRestoreCarDataCheck(
    hasCompletedFirstInstallSetup: Boolean,
    carSessionActive: Boolean,
    carFuelGranted: Boolean,
    alreadyCheckedThisProcess: Boolean,
    startupRequestInFlight: Boolean = false
): Boolean =
    hasCompletedFirstInstallSetup &&
        !carSessionActive &&
        !carFuelGranted &&
        !alreadyCheckedThisProcess &&
        !startupRequestInFlight

internal fun shouldShowMissingCarDataBanner(
    hasCompletedFirstInstallSetup: Boolean,
    carSessionActive: Boolean,
    carFuelGranted: Boolean,
    postRestoreCheckCompleted: Boolean,
    dismissedForSession: Boolean,
    isParked: Boolean = true
): Boolean =
    hasCompletedFirstInstallSetup &&
        !carSessionActive &&
        !carFuelGranted &&
        postRestoreCheckCompleted &&
        !dismissedForSession &&
        isParked

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

internal fun openCarDataAppDetailsSettings(context: Context) {
    runCatching {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        ).apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(intent)
    }
}

class MainActivity : ComponentActivity() {

    private var activeViewModel: RadarHudViewModel? = null
    private var pendingQuickActionIntent by mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            // Clear any stale exit flag left over from a prior car disconnect before app restart
            RadarAppState.acknowledgeExitHandled()
            pendingQuickActionIntent = intent
        }
        enableEdgeToEdge()

        // Initialize TomTom Maps, Traffic & Extended Routing engine immediately
        runCatching { NavigatorHolder.initializeWithActivity(this) }

        setContent {
            val viewModel: RadarHudViewModel = viewModel()
            SideEffect { activeViewModel = viewModel }
            LaunchedEffect(pendingQuickActionIntent) {
                val quickIntent = pendingQuickActionIntent ?: return@LaunchedEffect
                viewModel.handleQuickActionIntent(quickIntent)
                pendingQuickActionIntent = null
            }
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val banditModeEnabled by viewModel.banditModeEnabled.collectAsStateWithLifecycle()
            val isDark = resolveDarkTheme(settings.appThemeMode, banditModeEnabled)

            DisposableEffect(isDark) {
                enableEdgeToEdge(
                    statusBarStyle = if (isDark) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(
                            android.graphics.Color.TRANSPARENT,
                            android.graphics.Color.TRANSPARENT
                        )
                    },
                    navigationBarStyle = if (isDark) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(
                            android.graphics.Color.TRANSPARENT,
                            android.graphics.Color.TRANSPARENT
                        )
                    }
                )
                onDispose {}
            }

            RadarHudTheme(
                appThemeMode = settings.appThemeMode,
                banditModeEnabled = banditModeEnabled
            ) {
                val shouldExit by RadarAppState.shouldExitApp.collectAsStateWithLifecycle()
                val permissions by viewModel.permissions.collectAsStateWithLifecycle()
                val carSessionActive by viewModel.carSessionActive.collectAsStateWithLifecycle()

                var startupPermissionsRequested by rememberSaveable { mutableStateOf(false) }
                var startupPermissionInFlight by remember { mutableStateOf(false) }

                val startupPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) {
                    startupPermissionInFlight = false
                    viewModel.refreshPermissions()
                    if (viewModel.hasCompletedFirstInstallSetup.value &&
                        !viewModel.permissions.value.carFuelGranted
                    ) {
                        postRestoreCarDataCheckLaunchedInProcess.set(true)
                        postRestoreCarDataCheckCompletedInProcess.value = true
                    }
                }

                LaunchedEffect(startupPermissionsRequested, carSessionActive, permissions.allNonCarCoreGranted) {
                    if (!startupPermissionsRequested &&
                        !carSessionActive &&
                        !permissions.allNonCarCoreGranted
                    ) {
                        startupPermissionsRequested = true
                        startupPermissionInFlight = true
                        val requiredStartupPerms =
                            buildRequiredPhoneStartupPermissions(Build.VERSION.SDK_INT).toTypedArray()
                        runCatching {
                            startupPermissionLauncher.launch(requiredStartupPerms)
                        }.onFailure {
                            startupPermissionInFlight = false
                            viewModel.refreshPermissions()
                        }
                    }
                }

                LaunchedEffect(shouldExit) {
                    if (shouldExit) {
                        RadarAppState.acknowledgeExitHandled()
                        finishAndRemoveTask()
                    }
                }

                RadarHudCompanionShell(
                    viewModel = viewModel,
                    startupPermissionInFlight = startupPermissionInFlight
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val vm = activeViewModel
        if (vm != null) {
            vm.handleQuickActionIntent(intent)
        } else {
            pendingQuickActionIntent = intent
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val vm = activeViewModel
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            hasWindowFocus() &&
            vm != null &&
            vm.shouldConsumeVolumeKeyForQuickMute()
        ) {
            if (event == null || event.repeatCount == 0) {
                vm.executeQuickBogeyMute(sourceTag = "VOLUME_KEY")
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}

@Composable
internal fun RadarHudCompanionShell(
    viewModel: RadarHudViewModel,
    startupPermissionInFlight: Boolean = false
) {
    val colors = RadarTheme.colors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: HudTab.COCKPIT.route

    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val driverMode by viewModel.driverMode.collectAsStateWithLifecycle()
    val uiPolicy = remember(driverMode) { DriverModeSilo.uiPolicyFor(driverMode) }
    val isPerformanceVisibleInMenu = uiPolicy.showPerformanceTab
    val diagnosticsUnlocked = settings.diagnosticsUnlocked
    val isDiagnosticsVisibleInMenu = diagnosticsUnlocked || currentRoute == ROUTE_DIAGNOSTICS

    val instantMuteRemainingSec by viewModel.instantMuteRemainingSec.collectAsStateWithLifecycle()
    val commandFeedback by viewModel.lastR8CommandFeedback.collectAsStateWithLifecycle()
    val hasCompletedFirstInstallSetup by viewModel.hasCompletedFirstInstallSetup.collectAsStateWithLifecycle()
    val carSessionActive by viewModel.carSessionActive.collectAsStateWithLifecycle()
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val postRestoreCarDataCheckCompleted by postRestoreCarDataCheckCompletedInProcess.collectAsStateWithLifecycle()
    var carDataBannerDismissedForSession by rememberSaveable { mutableStateOf(false) }

    val carDataPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshPermissions()
        postRestoreCarDataCheckCompletedInProcess.value = true
    }

    LaunchedEffect(
        hasCompletedFirstInstallSetup,
        carSessionActive,
        permissions.carFuelGranted,
        startupPermissionInFlight
    ) {
        if (shouldTriggerPostRestoreCarDataCheck(
                hasCompletedFirstInstallSetup = hasCompletedFirstInstallSetup,
                carSessionActive = carSessionActive,
                carFuelGranted = permissions.carFuelGranted,
                alreadyCheckedThisProcess = postRestoreCarDataCheckLaunchedInProcess.get(),
                startupRequestInFlight = startupPermissionInFlight
            )
        ) {
            if (postRestoreCarDataCheckLaunchedInProcess.compareAndSet(false, true)) {
                runCatching {
                    carDataPermissionLauncher.launch(
                        arrayOf(
                            CarHardwareSnoopLogger.PERMISSION_CAR_FUEL,
                            CarHardwareSnoopLogger.PERMISSION_CAR_MILEAGE
                        )
                    )
                }.onFailure {
                    viewModel.refreshPermissions()
                    postRestoreCarDataCheckCompletedInProcess.value = true
                }
            }
        }
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val snackbarScope = rememberCoroutineScope()
    var countdownSnackbarJob by remember { mutableStateOf<Job?>(null) }
    val showInstantMuteFab = currentRoute == HudTab.COCKPIT.route
    var showMoreSheet by rememberSaveable { mutableStateOf(false) }

    // Back-stack protection: whenever Standard mode hides the Performance tab, evict any lingering
    // Performance route from the back stack and bounce to Cockpit if currently on Performance.
    LaunchedEffect(isPerformanceVisibleInMenu, currentRoute) {
        if (!isPerformanceVisibleInMenu) {
            navController.popBackStack(HudTab.PERFORMANCE.route, inclusive = true)
            if (currentRoute == HudTab.PERFORMANCE.route) {
                navigateToTab(navController, HudTab.COCKPIT.route)
            }
        }
    }

    val openDiagnostics: () -> Unit = {
        if (diagnosticsUnlocked || currentRoute == ROUTE_DIAGNOSTICS) {
            navController.navigate(ROUTE_DIAGNOSTICS) {
                launchSingleTop = true
            }
        }
    }
    val openCopilot: () -> Unit = {
        if (navController.currentDestination?.route == ROUTE_DIAGNOSTICS) {
            navController.popBackStack(ROUTE_DIAGNOSTICS, inclusive = true)
        }
        navController.navigate(ROUTE_COPILOT) {
            launchSingleTop = true
        }
    }
    val openAbout: () -> Unit = {
        if (navController.currentDestination?.route == ROUTE_DIAGNOSTICS) {
            navController.popBackStack(ROUTE_DIAGNOSTICS, inclusive = true)
        }
        navController.navigate(ROUTE_ABOUT) {
            launchSingleTop = true
        }
    }
    val openGarage: () -> Unit = {
        navigateToTab(navController, HudTab.GARAGE.route)
    }

    LaunchedEffect(commandFeedback?.id) {
        val fb = commandFeedback ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(
            message = fb.message,
            duration = SnackbarDuration.Short
        )
        viewModel.clearR8CommandFeedback()
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas)
            .drawBehind {
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            colors.accent.copy(alpha = if (colors.isDark) 0.07f else 0.05f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.5f, size.height * 0.05f),
                        radius = size.maxDimension * 0.65f
                    )
                )
            }
    ) {
        val isExpanded = maxWidth >= 600.dp
        val isCompactCover = isCompactSlabCoverWidth(maxWidth.value.toInt())

        LaunchedEffect(isExpanded) {
            if (isExpanded && showMoreSheet) {
                showMoreSheet = false
            }
        }

        val compactPrimaryTabs = remember {
            listOf(HudTab.COCKPIT, HudTab.NAVIGATE, HudTab.HEATMAP, HudTab.SETTINGS)
        }
        val isMoreDestinationActive = (isPerformanceVisibleInMenu && currentRoute == HudTab.PERFORMANCE.route) ||
            currentRoute == HudTab.GARAGE.route ||
            currentRoute == HudTab.DEVICES.route ||
            currentRoute == ROUTE_COPILOT ||
            currentRoute == ROUTE_ABOUT ||
            currentRoute == ROUTE_DIAGNOSTICS

        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            contentWindowInsets = WindowInsets.safeDrawing.only(
                if (isExpanded) {
                    WindowInsetsSides.Top + WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal
                } else {
                    WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                }
            ),
            bottomBar = {
                if (!isExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("compact_bottom_navigation_bar")
                    ) {
                        HorizontalDivider(thickness = 1.dp, color = colors.divider)
                        if (isCompactCover) {
                            Surface(
                                color = colors.chromeSurface,
                                tonalElevation = 0.dp,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .navigationBarsPadding()
                                        .heightIn(min = 64.dp)
                                        .padding(horizontal = 2.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    compactPrimaryTabs.forEach { tab ->
                                        val selected = currentRoute == tab.route && !showMoreSheet
                                        val compactLabelRes = if (tab == HudTab.NAVIGATE) {
                                            R.string.nav_map
                                        } else {
                                            tab.labelRes
                                        }
                                        CompactCoverNavBarItem(
                                            label = stringResource(compactLabelRes),
                                            icon = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            isSelected = selected,
                                            onClick = {
                                                showMoreSheet = false
                                                navigateToTab(navController, tab.route)
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag(tab.testTag)
                                        )
                                    }
                                    val moreSelected = showMoreSheet || isMoreDestinationActive
                                    CompactCoverNavBarItem(
                                        label = stringResource(R.string.nav_more),
                                        icon = if (moreSelected) Icons.Filled.MoreHoriz else Icons.Outlined.MoreHoriz,
                                        isSelected = moreSelected,
                                        onClick = { showMoreSheet = true },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("tab_more")
                                    )
                                }
                            }
                        } else {
                            NavigationBar(
                                containerColor = colors.chromeSurface,
                                tonalElevation = 0.dp
                            ) {
                                compactPrimaryTabs.forEach { tab ->
                                    val selected = currentRoute == tab.route && !showMoreSheet
                                    val compactLabelRes = if (tab == HudTab.NAVIGATE) {
                                        R.string.nav_map
                                    } else {
                                        tab.labelRes
                                    }
                                    NavigationBarItem(
                                        selected = selected,
                                        onClick = {
                                            showMoreSheet = false
                                            navigateToTab(navController, tab.route)
                                        },
                                        icon = {
                                            Icon(
                                                imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                                contentDescription = stringResource(compactLabelRes)
                                            )
                                        },
                                        label = {
                                            Text(
                                                text = stringResource(compactLabelRes),
                                                maxLines = 1,
                                                softWrap = false,
                                                style = MaterialTheme.typography.labelSmall
                                            )
                                        },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = colors.onAccentContainer,
                                            selectedTextColor = colors.onAccentContainer,
                                            indicatorColor = colors.accentContainer,
                                            unselectedIconColor = colors.textSecondary,
                                            unselectedTextColor = colors.textSecondary
                                        ),
                                        modifier = Modifier.testTag(tab.testTag)
                                    )
                                }
                                val moreSelected = showMoreSheet || isMoreDestinationActive
                                NavigationBarItem(
                                    selected = moreSelected,
                                    onClick = { showMoreSheet = true },
                                    icon = {
                                        Icon(
                                            imageVector = if (moreSelected) Icons.Filled.MoreHoriz else Icons.Outlined.MoreHoriz,
                                            contentDescription = stringResource(R.string.nav_more)
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = stringResource(R.string.nav_more),
                                            maxLines = 1,
                                            softWrap = false,
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = colors.onAccentContainer,
                                        selectedTextColor = colors.onAccentContainer,
                                        indicatorColor = colors.accentContainer,
                                        unselectedIconColor = colors.textSecondary,
                                        unselectedTextColor = colors.textSecondary
                                    ),
                                    modifier = Modifier.testTag("tab_more")
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (isExpanded) {
                    NavigationRail(
                        modifier = Modifier
                            .fillMaxHeight()
                            .zIndex(1f)
                            .testTag("expanded_navigation_rail"),
                        windowInsets = WindowInsets(0, 0, 0, 0),
                        containerColor = colors.chromeSurface,
                        header = {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = colors.accentContainer,
                                modifier = Modifier
                                    .padding(top = 8.dp, bottom = 12.dp)
                                    .size(44.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Filled.Radar,
                                        contentDescription = "RadarHUD",
                                        tint = colors.onAccentContainer,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                            }
                        }
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                        HudTab.entries.forEach { tab ->
                            if (tab == HudTab.PERFORMANCE && !isPerformanceVisibleInMenu) return@forEach
                            val selected = currentRoute == tab.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateToTab(navController, tab.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(tab.labelRes),
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = colors.onAccentContainer,
                                    selectedTextColor = colors.onAccentContainer,
                                    indicatorColor = colors.accentContainer,
                                    unselectedIconColor = colors.textSecondary,
                                    unselectedTextColor = colors.textSecondary
                                ),
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                        val copilotSelected = currentRoute == ROUTE_COPILOT
                        NavigationRailItem(
                            selected = copilotSelected,
                            onClick = openCopilot,
                            icon = {
                                Icon(
                                    imageVector = if (copilotSelected) Icons.Filled.AutoAwesome else Icons.Outlined.AutoAwesome,
                                    contentDescription = stringResource(R.string.nav_copilot)
                                )
                            },
                            label = {
                                Text(
                                    text = stringResource(R.string.nav_copilot),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = colors.onAccentContainer,
                                selectedTextColor = colors.onAccentContainer,
                                indicatorColor = colors.accentContainer,
                                unselectedIconColor = colors.textSecondary,
                                unselectedTextColor = colors.textSecondary
                            ),
                            modifier = Modifier.testTag("rail_copilot")
                        )
                        val aboutSelected = currentRoute == ROUTE_ABOUT
                        NavigationRailItem(
                            selected = aboutSelected,
                            onClick = openAbout,
                            icon = {
                                Icon(
                                    imageVector = if (aboutSelected) Icons.Filled.Info else Icons.Outlined.Info,
                                    contentDescription = stringResource(R.string.nav_about)
                                )
                            },
                            label = {
                                Text(
                                    text = stringResource(R.string.nav_about),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = colors.onAccentContainer,
                                selectedTextColor = colors.onAccentContainer,
                                indicatorColor = colors.accentContainer,
                                unselectedIconColor = colors.textSecondary,
                                unselectedTextColor = colors.textSecondary
                            ),
                            modifier = Modifier.testTag("rail_about")
                        )
                        if (isDiagnosticsVisibleInMenu) {
                            val diagnosticsSelected = currentRoute == ROUTE_DIAGNOSTICS
                            NavigationRailItem(
                                selected = diagnosticsSelected,
                                onClick = openDiagnostics,
                                icon = {
                                    Icon(
                                        imageVector = if (diagnosticsSelected) Icons.Filled.Terminal else Icons.Outlined.Terminal,
                                        contentDescription = stringResource(R.string.nav_diagnostics)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(R.string.nav_diagnostics),
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = colors.onAccentContainer,
                                    selectedTextColor = colors.onAccentContainer,
                                    indicatorColor = colors.accentContainer,
                                    unselectedIconColor = colors.textSecondary,
                                    unselectedTextColor = colors.textSecondary
                                ),
                                modifier = Modifier.testTag("rail_diagnostics")
                            )
                        }
                        }
                    }
                    VerticalDivider(
                        modifier = Modifier
                            .fillMaxHeight()
                            .zIndex(1f),
                        thickness = 1.dp,
                        color = colors.divider
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clipToBounds()
                        .testTag("main_content_pane")
                ) {
                    if (shouldShowMissingCarDataBanner(
                            hasCompletedFirstInstallSetup = hasCompletedFirstInstallSetup,
                            carSessionActive = carSessionActive,
                            carFuelGranted = permissions.carFuelGranted,
                            postRestoreCheckCompleted = postRestoreCarDataCheckCompleted,
                            dismissedForSession = carDataBannerDismissedForSession
                        )
                    ) {
                        MissingCarDataPermissionBannerSlot(
                            viewModel = viewModel,
                            onGrantClick = {
                                val activity = context.findActivity()
                                val rationaleApplies = activity != null && (
                                    ActivityCompat.shouldShowRequestPermissionRationale(
                                        activity,
                                        CarHardwareSnoopLogger.PERMISSION_CAR_FUEL
                                    ) || (
                                        !permissions.carMileageGranted &&
                                            ActivityCompat.shouldShowRequestPermissionRationale(
                                                activity,
                                                CarHardwareSnoopLogger.PERMISSION_CAR_MILEAGE
                                            )
                                    )
                                )
                                if (rationaleApplies) {
                                    runCatching {
                                        carDataPermissionLauncher.launch(
                                            arrayOf(
                                                CarHardwareSnoopLogger.PERMISSION_CAR_FUEL,
                                                CarHardwareSnoopLogger.PERMISSION_CAR_MILEAGE
                                            )
                                        )
                                    }.onFailure {
                                        openCarDataAppDetailsSettings(context)
                                    }
                                } else {
                                    openCarDataAppDetailsSettings(context)
                                }
                            },
                            onDismissClick = {
                                carDataBannerDismissedForSession = true
                            }
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    ) {
                    NavHost(
                        navController = navController,
                        startDestination = HudTab.COCKPIT.route,
                        modifier = Modifier.fillMaxSize()
                    ) {
                    composable(HudTab.COCKPIT.route) {
                        CockpitScreen(
                            viewModel = viewModel,
                            isExpandedWidth = isExpanded,
                            onOpenDevicesTab = { navigateToTab(navController, HudTab.DEVICES.route) },
                            onOpenNavigateTab = { navigateToTab(navController, HudTab.NAVIGATE.route) },
                            onOpenDiagnostics = openDiagnostics
                        )
                    }
                    composable(HudTab.NAVIGATE.route) {
                        NavigateScreen(
                            viewModel = viewModel,
                            isExpandedWidth = isExpanded
                        )
                    }
                    composable(HudTab.HEATMAP.route) {
                        HeatmapScreen(
                            viewModel = viewModel,
                            isExpandedWidth = isExpanded,
                            onShowFeedback = { message, actionLabel, onAction ->
                                snackbarScope.launch {
                                    snackbarHostState.currentSnackbarData?.dismiss()
                                    val result = snackbarHostState.showSnackbar(
                                        message = message,
                                        actionLabel = actionLabel,
                                        duration = SnackbarDuration.Short
                                    )
                                    if (result == SnackbarResult.ActionPerformed) {
                                        onAction?.invoke()
                                    }
                                }
                            }
                        )
                    }
                    composable(HudTab.PERFORMANCE.route) {
                        PerformanceScreen(
                            viewModel = viewModel,
                            isExpandedWidth = isExpanded
                        )
                    }
                    composable(HudTab.DEVICES.route) {
                        DevicesScreen(
                            viewModel = viewModel,
                            isExpandedWidth = isExpanded,
                            onOpenDiagnostics = openDiagnostics
                        )
                    }
                    composable(HudTab.SETTINGS.route) {
                        SettingsScreen(
                            viewModel = viewModel,
                            isExpandedWidth = isExpanded,
                            onOpenDiagnostics = openDiagnostics,
                            onOpenCopilot = openCopilot
                        )
                    }
                    composable(ROUTE_GARAGE) {
                        GarageVehiclesScreen(
                            viewModel = viewModel,
                            isExpandedWidth = isExpanded,
                            onNavigateBack = {
                                if (!navController.popBackStack()) {
                                    navigateToTab(navController, HudTab.SETTINGS.route)
                                }
                            }
                        )
                    }
                    composable(ROUTE_COPILOT) {
                        CopilotScreen(
                            viewModel = viewModel,
                            onNavigateBack = {
                                if (!navController.popBackStack()) {
                                    navigateToTab(navController, HudTab.COCKPIT.route)
                                }
                            },
                            onOpenApiKeysSettings = {
                                viewModel.requestExpandApiKeysSection()
                                navigateToTab(navController, HudTab.SETTINGS.route)
                            }
                        )
                    }
                    composable(ROUTE_ABOUT) {
                        AboutScreen(
                            isExpandedWidth = isExpanded,
                            isDiagnosticsUnlocked = diagnosticsUnlocked,
                            onUnlockDiagnostics = {
                                viewModel.setDiagnosticsUnlocked(true)
                            },
                            onShowCountdownFeedback = { message ->
                                countdownSnackbarJob?.cancel()
                                snackbarHostState.currentSnackbarData?.dismiss()
                                countdownSnackbarJob = snackbarScope.launch {
                                    snackbarHostState.showSnackbar(
                                        message = message,
                                        duration = SnackbarDuration.Short
                                    )
                                }
                            }
                        )
                    }
                    composable(ROUTE_DIAGNOSTICS) {
                        DiagnosticsScreen(
                            viewModel = viewModel,
                            onNavigateBack = {
                                if (!navController.popBackStack(ROUTE_DIAGNOSTICS, inclusive = true)) {
                                    navigateToTab(navController, HudTab.COCKPIT.route)
                                }
                            },
                            onOpenMapCamerasSettings = {
                                viewModel.requestExpandMapCamerasSection()
                                navigateToTab(navController, HudTab.SETTINGS.route)
                            }
                        )
                    }
                    }

                    if (showInstantMuteFab) {
                        InstantMuteHudFab(
                            remainingSeconds = instantMuteRemainingSec,
                            onClick = { viewModel.toggleInstantMute60s() },
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 16.dp, bottom = 16.dp)
                                .zIndex(2f)
                        )
                    }
                    }
                }
            }
        }

        if (showMoreSheet && !isExpanded) {
            CompactMoreToolsSheet(
                currentRoute = currentRoute,
                showPerformance = isPerformanceVisibleInMenu,
                showDiagnostics = isDiagnosticsVisibleInMenu,
                onSelectGarage = {
                    showMoreSheet = false
                    openGarage()
                },
                onSelectPerformance = {
                    showMoreSheet = false
                    if (isPerformanceVisibleInMenu) {
                        navigateToTab(navController, HudTab.PERFORMANCE.route)
                    }
                },
                onSelectDevices = {
                    showMoreSheet = false
                    navigateToTab(navController, HudTab.DEVICES.route)
                },
                onSelectCopilot = {
                    showMoreSheet = false
                    openCopilot()
                },
                onSelectAbout = {
                    showMoreSheet = false
                    openAbout()
                },
                onSelectDiagnostics = {
                    showMoreSheet = false
                    openDiagnostics()
                },
                onDismiss = { showMoreSheet = false }
            )
        }

        if (!hasCompletedFirstInstallSetup) {
            com.example.phone.FirstInstallSetupWizard(
                viewModel = viewModel,
                onOpenApiKeysSettings = {
                    viewModel.requestExpandApiKeysSection()
                    navigateToTab(navController, HudTab.SETTINGS.route)
                }
            )
        }
    }
}

@Composable
private fun MissingCarDataPermissionBannerSlot(
    viewModel: RadarHudViewModel,
    onGrantClick: () -> Unit,
    onDismissClick: () -> Unit
) {
    val isParkedFlow = remember(viewModel) {
        viewModel.currentSpeedMph
            .map { speedMph -> speedMph <= RadarAppState.PASSENGER_LOCK_SPEED_THRESHOLD_MPH }
            .distinctUntilChanged()
    }
    val isParked by isParkedFlow.collectAsStateWithLifecycle(initialValue = true)
    val passengerOverrideConfirmed by viewModel.passengerOverrideConfirmed.collectAsStateWithLifecycle()
    if (!isParked && !passengerOverrideConfirmed) return

    val colors = RadarTheme.colors
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.cardElevated,
        border = BorderStroke(1.dp, colors.warningAccent.copy(alpha = 0.75f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("missing_car_data_permission_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.DirectionsCar,
                contentDescription = null,
                tint = colors.warningAccent,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Android Auto Car Data Off",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary
                )
                Text(
                    text = "Grant Car Data permission for live EV battery & efficiency telemetry.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FilledTonalButton(
                    onClick = onGrantClick,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = colors.accentContainer,
                        contentColor = colors.onAccentContainer
                    ),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("missing_car_data_grant_button")
                ) {
                    Text(
                        text = "Grant Car Data",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                TextButton(
                    onClick = onDismissClick,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("missing_car_data_dismiss_button")
                ) {
                    Text(
                        text = "Dismiss",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textSecondary,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompactMoreToolsSheet(
    currentRoute: String,
    showPerformance: Boolean = true,
    showDiagnostics: Boolean,
    onSelectGarage: () -> Unit,
    onSelectPerformance: () -> Unit,
    onSelectDevices: () -> Unit,
    onSelectCopilot: () -> Unit,
    onSelectAbout: () -> Unit,
    onSelectDiagnostics: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = RadarTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.card,
        contentColor = colors.textPrimary,
        modifier = Modifier.testTag("compact_more_tools_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.more_menu_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = colors.headerText,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
            )

            if (showPerformance) {
                CompactMoreMenuRow(
                    icon = Icons.Filled.Speed,
                    title = stringResource(R.string.nav_performance),
                    subtitle = stringResource(R.string.more_menu_perf_desc),
                    selected = currentRoute == HudTab.PERFORMANCE.route,
                    onClick = onSelectPerformance,
                    testTag = "more_sheet_perf"
                )
            }
            CompactMoreMenuRow(
                icon = Icons.Filled.Garage,
                title = stringResource(R.string.nav_garage),
                subtitle = stringResource(R.string.more_menu_garage_desc),
                selected = currentRoute == HudTab.GARAGE.route,
                onClick = onSelectGarage,
                testTag = "more_sheet_garage"
            )
            CompactMoreMenuRow(
                icon = Icons.Filled.Bluetooth,
                title = stringResource(R.string.nav_devices),
                subtitle = stringResource(R.string.more_menu_devices_desc),
                selected = currentRoute == HudTab.DEVICES.route,
                onClick = onSelectDevices,
                testTag = "more_sheet_devices"
            )
            CompactMoreMenuRow(
                icon = Icons.Filled.AutoAwesome,
                title = stringResource(R.string.nav_copilot),
                subtitle = stringResource(R.string.more_menu_copilot_desc),
                selected = currentRoute == ROUTE_COPILOT,
                onClick = onSelectCopilot,
                testTag = "more_sheet_copilot"
            )
            CompactMoreMenuRow(
                icon = Icons.Filled.Info,
                title = stringResource(R.string.nav_about),
                subtitle = stringResource(R.string.more_menu_about_desc),
                selected = currentRoute == ROUTE_ABOUT,
                onClick = onSelectAbout,
                testTag = "more_sheet_about"
            )
            if (showDiagnostics) {
                CompactMoreMenuRow(
                    icon = Icons.Filled.Terminal,
                    title = stringResource(R.string.nav_diagnostics),
                    subtitle = stringResource(R.string.more_menu_diagnostics_desc),
                    selected = currentRoute == ROUTE_DIAGNOSTICS,
                    onClick = onSelectDiagnostics,
                    testTag = "more_sheet_diagnostics"
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}

@Composable
private fun CompactMoreMenuRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    val colors = RadarTheme.colors
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = if (selected) colors.accentContainer else colors.cardElevated,
        border = BorderStroke(
            width = colors.cardBorderWidth,
            color = if (selected) colors.accent else colors.outline
        ),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) colors.onAccentContainer else colors.accent,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (selected) colors.onAccentContainer else colors.textPrimary,
                    maxLines = 1,
                    softWrap = false
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) colors.onAccentContainer.copy(alpha = 0.85f) else colors.textSecondary,
                    maxLines = 1
                )
            }
            Icon(
                imageVector = Icons.Filled.ChevronRight,
                contentDescription = null,
                tint = if (selected) colors.onAccentContainer else colors.textMuted,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun CompactCoverNavBarItem(
    label: String,
    icon: ImageVector,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val contentTint = if (isSelected) colors.onAccentContainer else colors.textSecondary

    Column(
        modifier = modifier
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(12.dp))
            .semantics { selected = isSelected }
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 1.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .width(48.dp)
                .height(28.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(if (isSelected) colors.accentContainer else Color.Transparent)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = contentTint,
                modifier = Modifier.size(22.dp)
            )
        }
        Text(
            text = label,
            color = contentTint,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.sp,
                lineHeight = 12.sp,
                letterSpacing = (-0.2).sp,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
            ),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Visible
        )
    }
}

internal fun navigateToTab(navController: NavHostController, route: String) {
    runCatching {
        if (route == HudTab.PERFORMANCE.route && !DriverModeSilo.isPerformanceTabVisible(RadarAppState.driverMode.value)) {
            return
        }
        val current = navController.currentDestination?.route
        // Always unwind nested sub-routes (Diagnostics, Co-Pilot, About) so selecting any primary tab
        // lands directly on that tab's root screen.
        if (current == ROUTE_DIAGNOSTICS) {
            navController.popBackStack(ROUTE_DIAGNOSTICS, inclusive = true)
        } else if (current == ROUTE_COPILOT) {
            navController.popBackStack(ROUTE_COPILOT, inclusive = true)
        } else if (current == ROUTE_ABOUT) {
            navController.popBackStack(ROUTE_ABOUT, inclusive = true)
        }
        if (!DriverModeSilo.isPerformanceTabVisible(RadarAppState.driverMode.value)) {
            navController.popBackStack(HudTab.PERFORMANCE.route, inclusive = true)
        }
        if (navController.currentDestination?.route == route) {
            return
        }
        navController.navigate(route) {
            popUpTo(HudTab.COCKPIT.route) {
                inclusive = false
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }
}
