package com.panl.hook.pixel.plugin.tuner.hook

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage
import com.panl.hook.pixel.plugin.tuner.data.ModuleLog

class DualShadeHook : IXposedHookLoadPackage {
    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName == "android") {
            try { RecentsRotationLock.installSystemServer(lpparam.classLoader) }
            catch (t: Throwable) { de.robv.android.xposed.XposedBridge.log("[RecentsRotationLock] system install: $t") }
            return
        }
        val process = lpparam.processName ?: lpparam.packageName
        ModuleLog.hook("模块加载", "handleLoadPackage 进入 package=${lpparam.packageName} process=$process pid=${android.os.Process.myPid()} userId=${lpparam.appInfo?.uid}")
        try {
            ModuleLog.hook("模块加载", "开始安装目标进程 hooks：$process（LSPosed 已把模块注入此进程）")
            when (lpparam.packageName) {
                "com.android.systemui" -> SystemUiHooks(lpparam).install()
                "com.android.settings" -> SettingsHooks(lpparam).install()
                "com.google.android.apps.nexuslauncher" ->
                    LauncherRecentsHook().handleLoadPackage(lpparam)
            }
            ModuleLog.hook("模块加载", "目标进程 hooks 安装流程返回：$process")
        } catch (t: Throwable) {
            ModuleLog.info("模块加载", "hook 安装异常：${t.stackTraceToString().take(1500)}", ModuleLog.CATEGORY_MODULE, "E")
            XposedBridge.log("[DualQuickPanel] hook failed: ${t.stackTraceToString()}")
        }
    }
}
