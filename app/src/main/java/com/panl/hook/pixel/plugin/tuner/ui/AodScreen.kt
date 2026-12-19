package com.panl.hook.pixel.plugin.tuner.ui

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panl.hook.pixel.plugin.tuner.R

/**
 * Mirrors Settings' AmbientDisplayAlwaysOnPreferenceScreen:
 * - doze_always_on is the main AOD switch
 * - doze_always_on_wallpaper_enabled is the lock-screen wallpaper switch
 * - the wallpaper section only exists when the framework bool
 *   config_dozeSupportsAodWallpaper is true
 * - the wallpaper switch is available only while the main switch is on
 */
@Composable
internal fun AodPage(
    enabled: Boolean,
    wallpaperEnabled: Boolean,
    loading: Boolean,
    busy: Boolean,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onToggleAod: (Boolean) -> Unit,
    onToggleWallpaper: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val supportsAodWallpaper = remember(context) { supportsAodWallpaper(context) }
    val previewRes = when {
        !enabled -> R.drawable.aod_preview_off
        wallpaperEnabled && supportsAodWallpaper -> R.drawable.aod_preview_with_wallpaper
        else -> R.drawable.aod_preview_no_wallpaper
    }
    val interactive = !loading && !busy

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            PageHeader(
                title = "熄屏显示",
                onBack = onBack,
            )
        },
    ) { innerPadding ->
        val layoutDirection = LocalLayoutDirection.current
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = innerPadding.calculateStartPadding(layoutDirection),
                    top = innerPadding.calculateTopPadding(),
                    end = innerPadding.calculateEndPadding(layoutDirection),
                ),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 4.dp,
                    bottom = 32.dp + innerPadding.calculateBottomPadding(),
                ),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                item(key = "aod_intro") {
                    Text(
                        text = tr("在屏幕处于关闭状态时显示时间、日期等信息"),
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 15.sp,
                            lineHeight = 20.sp,
                        ),
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp),
                    )
                }
                item(key = "aod_illustration") {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = painterResource(previewRes),
                            contentDescription = null,
                            modifier = Modifier
                                .fillMaxWidth(0.86f)
                                .padding(vertical = 4.dp)
                                .aspectRatio(412f / 300f),
                        )
                    }
                }
                item(key = "aod_main_switch") {
                    AodSwitchCard(
                        title = "熄屏显示",
                        description = "启用后会增加耗电量",
                        checked = enabled,
                        enabled = interactive,
                        busy = busy,
                        containerColor = if (enabled) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        contentColor = if (enabled) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        onCheckedChange = onToggleAod,
                    )
                }
                if (supportsAodWallpaper) {
                    item(key = "aod_wallpaper_title") {
                        Text(
                            text = tr("壁纸选项"),
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontSize = 15.sp,
                                lineHeight = 20.sp,
                            ),
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 10.dp, top = 8.dp),
                        )
                    }
                    item(key = "aod_wallpaper_switch") {
                        AodSwitchCard(
                            title = "显示锁屏壁纸",
                            description = "使用“熄屏显示”功能时，显示锁屏壁纸",
                            checked = wallpaperEnabled,
                            enabled = enabled && interactive,
                            busy = busy,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            onCheckedChange = onToggleWallpaper,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AodSwitchCard(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    busy: Boolean,
    containerColor: Color,
    contentColor: Color,
    onCheckedChange: (Boolean) -> Unit,
) {
    val interactive = enabled && !busy
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = interactive,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
        shape = RoundedCornerShape(40.dp),
        colors = CardDefaults.cardColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = tr(title),
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontSize = 19.sp,
                        lineHeight = 25.sp,
                    ),
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(1.dp))
                Text(
                    text = tr(description),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    ),
                    color = contentColor.copy(alpha = if (enabled) 0.78f else 0.5f),
                )
            }
            Spacer(Modifier.width(10.dp))
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                )
            } else {
                Switch(
                    checked = checked,
                    onCheckedChange = null,
                    enabled = interactive,
                    modifier = Modifier.scale(0.93f),
                )
            }
        }
    }
}

private fun supportsAodWallpaper(context: Context): Boolean {
    return runCatching {
        val id = context.resources.getIdentifier(
            "config_dozeSupportsAodWallpaper",
            "bool",
            "android",
        )
        id != 0 && context.resources.getBoolean(id)
    }.getOrDefault(false)
}
