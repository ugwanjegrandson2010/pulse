package dev.pulse.android.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.pulse.android.MonitorViewModel
import dev.pulse.android.nav.Destination
import dev.pulse.android.ui.components.PulseIcon

/**
 * The app shell: a hand-rolled bottom bar over a `NavHost`.
 *
 * Five tabs fit a phone without crowding; Hardware and Alerts are deliberately *not* tabs — they
 * are reached from Overview and Settings, so the primary surface stays one thumb-reach wide.
 *
 * The navigation suite library would be the platform answer, but it is a separate artifact and
 * this build resolves its dependencies deliberately (see app/build.gradle.kts). A five-item
 * NavigationBar drawn from our own icon set is the smaller surface and behaves identically on
 * the phones the spec targets.
 */
@Composable
fun PulseApp(viewModel: MonitorViewModel) {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route

    val tabs = Destination.tabBar
    val showBar = tabs.any { it.route == currentRoute }

    val open: (Destination) -> Unit = { destination ->
        navController.navigate(destination.route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (showBar) {
                NavigationBar(containerColor = Color(0xF20A0D14)) {
                    tabs.forEach { destination ->
                        val selected = destination.route == currentRoute
                        NavigationBarItem(
                            selected = selected,
                            onClick = { open(destination) },
                            icon = {
                                PulseIcon(
                                    destination.icon,
                                    Modifier.size(22.dp),
                                    tint = if (selected) Color(0xFF56C8FC) else Color(0xFF8A96A6)
                                )
                            },
                            label = {
                                Text(
                                    text = destination.label,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Color(0xFF56C8FC),
                                selectedTextColor = Color(0xFF56C8FC),
                                unselectedIconColor = Color(0xFF8A96A6),
                                unselectedTextColor = Color(0xFF8A96A6),
                                indicatorColor = Color(0x2E56C8FC)
                            )
                        )
                    }
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            NavHost(
                navController = navController,
                startDestination = Destination.Overview.route
            ) {
                composable(Destination.Overview.route) { Overview(viewModel, open) }
                composable(Destination.Metrics.route) { MetricsScreen(viewModel, open) }
                composable(Destination.Processes.route) { ProcessesScreen(viewModel, open) }
                composable(Destination.Hardware.route) { HardwareScreen(viewModel) }
                composable(Destination.History.route) { HistoryScreen(viewModel) }
                composable(Destination.Alerts.route) { AlertsScreen(viewModel) }
                composable(Destination.Settings.route) { SettingsScreen(viewModel, open) }
            }
        }
    }
}
