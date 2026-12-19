@file:OptIn(ExperimentalMaterial3Api::class)

package com.panl.hook.pixel.plugin.tuner.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.panl.hook.pixel.plugin.tuner.R
import com.panl.hook.pixel.plugin.tuner.data.GitHubProject
import com.panl.hook.pixel.plugin.tuner.data.UpdateCheckResult
import kotlinx.coroutines.launch
import java.time.LocalTime
import java.time.format.DateTimeFormatter

@Composable
internal fun SoftwareUpdatePage(
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val language = LocalAppLanguage.current
    val currentVersion = remember(context) {
        try {
            context.packageManager
                .getPackageInfo(context.packageName, 0)
                .versionName ?: "?"
        } catch (_: Throwable) {
            "?"
        }
    }
    var result by remember { mutableStateOf<UpdateCheckResult?>(null) }
    var checking by remember { mutableStateOf(false) }
    var lastChecked by remember { mutableStateOf<LocalTime?>(null) }

    fun check() {
        if (checking) return
        checking = true
        scope.launch {
            result = GitHubProject.checkForUpdates(currentVersion)
            lastChecked = LocalTime.now()
            checking = false
        }
    }

    LaunchedEffect(Unit) {
        check()
    }

    val downloadOpenError = tr("没有可用的浏览器来打开下载页面。")

    fun openDownload(target: UpdateCheckResult.Available) {
        val url = target.downloadUrl ?: target.releaseUrl
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            scope.launch { snackbarHostState.showSnackbar(downloadOpenError) }
        } catch (_: Throwable) {
            scope.launch { snackbarHostState.showSnackbar(downloadOpenError) }
        }
    }

    val available = result as? UpdateCheckResult.Available
    val title = when {
        checking && result == null -> tr("正在检查更新")
        result == null -> tr("软件更新")
        result is UpdateCheckResult.UpToDate -> tr("软件已是最新版本")
        result is UpdateCheckResult.Available -> tr("发现新版本")
        result is UpdateCheckResult.NoRelease -> tr("尚未发布新版本")
        else -> tr("检查更新失败")
    }
    val latestVersion = when (val checked = result) {
        is UpdateCheckResult.UpToDate -> "v${checked.latestVersion}"
        is UpdateCheckResult.Available -> "v${checked.latestVersion}"
        else -> "—"
    }
    val checkedTime = lastChecked?.format(DateTimeFormatter.ofPattern("HH:mm"))
    val subtitle = when {
        checkedTime != null -> tr("上次检查更新的时间：%s", checkedTime)
        checking -> tr("正在检查更新…")
        else -> tr("尚未检查更新")
    }
    val buttonLabel = when {
        checking -> tr("正在检查…")
        available != null -> if (available.downloadUrl != null) tr("下载 APK") else tr("查看发布页")
        else -> tr("检查更新")
    }
    val rawReleaseNotes = when (val checked = result) {
        is UpdateCheckResult.UpToDate -> checked.releaseNotes
        is UpdateCheckResult.Available -> checked.releaseNotes
        else -> ""
    }
    val releaseNotes = formatReleaseNotes(rawReleaseNotes, language)
    val notesText = if (releaseNotes.isNotBlank()) {
        releaseNotes
    } else if (checking && result == null) {
        tr("正在获取更新日志…")
    } else {
        tr("暂无更新日志")
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = 16.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalIconButton(
                    onClick = onBack,
                    modifier = Modifier.size(40.dp),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = scheme.surfaceContainerHigh,
                        contentColor = scheme.onSurface,
                    ),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_arrow_back),
                        contentDescription = tr("返回"),
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp),
            ) {
                Spacer(Modifier.height(2.dp))
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_system_update),
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(44.dp),
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurface,
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    text = tr("当前版本：%s", currentVersion),
                    style = MaterialTheme.typography.bodyLarge,
                    color = scheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = tr("最新版本：%s", latestVersion),
                    style = MaterialTheme.typography.bodyLarge,
                    color = scheme.onSurface,
                )
                val failure = result as? UpdateCheckResult.Error
                if (failure != null) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = localizeDataMessage(language, failure.message),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.error,
                    )
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    text = tr("最新版本日志"),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurface,
                )
                Spacer(Modifier.height(6.dp))
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = scheme.surfaceContainerLow,
                    contentColor = scheme.onSurface,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = notesText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (releaseNotes.isNotBlank()) {
                            scheme.onSurface
                        } else {
                            scheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
                Spacer(Modifier.height(14.dp))
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 14.dp),
            ) {
                Button(
                    onClick = {
                        if (available != null) openDownload(available) else check()
                    },
                    enabled = !checking,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 24.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = scheme.primary,
                        contentColor = scheme.onPrimary,
                    ),
                ) {
                    if (checking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = scheme.onPrimary,
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    Text(
                        text = buttonLabel,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 96.dp),
        )
    }
}

private fun formatReleaseNotes(
    raw: String,
    language: EffectiveLanguage,
): String {
    val selected = selectLocalizedReleaseNotes(raw, language)
    return selected.lines().map { line ->
        val trimmed = line.trim()
        when {
            trimmed.startsWith("- ") || trimmed.startsWith("* ") -> "• " + trimmed.drop(2)
            trimmed.startsWith("### ") -> trimmed.removePrefix("### ").trim()
            trimmed.startsWith("## ") -> trimmed.removePrefix("## ").trim()
            trimmed.startsWith("# ") -> trimmed.removePrefix("# ").trim()
            else -> trimmed
        }
    }.joinToString("\n").trim()
}

private fun selectLocalizedReleaseNotes(
    raw: String,
    language: EffectiveLanguage,
): String {
    val zhMarker = "<!-- zh -->"
    val enMarker = "<!-- en -->"
    val zhIndex = raw.indexOf(zhMarker)
    val enIndex = raw.indexOf(enMarker)
    if (zhIndex < 0 || enIndex < 0) return raw
    return if (language == EffectiveLanguage.English) {
        val start = enIndex + enMarker.length
        val end = raw.indexOf(zhMarker, start).let { if (it < 0) raw.length else it }
        raw.substring(start, end).trim()
    } else {
        val start = zhIndex + zhMarker.length
        val end = raw.indexOf(enMarker, start).let { if (it < 0) raw.length else it }
        raw.substring(start, end).trim()
    }
}
