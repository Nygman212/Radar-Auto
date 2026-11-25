package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Navigation
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Whatshot
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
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
import com.example.ai.configureAppCheck
import com.example.phone.CockpitScreen
import com.example.phone.CopilotScreen
import com.example.phone.DevicesScreen
import com.example.phone.DiagnosticsScreen
import com.example.phone.HeatmapScreen
import com.example.phone.InstantMuteHudFab
import com.example.phone.NavigateScreen
import com.example.phone.PerformanceScreen
import com.example.phone.RadarHudViewModel
import com.example.phone.SettingsScreen
import com.example.service.NavigatorHolder
import com.example.state.RadarAppState
import com.example.ui.theme.RadarHudTheme
import com.example.ui.theme.RadarTheme
import com.example.ui.theme.resolveDarkTheme

/**
 * Streamlined 5-tab primary navigation for glare-free, uncluttered phone driving ergonomics.
 * Secondary tools (AI Co-Pilot & BLE Diagnostics) open cleanly as sub-routes and unwind automatically
 * whenever any primary tab is selected.
 */
private enum class HudTab(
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

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            // Clear any stale exit flag left over from a prior car disconnect before app restart
            RadarAppState.acknowledgeExitHandled()
        }
        configureAppCheck(this, intent)
        enableEdgeToEdge()

        // Initialize TomTom Maps, Traffic & Extended Routing engine immediately
        runCatching { NavigatorHolder.initializeWithActivity(this) }

        setContent {
            val viewModel: RadarHudViewModel = viewModel()
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val isDark = resolveDarkTheme(settings.appThemeMode)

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

            RadarHudTheme(appThemeMode = settings.appThemeMode) {
                val shouldExit by RadarAppState.shouldExitApp.collectAsStateWithLifecycle()
                val lifecycleOwner = LocalLifecycleOwner.current

                LaunchedEffect(shouldExit) {
                    if (shouldExit) {
                        RadarAppState.acknowledgeExitHandled()
                        finishAndRemoveTask()
                    }
                }

                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            viewModel.refreshPermissions()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }
                RadarHudCompanionShell(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        configureAppCheck(this, intent)
    }
}

@Composable
private fun RadarHudCompanionShell(viewModel: RadarHudViewModel) {
    val colors = RadarTheme.colors
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: HudTab.COCKPIT.route

    val instantMuteRemainingSec by viewModel.instantMuteRemainingSec.collectAsStateWithLifecycle()
    val commandFeedback by viewModel.lastR8CommandFeedback.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val snackbarScope = rememberCoroutineScope()
    val showInstantMuteFab = currentRoute == HudTab.COCKPIT.route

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
            floatingActionButton = {
                if (showInstantMuteFab) {
                    InstantMuteHudFab(
                        remainingSeconds = instantMuteRemainingSec,
                        onClick = { viewModel.toggleInstantMute60s() }
                    )
                }
            },
            bottomBar = {
                if (!isExpanded) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HorizontalDivider(thickness = 1.dp, color = colors.divider)
                        NavigationBar(
                            containerColor = colors.chromeSurface,
                            tonalElevation = 0.dp
                        ) {
                            HudTab.entries.forEach { tab ->
                                val selected = currentRoute == tab.route
                                NavigationBarItem(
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
                        HudTab.entries.forEach { tab ->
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
                            onClick = {
                                navController.navigate(ROUTE_COPILOT) {
                                    launchSingleTop = true
                                }
                            },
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
                        val diagnosticsSelected = currentRoute == ROUTE_DIAGNOSTICS
                        NavigationRailItem(
                            selected = diagnosticsSelected,
                            onClick = {
                                navController.navigate(ROUTE_DIAGNOSTICS) {
                                    launchSingleTop = true
                                }
                            },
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
                    VerticalDivider(
                        modifier = Modifier
                            .fillMaxHeight()
                            .zIndex(1f),
                        thickness = 1.dp,
                        color = colors.divider
                    )
                }

                val openDiagnostics = {
                    navController.navigate(ROUTE_DIAGNOSTICS) {
                        launchSingleTop = true
                    }
                }
                val openCopilot = {
                    navController.navigate(ROUTE_COPILOT) {
                        launchSingleTop = true
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clipToBounds()
                        .testTag("main_content_pane")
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
                            onOpenDiagnostics = openDiagnostics,
                            onOpenCopilot = openCopilot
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
                    composable(ROUTE_COPILOT) {
                        CopilotScreen(
                            viewModel = viewModel,
                            onNavigateBack = {
                                if (!navController.popBackStack()) {
                                    navigateToTab(navController, HudTab.COCKPIT.route)
                                }
                            }
                        )
                    }
                    composable(ROUTE_DIAGNOSTICS) {
                        DiagnosticsScreen(
                            viewModel = viewModel,
                            onNavigateBack = {
                                if (!navController.popBackStack()) {
                                    navigateToTab(navController, HudTab.SETTINGS.route)
                                }
                            }
                        )
                    }
                    }
                }
            }
        }
    }
}

internal fun navigateToTab(navController: NavHostController, route: String) {
    runCatching {
        val current = navController.currentDestination?.route
        // Always unwind nested sub-routes (Diagnostics, Co-Pilot) so selecting Settings or any tab
        // lands directly on that tab's root screen.
        if (current == ROUTE_DIAGNOSTICS) {
            navController.popBackStack(ROUTE_DIAGNOSTICS, inclusive = true)
        } else if (current == ROUTE_COPILOT) {
            navController.popBackStack(ROUTE_COPILOT, inclusive = true)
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
