@file:OptIn(ExperimentalMaterial3Api::class)

package com.panl.hook.pixel.plugin.tuner.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.panl.hook.pixel.plugin.tuner.R
import com.panl.hook.pixel.plugin.tuner.data.GitHubProject
import com.panl.hook.pixel.plugin.tuner.data.RestartProgress
import com.panl.hook.pixel.plugin.tuner.data.RootDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AboutPage(
    snackbarHostState: SnackbarHostState,
    busy: Boolean,
    restartProgress: RestartProgress?,
    onRestartScopedApps: () -> Unit,
    onOpenSoftwareUpdate: () -> Unit,
    onOpenLanguage: () -> Unit,
    onOpenLogs: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showRestartConfirm by remember { mutableStateOf(false) }
    var rootChecking by remember { mutableStateOf(false) }
    var rootGranted by remember { mutableStateOf<Boolean?>(null) }
    val currentVersion = remember(context) {
        try {
            context.packageManager
                .getPackageInfo(context.packageName, 0)
                .versionName ?: "?"
        } catch (_: Throwable) {
            "?"
        }
    }
    fun openUrl(url: String, failureMessage: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            scope.launch { snackbarHostState.showSnackbar(failureMessage) }
        } catch (_: Throwable) {
            scope.launch { snackbarHostState.showSnackbar(failureMessage) }
        }
    }
    val githubOpenError = tr("没有可用的浏览器来打开 GitHub。")
    fun runRootCheck() {
        if (rootChecking) return
        rootChecking = true
        rootGranted = null
        scope.launch {
            rootGranted = withContext(Dispatchers.IO) { RootDetector.detect() }
            rootChecking = false
        }
    }
    LaunchedEffect(Unit) {
        runRootCheck()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = 84.dp),
            )
        },
        topBar = {
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding(),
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
                    top = 10.dp,
                    bottom = 32.dp + innerPadding.calculateBottomPadding() + 86.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item(key = "about_logo") {
                    AboutHero(currentVersion = currentVersion)
                }
                item(key = "about_root") {
                    RootCheckCard(
                        rootChecking = rootChecking,
                        rootGranted = rootGranted,
                        onClick = { runRootCheck() },
                    )
                }
                item(key = "about_github") {
                    GitHubCard(
                        onClick = {
                            openUrl(GitHubProject.REPOSITORY_URL, githubOpenError)
                        },
                    )
                }
                item(key = "about_language") {
                    LanguageCard(onClick = onOpenLanguage)
                }
                item(key = "about_update") {
                    SoftwareUpdateCard(
                        onClick = onOpenSoftwareUpdate,
                    )
                }
                item(key = "about_restart_scope") {
                    RestartScopedAppsCard(
                        busy = busy,
                        onClick = { showRestartConfirm = true },
                    )
                }
                item(key = "about_module_logs") {
                    ModuleLogCard(onClick = onOpenLogs)
                }
            }
        }
    }

    if (showRestartConfirm) {
        TunerDialog(
            iconRes = R.drawable.ic_restart,
            title = tr("重启作用域应用？"),
            message = tr("将重启 LSPosed 作用域中勾选的应用。确定继续吗？"),
            onDismissRequest = { showRestartConfirm = false },
            actions = {
                TunerDialogActionButton(
                    label = tr("确认"),
                    onClick = {
                        showRestartConfirm = false
                        onRestartScopedApps()
                    },
                    enabled = !busy,
                )
                TunerDialogActionButton(
                    label = tr("取消"),
                    onClick = { showRestartConfirm = false },
                )
            },
        )
    }

    val progress = restartProgress
    if (progress != null) {
        val total = progress.total
        val current = progress.current
        val taskFinished = total > 0 && current >= total && progress.packageName == null
        val progressLabel = when {
            total <= 0 -> null
            taskFinished -> null
            progress.packageName != null -> tr(
                "正在重启 %s/%s：%s",
                current.toString(),
                total.toString(),
                progress.packageName,
            )
            else -> null
        }
        TunerDialog(
            iconRes = R.drawable.ic_restart,
            title = if (taskFinished) {
                tr("已请求重启作用域应用。")
            } else {
                tr("正在重启作用域应用…")
            },
            message = progressLabel,
            onDismissRequest = {},
            content = {
                val indicatorModifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                if (total <= 0) {
                    LinearProgressIndicator(
                        modifier = indicatorModifier,
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
                        strokeCap = StrokeCap.Round,
                    )
                } else {
                    val fraction = (current.toFloat() / total).coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = indicatorModifier,
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
                        strokeCap = StrokeCap.Round,
                    )
                }
            },
            actions = {},
        )
    }

}

@Composable
private fun AboutHero(currentVersion: String) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = colorResource(R.color.ic_launcher_background),
            shadowElevation = 3.dp,
            modifier = Modifier.size(104.dp),
        ) {
            Image(
                painter = painterResource(R.drawable.ic_launcher_foreground),
                contentDescription = tr("Pixel Plugin Tuner 桌面图标"),
                modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = "Pixel Plugin Tuner",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = tr("版本 %s", currentVersion),
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AboutBadge(iconRes: Int, tint: Color, container: Color) {
    Surface(
        shape = CircleShape,
        color = container,
        contentColor = tint,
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

@Composable
private fun RootCheckCard(
    rootChecking: Boolean,
    rootGranted: Boolean?,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val status = when {
        rootChecking -> tr("正在检测 Root…")
        rootGranted == true -> tr("已获取 Root 权限")
        rootGranted == false -> tr("未获取 Root 权限")
        else -> tr("正在检测 Root…")
    }
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = scheme.surfaceContainerLow,
            contentColor = scheme.onSurface,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AboutBadge(
                iconRes = R.drawable.ic_root,
                tint = scheme.onSecondaryFixedVariant,
                container = scheme.secondaryFixed,
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = tr("Root 检测"),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            }
            if (rootChecking) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                )
            }
        }
    }
}

@Composable
private fun GitHubCard(onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = scheme.surfaceContainerLow,
            contentColor = scheme.onSurface,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AboutBadge(
                iconRes = R.drawable.ic_code,
                tint = scheme.onPrimaryFixedVariant,
                container = scheme.primaryFixed,
            )
            Spacer(Modifier.width(14.dp))
            Text(
                text = "GitHub",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SoftwareUpdateCard(onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = scheme.surfaceContainerLow,
            contentColor = scheme.onSurface,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AboutBadge(
                iconRes = R.drawable.ic_system_update,
                tint = scheme.onSecondaryFixedVariant,
                container = scheme.secondaryFixed,
            )
            Spacer(Modifier.width(14.dp))
            Text(
                text = tr("软件更新"),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun LanguageCard(onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = scheme.surfaceContainerLow,
            contentColor = scheme.onSurface,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AboutBadge(
                iconRes = R.drawable.ic_language,
                tint = scheme.onPrimaryFixedVariant,
                container = scheme.primaryFixed,
            )
            Spacer(Modifier.width(14.dp))
            Text(
                text = tr("语言"),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun RestartScopedAppsCard(
    busy: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Card(
        onClick = onClick,
        enabled = !busy,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = scheme.surfaceContainerLow,
            contentColor = scheme.onSurface,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AboutBadge(
                    iconRes = R.drawable.ic_restart,
                    tint = scheme.onTertiaryFixedVariant,
                    container = scheme.tertiaryFixed,
                )
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tr("重启作用域勾选的APP"),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (busy) {
                    Spacer(Modifier.width(8.dp))
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun ModuleLogCard(onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = scheme.surfaceContainerLow,
            contentColor = scheme.onSurface,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AboutBadge(
                iconRes = R.drawable.ic_info,
                tint = scheme.onPrimaryFixedVariant,
                container = scheme.primaryFixed,
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = tr("日志"),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
