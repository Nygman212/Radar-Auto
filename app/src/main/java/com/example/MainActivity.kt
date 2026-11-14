package com.example

import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Navigation
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Settings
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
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
import com.example.phone.InstantMuteHudFab
import com.example.phone.NavigateScreen
import com.example.phone.RadarHudViewModel
import com.example.phone.SettingsScreen
import com.example.service.NavigatorHolder
import com.example.state.RadarAppState
import com.example.ui.theme.CockpitDivider
import com.example.ui.theme.CockpitObsidian
import com.example.ui.theme.CockpitSlate
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.RadarHudTheme
import com.example.ui.theme.TextSecondary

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
    COPILOT(
        route = "copilot",
        labelRes = R.string.nav_copilot,
        selectedIcon = Icons.Filled.AutoAwesome,
        unselectedIcon = Icons.Outlined.AutoAwesome,
        testTag = "tab_copilot"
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

class MainActivity : FragmentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureAppCheck(this, intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )

        // Attempt Navigation SDK initialization on phone screen (shows Google ToS on first run)
        NavigatorHolder.initializeWithActivity(this)

        setContent {
            RadarHudTheme {
                val viewModel: RadarHudViewModel = viewModel()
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
}

@Composable
private fun RadarHudCompanionShell(viewModel: RadarHudViewModel) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: HudTab.COCKPIT.route

    val instantMuteRemainingSec by viewModel.instantMuteRemainingSec.collectAsStateWithLifecycle()
    val showInstantMuteFab = currentRoute == HudTab.COCKPIT.route ||
        currentRoute == HudTab.NAVIGATE.route

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(CockpitObsidian)
            .drawBehind {
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            ElectricCyan.copy(alpha = 0.08f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.5f, size.height * 0.06f),
                        radius = size.maxDimension * 0.65f
                    )
                )
            }
    ) {
        val isExpanded = maxWidth >= 600.dp

        Scaffold(
            containerColor = Color.Transparent,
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
                        HorizontalDivider(thickness = 1.dp, color = CockpitDivider)
                        NavigationBar(
                            containerColor = CockpitSlate,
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
                                            maxLines = 1
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = ElectricCyan,
                                        selectedTextColor = ElectricCyan,
                                        indicatorColor = ElectricCyanDim,
                                        unselectedIconColor = TextSecondary,
                                        unselectedTextColor = TextSecondary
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
                        containerColor = CockpitSlate,
                        header = {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = ElectricCyanDim,
                                modifier = Modifier
                                    .padding(top = 8.dp, bottom = 12.dp)
                                    .size(44.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Filled.Radar,
                                        contentDescription = "RadarHUD",
                                        tint = ElectricCyan,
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
                                label = { Text(stringResource(tab.labelRes)) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = ElectricCyan,
                                    selectedTextColor = ElectricCyan,
                                    indicatorColor = ElectricCyanDim,
                                    unselectedIconColor = TextSecondary,
                                    unselectedTextColor = TextSecondary
                                ),
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                    VerticalDivider(
                        modifier = Modifier.fillMaxHeight(),
                        thickness = 1.dp,
                        color = CockpitDivider
                    )
                }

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
                            onOpenNavigateTab = { navigateToTab(navController, HudTab.NAVIGATE.route) }
                        )
                    }
                    composable(HudTab.NAVIGATE.route) {
                        NavigateScreen(viewModel = viewModel)
                    }
                    composable(HudTab.COPILOT.route) {
                        CopilotScreen(viewModel = viewModel)
                    }
                    composable(HudTab.DEVICES.route) {
                        DevicesScreen(viewModel = viewModel)
                    }
                    composable(HudTab.SETTINGS.route) {
                        SettingsScreen(viewModel = viewModel)
                    }
                }
            }
        }
    }
}

private fun navigateToTab(navController: NavHostController, route: String) {
    navController.navigate(route) {
        popUpTo(HudTab.COCKPIT.route) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
