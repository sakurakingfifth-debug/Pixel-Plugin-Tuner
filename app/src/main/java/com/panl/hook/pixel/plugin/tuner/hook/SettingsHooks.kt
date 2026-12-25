package com.panl.hook.pixel.plugin.tuner.hook

import android.content.Context
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

/**
 * In the test build, ShadePanelsPreferenceController's Companion method is
 * hard-coded to return 2 (unavailable) and logs "Dual Shade is disabled".
 * Returning 0 (AVAILABLE) lets the existing Settings page appear again.
 */
internal class SettingsHooks(private val lpparam: XC_LoadPackage.LoadPackageParam) {
    fun install() {
        com.panl.hook.pixel.plugin.tuner.data.ModuleLog.hook(
            "SettingsHooks",
            "install() 开始：Settings 进程已注入，pid=${android.os.Process.myPid()}",
        )
        val companion = XposedHelpers.findClass(
            "com.android.settings.system.ShadePanelsPreferenceController\$Companion",
            lpparam.classLoader,
        )
        XposedHelpers.findAndHookMethod(
            companion,
            "getDualShadeAvailability\$Settings_core__android_common",
            Context::class.java,
            object : XC_MethodReplacement() {
                override fun replaceHookedMethod(param: XC_MethodHook.MethodHookParam): Any = 0
            },
        )
        XposedBridge.log("[DualQuickPanel] Settings availability hook installed")
    }
}
