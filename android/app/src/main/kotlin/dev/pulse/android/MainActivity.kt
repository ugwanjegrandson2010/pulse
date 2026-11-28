package dev.pulse.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import dev.pulse.android.ui.Overview
import dev.pulse.android.ui.PulseTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * The whole Android app: one screen over the shared `MonitorPipeline`.
 *
 * Sampling follows the Activity's visibility, so nothing runs in the background and the app
 * cannot quietly drain the battery while it is off screen.
 */
class MainActivity : ComponentActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var monitor: PulseMonitor

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        monitor = PulseMonitor(applicationContext, scope)
        setContent {
            PulseTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    Overview(monitor)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        monitor.start()
    }

    override fun onStop() {
        monitor.stop()
        super.onStop()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
