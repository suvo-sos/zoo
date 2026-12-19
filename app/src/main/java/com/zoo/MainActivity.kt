package com.zoo

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zoo.island.IslandPrefs
import com.zoo.island.ZooIsland
import com.zoo.openclaw.OpenClawClient
import com.zoo.openclaw.OpenClawPrefs
import com.zoo.overlay.OverlayController
import com.zoo.ui.theme.ZooTheme

internal val ZooBg = Color(0xFFF7F7F7)
internal val ZooInk = Color(0xFF0A0A0A)

/**
 * Top padding equal to the status-bar height, kept stable even
 * while the island sits over the bar. Seeded from the system
 * `status_bar_height` dimen so it is right even on a screen first
 * composed while the bar is already hidden.
 */
@Composable
internal fun stableStatusBarTopPadding(): Dp {
    val density = LocalDensity.current
    val context = LocalContext.current
    val currentPx = WindowInsets.statusBars.getTop(density)
    val dimenPx = remember(context) {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        if (resId > 0) {
            context.resources.getDimensionPixelSize(resId)
        } else {
            (24f * density.density).toInt()
        }
    }
    var maxPx by remember { mutableIntStateOf(maxOf(currentPx, dimenPx)) }
    LaunchedEffect(currentPx) {
        if (currentPx > maxPx) maxPx = currentPx
    }
    return with(density) { maxPx.toDp() }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Light page background, so system bar icons must be dark.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )

        // When the user has enabled Zoo's accessibility service,
        // keep the topmost island active across app launches.
        if (OverlayController.isAccessibilityEnabled(this)) {
            runCatching { OverlayController.start(this) }
        }

        IslandPrefs.load(this)
        OpenClawPrefs.load(this)
        // Reconnect Zoo to its gateway automatically when this
        // device was already paired (a device token is saved).
        OpenClawClient.connectIfPaired(this)

        setContent {
            ZooTheme {
                val context = this@MainActivity
                // Stand the in-app island down when the accessibility
                // overlay is enabled: waiting for the service to
                // report running composed BOTH islands for a few
                // frames, overlapping offset copies. The flow takes
                // over only once it has reported true at least once
                // this process, so a later stop still hands back to
                // the in-app copy.
                var overlayRunning by remember {
                    mutableStateOf(
                        OverlayController.isAccessibilityEnabled(context) &&
                            OverlayController.isEnabled(context),
                    )
                }
                var overlaySawRunning by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    OverlayController.running.collect { running ->
                        if (running) {
                            overlaySawRunning = true
                            overlayRunning = true
                        } else if (overlaySawRunning) {
                            overlayRunning = false
                        }
                    }
                }
                val accessibilitySettingsLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartActivityForResult(),
                ) {
                    if (OverlayController.isAccessibilityEnabled(context)) {
                        OverlayController.start(context)
                    }
                }
                val toggleOverlay: (Boolean) -> Unit = remember(context) {
                    { enabled ->
                        if (enabled) {
                            OverlayController.requestStart(context)
                            if (OverlayController.isAccessibilityEnabled(context)) {
                                OverlayController.start(context)
                            } else {
                                accessibilitySettingsLauncher.launch(
                                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
                                )
                            }
                        } else {
                            OverlayController.stop(context)
                        }
                    }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    HomeScreen(
                        modifier = Modifier.fillMaxSize(),
                        overlayEnabled = overlayRunning,
                        onToggleOverlay = toggleOverlay,
                    )
                    // When the overlay is alive it is the one island
                    // on screen; otherwise the in-app copy takes over.
                    if (!overlayRunning) {
                        ZooIsland(modifier = Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}
