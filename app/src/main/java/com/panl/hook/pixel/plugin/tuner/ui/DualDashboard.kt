@file:OptIn(ExperimentalMaterial3Api::class)

package com.panl.hook.pixel.plugin.tuner.ui

import android.content.Intent
import android.util.Log
import com.panl.hook.pixel.plugin.tuner.RecentsStyleActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.panl.hook.pixel.plugin.tuner.R
import com.panl.hook.pixel.plugin.tuner.data.RestartProgress
import com.panl.hook.pixel.plugin.tuner.data.SystemController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class DashboardUiState(
    val loading: Boolean = true,
    val busy: Boolean = false,
    val dualEnabled: Boolean = false,
    val splitGestureEnabled: Boolean = false,
    val horizontalSwipeEnabled: Boolean = false,
    val threeFingerScreenshotEnabled: Boolean = false,
    val threeFingerSplitEnabled: Boolean = false,
    val fourFingerBubbleEnabled: Boolean = false,
    val doubleTapSleepEnabled: Boolean = false,
    val doubleTapLockscreenSleepEnabled: Boolean = false,
    val aodEnabled: Boolean = false,
    val aodWallpaperEnabled: Boolean = false,
    val transparentShadePanel: Boolean = true,
    val recentsStackedEnabled: Boolean = false,
    val hookOnline: Boolean = false,
)

private data class DashboardRead(
    val dualEnabled: Boolean,
    val splitGestureEnabled: Boolean,
    val horizontalSwipeEnabled: Boolean,
    val threeFingerScreenshotEnabled: Boolean,
    val threeFingerSplitEnabled: Boolean,
    val fourFingerBubbleEnabled: Boolean,
    val doubleTapSleepEnabled: Boolean,
    val doubleTapLockscreenSleepEnabled: Boolean,
    val aodEnabled: Boolean,
    val aodWallpaperEnabled: Boolean,
    val transparentShadePanel: Boolean,
    val recentsStackedEnabled: Boolean,
)

private enum class AppPage {
    Home,
    About,
    Search,
    Update,
    Language,
    SystemUi,
    Aod,
    StatusBarIcons,
    Gesture,
    Fingerprint,
    Bubbles,
    Logs,
}

private fun appPageFromKey(key: String): AppPage = when (key) {
    "system_ui" -> AppPage.SystemUi
    "aod" -> AppPage.Aod
    "about" -> AppPage.About
    "search" -> AppPage.Search
    "update" -> AppPage.Update
    "language" -> AppPage.Language
    "status_bar_icons" -> AppPage.StatusBarIcons
    "gesture" -> AppPage.Gesture
    "fingerprint" -> AppPage.Fingerprint
    "bubbles" -> AppPage.Bubbles
    "logs" -> AppPage.Logs
    else -> AppPage.Home
}

private fun isRootPage(page: AppPage): Boolean =
    page == AppPage.Home || page == AppPage.About

@Composable
fun DualDashboard(refreshKey: Int = 0) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val language = LocalAppLanguage.current
    val snackbarHostState = remember { SnackbarHostState() }
    var ui by remember { mutableStateOf(DashboardUiState()) }
    var pageKey by rememberSaveable { mutableStateOf("home") }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchOriginKey by rememberSaveable { mutableStateOf("home") }
    var predictiveBack by remember { mutableStateOf(false) }
    var backProgress by remember { mutableStateOf(0f) }
    var backCancelPending by remember { mutableStateOf(false) }
    var restartProgress by remember { mutableStateOf<RestartProgress?>(null) }
    val currentPage = appPageFromKey(pageKey)
    val backTargetKey = when (currentPage) {
        AppPage.About -> "home"
        AppPage.Update -> "about"
        AppPage.Language -> "about"
        AppPage.Search -> searchOriginKey
        AppPage.Bubbles -> "home"
        AppPage.Logs -> "about"
        else -> "home"
    }
    val backTargetPage = appPageFromKey(backTargetKey)
    val transitionState = remember { SeekableTransitionState(currentPage) }
    val transition = rememberTransition(transitionState, label = "page_transition")

    fun showMessage(message: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    fun msg(template: String, vararg args: Any?): String =
        translate(language, template, *args)

    fun refresh() {
        if (ui.busy) return
        scope.launch {
            val read = withContext(Dispatchers.IO) {
                DashboardRead(
                    dualEnabled = SystemController.readDualShade(context),
                    splitGestureEnabled = SystemController.readDualShadeSplitGesture(context),
                    horizontalSwipeEnabled = SystemController.readDualShadeHorizontalSwipe(context),
                    threeFingerScreenshotEnabled =
                        SystemController.readGestureThreeFingerScreenshot(context),
                    threeFingerSplitEnabled =
                        SystemController.readGestureThreeFingerSplitScreen(context),
                    fourFingerBubbleEnabled =
                        SystemController.readGestureFourFingerBubble(context),
                    doubleTapSleepEnabled =
                        SystemController.readGestureDoubleTapSleep(context),
                    doubleTapLockscreenSleepEnabled =
                        SystemController.readGestureDoubleTapLockscreenSleep(context),
                    aodEnabled = SystemController.readAodEnabled(context),
                    aodWallpaperEnabled = SystemController.readAodWallpaperEnabled(context),
                    transparentShadePanel = SystemController.readTransparentShadePanel(context),
                    recentsStackedEnabled = SystemController.readRecentsStackedStyle(context),
                )
            }
            if (ui.loading) {
                ui = ui.copy(
                    dualEnabled = read.dualEnabled,
                    splitGestureEnabled = read.splitGestureEnabled,
                    horizontalSwipeEnabled = read.horizontalSwipeEnabled,
                    threeFingerScreenshotEnabled = read.threeFingerScreenshotEnabled,
                    threeFingerSplitEnabled = read.threeFingerSplitEnabled,
                    fourFingerBubbleEnabled = read.fourFingerBubbleEnabled,
                    doubleTapSleepEnabled = read.doubleTapSleepEnabled,
                    doubleTapLockscreenSleepEnabled =
                        read.doubleTapLockscreenSleepEnabled,
                    aodEnabled = read.aodEnabled,
                    aodWallpaperEnabled = read.aodWallpaperEnabled,
                    transparentShadePanel = read.transparentShadePanel,
                    recentsStackedEnabled = read.recentsStackedEnabled,
                )
            }
            val online = SystemController.isHookOnline(context)
            ui = ui.copy(
                loading = false,
                dualEnabled = read.dualEnabled,
                splitGestureEnabled = read.splitGestureEnabled,
                horizontalSwipeEnabled = read.horizontalSwipeEnabled,
                threeFingerScreenshotEnabled = read.threeFingerScreenshotEnabled,
                threeFingerSplitEnabled = read.threeFingerSplitEnabled,
                fourFingerBubbleEnabled = read.fourFingerBubbleEnabled,
                doubleTapSleepEnabled = read.doubleTapSleepEnabled,
                doubleTapLockscreenSleepEnabled =
                    read.doubleTapLockscreenSleepEnabled,
                aodEnabled = read.aodEnabled,
                aodWallpaperEnabled = read.aodWallpaperEnabled,
                transparentShadePanel = read.transparentShadePanel,
                recentsStackedEnabled = read.recentsStackedEnabled,
                hookOnline = online,
            )
        }
    }

    fun toggleDual(enable: Boolean) {
        if (ui.busy) return
        scope.launch {
            ui = ui.copy(busy = true)
            val result = SystemController.setDualShade(context, enable)
            if (result.isSuccess) {
                ui = ui.copy(busy = false, dualEnabled = enable)
                showMessage(msg(if (enable) "已开启双面板。" else "已关闭双面板。"))
                refresh()
            } else {
                ui = ui.copy(busy = false)
                val reason = result.exceptionOrNull()?.message ?: "未知错误"
                showMessage(msg("操作失败：%s", localizeDataMessage(language, reason)))
            }
        }
    }

    fun toggleSplitGesture(enable: Boolean) {
        if (ui.busy) return
        scope.launch {
            ui = ui.copy(busy = true)
            val result = SystemController.setDualShadeSplitGesture(context, enable)
            if (result.isSuccess) {
                ui = ui.copy(busy = false, splitGestureEnabled = enable)
                showMessage(msg(if (enable) "已开启左右分区下拉。" else "已关闭左右分区下拉。"))
                refresh()
            } else {
                ui = ui.copy(busy = false)
                val reason = result.exceptionOrNull()?.message ?: "未知错误"
                showMessage(msg("操作失败：%s", localizeDataMessage(language, reason)))
            }
        }
    }

    fun toggleHorizontalSwipe(enable: Boolean) {
        if (ui.busy) return
        scope.launch {
            ui = ui.copy(busy = true)
            val result = SystemController.setDualShadeHorizontalSwipe(context, enable)
            if (result.isSuccess) {
                ui = ui.copy(busy = false, horizontalSwipeEnabled = enable)
                showMessage(msg(if (enable) "已开启左右滑动切换面板。" else "已关闭左右滑动切换面板。"))
                refresh()
            } else {
                ui = ui.copy(busy = false)
                val reason = result.exceptionOrNull()?.message ?: "未知错误"
                showMessage(msg("操作失败：%s", localizeDataMessage(language, reason)))
            }
        }
    }

    fun toggleTransparentShadePanel(enable: Boolean) {
        if (ui.busy) return
        scope.launch {
            ui = ui.copy(busy = true)
            val result = SystemController.setTransparentShadePanel(context, enable)
            if (result.isSuccess) {
                ui = ui.copy(busy = false, transparentShadePanel = enable)
                showMessage(msg(if (enable) "已移除面板背景。" else "已恢复面板背景。"))
                refresh()
            } else {
                ui = ui.copy(busy = false)
                val reason = result.exceptionOrNull()?.message ?: "未知错误"
                showMessage(msg("操作失败：%s", localizeDataMessage(language, reason)))
            }
        }
    }

    fun toggleThreeFingerScreenshot(enable: Boolean) {
        if (ui.busy) return
        scope.launch {
            ui = ui.copy(busy = true)
            val result = SystemController.setGestureThreeFingerScreenshot(context, enable)
            if (result.isSuccess) {
                ui = ui.copy(busy = false, threeFingerScreenshotEnabled = enable)
                showMessage(msg(if (enable) "已开启三指截图。" else "已关闭三指截图。"))
                refresh()
            } else {
                ui = ui.copy(busy = false)
                val reason = result.exceptionOrNull()?.message ?: "未知错误"
                showMessage(msg("操作失败：%s", localizeDataMessage(language, reason)))
            }
        }
    }

    fun toggleThreeFingerSplitScreen(enable: Boolean) {
        if (ui.busy) return
        scope.launch {
            ui = ui.copy(busy = true)
            val result = SystemController.setGestureThreeFingerSplitScreen(context, enable)
            if (result.isSuccess) {
                ui = ui.copy(busy = false, threeFingerSplitEnabled = enable)
                showMessage(
                    msg(if (enable) "已开启三指上滑分屏。" else "已关闭三指上滑分屏。"),
                )
                refresh()
            } else {
                ui = ui.copy(busy = false)
                val reason = result.exceptionOrNull()?.message ?: "未知错误"
                showMessage(msg("操作失败：%s", localizeDataMessage(language, reason)))
            }
        }
    }

    fun toggleFourFingerBubble(enable: Boolean) {
        if (ui.busy) return
        scope.launch {
            ui = ui.copy(busy = true)
            val result = SystemController.setGestureFourFingerBubble(context, enable)
            if (result.isSuccess) {
                ui = ui.copy(busy = false, fourFingerBubbleEnabled = enable)
                showMessage(
                    msg(if (enable) "已开启四指气泡手势。" else "已关闭四指气泡手势。"),
                )
                refresh()
            } else {
                ui = ui.copy(busy = false)
                val reason = result.exceptionOrNull()?.message ?: "未知错误"
                showMessage(msg("操作失败：%s", localizeDataMessage(language, reason)))
            }
        }
    }

    fun toggleDoubleTapSleep(enable: Boolean) {
        if (ui.busy) return
        scope.launch {
            ui = ui.copy(busy = true)
            val result = SystemController.setGestureDoubleTapSleep(context, enable)
            if (result.isSuccess) {
                ui = ui.copy(busy = false, doubleTapSleepEnabled = enable)
                showMessage(
                    msg(if (enable) "已开启双击桌面空白处锁屏。" else "已关闭双击桌面空白处锁屏。"),
                )
                refresh()
            } else {
                ui = ui.copy(busy = false)
                val reason = result.exceptionOrNull()?.message ?: "未知错误"
                showMessage(msg("操作失败：%s", localizeDataMessage(language, reason)))
            }
        }
    }

    fun toggleDoubleTapLockscreenSleep(enable: Boolean) {
        if (ui.busy) return
        scope.launch {
            ui = ui.copy(busy = true)
            val result = SystemController.setGestureDoubleTapLockscreenSleep(context, enable)
            if (result.isSuccess) {
                ui = ui.copy(busy = false, doubleTapLockscreenSleepEnabled = enable)
                showMessage(
                    msg(
                        if (enable) {
                            "已开启双击锁屏区域锁屏。"
                        } else {
                            "已关闭双击锁屏区域锁屏。"
                        },
                    ),
                )
                refresh()
            } else {
                ui = ui.copy(busy = false)
                val reason = result.exceptionOrNull()?.message ?: "未知错误"
                showMessage(msg("操作失败：%s", localizeDataMessage(language, reason)))
            }
        }
    }

    fun toggleRecentsStacked(enable: Boolean) {
        if (ui.busy) return
        scope.launch {
            ui = ui.copy(busy = true)
            val result = SystemController.setRecentsStackedStyle(context, enable)
            if (result.isSuccess) {
                ui = ui.copy(busy = false, recentsStackedEnabled = enable)
                showMessage(
                    msg(
                        if (enable) "已切换为 iOS 堆叠样式。" else "已切换为系统默认平铺样式。",
                    ),
                )
                refresh()
            } else {
                ui = ui.copy(busy = false)
                val reason = result.exceptionOrNull()?.message ?: "未知错误"
                showMessage(msg("操作失败：%s", localizeDataMessage(language, reason)))
            }
        }
    }

    fun toggleAod(enable: Boolean) {
        if (ui.busy) return
        scope.launch {
            ui = ui.copy(busy = true)
            val result = SystemController.setAodEnabled(context, enable)
            if (result.isSuccess) {
                ui = ui.copy(busy = false, aodEnabled = enable)
                showMessage(msg(if (enable) "已开启熄屏显示。" else "已关闭熄屏显示。"))
                refresh()
            } else {
                ui = ui.copy(busy = false)
                val reason = result.exceptionOrNull()?.message ?: "未知错误"
                showMessage(msg("操作失败：%s", localizeDataMessage(language, reason)))
            }
        }
    }

    fun toggleAodWallpaper(enable: Boolean) {
        if (ui.busy) return
        scope.launch {
            ui = ui.copy(busy = true)
            val result = SystemController.setAodWallpaperEnabled(context, enable)
            if (result.isSuccess) {
                ui = ui.copy(busy = false, aodWallpaperEnabled = enable)
                showMessage(msg(if (enable) "已开启锁屏壁纸显示。" else "已关闭锁屏壁纸显示。"))
                refresh()
            } else {
                ui = ui.copy(busy = false)
                val reason = result.exceptionOrNull()?.message ?: "未知错误"
                showMessage(msg("操作失败：%s", localizeDataMessage(language, reason)))
            }
        }
    }

    fun restartScopedApps() {
        if (ui.busy) return
        scope.launch {
            ui = ui.copy(busy = true)
            restartProgress = RestartProgress(current = 0, total = 0, packageName = null)
            val result = SystemController.restartScopedApps(context) { progress ->
                withContext(Dispatchers.Main.immediate) {
                    restartProgress = progress
                }
            }
            if (result.isSuccess) {
                delay(600)
                restartProgress = null
                ui = ui.copy(busy = false)
                showMessage(msg("已请求重启作用域应用。"))
                delay(3_000)
                refresh()
            } else {
                restartProgress = null
                ui = ui.copy(busy = false)
                val reason = result.exceptionOrNull()?.message ?: "未知错误"
                showMessage(msg("重启失败：%s", localizeDataMessage(language, reason)))
            }
        }
    }

    LaunchedEffect(refreshKey) {
        if (refreshKey > 0) refresh()
    }

    LaunchedEffect(currentPage, predictiveBack, backCancelPending) {
        if (predictiveBack) return@LaunchedEffect
        if (backCancelPending) {
            // A canceled back gesture must animate the existing transition back
            // to progress 0 while its target is still backTargetPage. Calling
            // animateTo(currentPage) here changes the target first, which makes
            // the transition restart and visibly bounce at the end of the cancel.
            val startProgress = backProgress.coerceIn(0f, 1f)
            if (startProgress > 0f) {
                val durationMs = (220 * startProgress).toInt().coerceIn(1, 220)
                val startNanos = withFrameNanos { it }
                while (true) {
                    val nowNanos = withFrameNanos { it }
                    val elapsedMs = (nowNanos - startNanos) / 1_000_000f
                    val fraction = (elapsedMs / durationMs).coerceIn(0f, 1f)
                    val eased = FastOutSlowInEasing.transform(fraction)
                    transitionState.seekTo(
                        startProgress * (1f - eased),
                        backTargetPage,
                    )
                    if (fraction >= 1f) break
                }
            }
            transitionState.snapTo(currentPage)
            backCancelPending = false
            return@LaunchedEffect
        }
        if (transitionState.currentState != currentPage ||
            transitionState.targetState != currentPage
        ) {
            transitionState.animateTo(currentPage)
        }
    }

    PredictiveBackHandler(enabled = currentPage != AppPage.Home) { backEvents ->
        predictiveBack = true
        backCancelPending = false
        backProgress = 0f
        Log.d("PPTMotion", "predictive back started")
        try {
            backEvents.collect { event ->
                backProgress = event.progress
                Log.d("PPTMotion", "predictive back progress=${"%.2f".format(event.progress)}")
            }
            predictiveBack = false
            backCancelPending = false
            if (currentPage == AppPage.Search) searchQuery = ""
            pageKey = backTargetKey
            Log.d("PPTMotion", "predictive back committed")
        } catch (e: CancellationException) {
            predictiveBack = false
            backCancelPending = true
            Log.d("PPTMotion", "predictive back cancelled")
            throw e
        }
    }

    LaunchedEffect(predictiveBack, backProgress) {
        if (predictiveBack && currentPage != AppPage.Home) {
            transitionState.seekTo(backProgress, backTargetPage)
        }
    }

    // Android17 PixelOS/Nothing 上跨进程 ordered-broadcast ping 返回值不可靠，
    // 即使 SystemUI hooks 已安装也会返回 offline。功能调用本身会显示真实错误，
    // 这里不再用误判的 ping 结果遮挡整个功能页。
    val hookAvailable = true

    val searchResults = listOf(
        SearchResult(
            id = "search_dual_shade",
            title = "双面板",
            description = "通知与快捷设置各自独立展开。",
            keywords = "dual shade 双面板 通知 快捷设置",
            iconRes = R.drawable.ic_split_panel,
            tone = FeatureTone.Primary,
        ) { searchQuery = ""; pageKey = "system_ui" },
        SearchResult(
            id = "search_transparent_panel",
            title = "移除面板背景",
            description = "去掉面板底色，自动切换文字与不可用磁贴对比色。",
            keywords = "透明 面板背景 对比色 反色 panel background",
            iconRes = R.drawable.ic_panel_bg_off,
            tone = FeatureTone.Secondary,
        ) { searchQuery = ""; pageKey = "system_ui" },
        SearchResult(
            id = "search_control_center",
            title = "控制中心",
            description = "双面板开关与预览。",
            keywords = "control center system ui 控制中心 系统界面 快捷设置",
            iconRes = R.drawable.ic_control_center,
            tone = FeatureTone.Primary,
        ) { searchQuery = ""; pageKey = "system_ui" },
        SearchResult(
            id = "search_aod",
            title = "息屏",
            description = "熄屏显示与锁屏壁纸。",
            keywords = "aod always on display 息屏 熄屏",
            iconRes = R.drawable.ic_aod_clock,
            tone = FeatureTone.Secondary,
        ) { searchQuery = ""; pageKey = "aod" },
        SearchResult(
            id = "search_aod_enabled",
            title = "熄屏显示",
            description = "启用后会增加耗电量。",
            keywords = "aod doze 熄屏显示 开启",
            iconRes = R.drawable.ic_aod_clock,
            tone = FeatureTone.Secondary,
        ) { searchQuery = ""; pageKey = "aod" },
        SearchResult(
            id = "search_aod_wallpaper",
            title = "锁屏壁纸",
            description = "在熄屏显示中显示锁屏壁纸。",
            keywords = "壁纸 锁屏 wallpaper aod",
            iconRes = R.drawable.ic_aod_clock,
            tone = FeatureTone.Secondary,
        ) { searchQuery = ""; pageKey = "aod" },
        SearchResult(
            id = "search_status_bar_icons",
            title = "状态栏图标",
            description = "选择要显示在状态栏的图标。",
            keywords = "状态栏 图标 电池 时间 蓝牙 vpn wifi 信号 status bar",
            iconRes = R.drawable.ic_status_bar_icons,
            tone = FeatureTone.Tertiary,
        ) { searchQuery = ""; pageKey = "status_bar_icons" },
        SearchResult(
            id = "search_launcher",
            title = "系统桌面",
            description = "最近任务卡片样式",
            keywords = "系统桌面 桌面 启动器 launcher 最近任务 recent tasks 堆叠",
            iconRes = R.drawable.ic_desktop_windows,
            tone = FeatureTone.Tertiary,
        ) {
            searchQuery = ""
            context.startActivity(Intent(context, RecentsStyleActivity::class.java))
        },
        SearchResult(
            id = "search_recents_style",
            title = "最近任务管理样式",
            description = "关闭时使用系统默认平铺样式，开启时使用 iOS 堆叠样式。",
            keywords = "最近任务管理样式 最近任务 后台 卡片 平铺 堆叠 ios recents stacked",
            iconRes = R.drawable.ic_layers,
            tone = FeatureTone.Primary,
        ) {
            searchQuery = ""
            context.startActivity(Intent(context, RecentsStyleActivity::class.java))
        },
        SearchResult(
            id = "search_gesture",
            title = "手势",
            description = "三指下滑截取当前屏幕。",
            keywords = "手势 gesture 三指 截图 截屏 screenshot",
            iconRes = R.drawable.ic_swipe_down,
            tone = FeatureTone.Tertiary,
        ) { searchQuery = ""; pageKey = "gesture" },
        SearchResult(
            id = "search_four_finger_bubble",
            title = "四指气泡手势",
            description = "四指收拢将当前应用放入气泡模式，四指张开让气泡应用退出气泡模式。",
            keywords = "四指气泡手势 四指 收拢 张开 气泡 bubble pinch spread four finger",
            iconRes = R.drawable.ic_pinch,
            tone = FeatureTone.Secondary,
        ) { searchQuery = ""; pageKey = "gesture" },
        SearchResult(
            id = "search_three_finger_screenshot",
            title = "三指截图",
            description = "三指下滑截取当前屏幕。",
            keywords = "三指截图 三指 截图 截屏 screenshot three finger",
            iconRes = R.drawable.ic_screenshot,
            tone = FeatureTone.Secondary,
        ) { searchQuery = ""; pageKey = "gesture" },
        SearchResult(
            id = "search_three_finger_split_screen",
            title = "三指上滑分屏",
            description = "三指上滑让当前应用进入分屏模式。",
            keywords = "三指上滑 三指 分屏 分割屏幕 split screen three finger",
            iconRes = R.drawable.ic_splitscreen,
            tone = FeatureTone.Tertiary,
        ) { searchQuery = ""; pageKey = "gesture" },
        SearchResult(
            id = "search_restart_systemui",
            title = "重启作用域勾选的APP",
            description = "重启 LSPosed 作用域中勾选的应用。",
            keywords = "重启 systemui restart 刷新 作用域 scope",
            iconRes = R.drawable.ic_restart,
            tone = FeatureTone.Tertiary,
        ) { searchQuery = ""; pageKey = "about" },
        SearchResult(
            id = "search_about",
            title = "关于",
            description = "桌面 Logo、GitHub 地址与版本信息。",
            keywords = "about 关于 版本 应用 图标 logo",
            iconRes = R.drawable.ic_info,
            tone = FeatureTone.Primary,
        ) { searchQuery = ""; pageKey = "about" },
        SearchResult(
            id = "search_fingerprint",
            title = "指纹",
            description = "指纹识别界面选项",
            keywords = "指纹 指纹识别 白色背景 指纹图标 fingerprint",
            iconRes = R.drawable.ic_fingerprint,
            tone = FeatureTone.Secondary,
        ) { searchQuery = ""; pageKey = "fingerprint" },
        SearchResult(
            id = "search_bubbles",
            title = "气泡",
            description = "添加已安装应用，点击图标以气泡方式打开",
            keywords = "气泡 bubble bubbles 浮动 小窗 应用 bubble bar",
            iconRes = R.drawable.ic_bubble,
            tone = FeatureTone.Tertiary,
        ) { searchQuery = ""; pageKey = "bubbles" },
        SearchResult(
            id = "search_language",
            title = "语言",
            description = "选择应用显示语言",
            keywords = "语言 language english 中文 跟随系统",
            iconRes = R.drawable.ic_language,
            tone = FeatureTone.Primary,
        ) { searchQuery = ""; pageKey = "language" },
        SearchResult(
            id = "search_github",
            title = "GitHub 地址",
            description = "查看源码、发布版本与项目更新。",
            keywords = "github 地址 源代码 源码 release",
            iconRes = R.drawable.ic_code,
            tone = FeatureTone.Primary,
        ) { searchQuery = ""; pageKey = "about" },
        SearchResult(
            id = "search_update",
            title = "软件更新",
            description = "查看版本信息并检查软件更新。",
            keywords = "更新 update 软件更新 版本 检测 release",
            iconRes = R.drawable.ic_system_update,
            tone = FeatureTone.Secondary,
        ) { searchQuery = ""; pageKey = "update" },
    )

    Box(modifier = Modifier.fillMaxSize()) {
        transition.AnimatedContent(
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                when {
                    isRootPage(initialState) && isRootPage(targetState) -> {
                        fadeIn(tween(220)) togetherWith fadeOut(tween(180))
                    }
                    isRootPage(targetState) -> {
                        (
                            slideInHorizontally(
                                animationSpec = tween(320, easing = FastOutSlowInEasing),
                            ) { fullWidth -> -fullWidth / 4 } + fadeIn(tween(220))
                        ) togetherWith (
                            slideOutHorizontally(
                                animationSpec = tween(320, easing = FastOutSlowInEasing),
                            ) { fullWidth -> fullWidth } + fadeOut(tween(180))
                        )
                    }
                    else -> {
                        (
                            slideInHorizontally(
                                animationSpec = tween(320, easing = FastOutSlowInEasing),
                            ) { fullWidth -> fullWidth } + fadeIn(tween(220))
                        ) togetherWith (
                            slideOutHorizontally(
                                animationSpec = tween(320, easing = FastOutSlowInEasing),
                            ) { fullWidth -> -fullWidth / 4 } + fadeOut(tween(180))
                        )
                    }
                }
            },
        ) { page ->
            when (page) {
                AppPage.Home -> FeaturePage(
                    title = "Pixel Plugin Tuner",
                    entries = homeEntries(
                        busy = ui.busy,
                        onOpenSystemUi = { pageKey = "system_ui" },
                        onOpenLauncher = {
                            context.startActivity(Intent(context, RecentsStyleActivity::class.java))
                        },
                        onOpenAod = { pageKey = "aod" },
                        onOpenStatusBarIcons = { pageKey = "status_bar_icons" },
                        onOpenGesture = { pageKey = "gesture" },
                        onOpenFingerprint = { pageKey = "fingerprint" },
                        onOpenBubbles = { pageKey = "bubbles" },
                    ),
                    snackbarHostState = snackbarHostState,
                    showOfflineNotice = !hookAvailable,
                    extraBottomPadding = 92.dp,
                    snackbarBottomPadding = 76.dp,
                )
                AppPage.About -> AboutPage(
                    snackbarHostState = snackbarHostState,
                    busy = ui.busy,
                    restartProgress = restartProgress,
                    onRestartScopedApps = ::restartScopedApps,
                    onOpenSoftwareUpdate = { pageKey = "update" },
                    onOpenLanguage = { pageKey = "language" },
                    onOpenLogs = { pageKey = "logs" },
                )
                AppPage.Search -> SearchPage(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    results = searchResults,
                    onBack = {
                        searchQuery = ""
                        pageKey = searchOriginKey
                    },
                    snackbarHostState = snackbarHostState,
                )
                AppPage.Update -> SoftwareUpdatePage(
                    snackbarHostState = snackbarHostState,
                    onBack = { pageKey = "about" },
                )
                AppPage.Language -> LanguagePage(
                    onBack = { pageKey = "about" },
                )
                AppPage.Logs -> ModuleLogPage(
                    onBack = { pageKey = "about" },
                )
                AppPage.SystemUi -> FeaturePage(
                    title = "控制中心",
                    entries = systemUiEntries(
                        ui = ui,
                        onToggleDual = ::toggleDual,
                        onToggleSplitGesture = ::toggleSplitGesture,
                        onToggleHorizontalSwipe = ::toggleHorizontalSwipe,
                        onToggleTransparentShadePanel = ::toggleTransparentShadePanel,
                    ),
                    snackbarHostState = snackbarHostState,
                    showOfflineNotice = !hookAvailable,
                    onBack = { pageKey = "home" },
                )
                AppPage.Aod -> AodPage(
                    enabled = ui.aodEnabled,
                    wallpaperEnabled = ui.aodWallpaperEnabled,
                    loading = ui.loading,
                    busy = ui.busy,
                    snackbarHostState = snackbarHostState,
                    onBack = { pageKey = "home" },
                    onToggleAod = ::toggleAod,
                    onToggleWallpaper = ::toggleAodWallpaper,
                )
                AppPage.StatusBarIcons -> StatusBarIconPage(
                    refreshKey = refreshKey,
                    snackbarHostState = snackbarHostState,
                    onBack = { pageKey = "home" },
                )
                AppPage.Gesture -> FeaturePage(
                    title = "手势",
                    entries = gestureEntries(
                        ui = ui,
                        onToggleThreeFingerScreenshot = ::toggleThreeFingerScreenshot,
                        onToggleThreeFingerSplitScreen = ::toggleThreeFingerSplitScreen,
                        onToggleFourFingerBubble = ::toggleFourFingerBubble,
                        onToggleDoubleTapSleep = ::toggleDoubleTapSleep,
                        onToggleDoubleTapLockscreenSleep = ::toggleDoubleTapLockscreenSleep,
                    ),
                    snackbarHostState = snackbarHostState,
                    showOfflineNotice = !hookAvailable,
                    onBack = { pageKey = "home" },
                )
                AppPage.Fingerprint -> FingerprintPage(
                    snackbarHostState = snackbarHostState,
                    onBack = { pageKey = "home" },
                )
                AppPage.Bubbles -> BubblePage(
                    snackbarHostState = snackbarHostState,
                    onBack = { pageKey = "home" },
                )
            }
        }

        AnimatedVisibility(
            visible = isRootPage(currentPage),
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(
                animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing),
                initialOffsetY = { height -> height / 2 },
            ) + fadeIn(animationSpec = tween(durationMillis = 220)) +
                scaleIn(
                    animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing),
                    initialScale = 0.86f,
                ),
            exit = slideOutVertically(
                animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                targetOffsetY = { height -> height / 2 },
            ) + fadeOut(animationSpec = tween(durationMillis = 180)) +
                scaleOut(
                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                    targetScale = 0.86f,
                ),
        ) {
            FloatingDock(
                selected = if (currentPage == AppPage.About) RootTab.About else RootTab.Features,
                enabled = isRootPage(currentPage),
                onSelect = { tab ->
                    when (tab) {
                        RootTab.Features -> if (currentPage != AppPage.Home) pageKey = "home"
                        RootTab.About -> if (currentPage != AppPage.About) pageKey = "about"
                    }
                },
                onSearch = {
                    searchOriginKey = if (currentPage == AppPage.About) "about" else "home"
                    searchQuery = ""
                    pageKey = "search"
                },
            )
        }
    }
}

private fun homeEntries(
    busy: Boolean,
    onOpenSystemUi: () -> Unit,
    onOpenLauncher: () -> Unit,
    onOpenAod: () -> Unit,
    onOpenStatusBarIcons: () -> Unit,
    onOpenGesture: () -> Unit,
    onOpenFingerprint: () -> Unit,
    onOpenBubbles: () -> Unit,
): List<FeatureEntry> = listOf(
    FeatureEntry.Action(
        id = "system_ui_category",
        title = "控制中心",
        description = "双面板开关与预览",
        iconRes = R.drawable.ic_control_center,
        tone = FeatureTone.Primary,
        enabled = !busy,
        onClick = onOpenSystemUi,
    ),
    FeatureEntry.Action(
        id = "launcher_category",
        title = "系统桌面",
        description = "最近任务卡片样式",
        iconRes = R.drawable.ic_desktop_windows,
        tone = FeatureTone.Tertiary,
        enabled = !busy,
        onClick = onOpenLauncher,
    ),
    FeatureEntry.Action(
        id = "bubbles_category",
        title = "气泡",
        description = "添加已安装应用，点击图标以气泡方式打开",
        iconRes = R.drawable.ic_bubble,
        tone = FeatureTone.Secondary,
        enabled = !busy,
        onClick = onOpenBubbles,
    ),
    FeatureEntry.Action(
        id = "aod_category",
        title = "息屏",
        description = "熄屏显示与锁屏壁纸",
        iconRes = R.drawable.ic_aod_clock,
        tone = FeatureTone.Secondary,
        enabled = !busy,
        onClick = onOpenAod,
    ),
    FeatureEntry.Action(
        id = "status_bar_icons_category",
        title = "状态栏图标",
        description = "关闭状态栏上不需要的图标",
        iconRes = R.drawable.ic_status_bar_icons,
        tone = FeatureTone.Tertiary,
        enabled = !busy,
        onClick = onOpenStatusBarIcons,
    ),
    FeatureEntry.Action(
        id = "gesture_category",
        title = "手势",
        description = "三指截图、分屏与四指气泡手势",
        iconRes = R.drawable.ic_swipe_down,
        tone = FeatureTone.Secondary,
        enabled = !busy,
        onClick = onOpenGesture,
    ),
    FeatureEntry.Action(
        id = "fingerprint_category",
        title = "指纹",
        description = "指纹识别界面选项",
        iconRes = R.drawable.ic_fingerprint,
        tone = FeatureTone.Secondary,
        enabled = !busy,
        onClick = onOpenFingerprint,
    ),
)

private fun gestureEntries(
    ui: DashboardUiState,
    onToggleThreeFingerScreenshot: (Boolean) -> Unit,
    onToggleThreeFingerSplitScreen: (Boolean) -> Unit,
    onToggleFourFingerBubble: (Boolean) -> Unit,
    onToggleDoubleTapSleep: (Boolean) -> Unit,
    onToggleDoubleTapLockscreenSleep: (Boolean) -> Unit,
): List<FeatureEntry> = listOf(
    FeatureEntry.Toggle(
        id = "gesture_three_finger_screenshot",
        title = "三指截图",
        description = "三指下滑截取当前屏幕。",
        iconRes = R.drawable.ic_screenshot,
        tone = FeatureTone.Primary,
        checked = ui.threeFingerScreenshotEnabled,
        busy = ui.busy,
        enabled = !ui.loading,
        onCheckedChange = onToggleThreeFingerScreenshot,
    ),
    FeatureEntry.Toggle(
        id = "gesture_three_finger_split_screen",
        title = "三指上滑分屏",
        description = "三指上滑让当前应用进入分屏模式。",
        iconRes = R.drawable.ic_splitscreen,
        tone = FeatureTone.Secondary,
        checked = ui.threeFingerSplitEnabled,
        busy = ui.busy,
        enabled = !ui.loading,
        onCheckedChange = onToggleThreeFingerSplitScreen,
    ),
    FeatureEntry.Toggle(
        id = "gesture_four_finger_bubble",
        title = "四指气泡手势",
        description = "四指收拢将当前应用放入气泡模式，四指张开让气泡应用退出气泡模式。",
        iconRes = R.drawable.ic_pinch,
        tone = FeatureTone.Secondary,
        checked = ui.fourFingerBubbleEnabled,
        busy = ui.busy,
        enabled = !ui.loading,
        onCheckedChange = onToggleFourFingerBubble,
    ),
    FeatureEntry.Toggle(
        id = "gesture_double_tap_sleep",
        title = "双击桌面锁屏",
        description = "双击桌面空白处进去锁屏状态",
        iconRes = R.drawable.ic_desktop_windows,
        tone = FeatureTone.Secondary,
        checked = ui.doubleTapSleepEnabled,
        busy = ui.busy,
        enabled = !ui.loading,
        onCheckedChange = onToggleDoubleTapSleep,
    ),
    FeatureEntry.Toggle(
        id = "gesture_double_tap_lockscreen_sleep",
        title = "双击锁屏区域锁屏",
        description = "在锁屏界面空白区域双击后熄灭屏幕。",
        iconRes = R.drawable.ic_aod_clock,
        tone = FeatureTone.Tertiary,
        checked = ui.doubleTapLockscreenSleepEnabled,
        busy = ui.busy,
        enabled = !ui.loading,
        onCheckedChange = onToggleDoubleTapLockscreenSleep,
    ),
)

private fun systemUiEntries(
    ui: DashboardUiState,
    onToggleDual: (Boolean) -> Unit,
    onToggleSplitGesture: (Boolean) -> Unit,
    onToggleHorizontalSwipe: (Boolean) -> Unit,
    onToggleTransparentShadePanel: (Boolean) -> Unit,
): List<FeatureEntry> = listOf(
    FeatureEntry.Toggle(
        id = "dual_shade",
        title = "双面板",
        description = "通知与快捷设置各自独立展开。",
        iconRes = R.drawable.ic_split_panel,
        tone = FeatureTone.Primary,
        checked = ui.dualEnabled,
        busy = ui.busy,
        enabled = !ui.loading,
        onCheckedChange = onToggleDual,
        preview = { DualShadePreview(enabled = ui.dualEnabled) },
    ),
    FeatureEntry.Toggle(
        id = "dual_shade_split_gesture",
        title = "左右分区下拉",
        description = "状态栏左半边下滑打开通知中心，右半边下滑打开控制中心。",
        iconRes = R.drawable.ic_split_swipe,
        tone = FeatureTone.Secondary,
        checked = ui.splitGestureEnabled,
        busy = ui.busy,
        // 左右分区下拉可独立配置，不因双面板总开关为0而不可操作。
        enabled = !ui.loading,
        onCheckedChange = onToggleSplitGesture,
    ),
    FeatureEntry.Toggle(
        id = "dual_shade_horizontal_swipe",
        title = "左右滑动切换面板",
        description = "在通知中心左滑打开控制中心，在控制中心右滑打开通知中心。",
        iconRes = R.drawable.ic_swap_horizontal,
        tone = FeatureTone.Tertiary,
        checked = ui.horizontalSwipeEnabled,
        busy = ui.busy,
        enabled = !ui.loading && ui.dualEnabled,
        onCheckedChange = onToggleHorizontalSwipe,
    ),
    FeatureEntry.Toggle(
        id = "transparent_shade_panel",
        title = "移除面板背景",
        description = "去掉通知与控制中心的面板底色，保留卡片底色。",
        iconRes = R.drawable.ic_panel_bg_off,
        tone = FeatureTone.Secondary,
        checked = ui.transparentShadePanel,
        busy = ui.busy,
        enabled = !ui.loading,
        onCheckedChange = onToggleTransparentShadePanel,
    ),
)

@Composable
internal fun PageHeader(
    title: String,
    onBack: (() -> Unit)?,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                FilledTonalIconButton(
                    onClick = onBack,
                    modifier = Modifier.size(40.dp),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_arrow_back),
                        contentDescription = tr("返回"),
                    )
                }
                Spacer(Modifier.width(12.dp))
            }
            Text(
                text = tr(title),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun FeaturePage(
    title: String,
    entries: List<FeatureEntry>,
    snackbarHostState: SnackbarHostState,
    showOfflineNotice: Boolean,
    onBack: (() -> Unit)? = null,
    extraBottomPadding: Dp = 0.dp,
    snackbarBottomPadding: Dp = 0.dp,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = snackbarBottomPadding),
            )
        },
        topBar = {
            PageHeader(
                title = title,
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
                    top = 6.dp,
                    bottom = 32.dp + innerPadding.calculateBottomPadding() + extraBottomPadding,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (showOfflineNotice) {
                    item(key = "hook_warning") {
                        HookOfflineNotice()
                    }
                }
                item(key = "feature_entries") {
                    FeatureEntryList(entries)
                }
            }
        }
    }
}

@Composable
private fun HookOfflineNotice() {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = scheme.errorContainer,
        contentColor = scheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_bolt),
                contentDescription = null,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(22.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column {
                Text(
                    text = tr("控制中心 Hook 未生效"),
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = tr("请在 LSPosed 中启用本模块并重启控制中心。"),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun FeatureEntryList(entries: List<FeatureEntry>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        entries.forEach { entry ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
            ) {
                when (entry) {
                    is FeatureEntry.Toggle -> {
                        entry.preview?.invoke()
                        ToggleFeatureRow(entry)
                    }
                    is FeatureEntry.Action -> ActionFeatureRow(entry)
                }
            }
        }
    }
}

@Composable
private fun ToggleFeatureRow(entry: FeatureEntry.Toggle) {
    val interactive = entry.enabled && !entry.busy
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = entry.checked,
                enabled = interactive,
                role = Role.Switch,
                onValueChange = entry.onCheckedChange,
            )
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FeatureIcon(iconRes = entry.iconRes, tone = entry.tone)
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = tr(entry.title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            val description = tr(entry.description)
            if (description.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        SettingSwitch(
            checked = entry.checked,
            enabled = entry.enabled,
            busy = entry.busy,
        )
    }
}

@Composable
private fun ActionFeatureRow(entry: FeatureEntry.Action) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                enabled = entry.enabled,
                role = Role.Button,
                onClick = entry.onClick,
            )
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FeatureIcon(iconRes = entry.iconRes, tone = entry.tone)
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = tr(entry.title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun FeatureIcon(iconRes: Int, tone: FeatureTone) {
    val scheme = MaterialTheme.colorScheme
    // Fixed tonal tokens stay pastel in both schemes, like the circular
    // category badges in the Pixel Settings list.
    val (container, content) = when (tone) {
        FeatureTone.Primary -> scheme.primaryFixed to scheme.onPrimaryFixedVariant
        FeatureTone.Secondary -> scheme.secondaryFixed to scheme.onSecondaryFixedVariant
        FeatureTone.Tertiary -> scheme.tertiaryFixed to scheme.onTertiaryFixedVariant
    }
    Surface(
        shape = CircleShape,
        color = container,
        contentColor = content,
        modifier = Modifier.size(44.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}
