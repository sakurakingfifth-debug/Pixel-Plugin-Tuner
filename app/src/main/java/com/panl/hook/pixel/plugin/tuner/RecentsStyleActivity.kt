package com.panl.hook.pixel.plugin.tuner

import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.panl.hook.pixel.plugin.tuner.data.SystemController
import com.panl.hook.pixel.plugin.tuner.ui.AppLanguageProvider
import com.panl.hook.pixel.plugin.tuner.ui.DualQuickPanelTheme
import com.panl.hook.pixel.plugin.tuner.ui.RecentsStyleScreen

/**
 * Compose host for the Material 3 Expressive recent-tasks style page.
 */
class RecentsStyleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                lightScrim = Color.TRANSPARENT,
                darkScrim = Color.TRANSPARENT,
            ),
            navigationBarStyle = SystemBarStyle.auto(
                lightScrim = Color.TRANSPARENT,
                darkScrim = Color.TRANSPARENT,
            ),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }

        val initialStacked = SystemController.readRecentsStackedStyle(this)
        val initialFeedDisabled = SystemController.readGoogleFeedDisabled(this)
        setContent {
            AppLanguageProvider {
                DualQuickPanelTheme {
                    RecentsStyleScreen(
                        initialStacked = initialStacked,
                        initialFeedDisabled = initialFeedDisabled,
                        onBack = { finish() },
                    )
                }
            }
        }
    }
}
