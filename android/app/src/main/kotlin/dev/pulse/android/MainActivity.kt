package dev.pulse.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.pulse.android.ui.PulseApp
import dev.pulse.android.ui.PulseTheme

/**
 * The whole Android app: one Activity over the shared monitoring engine.
 *
 * The Activity deliberately owns almost nothing. Sampling lives in [PulseMonitor] (a process
 * singleton) and is leased by [MonitorViewModel] for the screen and by the foreground service for
 * background operation, so rotating the phone, backgrounding it, or returning from another app
 * changes nothing about what is measured. The Activity's only jobs are to build the window and to
 * opt into edge-to-edge, which at target SDK 36 the platform does anyway — doing it explicitly
 * here means an API 26 device lays out the same way, and `Scaffold`'s content window insets are
 * what keep content out from under the status and gesture bars.
 *
 * There is no `configChanges` in the manifest on purpose: recreation is the platform's own
 * lifecycle path, and the ViewModel is what keeps the state across it.
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            // `viewModel()` resolves an AndroidViewModel through this Activity's default factory.
            val viewModel: MonitorViewModel = viewModel()
            PulseTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    PulseApp(viewModel)
                }
            }
        }
    }
}
