package com.panl.hook.pixel.plugin.tuner.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.panl.hook.pixel.plugin.tuner.R
import com.panl.hook.pixel.plugin.tuner.data.BubbleBackGestureSettings
import com.panl.hook.pixel.plugin.tuner.data.BubbleLauncher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private data class BubbleApp(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap?,
)

private fun loadInstalledApps(context: Context): List<BubbleApp> {
    val pm = context.packageManager
    val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val resolved = try {
        @Suppress("DEPRECATION")
        pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
    } catch (_: Throwable) {
        emptyList()
    }
    val seen = HashSet<String>()
    val result = ArrayList<BubbleApp>()
    for (info in resolved) {
        val activityInfo = info.activityInfo ?: continue
        val packageName = activityInfo.packageName ?: continue
        if (!seen.add(packageName)) continue
        val label = try {
            info.loadLabel(pm).toString()
        } catch (_: Throwable) {
            packageName
        }
        val icon = try {
            drawableToImageBitmap(info.loadIcon(pm))
        } catch (_: Throwable) {
            null
        }
        result += BubbleApp(packageName, label, icon)
    }
    return result.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
}

private fun drawableToImageBitmap(drawable: Drawable, size: Int = 128): ImageBitmap {
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    drawable.setBounds(0, 0, size, size)
    drawable.draw(canvas)
    return bitmap.asImageBitmap()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BubblePage(
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val language = LocalAppLanguage.current
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var installedApps by remember { mutableStateOf<List<BubbleApp>?>(null) }
    var pickerOpen by remember { mutableStateOf(false) }
    var backHoldEnabled by remember { mutableStateOf(false) }
    var backHoldSeconds by remember {
        mutableStateOf(BubbleBackGestureSettings.DEFAULT_SECONDS.toFloat())
    }
    var backHoldSavedSeconds by remember {
        mutableStateOf(BubbleBackGestureSettings.DEFAULT_SECONDS)
    }
    var backHoldBusy by remember { mutableStateOf(false) }
    var backHoldTimeBusy by remember { mutableStateOf(false) }
    var backHoldInstantEnabled by remember { mutableStateOf(false) }
    var backHoldInstantBusy by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val stored = withContext(Dispatchers.IO) { BubbleLauncher.readPackages(context) }
        selected = stored
        BubbleLauncher.syncApps(context, stored)
        installedApps = withContext(Dispatchers.IO) { loadInstalledApps(context) }
        backHoldEnabled = withContext(Dispatchers.IO) {
            BubbleBackGestureSettings.readEnabled(context)
        }
        val storedSeconds = withContext(Dispatchers.IO) {
            BubbleBackGestureSettings.readSeconds(context)
        }
        backHoldSavedSeconds = storedSeconds
        backHoldSeconds = storedSeconds.toFloat()
        backHoldInstantEnabled = withContext(Dispatchers.IO) {
            BubbleBackGestureSettings.readInstantEnabled(context)
        }
    }

    fun showMessage(message: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    fun showError(error: Throwable) {
        showMessage(error.message ?: translate(language, "气泡打开失败"))
    }

    fun togglePackage(packageName: String, add: Boolean) {
        val next = if (add) selected + packageName else selected - packageName
        selected = next
        BubbleLauncher.savePackages(context, next)
        BubbleLauncher.syncApps(context, next)
    }

    fun changeBackHoldEnabled(enable: Boolean) {
        if (backHoldBusy || installedApps == null) return
        val previous = backHoldEnabled
        backHoldEnabled = enable
        backHoldBusy = true
        scope.launch {
            val result = BubbleBackGestureSettings.setEnabled(context, enable)
            backHoldBusy = false
            if (result.isFailure) {
                backHoldEnabled = previous
                result.exceptionOrNull()?.let(::showError)
            }
        }
    }

    fun saveBackHoldSeconds() {
        if (backHoldTimeBusy || installedApps == null || !backHoldEnabled) return
        val seconds = backHoldSeconds.roundToInt().coerceIn(
            BubbleBackGestureSettings.MIN_SECONDS,
            BubbleBackGestureSettings.MAX_SECONDS,
        )
        backHoldSeconds = seconds.toFloat()
        backHoldTimeBusy = true
        scope.launch {
            val result = BubbleBackGestureSettings.setSeconds(context, seconds)
            backHoldTimeBusy = false
            if (result.isSuccess) {
                backHoldSavedSeconds = seconds
            } else {
                backHoldSeconds = backHoldSavedSeconds.toFloat()
                result.exceptionOrNull()?.let(::showError)
            }
        }
    }

    fun changeBackHoldInstant(enable: Boolean) {
        if (backHoldInstantBusy || installedApps == null || !backHoldEnabled) return
        val previous = backHoldInstantEnabled
        backHoldInstantEnabled = enable
        backHoldInstantBusy = true
        scope.launch {
            val result = BubbleBackGestureSettings.setInstantEnabled(context, enable)
            backHoldInstantBusy = false
            if (result.isFailure) {
                backHoldInstantEnabled = previous
                result.exceptionOrNull()?.let(::showError)
            }
        }
    }

    val shownApps = installedApps.orEmpty().filter { it.packageName in selected }

    Scaffold(
        containerColor = scheme.surface,
        contentColor = scheme.onSurface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            PageHeader(
                title = "气泡",
                onBack = onBack,
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = 32.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            item(key = "bubble_section_title") {
                Text(
                    text = tr("应用气泡"),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                    ),
                    fontWeight = FontWeight.Bold,
                    color = scheme.primary,
                    modifier = Modifier.padding(start = 10.dp, top = 8.dp),
                )
            }
            item(key = "bubble_apps_card") {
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
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                    ) {
                        Text(
                            text = tr("点击应用图标，以气泡形式打开。"),
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 15.sp,
                                lineHeight = 21.sp,
                            ),
                            color = scheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(14.dp))
                        if (installedApps == null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(96.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(26.dp),
                                    strokeWidth = 2.5.dp,
                                )
                            }
                        } else {
                            if (shownApps.isEmpty()) {
                                Text(
                                    text = tr("还没有添加应用，点击加号选择应用。"),
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontSize = 14.sp,
                                        lineHeight = 20.sp,
                                    ),
                                    color = scheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 4.dp),
                                )
                                Spacer(Modifier.height(12.dp))
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                maxItemsInEachRow = 4,
                            ) {
                                shownApps.forEach { app ->
                                    BubbleAppItem(
                                        app = app,
                                        onClick = {
                                            if (!BubbleLauncher.openApp(context, app.packageName)) {
                                                showMessage(
                                                    translate(
                                                        language,
                                                        "气泡打开失败",
                                                    ),
                                                )
                                            }
                                        },
                                    )
                                }
                                BubbleAddItem(onClick = { pickerOpen = true })
                            }
                        }
                    }
                }
            }
            item(key = "bubble_manage_apps") {
                FilledTonalButton(
                    onClick = { pickerOpen = true },
                    enabled = installedApps != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_tune),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = tr("管理应用"),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            item(key = "bubble_back_hold_card") {
                BubbleBackGestureCard(
                    enabled = installedApps != null,
                    checked = backHoldEnabled,
                    seconds = backHoldSeconds.roundToInt(),
                    busy = backHoldBusy,
                    timeBusy = backHoldTimeBusy,
                    onCheckedChange = ::changeBackHoldEnabled,
                    instantEnabled = backHoldInstantEnabled,
                    instantBusy = backHoldInstantBusy,
                    onInstantChange = ::changeBackHoldInstant,
                    onSecondsChange = {
                        if (!backHoldTimeBusy && backHoldEnabled) backHoldSeconds = it
                    },
                    onSecondsChangeFinished = ::saveBackHoldSeconds,
                )
            }
        }
    }

    if (pickerOpen) {
        BubbleAppPickerDialog(
            installedApps = installedApps,
            selected = selected,
            onToggle = ::togglePackage,
            onDismiss = { pickerOpen = false },
        )
    }
}

@Composable
private fun BubbleBackGestureCard(
    enabled: Boolean,
    checked: Boolean,
    seconds: Int,
    busy: Boolean,
    timeBusy: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    instantEnabled: Boolean,
    instantBusy: Boolean,
    onInstantChange: (Boolean) -> Unit,
    onSecondsChange: (Float) -> Unit,
    onSecondsChangeFinished: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val subEnabled = enabled && checked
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
                        text = tr("侧滑返回呼出添加面板"),
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 19.sp,
                            lineHeight = 25.sp,
                        ),
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = tr("用侧面返回手势并按住设定时间后松手，打开气泡添加应用的面板。"),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                        ),
                        color = scheme.onSurfaceVariant.copy(alpha = 0.78f),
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
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tr("不用松手即可呼出"),
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 15.sp,
                            lineHeight = 20.sp,
                        ),
                        fontWeight = FontWeight.SemiBold,
                        color = if (subEnabled) {
                            scheme.onSurface
                        } else {
                            scheme.onSurface.copy(alpha = 0.38f)
                        },
                    )
                    Spacer(Modifier.height(1.dp))
                    Text(
                        text = tr("开启后，侧滑并按住到设定时间会立即打开面板。"),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                        ),
                        color = scheme.onSurfaceVariant.copy(
                            alpha = if (subEnabled) 0.78f else 0.38f,
                        ),
                    )
                }
                Spacer(Modifier.width(8.dp))
                SettingSwitch(
                    checked = instantEnabled,
                    enabled = subEnabled,
                    busy = instantBusy,
                    onCheckedChange = onInstantChange,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = tr("侧滑时间"),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                    ),
                    fontWeight = FontWeight.SemiBold,
                    color = if (subEnabled) {
                        scheme.onSurface
                    } else {
                        scheme.onSurface.copy(alpha = 0.38f)
                    },
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = tr("%s 秒", seconds.toString()),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                    ),
                    fontWeight = FontWeight.SemiBold,
                    color = if (subEnabled) {
                        scheme.primary
                    } else {
                        scheme.onSurfaceVariant.copy(alpha = 0.5f)
                    },
                )
            }
            Slider(
                value = seconds.toFloat(),
                onValueChange = onSecondsChange,
                onValueChangeFinished = onSecondsChangeFinished,
                enabled = subEnabled && !timeBusy,
                valueRange = BubbleBackGestureSettings.MIN_SECONDS.toFloat()..
                    BubbleBackGestureSettings.MAX_SECONDS.toFloat(),
                steps = BubbleBackGestureSettings.MAX_SECONDS -
                    BubbleBackGestureSettings.MIN_SECONDS - 1,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = tr("%s 秒", BubbleBackGestureSettings.MIN_SECONDS.toString()),
                    fontSize = 11.sp,
                    color = if (subEnabled) {
                        scheme.onSurfaceVariant
                    } else {
                        scheme.onSurfaceVariant.copy(alpha = 0.38f)
                    },
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = tr("%s 秒", BubbleBackGestureSettings.MAX_SECONDS.toString()),
                    fontSize = 11.sp,
                    color = if (subEnabled) {
                        scheme.onSurfaceVariant
                    } else {
                        scheme.onSurfaceVariant.copy(alpha = 0.38f)
                    },
                )
            }
        }
    }
}

@Composable
private fun BubbleAppItem(
    app: BubbleApp,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .width(74.dp)
            .clip(RoundedCornerShape(20.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(58.dp)
                .clip(CircleShape)
                .background(scheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            BubbleAppIcon(app = app, size = 52.dp, iconSize = 30.dp)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = app.label,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun BubbleAddItem(onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .width(74.dp)
            .clip(RoundedCornerShape(20.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(58.dp)
                .clip(CircleShape)
                .background(scheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_add),
                contentDescription = tr("添加应用"),
                tint = scheme.onPrimaryContainer,
                modifier = Modifier.size(26.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = tr("添加应用"),
            fontSize = 12.sp,
            lineHeight = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun BubbleAppIcon(
    app: BubbleApp,
    size: androidx.compose.ui.unit.Dp,
    iconSize: androidx.compose.ui.unit.Dp,
) {
    if (app.icon != null) {
        Image(
            bitmap = app.icon,
            contentDescription = app.label,
            modifier = Modifier
                .size(size)
                .clip(CircleShape),
        )
    } else {
        Icon(
            painter = painterResource(R.drawable.ic_bubble),
            contentDescription = app.label,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
private fun BubbleAppPickerDialog(
    installedApps: List<BubbleApp>?,
    selected: Set<String>,
    onToggle: (String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        androidx.compose.material3.Surface(
            shape = RoundedCornerShape(36.dp),
            color = scheme.surfaceContainerHigh,
            contentColor = scheme.onSurface,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 24.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_bubble),
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.size(30.dp),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = tr("选择应用"),
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontSize = 23.sp,
                        lineHeight = 29.sp,
                    ),
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    color = scheme.onSurface,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = tr("勾选要在气泡页面显示的应用"),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                    ),
                    textAlign = TextAlign.Center,
                    color = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    label = { Text(tr("搜索应用")) },
                    leadingIcon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_search),
                            contentDescription = null,
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                if (installedApps == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(160.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(26.dp),
                            strokeWidth = 2.5.dp,
                        )
                    }
                } else {
                    val filtered = installedApps.filter { app ->
                        query.isBlank() ||
                            app.label.contains(query, ignoreCase = true) ||
                            app.packageName.contains(query, ignoreCase = true)
                    }
                    if (filtered.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(120.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = tr("未找到应用"),
                                fontSize = 14.sp,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 380.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            items(filtered, key = { it.packageName }) { app ->
                                BubblePickerRow(
                                    app = app,
                                    checked = app.packageName in selected,
                                    onCheckedChange = { add ->
                                        onToggle(app.packageName, add)
                                    },
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                TunerDialogActionButton(
                    label = tr("完成"),
                    onClick = onDismiss,
                )
            }
        }
    }
}

@Composable
private fun BubblePickerRow(
    app: BubbleApp,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .toggleable(
                value = checked,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(scheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            BubbleAppIcon(app = app, size = 38.dp, iconSize = 24.dp)
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = app.label,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 16.sp,
                lineHeight = 21.sp,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Checkbox(
            checked = checked,
            onCheckedChange = null,
        )
    }
}
