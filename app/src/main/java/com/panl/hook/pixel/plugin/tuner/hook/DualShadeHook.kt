package com.panl.hook.pixel.plugin.tuner.hook

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage

class DualShadeHook : IXposedHookLoadPackage {
    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            when (lpparam.packageName) {
                "com.android.systemui" -> SystemUiHooks(lpparam).install()
                "com.android.settings" -> SettingsHooks(lpparam).install()
            }
        } catch (t: Throwable) {
            XposedBridge.log("[DualQuickPanel] hook failed: ${t.stackTraceToString()}")
        }
    }
}
