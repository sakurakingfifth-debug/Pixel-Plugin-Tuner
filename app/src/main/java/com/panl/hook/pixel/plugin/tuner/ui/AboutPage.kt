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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.panl.hook.pixel.plugin.tuner.R
import com.panl.hook.pixel.plugin.tuner.data.GitHubProject
import com.panl.hook.pixel.plugin.tuner.data.UpdateCheckResult
import kotlinx.coroutines.launch

@Composable
internal fun AboutPage(
    snackbarHostState: SnackbarHostState,
    busy: Boolean,
    onRestartScopedApps: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentVersion = remember(context) {
        try {
            context.packageManager
                .getPackageInfo(context.packageName, 0)
                .versionName ?: "?"
        } catch (_: Throwable) {
            "?"
        }
    }
    var updateResult by remember { mutableStateOf<UpdateCheckResult?>(null) }
    var checkingUpdate by remember { mutableStateOf(false) }

    fun openUrl(url: String, failureMessage: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            scope.launch { snackbarHostState.showSnackbar(failureMessage) }
        } catch (_: Throwable) {
            scope.launch { snackbarHostState.showSnackbar(failureMessage) }
        }
    }

    fun checkUpdate() {
        if (checkingUpdate) return
        checkingUpdate = true
        scope.launch {
            updateResult = GitHubProject.checkForUpdates(currentVersion)
            checkingUpdate = false
        }
    }

    LaunchedEffect(Unit) {
        checkUpdate()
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
                item(key = "about_github") {
                    GitHubCard(
                        onClick = {
                            openUrl(GitHubProject.REPOSITORY_URL, "没有可用的浏览器来打开 GitHub。")
                        },
                    )
                }
                item(key = "about_update") {
                    UpdateCard(
                        result = updateResult,
                        checking = checkingUpdate,
                        onCheck = ::checkUpdate,
                        onDownload = { result ->
                            if (result is UpdateCheckResult.Available) {
                                val url = result.downloadUrl ?: result.releaseUrl
                                openUrl(url, "没有可用的浏览器来打开下载页面。")
                            }
                        },
                    )
                }
                item(key = "about_restart_scope") {
                    RestartScopedAppsCard(
                        busy = busy,
                        onClick = onRestartScopedApps,
                    )
                }
            }
        }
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
                contentDescription = "Pixel Plugin Tuner 桌面图标",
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
            text = "版本 $currentVersion",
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
                modifier = Modifier.size(22.dp),
            )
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
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "GitHub",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = GitHubProject.REPOSITORY_URL,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "查看源码、发布版本与项目更新",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(8.dp))
            Icon(
                painter = painterResource(R.drawable.ic_open_in_new),
                contentDescription = "打开 GitHub",
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
private fun UpdateCard(
    result: UpdateCheckResult?,
    checking: Boolean,
    onCheck: () -> Unit,
    onDownload: (UpdateCheckResult) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = scheme.surfaceContainerLow,
            contentColor = scheme.onSurface,
        ),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AboutBadge(
                    iconRes = R.drawable.ic_refresh,
                    tint = scheme.onSecondaryFixedVariant,
                    container = scheme.secondaryFixed,
                )
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "更新检测",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = updateStatusText(result, checking),
                        style = MaterialTheme.typography.bodyMedium,
                        color = when (result) {
                            is UpdateCheckResult.Available -> scheme.primary
                            is UpdateCheckResult.Error -> scheme.error
                            else -> scheme.onSurfaceVariant
                        },
                    )
                }
                Spacer(Modifier.width(8.dp))
                if (checking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    IconButton(onClick = onCheck) {
                        Icon(
                            painter = painterResource(R.drawable.ic_refresh),
                            contentDescription = "检查更新",
                        )
                    }
                }
            }
            val available = result as? UpdateCheckResult.Available
            if (available != null) {
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "当前 ${available.currentVersion} → 最新 ${available.latestVersion}",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { onDownload(available) }) {
                        Text(if (available.downloadUrl != null) "下载 APK" else "查看发布页")
                    }
                }
            }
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
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AboutBadge(
                iconRes = R.drawable.ic_refresh,
                tint = scheme.onTertiaryFixedVariant,
                container = scheme.tertiaryFixed,
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "重启作用域勾选的APP",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "重启 LSPosed 作用域中勾选的应用。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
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

private fun updateStatusText(result: UpdateCheckResult?, checking: Boolean): String {
    if (checking) return "正在检查 GitHub Releases…"
    return when (result) {
        null -> "点击右侧按钮检查更新"
        is UpdateCheckResult.UpToDate -> "已是最新版本（v${result.latestVersion}）"
        is UpdateCheckResult.Available -> "发现新版本 v${result.latestVersion}"
        is UpdateCheckResult.NoRelease -> "GitHub 上尚未发布 Release"
        is UpdateCheckResult.Error -> result.message
    }
}
