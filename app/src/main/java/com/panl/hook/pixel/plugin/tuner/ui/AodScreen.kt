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
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.panl.hook.pixel.plugin.tuner.data.AodBrightnessSettings
import com.panl.hook.pixel.plugin.tuner.data.AodWallpaperBlurSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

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
    val language = LocalAppLanguage.current
    val scope = rememberCoroutineScope()
    val supportsAodWallpaper = remember(context) { supportsAodWallpaper(context) }
    var brightnessEnabled by remember { mutableStateOf(false) }
    var brightnessLevel by remember {
        mutableFloatStateOf(AodBrightnessSettings.DEFAULT_LEVEL / 100f)
    }
    var brightnessLoaded by remember { mutableStateOf(false) }
    var brightnessBusy by remember { mutableStateOf(false) }
    var wallpaperBlurEnabled by remember { mutableStateOf(true) }
    var wallpaperBlurBusy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) { AodBrightnessSettings.read(context) }
        val blurEnabled = withContext(Dispatchers.IO) {
            AodWallpaperBlurSettings.read(context)
        }
        brightnessEnabled = loaded.enabled
        brightnessLevel = loaded.level / 100f
        wallpaperBlurEnabled = blurEnabled
        brightnessLoaded = true
    }
    fun showAodError(error: Throwable) {
        val reason = error.message ?: translate(language, "未知错误")
        val message = translate(
            language,
            "操作失败：%s",
            localizeDataMessage(language, reason),
        )
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }
    fun changeBrightnessEnabled(enable: Boolean) {
        if (brightnessBusy || !brightnessLoaded) return
        val previous = brightnessEnabled
        brightnessEnabled = enable
        brightnessBusy = true
        scope.launch {
            val result = AodBrightnessSettings.setEnabled(context, enable)
            brightnessBusy = false
            if (result.isFailure) {
                brightnessEnabled = previous
                result.exceptionOrNull()?.let(::showAodError)
            }
        }
    }
    fun saveBrightnessLevel(level: Float) {
        if (brightnessBusy) return
        val value = (level * 100f).roundToInt().coerceIn(0, 100)
        brightnessBusy = true
        scope.launch {
            val result = AodBrightnessSettings.setLevel(context, value)
            brightnessBusy = false
            result.exceptionOrNull()?.let(::showAodError)
        }
    }
    fun changeWallpaperBlur(enable: Boolean) {
        if (wallpaperBlurBusy || !brightnessLoaded) return
        val previous = wallpaperBlurEnabled
        wallpaperBlurEnabled = enable
        wallpaperBlurBusy = true
        scope.launch {
            val result = AodWallpaperBlurSettings.setEnabled(context, enable)
            wallpaperBlurBusy = false
            if (result.isFailure) {
                wallpaperBlurEnabled = previous
                result.exceptionOrNull()?.let(::showAodError)
            }
        }
    }
    val previewRes = when {
        !enabled -> R.drawable.aod_preview_off
        wallpaperEnabled && supportsAodWallpaper -> R.drawable.aod_preview_with_wallpaper
        else -> R.drawable.aod_preview_no_wallpaper
    }
    val interactive = !loading && !busy
    val brightnessControlsEnabled = interactive && brightnessLoaded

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
                    item(key = "aod_wallpaper_blur_switch") {
                        AodSwitchCard(
                            title = "锁屏壁纸模糊",
                            description = "关闭后，熄屏显示中的锁屏壁纸将不再模糊",
                            checked = wallpaperBlurEnabled,
                            enabled = enabled && wallpaperEnabled && interactive &&
                                brightnessLoaded,
                            busy = wallpaperBlurBusy,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            onCheckedChange = ::changeWallpaperBlur,
                        )
                    }
                }
                item(key = "aod_brightness_title") {
                    Text(
                        text = tr("息屏亮度"),
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 15.sp,
                            lineHeight = 20.sp,
                        ),
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 10.dp, top = 8.dp),
                    )
                }
                item(key = "aod_brightness_card") {
                    AodBrightnessCard(
                        title = "提高息屏亮度",
                        description = "开启后会提高常驻息屏显示的最低亮度",
                        checked = brightnessEnabled,
                        level = brightnessLevel,
                        enabled = brightnessControlsEnabled,
                        busy = brightnessBusy,
                        onCheckedChange = ::changeBrightnessEnabled,
                        onLevelChange = { brightnessLevel = it },
                        onLevelChangeFinished = { saveBrightnessLevel(brightnessLevel) },
                    )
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
            .clip(RoundedCornerShape(40.dp))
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
            SettingSwitch(
                checked = checked,
                enabled = enabled,
                busy = busy,
            )
        }
    }
}

@Composable
private fun AodBrightnessCard(
    title: String,
    description: String,
    checked: Boolean,
    level: Float,
    enabled: Boolean,
    busy: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onLevelChange: (Float) -> Unit,
    onLevelChangeFinished: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val interactive = enabled && !busy
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(40.dp),
        colors = CardDefaults.cardColors(
            containerColor = scheme.surfaceContainerLow,
            contentColor = scheme.onSurface,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 15.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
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
                        color = scheme.onSurfaceVariant.copy(
                            alpha = if (enabled) 0.78f else 0.5f,
                        ),
                    )
                }
                Spacer(Modifier.width(10.dp))
                SettingSwitch(
                    checked = checked,
                    enabled = enabled,
                    busy = busy,
                    onCheckedChange = onCheckedChange,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = tr("亮度"),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                    ),
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "${(level * 100f).roundToInt()}%",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                    ),
                    fontWeight = FontWeight.SemiBold,
                    color = if (interactive) scheme.primary else scheme.onSurfaceVariant,
                )
            }
            Slider(
                value = level,
                onValueChange = onLevelChange,
                onValueChangeFinished = onLevelChangeFinished,
                enabled = interactive,
                valueRange = 0f..1f,
                steps = 19,
                modifier = Modifier.fillMaxWidth(),
            )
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
