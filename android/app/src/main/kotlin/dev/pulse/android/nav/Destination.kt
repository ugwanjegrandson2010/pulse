package dev.pulse.android.nav

import dev.pulse.android.ui.components.IconKind

/**
 * The seven screens, mirroring the desktop app's screen set (app-desktop `AppState.Screen`)
 * without pretending a phone has the same surface as a 1440 px desktop.
 *
 * Routes are type-safe objects rather than strings, so a rename is a compile error instead of a
 * runtime "no route" crash.
 */
sealed class Destination(
    val route: String,
    val label: String,
    val icon: IconKind
) {
    data object Overview : Destination("overview", "Overview", IconKind.Pulse)
    data object Metrics : Destination("metrics", "Metrics", IconKind.Bars)
    data object Processes : Destination("processes", "Apps", IconKind.Layers)
    data object Hardware : Destination("hardware", "Hardware", IconKind.Chip)
    data object History : Destination("history", "History", IconKind.History)
    data object Alerts : Destination("alerts", "Alerts", IconKind.Alert)
    data object Settings : Destination("settings", "Settings", IconKind.Tune)

    companion object {
        /** Bottom-navigation order: five tabs fit a phone without crowding. */
        val tabBar: List<Destination> = listOf(Overview, Metrics, Processes, History, Settings)
        val all: List<Destination> = listOf(Overview, Metrics, Processes, Hardware, History, Alerts, Settings)

        fun fromRoute(route: String?): Destination = all.firstOrNull { it.route == route } ?: Overview
    }
}
