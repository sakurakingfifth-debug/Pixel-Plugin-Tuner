@file:OptIn(ExperimentalMaterial3Api::class)

package com.panl.hook.pixel.plugin.tuner.ui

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panl.hook.pixel.plugin.tuner.data.BatteryDisplayMode
import com.panl.hook.pixel.plugin.tuner.data.ClockDisplayMode
import com.panl.hook.pixel.plugin.tuner.data.StatusBarIconSettings
import com.panl.hook.pixel.plugin.tuner.data.StatusBarIconState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class StatusBarIconToggle(
    val token: String,
    val title: String,
)

private val statusBarIconToggles = listOf(
    StatusBarIconToggle("rotate", "自动旋转屏幕"),
    StatusBarIconToggle("headset", "耳机"),
    StatusBarIconToggle("managed_profile", "工作资料"),
    StatusBarIconToggle("cast", "投放"),
    StatusBarIconToggle("hotspot", "热点"),
    StatusBarIconToggle("vpn", "VPN"),
    StatusBarIconToggle("bluetooth", "蓝牙"),
    StatusBarIconToggle("cameratoggle", "相机权限"),
    StatusBarIconToggle("zen", "勿扰"),
    StatusBarIconToggle("volume", "音量"),
    StatusBarIconToggle("wifi", "WLAN"),
    StatusBarIconToggle("ethernet", "以太网"),
    StatusBarIconToggle("mobile", "移动数据"),
    StatusBarIconToggle("airplane", "飞行模式"),
)

private const val BATTERY_BUSY_KEY = "battery_mode"
private const val CLOCK_BUSY_KEY = "clock_mode"
private const val LOW_PRIORITY_BUSY_KEY = "low_priority"

@Composable
internal fun StatusBarIconPage(
    refreshKey: Int,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val language = LocalAppLanguage.current
    var state by remember { mutableStateOf<StatusBarIconState?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var busyKey by remember { mutableStateOf<String?>(null) }
    var batteryDialogOpen by remember { mutableStateOf(false) }
    var clockDialogOpen by remember { mutableStateOf(false) }

    fun showError(error: Throwable) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            val message = error.message
            snackbarHostState.showSnackbar(
                if (message == null) {
                    translate(language, "操作失败")
                } else {
                    localizeDataMessage(language, message)
                },
            )
        }
    }

    suspend fun refreshState() {
        val loaded = withContext(Dispatchers.IO) {
            runCatching { StatusBarIconSettings.read(context) }
        }
        loaded.onSuccess {
            state = it
            loadError = null
        }.onFailure {
            loadError = it.message ?: ""
        }
    }

    fun reload() {
        scope.launch { refreshState() }
    }

    LaunchedEffect(refreshKey) {
        refreshState()
    }

    fun toggleIcon(token: String, visible: Boolean) {
        if (busyKey != null) return
        busyKey = token
        scope.launch {
            val result = StatusBarIconSettings.setIconVisible(context, token, visible)
            if (result.isSuccess) refreshState() else showError(result.exceptionOrNull() ?: Exception("操作失败"))
            busyKey = null
        }
    }

    fun changeBatteryMode(mode: BatteryDisplayMode) {
        if (busyKey != null) return
        busyKey = BATTERY_BUSY_KEY
        scope.launch {
            val result = StatusBarIconSettings.setBatteryMode(context, mode)
            if (result.isSuccess) refreshState() else showError(result.exceptionOrNull() ?: Exception("操作失败"))
            busyKey = null
        }
    }

    fun changeClockMode(mode: ClockDisplayMode) {
        if (busyKey != null) return
        busyKey = CLOCK_BUSY_KEY
        scope.launch {
            val result = StatusBarIconSettings.setClockMode(context, mode)
            if (result.isSuccess) refreshState() else showError(result.exceptionOrNull() ?: Exception("操作失败"))
            busyKey = null
        }
    }

    fun changeLowPriority(show: Boolean) {
        if (busyKey != null) return
        busyKey = LOW_PRIORITY_BUSY_KEY
        scope.launch {
            val result = StatusBarIconSettings.setShowLowPriority(context, show)
            if (result.isSuccess) refreshState() else showError(result.exceptionOrNull() ?: Exception("操作失败"))
            busyKey = null
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            PageHeader(
                title = "状态栏图标",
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
            when {
                loadError != null -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = if (loadError.isNullOrBlank()) {
                            tr("无法读取状态栏设置")
                        } else {
                            tr("无法读取状态栏设置：%s", localizeDataMessage(language, loadError.orEmpty()))
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                    )
                    TextButton(onClick = { reload() }) {
                        Text(tr("重试"))
                    }
                }
                state == null -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
                else -> {
                    val current = state
                    if (current == null) {
                        return@Box
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            top = 4.dp,
                            bottom = 32.dp + innerPadding.calculateBottomPadding(),
                        ),
                    ) {
                        items(statusBarIconToggles, key = { it.token }) { item ->
                            val checked = item.token !in current.hiddenTokens
                            StatusBarSwitchRow(
                                title = item.title,
                                checked = checked,
                                busy = busyKey == item.token,
                                onCheckedChange = { visible -> toggleIcon(item.token, visible) },
                            )
                        }
                        item(key = "battery_mode") {
                            StatusBarChoiceRow(
                                title = "电池",
                                subtitle = batteryModeLabel(current.batteryMode),
                                busy = busyKey == BATTERY_BUSY_KEY,
                                onClick = { if (busyKey == null) batteryDialogOpen = true },
                            )
                        }
                        item(key = "alarm_clock") {
                            StatusBarSwitchRow(
                                title = "闹钟",
                                checked = "alarm_clock" !in current.hiddenTokens,
                                busy = busyKey == "alarm_clock",
                                onCheckedChange = { visible -> toggleIcon("alarm_clock", visible) },
                            )
                        }
                        item(key = "clock_mode") {
                            StatusBarChoiceRow(
                                title = "时间",
                                subtitle = clockModeLabel(current.clockMode),
                                busy = busyKey == CLOCK_BUSY_KEY,
                                onClick = { if (busyKey == null) clockDialogOpen = true },
                            )
                        }
                        item(key = "low_priority") {
                            StatusBarSwitchRow(
                                title = "显示低优先级的通知图标",
                                checked = current.showLowPriority,
                                busy = busyKey == LOW_PRIORITY_BUSY_KEY,
                                onCheckedChange = ::changeLowPriority,
                            )
                        }
                    }
                }
            }
        }
    }

    if (batteryDialogOpen) {
        val current = state
        if (current != null) {
            StatusBarChoiceDialog(
                title = "电池",
                options = listOf(
                    BatteryDisplayMode.AlwaysPercent to "一律显示百分比",
                    BatteryDisplayMode.Charging to "充电时显示百分比（默认）",
                    BatteryDisplayMode.Hidden to "不显示此图标",
                ),
                selected = current.batteryMode,
                onDismiss = { batteryDialogOpen = false },
                onSelect = {
                    batteryDialogOpen = false
                    changeBatteryMode(it)
                },
            )
        }
    }

    if (clockDialogOpen) {
        val current = state
        if (current != null) {
            StatusBarChoiceDialog(
                title = "时间",
                options = listOf(
                    ClockDisplayMode.Seconds to "显示小时、分钟和秒",
                    ClockDisplayMode.HoursMinutes to "显示小时和分钟（默认）",
                    ClockDisplayMode.Hidden to "不显示此图标",
                ),
                selected = current.clockMode,
                onDismiss = { clockDialogOpen = false },
                onSelect = {
                    clockDialogOpen = false
                    changeClockMode(it)
                },
            )
        }
    }
}

@Composable
private fun StatusBarSwitchRow(
    title: String,
    checked: Boolean,
    busy: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = !busy,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = 24.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = tr(title),
            style = MaterialTheme.typography.titleLarge.copy(
                fontSize = 18.sp,
                lineHeight = 24.sp,
            ),
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        // Keep the Switch mounted while the write is in flight. Replacing it
        // with a spinner and back made the row jump; the toggleable container
        // already blocks repeat taps during the short write.
        Switch(
            checked = checked,
            onCheckedChange = null,
            modifier = Modifier.scale(0.93f),
        )
    }
}

@Composable
private fun StatusBarChoiceRow(
    title: String,
    subtitle: String,
    busy: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                enabled = !busy,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 24.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = tr(title),
                style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = 18.sp,
                    lineHeight = 24.sp,
                ),
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = tr(subtitle),
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.dp,
            )
        }
    }
}

@Composable
private fun <T> StatusBarChoiceDialog(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onDismiss: () -> Unit,
    onSelect: (T) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(title)) },
        text = {
            Column {
                options.forEach { (value, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = value == selected,
                                role = Role.RadioButton,
                                onClick = { onSelect(value) },
                            )
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = value == selected,
                            onClick = null,
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = tr(label),
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 15.sp,
                                lineHeight = 20.sp,
                            ),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(tr("取消"))
            }
        },
    )
}

private fun batteryModeLabel(mode: BatteryDisplayMode): String = when (mode) {
    BatteryDisplayMode.AlwaysPercent -> "一律显示百分比"
    BatteryDisplayMode.Charging -> "充电时显示百分比（默认）"
    BatteryDisplayMode.Hidden -> "不显示此图标"
}

private fun clockModeLabel(mode: ClockDisplayMode): String = when (mode) {
    ClockDisplayMode.Seconds -> "显示小时、分钟和秒"
    ClockDisplayMode.HoursMinutes -> "显示小时和分钟（默认）"
    ClockDisplayMode.Hidden -> "不显示此图标"
}
