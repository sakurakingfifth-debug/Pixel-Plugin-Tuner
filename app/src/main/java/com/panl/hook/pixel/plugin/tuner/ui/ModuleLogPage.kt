@file:OptIn(ExperimentalMaterial3Api::class)

package com.panl.hook.pixel.plugin.tuner.ui

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.panl.hook.pixel.plugin.tuner.R
import com.panl.hook.pixel.plugin.tuner.data.ModuleLog
import kotlinx.coroutines.delay

private data class LogEntry(
    val timestamp: String,
    val level: String,
    val category: String,
    val process: String,
    val pid: String,
    val tag: String,
    val message: String,
)

private fun parseLogs(content: String): List<LogEntry> {
    val out = ArrayList<LogEntry>()
    for (raw in content.lineSequence()) {
        if (raw.isBlank()) continue
        val p = raw.split('|', limit = 7)
        if (p.size == 7) {
            out.add(LogEntry(p[0], p[1], p[2], p[3], p[4], p[5], p[6]))
            continue
        }
        // 兼容 1.31.0 早期纯文本格式：MM-dd HH:mm:ss.SSS pid=123 [tag] msg
        val m = Regex("^(.{18}) pid=(\\d+) \\[([^]]+)] (.*)$").matchEntire(raw)
        if (m != null) {
            out.add(LogEntry(m.groupValues[1], "I", "旧日志", "未知进程", m.groupValues[2], m.groupValues[3], m.groupValues[4]))
        } else {
            out.add(LogEntry("", "I", "旧日志", "", "", "日志", raw))
        }
    }
    return out
}

private fun isModuleEntry(e: LogEntry): Boolean =
    e.category == ModuleLog.CATEGORY_MODULE ||
        e.tag == "模块加载" || e.tag.endsWith("Hook") || e.tag.endsWith("Hooks") ||
        e.message.contains("hook 安装") || e.message.contains("install()")

/** 模块内置诊断日志：按 LSPosed 风格展示进程、PID、标签、时间与消息。 */
@Composable
internal fun ModuleLogPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val language = LocalAppLanguage.current
    var content by remember { mutableStateOf("") }
    var refresh by remember { mutableStateOf(0) }
    var moduleOnly by remember { mutableStateOf(true) }
    var showClearConfirm by remember { mutableStateOf(false) }
    LaunchedEffect(refresh) {
        while (true) {
            content = ModuleLog.read(context)
            delay(1000L)
        }
    }
    fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
    val entries = remember(content, moduleOnly) {
        val all = parseLogs(content)
        val filtered = if (moduleOnly) all.filter(::isModuleEntry) else all
        filtered.takeLast(500)
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            Column(modifier = Modifier.fillMaxWidth().statusBarsPadding()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = tr("返回"))
                    }
                    Text(
                        text = tr("模块日志"),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (moduleOnly) Button(onClick = { moduleOnly = true }, modifier = Modifier.weight(1f)) {
                    Text(tr("模块日志"))
                } else OutlinedButton(onClick = { moduleOnly = true }, modifier = Modifier.weight(1f)) {
                    Text(tr("模块日志"))
                }
                if (!moduleOnly) Button(onClick = { moduleOnly = false }, modifier = Modifier.weight(1f)) {
                    Text(tr("详细日志"))
                } else OutlinedButton(onClick = { moduleOnly = false }, modifier = Modifier.weight(1f)) {
                    Text(tr("详细日志"))
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val ok = saveLog(context, content)
                        toast(
                            if (ok) {
                                translate(language, "日志已保存到 下载/PixelPluginTuner")
                            } else {
                                translate(language, "保存日志失败或日志为空")
                            },
                        )
                    },
                    modifier = Modifier.weight(1f),
                ) { Text(tr("保存到本地")) }
                OutlinedButton(
                    onClick = {
                        try {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(
                                    Intent.EXTRA_SUBJECT,
                                    translate(language, "Pixel Plugin Tuner 模块日志"),
                                )
                                putExtra(
                                    Intent.EXTRA_TEXT,
                                    content.ifBlank { translate(language, "（日志为空）") },
                                )
                            }
                            context.startActivity(
                                Intent.createChooser(send, translate(language, "分享模块日志")),
                            )
                        } catch (_: Throwable) {
                            toast(translate(language, "没有可用的分享应用"))
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) { Text(tr("分享")) }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { refresh++; content = ModuleLog.read(context) },
                    modifier = Modifier.weight(1f),
                ) { Text(tr("刷新")) }
                OutlinedButton(
                    onClick = { showClearConfirm = true },
                    modifier = Modifier.weight(1f),
                ) { Text(tr("清空")) }
            }
            if (entries.isEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
                ) {
                    Text(
                        text = if (moduleOnly) {
                            tr("暂无模块加载日志。请先重启作用域应用（或重启 SystemUI/Launcher），再回到此页查看。")
                        } else {
                            tr("暂无详细日志。复现失效的功能后再回来查看，或打开对应开关后重试。")
                        },
                        modifier = Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                SelectionContainer(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp),
                    ) {
                        items(entries) { e -> LogEntryCard(e) }
                    }
                }
            }
        }
    }
    if (showClearConfirm) {
        TunerDialog(
            iconRes = R.drawable.ic_info,
            title = tr("清空模块日志？"),
            message = tr("将删除当前已记录的全部模块日志，此操作无法撤销。"),
            onDismissRequest = { showClearConfirm = false },
            actions = {
                TunerDialogActionButton(
                    label = tr("确认清空"),
                    onClick = {
                        showClearConfirm = false
                        ModuleLog.clear(context)
                        content = ""
                        toast(translate(language, "日志已清空"))
                    },
                )
                TunerDialogActionButton(
                    label = tr("取消"),
                    onClick = { showClearConfirm = false },
                )
            },
        )
    }
}

@Composable
private fun LogEntryCard(e: LogEntry) {
    val scheme = MaterialTheme.colorScheme
    val levelColor = when (e.level) {
        "E" -> scheme.error
        "W" -> Color(0xFFB26A00)
        else -> Color(0xFF1976D2)
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = scheme.surfaceContainerLowest),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = e.level,
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(levelColor).padding(horizontal = 6.dp, vertical = 2.dp),
                )
                androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                Text(
                    text = if (e.pid.isNotBlank()) {
                        "${tr(e.tag)} (${e.pid})"
                    } else {
                        tr(e.tag)
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = e.timestamp.takeLast(12),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            if (e.process.isNotBlank()) {
                Text(
                    text = tr(e.process),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Text(
                text = e.message.replace("\\n", "\n"),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Default,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

private fun saveLog(context: Context, text: String): Boolean {
    if (text.isBlank()) return false
    return try {
        val name = "PixelPluginTuner-log-" + java.text.SimpleDateFormat(
            "yyyyMMdd-HHmmss",
            java.util.Locale.US,
        ).format(java.util.Date()) + ".txt"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/PixelPluginTuner")
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: return false
        context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            ?: return false
        true
    } catch (_: Throwable) {
        false
    }
}
