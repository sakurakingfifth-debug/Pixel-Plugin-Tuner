package com.panl.hook.pixel.plugin.tuner.data

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 模块内置诊断日志（参考 LSPosed 日志的进程/级别/标签概念）。
 *
 * 各作用域进程不依赖 LSPosed 写日志：主 App 直接写 files/module_logs.txt；
 * SystemUI / Launcher / Settings 等通过显式广播把结构化条目交给主 App 的
 * ModuleLogReceiver 落盘。只记录模块生命周期、hook 命中数、开关读取和异常，
 * 不记录通知内容、账号、剪贴板或详细触摸轨迹。
 */
object ModuleLog {
    const val ACTION_APPEND = "com.panl.hook.pixel.plugin.tuner.action.MODULE_LOG_APPEND"
    const val EXTRA_TAG = "tag"
    const val EXTRA_MESSAGE = "message"
    const val EXTRA_CATEGORY = "category"
    const val EXTRA_LEVEL = "level"
    const val EXTRA_PROCESS = "process"
    const val EXTRA_PID = "pid"
    const val PACKAGE = "com.panl.hook.pixel.plugin.tuner"
    const val CATEGORY_MODULE = "模块"
    const val CATEGORY_DETAIL = "详细"
    private const val FILE_NAME = "module_logs.txt"
    private const val MAX_BYTES = 480 * 1024

    fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    private fun processName(app: Application): String {
        return try {
            val at = Class.forName("android.app.ActivityThread")
            (at.getMethod("currentProcessName").invoke(null) as? String)
                ?: app.packageName
        } catch (_: Throwable) {
            app.packageName
        }
    }

    @Synchronized
    fun appendDirect(
        context: Context,
        tag: String,
        message: String,
        category: String = CATEGORY_DETAIL,
        level: String = "I",
        processOverride: String? = null,
        pidOverride: Int? = null,
    ) {
        try {
            val app = context.applicationContext as? Application
            val f = file(context.applicationContext)
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            val pid = pidOverride ?: android.os.Process.myPid()
            val proc = processOverride ?: if (app != null) processName(app) else context.packageName
            val safeTag = tag.replace('|', '/').replace('\n', ' ')
            val safeMsg = message.replace('\n', ' ').replace('|', '/')
            val line = "$stamp|$level|$category|$proc|$pid|$safeTag|$safeMsg\n"
            try { android.util.Log.i("DualQuickPanel", line.trim()) } catch (_: Throwable) {}
            if (f.exists() && f.length() > MAX_BYTES) {
                val old = f.readText()
                val cut = old.length - MAX_BYTES * 3 / 4
                val start = old.indexOf("\n", cut.coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
                f.writeText(old.substring(start))
            }
            f.appendText(line)
        } catch (_: Throwable) {
            // 日志失败绝不能影响模块功能。
        }
    }

    fun info(
        tag: String,
        message: String,
        category: String = CATEGORY_DETAIL,
        level: String = "I",
    ) {
        try {
            val app = Class.forName("android.app.ActivityThread")
                .getMethod("currentApplication")
                .invoke(null) as? Application ?: return
            if (app.packageName == PACKAGE) {
                appendDirect(app, tag, message, category, level)
            } else {
                try { android.util.Log.i("DualQuickPanel", "[$tag] $message") } catch (_: Throwable) {}
                val senderProcess = processName(app)
                val intent = Intent(ACTION_APPEND)
                    .setPackage(PACKAGE)
                    .putExtra(EXTRA_TAG, tag)
                    .putExtra(EXTRA_MESSAGE, message)
                    .putExtra(EXTRA_CATEGORY, category)
                    .putExtra(EXTRA_LEVEL, level)
                    .putExtra(EXTRA_PROCESS, senderProcess)
                    .putExtra(EXTRA_PID, android.os.Process.myPid())
                app.sendBroadcast(intent)
            }
        } catch (_: Throwable) {
        }
    }

    /** 模块是否成功加载到目标进程、各 hook 安装结果。 */
    fun hook(tag: String, message: String) {
        info(tag, message, CATEGORY_MODULE)
    }

    fun read(context: Context): String {
        return try {
            val f = file(context.applicationContext)
            if (f.exists()) f.readText() else ""
        } catch (_: Throwable) {
            ""
        }
    }

    fun clear(context: Context) {
        try {
            file(context.applicationContext).writeText("")
        } catch (_: Throwable) {
        }
    }
}

class ModuleLogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ModuleLog.ACTION_APPEND) return
        val tag = intent.getStringExtra(ModuleLog.EXTRA_TAG) ?: "Module"
        val message = intent.getStringExtra(ModuleLog.EXTRA_MESSAGE) ?: return
        val category = intent.getStringExtra(ModuleLog.EXTRA_CATEGORY) ?: ModuleLog.CATEGORY_DETAIL
        val level = intent.getStringExtra(ModuleLog.EXTRA_LEVEL) ?: "I"
        val process = intent.getStringExtra(ModuleLog.EXTRA_PROCESS)
        val pid = intent.getIntExtra(ModuleLog.EXTRA_PID, 0).takeIf { it > 0 }
        ModuleLog.appendDirect(context, tag, message, category, level, process, pid)
    }
}
