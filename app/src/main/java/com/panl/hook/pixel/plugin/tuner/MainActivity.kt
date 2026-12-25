package com.panl.hook.pixel.plugin.tuner

import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import com.panl.hook.pixel.plugin.tuner.ui.AppLanguageProvider
import com.panl.hook.pixel.plugin.tuner.ui.DualDashboard
import com.panl.hook.pixel.plugin.tuner.ui.DualQuickPanelTheme
import com.panl.hook.pixel.plugin.tuner.data.RecentsMotionSettings

class MainActivity : ComponentActivity() {
    private val resumeKey = mutableStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Draw behind both system bars, with fully transparent scrims. The
        // SystemBarStyle.auto() variant also picks the correct light/dark icon
        // appearance for status and gesture navigation bars.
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

        LauncherIconSync.sync(applicationContext)
        RecentsMotionSettings.ensureDefaults(applicationContext)

        setContent {
            AppLanguageProvider {
                DualQuickPanelTheme {
                    DualDashboard(refreshKey = resumeKey.value)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeKey.value += 1
    }

}
