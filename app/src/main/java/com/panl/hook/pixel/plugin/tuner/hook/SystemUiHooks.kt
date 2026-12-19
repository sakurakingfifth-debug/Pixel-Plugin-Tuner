package com.panl.hook.pixel.plugin.tuner.hook

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.KeyguardManager
import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import com.panl.hook.pixel.plugin.tuner.data.ACTION_HOOK_PING
import com.panl.hook.pixel.plugin.tuner.data.SETTING_DUAL_SHADE
import com.panl.hook.pixel.plugin.tuner.data.SETTING_TRANSPARENT_SHADE_PANEL
import com.panl.hook.pixel.plugin.tuner.data.StatusBarIconSettings
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The Android 17/18 test build keeps the Dual Shade view models but removed the
 * two places that wire them together when its feature flag was folded away:
 *
 * 1. ShadeModeInteractorImpl can only return Single or Split.
 * 2. SceneContainerConfig does not register the two Dual Shade overlays.
 *
 * These hooks put those two decisions back at runtime. They are active only when
 * Settings.Secure "dual_shade" is 1; otherwise the original formulas are used.
 */
internal class SystemUiHooks(private val lpparam: XC_LoadPackage.LoadPackageParam) {
    private val classLoader = lpparam.classLoader
    private val stateAccess by lazy { ShadeStateAccess(classLoader) }

    @Volatile
    private var configHookInstalled = false

    fun install() {
        stateAccess // Resolve all reflection fields before exposing any hook.
        hookShadeMode()
        hookContainerConfig()
        try {
            hookLegacyVpnStatusIcon()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] legacy VPN status icon hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            hookSystemStatusIconBlocklist()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] system status icon blocklist hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            hookShadePanelBackground()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] shade panel background hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            hookNotificationScrimBackground()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] notification scrim background hook unavailable: ${t.stackTraceToString()}",
            )
        }
        hookShadeContrast()
        hookPingReceiver()
        XposedBridge.log(
            "[DualQuickPanel] SystemUI hooks installed " +
                "(shadeMode=${stateAccess.isDualNow()})",
        )
    }

    private fun hookShadeMode() {
        val implClass = stateAccess.implClass
        XposedHelpers.findAndHookMethod(
            implClass,
            "getShadeMode",
            object : XC_MethodReplacement() {
                override fun replaceHookedMethod(param: XC_MethodHook.MethodHookParam): Any? {
                    return stateAccess.shadeMode(param.thisObject, configHookInstalled)
                }
            },
        )
        XposedHelpers.findAndHookMethod(
            implClass,
            "isFullWidthShade",
            object : XC_MethodReplacement() {
                override fun replaceHookedMethod(param: XC_MethodHook.MethodHookParam): Any {
                    return stateAccess.isFullWidth(param.thisObject, configHookInstalled)
                }
            },
        )
    }

    private fun setupVpnIconSettingObserver(app: Application) {
        if (vpnIconSettingObserver != null) return
        try {
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    applyVpnBlockedSlotToHosts()
                    XposedBridge.log(
                        "[DualQuickPanel] status bar VPN icon hidden=${isVpnIconHidden(app)}",
                    )
                }
            }
            app.contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(StatusBarIconSettings.KEY_ICON_HIDE_LIST),
                false,
                observer,
            )
            vpnIconSettingObserver = observer
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] VPN icon setting observer failed: ${t.stackTraceToString()}",
            )
        }
    }

    private fun isVpnIconHidden(context: Context): Boolean {
        return try {
            Settings.Secure.getString(
                context.contentResolver,
                StatusBarIconSettings.KEY_ICON_HIDE_LIST,
            ).orEmpty().split(',').any { it.trim() == "vpn" }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * The legacy StatusBarSignalPolicy still owns the VPN slot and always
     * reports its live state, ignoring icon_blacklist. Hide it explicitly in
     * the posted update lambda, and re-run that lambda when the blacklist
     * changes so toggling VPN is immediate.
     */
    private fun hookLegacyVpnStatusIcon() {
        val policyClass = XposedHelpers.findClass(
            "com.android.systemui.statusbar.phone.StatusBarSignalPolicy",
            classLoader,
        )
        try {
            val runnableClass = XposedHelpers.findClass(
                "com.android.systemui.statusbar.phone.StatusBarSignalPolicy\$\$0",
                classLoader,
            )
            XposedHelpers.findAndHookMethod(
                runnableClass,
                "run",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val policy = XposedHelpers.getObjectField(param.thisObject, "f\$0")
                        val context = XposedHelpers.getObjectField(policy, "mContext") as? Context ?: return
                        if (!isVpnIconHidden(context)) return
                        val controller = XposedHelpers.getObjectField(policy, "mIconController")
                        val slot = XposedHelpers.getObjectField(policy, "mSlotVpn") as? String ?: return
                        XposedHelpers.callMethod(controller, "setIconVisibility", slot, false)
                    }
                },
            )
        } catch (t: Throwable) {
            XposedBridge.log("[DualQuickPanel] VPN update lambda hook failed: ${t.stackTraceToString()}")
        }
        XposedHelpers.findAndHookMethod(
            policyClass,
            "onTuningChanged",
            String::class.java,
            String::class.java,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.args.firstOrNull() != StatusBarIconSettings.KEY_ICON_HIDE_LIST) return
                    try {
                        XposedHelpers.callMethod(param.thisObject, "onStateChanged")
                    } catch (t: Throwable) {
                        XposedBridge.log("[DualQuickPanel] VPN visibility refresh failed: $t")
                    }
                }
            },
        )
        XposedBridge.log("[DualQuickPanel] legacy VPN status icon hook installed")
    }

    /**
     * The new SystemStatusIcons blocklist is an empty interactor on this
     * build. Inject the VPN slot into the backing Compose state so derived
     * icon lists update immediately when the VPN option changes.
     */
    private fun hookSystemStatusIconBlocklist() {
        val viewModelClass = try {
            XposedHelpers.findClass(
                "com.android.systemui.statusbar.systemstatusicons.ui.viewmodel.SystemStatusIconsViewModelImpl",
                classLoader,
            )
        } catch (_: Throwable) {
            return
        }
        XposedHelpers.findAndHookMethod(
            viewModelClass,
            "getBlockedSlots",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val host = param.thisObject
                    val added = synchronized(vpnBlockedSlotHosts) {
                        if (vpnBlockedSlotHosts.none { it === host }) {
                            vpnBlockedSlotHosts.add(host)
                            true
                        } else {
                            false
                        }
                    }
                    if (added) {
                        Handler(Looper.getMainLooper()).post {
                            applyVpnBlockedSlotToHosts()
                        }
                    }
                    val context = appContextRef ?: return
                    if (!isVpnIconHidden(context)) return
                    val original = param.result as? Set<*> ?: emptySet<Any>()
                    val updated = LinkedHashSet<Any?>()
                    updated.addAll(original)
                    updated.add("vpn")
                    param.result = updated
                }
            },
        )
        XposedBridge.log("[DualQuickPanel] system status icon blocklist hook installed")
    }

    private fun applyVpnBlockedSlotToHosts() {
        val context = appContextRef ?: return
        val hidden = isVpnIconHidden(context)
        val hosts = synchronized(vpnBlockedSlotHosts) {
            vpnBlockedSlotHosts.toList()
        }
        for (host in hosts) {
            try {
                val delegate = XposedHelpers.getObjectField(host, "blockedSlots\$delegate")
                val state = XposedHelpers.getObjectField(delegate, "\$internalState")
                val current = (XposedHelpers.callMethod(state, "getValue") as? Set<*>)
                    ?.mapNotNull { it as? String }
                    ?.toMutableSet()
                    ?: mutableSetOf()
                val changed = if (hidden) {
                    current.add("vpn")
                } else {
                    current.remove("vpn")
                }
                if (changed) {
                    XposedHelpers.callMethod(state, "setValue", current)
                }
            } catch (t: Throwable) {
                XposedBridge.log("[DualQuickPanel] VPN blocked-slot update failed: $t")
            }
        }
    }

    private fun hookContainerConfig() {
        val factory = XposedHelpers.findClass(
            "com.android.systemui.scene.SceneContainerFrameworkModule_Companion_ContainerConfigFactory",
            classLoader,
        )
        XposedHelpers.findAndHookMethod(
            factory,
            "containerConfig",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                    val config = param.result ?: return
                    try {
                        val overlays = XposedHelpers.findClass(
                            "com.android.systemui.scene.shared.model.Overlays",
                            classLoader,
                        )
                        val notifications = XposedHelpers.getStaticObjectField(
                            overlays,
                            "NotificationsShade",
                        )
                        val quickSettings = XposedHelpers.getStaticObjectField(
                            overlays,
                            "QuickSettingsShade",
                        )
                        val old = XposedHelpers.getObjectField(config, "overlayKeys")
                            as? List<*> ?: emptyList<Any?>()
                        val merged = ArrayList<Any?>(old.size + 2)
                        if (!old.contains(notifications)) merged.add(notifications)
                        if (!old.contains(quickSettings)) merged.add(quickSettings)
                        merged.addAll(old)
                        XposedHelpers.setObjectField(config, "overlayKeys", merged)
                        XposedBridge.log("[DualQuickPanel] Dual Shade overlays registered")
                    } catch (t: Throwable) {
                        XposedBridge.log(
                            "[DualQuickPanel] overlay registration failed: ${t.stackTraceToString()}",
                        )
                    }
                }
            },
        )
        configHookInstalled = true
    }

    /**
     * ShadeColors.shadePanel supplies the large rounded background card behind
     * the notification panel and the quick settings panel. Notification cards
     * and tile backgrounds use their own colors and are not touched here.
     */
    private fun hookShadePanelBackground() {
        val colorsClass = XposedHelpers.findClass(
            "com.android.systemui.shade.ui.ShadeColors",
            classLoader,
        )
        XposedHelpers.findAndHookMethod(
            colorsClass,
            "shadePanel",
            Context::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                    val context = param.args.firstOrNull() as? Context ?: return
                    try {
                        if (transparentShadePanel) noteShadeVisible()
                        if (transparentShadePanel) refreshShadeForeground()
                        if (transparentShadePanel) {
                            param.result = Color.TRANSPARENT
                        }
                    } catch (t: Throwable) {
                        XposedBridge.log(
                            "[DualQuickPanel] shade panel color hook failed: $t",
                        )
                    }
                }
            },
        )
        XposedBridge.log("[DualQuickPanel] shade panel background hook installed")
    }

    /**
     * The notification pane paints its own rounded backdrop through
     * NotificationsKt$NestedScrollingNotificationPanel$7$3$1.invoke()
     * (the animatedBackground color = AndroidColorScheme.surfaceEffect0).
     * It is the lower rounded mask visible in the merged single-shade style
     * after the outer shade backdrop has been removed. Keep notification
     * cards and QS tile backgrounds untouched; only that one lambda's color
     * is overridden to transparent while the shared setting is on.
     */
    private fun hookNotificationScrimBackground() {
        val composeColorClass = XposedHelpers.findClass(
            "androidx.compose.ui.graphics.Color",
            classLoader,
        )
        // Color is a Kotlin value class; the background lambda returns its boxed
        // wrapper object, not a raw Long. Find box-impl(long) without relying
        // on the mangled JVM name.
        val boxMethod = composeColorClass.declaredMethods.firstOrNull {
            Modifier.isStatic(it.modifiers) &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == Long::class.javaPrimitiveType &&
                it.returnType == composeColorClass
        } ?: error("Compose Color.box-impl(long) not found")
        val transparentColor = boxMethod.invoke(null, 0L)
        val lambdaClass = XposedHelpers.findClass(
            "com.android.systemui.notifications.ui.composable." +
                "NotificationsKt\$NestedScrollingNotificationPanel\$7\$3\$1",
            classLoader,
        )
        XposedHelpers.findAndHookMethod(
            lambdaClass,
            "invoke",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                    if (transparentShadePanel) noteShadeVisible()
                    if (transparentShadePanel) refreshShadeForeground()
                    if (transparentShadePanel) {
                        param.result = transparentColor
                    }
                }
            },
        )
        XposedBridge.log("[DualQuickPanel] notification scrim background hook installed")
    }

    /**
     * With the panel backdrops removed, the old dark-on-light foregrounds
     * become hard to read over arbitrary blurred wallpaper/apps. Only the
     * foregrounds that are no longer backed by a surface are adjusted here:
     * the shade header, notification section headers, the build-number text,
     * the page-indicator dots and the bare QS edit/tool icons. Cards, tiles
     * and notification content keep their own colors.
     */
    private fun hookShadeContrast() {
        try {
            val darkTheme = XposedHelpers.findClass(
                "androidx.compose.foundation.DarkThemeKt",
                classLoader,
            )
            val composer = XposedHelpers.findClass(
                "androidx.compose.runtime.Composer",
                classLoader,
            )
            val stateKt = XposedHelpers.findClass(
                "androidx.compose.runtime.SnapshotStateKt",
                classLoader,
            )
            headerForegroundState = XposedHelpers.callStaticMethod(
                stateKt,
                "mutableStateOf\$default",
                false,
                null,
                2,
                null,
            )
            XposedHelpers.findAndHookMethod(
                darkTheme,
                "isSystemInDarkTheme",
                composer,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                        if (!transparentShadePanel) return
                        refreshShadeForeground()
                        if (!isShadeHeaderStack()) return
                        observeHeaderForegroundState()
                        param.result = shadeForegroundLight
                    }
                },
            )
            XposedBridge.log("[DualQuickPanel] shade header contrast hook installed")
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] shade header contrast hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            val buildNumber = XposedHelpers.findClass(
                "com.android.systemui.development.ui.compose.BuildNumberKt",
                classLoader,
            )
            var count = 0
            buildNumber.declaredMethods
                .filter {
                    it.name.contains("BuildNumber") &&
                        it.parameterTypes.any { type -> type == Long::class.javaPrimitiveType }
                }
                .forEach { method ->
                    count++
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: XC_MethodHook.MethodHookParam) {
                            if (!transparentShadePanel) return
                            refreshShadeForeground()
                            observeHeaderForegroundState()
                            val index = param.args.indexOfFirst { it is Long }
                            if (index >= 0) {
                                param.args[index] = if (shadeForegroundLight) {
                                    WHITE_COMPOSE
                                } else {
                                    BLACK_COMPOSE
                                }
                            }
                            // The 7-argument overload passes a default mask for the
                            // color parameter. Clearing it stops Compose from
                            // recomputing the default onSurface color and dropping
                            // the override in the dual-QS call site.
                            if (param.args.size == 7 && param.args[6] is Int) {
                                param.args[6] = 0
                            }
                        }
                    })
                }
            XposedBridge.log(
                "[DualQuickPanel] build-number contrast hook installed ($count methods)",
            )
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] build-number contrast hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            val header = XposedHelpers.findClass(
                "com.android.systemui.statusbar.notification.stack.SectionHeaderView",
                classLoader,
            )
            XposedHelpers.findAndHookMethod(
                header,
                "onFinishInflate",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                        val view = param.thisObject as? View ?: return
                        rememberSectionHeader(view)
                    }
                },
            )
            try {
                XposedHelpers.findAndHookMethod(
                    "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout",
                    classLoader,
                    "updateDecorViews",
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                            if (transparentShadePanel) reapplyContrastViews()
                        }
                    },
                )
            } catch (t: Throwable) {
                XposedBridge.log(
                    "[DualQuickPanel] updateDecorViews contrast hook unavailable: ${t.message}",
                )
            }
            XposedBridge.log("[DualQuickPanel] section-header contrast hook installed")
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] section-header contrast hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            val indicator = XposedHelpers.findClass(
                "com.android.systemui.qs.PageIndicator",
                classLoader,
            )
            val recolor = object : XC_MethodHook() {
                override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    synchronized(pageIndicators) {
                        pageIndicators[view] = Unit
                    }
                    applyPageIndicator(view)
                }
            }
            XposedBridge.hookAllConstructors(indicator, recolor)
            XposedBridge.hookAllMethods(indicator, "setNumPages", recolor)
            XposedBridge.log("[DualQuickPanel] page-indicator contrast hook installed")
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] page-indicator contrast hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            val carrierGroup = XposedHelpers.findClass(
                "com.android.systemui.statusbar.pipeline.mobile.ui.view." +
                    "ModernShadeCarrierGroupMobileView\$Companion",
                classLoader,
            )
            XposedBridge.hookAllMethods(
                carrierGroup,
                "constructAndBind",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                        val view = param.result as? View ?: return
                        rememberContrastTree(view)
                        view.post { reapplyContrastViews() }
                        view.postDelayed({ reapplyContrastViews() }, 250L)
                        view.postDelayed({ reapplyContrastViews() }, 800L)
                        view.postDelayed({ reapplyContrastViews() }, 1800L)
                    }
                },
            )
            XposedBridge.log("[DualQuickPanel] shade carrier-group contrast hook installed")
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] shade carrier-group contrast hook unavailable: " +
                    t.stackTraceToString(),
            )
        }
        try {
            val tileDefaults = XposedHelpers.findClass(
                "com.android.systemui.qs.panels.ui.compose.infinitegrid.TileDefaults",
                classLoader,
            )
            val tileColorsClass = XposedHelpers.findClass(
                "com.android.systemui.qs.panels.ui.compose.infinitegrid.TileColors",
                classLoader,
            )
            val tileColorsCtor = tileColorsClass.getConstructor(
                Long::class.javaPrimitiveType,
                Long::class.javaPrimitiveType,
                Long::class.javaPrimitiveType,
                Long::class.javaPrimitiveType,
                Long::class.javaPrimitiveType,
            )
            XposedBridge.hookAllMethods(
                tileDefaults,
                "getColorForState",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: XC_MethodHook.MethodHookParam) {
                        if (!transparentShadePanel) return
                        refreshShadeForeground()
                        observeHeaderForegroundState()
                    }

                    override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                        if (!transparentShadePanel) return
                        val original = param.result ?: return
                        try {
                            val tileUiState = param.args.getOrNull(0) ?: return
                            val visualState = XposedHelpers.getIntField(
                                tileUiState,
                                "visualState",
                            )
                            // getColorForState uses visualState 1 for inactive
                            // and 2 for active; the other value is unavailable.
                            if (visualState == 1 || visualState == 2) return
                            val background = XposedHelpers.getLongField(original, "background")
                            val iconBackground = XposedHelpers.getLongField(
                                original,
                                "iconBackground",
                            )
                            val primary = if (shadeForegroundLight) {
                                0xCCFFFFFF00000000uL.toLong()
                            } else {
                                0xCC00000000000000uL.toLong()
                            }
                            val secondary = if (shadeForegroundLight) {
                                0xA6FFFFFF00000000uL.toLong()
                            } else {
                                0xA600000000000000uL.toLong()
                            }
                            param.result = tileColorsCtor.newInstance(
                                background,
                                iconBackground,
                                primary,
                                secondary,
                                primary,
                            )
                        } catch (t: Throwable) {
                            if (!loggedUnavailableTileFailure) {
                                loggedUnavailableTileFailure = true
                                XposedBridge.log(
                                    "[DualQuickPanel] unavailable-tile contrast failed: $t",
                                )
                            }
                        }
                    }
                },
            )
            XposedBridge.log("[DualQuickPanel] unavailable-tile contrast hook installed")
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] unavailable-tile contrast hook unavailable: " +
                    t.stackTraceToString(),
            )
        }
        try {
            val toolbar = XposedHelpers.findClass(
                "com.android.systemui.qs.panels.ui.compose.toolbar.ToolbarKt",
                classLoader,
            )
            var count = 0
            toolbar.declaredMethods
                .filter {
                    it.name.contains("ToolbarIcon") &&
                        it.parameterTypes.any { type -> type == Long::class.javaPrimitiveType }
                }
                .forEach { method ->
                    count++
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: XC_MethodHook.MethodHookParam) {
                            if (!transparentShadePanel) return
                            refreshShadeForeground()
                            // The merged layout's toolbar buttons have their own
                            // tonal pill; only the bare dual-QS toolbar is recolored.
                            if (!dualShadeOn) return
                            observeHeaderForegroundState()
                            val index = param.args.indexOfFirst { it is Long }
                            if (index >= 0) {
                                param.args[index] = if (shadeForegroundLight) {
                                    WHITE_COMPOSE
                                } else {
                                    BLACK_COMPOSE
                                }
                            }
                        }
                    })
                }
            XposedBridge.log(
                "[DualQuickPanel] dual-QS toolbar contrast hook installed ($count methods)",
            )
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] dual-QS toolbar contrast hook unavailable: " +
                    t.stackTraceToString(),
            )
        }
        try {
            val carrier = XposedHelpers.findClass(
                "com.android.systemui.shade.carrier.ShadeCarrier",
                classLoader,
            )
            val recolor = object : XC_MethodHook() {
                override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    rememberContrastTree(view)
                    view.post { reapplyContrastViews() }
                }
            }
            XposedBridge.hookAllMethods(carrier, "onFinishInflate", recolor)
            XposedBridge.hookAllMethods(carrier, "updateState", recolor)
            val group = XposedHelpers.findClass(
                "com.android.systemui.shade.carrier.ShadeCarrierGroup",
                classLoader,
            )
            XposedBridge.hookAllMethods(group, "onFinishInflate", recolor)
            XposedBridge.log("[DualQuickPanel] legacy shade-carrier contrast hook installed")
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] legacy shade-carrier contrast hook unavailable: " +
                    t.stackTraceToString(),
            )
        }
        try {
            val contentColor = XposedHelpers.findClass(
                "androidx.compose.material3.ContentColorKt",
                classLoader,
            )
            val localContentColor = XposedHelpers.getStaticObjectField(
                contentColor,
                "LocalContentColor",
            )
            val providable = XposedHelpers.findClass(
                "androidx.compose.runtime.ProvidableCompositionLocal",
                classLoader,
            )
            val colorClass = XposedHelpers.findClass(
                "androidx.compose.ui.graphics.Color",
                classLoader,
            )
            val colorValueField = colorClass.getDeclaredField("value").apply {
                isAccessible = true
            }
            XposedHelpers.findAndHookMethod(
                providable,
                "provides",
                Any::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                        try {
                            if (param.thisObject !== localContentColor || !transparentShadePanel) return
                            if (!isContentColorTargetStack()) {
                                return
                            }
                            refreshShadeForeground()
                            observeHeaderForegroundState()
                            val provided = param.result ?: return
                            // The Color box here was created specifically for this
                            // provides() call, so updating its inline value is safe.
                            val colorBox = XposedHelpers.getObjectField(provided, "providedValue")
                            colorValueField.setLong(
                                colorBox,
                                if (shadeForegroundLight) WHITE_COMPOSE else BLACK_COMPOSE,
                            )
                        } catch (t: Throwable) {
                            if (!loggedEditButtonFailure) {
                                loggedEditButtonFailure = true
                                XposedBridge.log(
                                    "[DualQuickPanel] QS edit-button contrast failed: $t",
                                )
                            }
                        }
                    }
                },
            )
            XposedBridge.log("[DualQuickPanel] QS edit-button contrast hook installed")
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] QS edit-button contrast hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            val textKt = XposedHelpers.findClass(
                "androidx.compose.material3.TextKt",
                classLoader,
            )
            var count = 0
            textKt.declaredMethods
                .filter { method ->
                    val firstType = method.parameterTypes[0]
                    method.name.contains("Text") &&
                        method.parameterTypes.size >= 9 &&
                        (firstType == String::class.java ||
                            firstType.name == "androidx.compose.ui.text.AnnotatedString") &&
                        method.parameterTypes[2] == Long::class.javaPrimitiveType
                }
                .forEach { method ->
                    count++
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: XC_MethodHook.MethodHookParam) {
                            if (!transparentShadePanel) return
                            if (!isComposeStack(
                                    "com.android.systemui.qs.panels.ui.compose.toolbar.SecurityInfoKt",
                                ) &&
                                !isCarrierTextStack() &&
                                !isBuildNumberTextStack()
                            ) {
                                return
                            }
                            refreshShadeForeground()
                            observeHeaderForegroundState()
                            param.args[2] = if (shadeForegroundLight) {
                                WHITE_COMPOSE
                            } else {
                                BLACK_COMPOSE
                            }
                            // Text has a defaulted color parameter as well. Clear
                            // its default bit so Material3 does not replace our
                            // explicit color with LocalContentColor again.
                            val lastIndex = param.args.lastIndex
                            if (param.args[lastIndex] is Int) {
                                param.args[lastIndex] =
                                    (param.args[lastIndex] as Int) and 4.inv()
                            }
                            // Mark the color argument as changed, otherwise a
                            // restartable Text group may skip execution and keep
                            // the previously drawn (dark) text.
                            val changedIndex = lastIndex - 2
                            if (param.args[changedIndex] is Int) {
                                param.args[changedIndex] =
                                    (param.args[changedIndex] as Int) or 0x180
                            }
                        }
                    })
                }
            XposedBridge.log(
                "[DualQuickPanel] toolbar/carrier text contrast hook installed ($count methods)",
            )
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] toolbar/carrier text contrast hook unavailable: " +
                    t.stackTraceToString(),
            )
        }
    }

    private fun isShadeHeaderStack(): Boolean {
        return isComposeStack("com.android.systemui.shade.ui.composable.ShadeHeaderKt")
    }

    private fun isContentColorTargetStack(): Boolean {
        return isComposeStack(
            "com.android.systemui.qs.panels.ui.compose.toolbar.EditModeButtonKt",
        ) || isComposeStack(
            "com.android.systemui.qs.panels.ui.compose.toolbar.SecurityInfoKt",
        )
    }

    private fun isCarrierTextStack(): Boolean {
        return Thread.currentThread().stackTrace.any {
            it.className.startsWith(
                "com.android.systemui.shade.ui.composable.ShadeHeaderKt",
            ) && it.methodName.contains("CarrierText")
        }
    }

    private fun isBuildNumberTextStack(): Boolean {
        return isComposeStack(
            "com.android.systemui.development.ui.compose.BuildNumberKt",
        )
    }

    private fun isComposeStack(classNamePrefix: String): Boolean {
        return Thread.currentThread().stackTrace.any {
            it.className.startsWith(classNamePrefix)
        }
    }

    /**
     * Reading the snapshot state from inside a composable subscribes that
     * composable to it. Publishing a new foreground therefore invalidates the
     * shade-header color scopes even when the shade is already open.
     */
    private fun observeHeaderForegroundState() {
        try {
            headerForegroundState?.let { XposedHelpers.callMethod(it, "getValue") }
        } catch (t: Throwable) {
            if (!loggedHeaderStateFailure) {
                loggedHeaderStateFailure = true
                XposedBridge.log("[DualQuickPanel] header state read failed: $t")
            }
        }
    }

    private fun publishHeaderForegroundState(light: Boolean) {
        val state = headerForegroundState ?: return
        try {
            val current = XposedHelpers.callMethod(state, "getValue") as? Boolean
            if (current != light) {
                XposedHelpers.callMethod(state, "setValue", light)
            }
        } catch (t: Throwable) {
            if (!loggedHeaderStateFailure) {
                loggedHeaderStateFailure = true
                XposedBridge.log("[DualQuickPanel] header state write failed: $t")
            }
            Handler(Looper.getMainLooper()).post {
                try {
                    XposedHelpers.callMethod(state, "setValue", light)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun rememberSectionHeader(view: View) {
        try {
            val label = XposedHelpers.getObjectField(view, "mLabelView") as? TextView ?: return
            val button = XposedHelpers.getObjectField(view, "mClearAllButton") as? ImageView
            synchronized(sectionLabels) {
                if (!sectionLabels.containsKey(label)) {
                    sectionLabels[label] = label.currentTextColor
                }
                if (button != null && !sectionButtons.containsKey(button)) {
                    sectionButtons[button] = button.imageTintList
                }
            }
            applySectionHeader(label, button)
        } catch (t: Throwable) {
            XposedBridge.log("[DualQuickPanel] section header capture failed: $t")
        }
    }

    private fun rememberContrastTree(view: View) {
        try {
            if (view is TextView) {
                synchronized(sectionLabels) {
                    if (!sectionLabels.containsKey(view)) {
                        sectionLabels[view] = view.currentTextColor
                    }
                }
            } else if (view is ImageView) {
                synchronized(sectionButtons) {
                    if (!sectionButtons.containsKey(view)) {
                        sectionButtons[view] = view.imageTintList
                    }
                }
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    rememberContrastTree(view.getChildAt(index))
                }
            }
            reapplyContrastViews()
        } catch (t: Throwable) {
            XposedBridge.log("[DualQuickPanel] contrast view-tree capture failed: $t")
        }
    }

    private fun applySectionHeader(label: TextView, button: ImageView?) {
        val chosen = if (transparentShadePanel) shadeForegroundColor() else null
        synchronized(sectionLabels) {
            val original = sectionLabels[label] ?: label.currentTextColor
            label.setTextColor(chosen ?: original)
        }
        if (button != null) {
            synchronized(sectionButtons) {
                val original = sectionButtons[button]
                val tint = if (chosen != null) ColorStateList.valueOf(chosen) else original
                button.imageTintList = tint
            }
        }
    }

    private fun applyPageIndicator(view: View) {
        val base = try {
            XposedHelpers.getObjectField(view, "mTint") as? ColorStateList
        } catch (_: Throwable) {
            null
        }
        val tint = if (transparentShadePanel) {
            ColorStateList.valueOf(shadeForegroundColor())
        } else {
            base
        } ?: return
        val group = view as? ViewGroup ?: return
        for (index in 0 until group.childCount) {
            val child = group.getChildAt(index) as? ImageView ?: continue
            child.imageTintList = tint
        }
    }

    private fun reapplyContrastViews() {
        try {
            val labels = synchronized(sectionLabels) {
                sectionLabels.entries.map { it.key to it.value }
            }
            for ((label, original) in labels) {
                val chosen = if (transparentShadePanel) shadeForegroundColor() else original
                label.setTextColor(chosen)
            }
            val buttons = synchronized(sectionButtons) {
                sectionButtons.entries.map { it.key to it.value }
            }
            for ((button, original) in buttons) {
                val tint = if (transparentShadePanel) {
                    ColorStateList.valueOf(shadeForegroundColor())
                } else {
                    original
                }
                button.imageTintList = tint
            }
            val indicators = synchronized(pageIndicators) {
                pageIndicators.keys.toList()
            }
            for (indicator in indicators) applyPageIndicator(indicator)
        } catch (t: Throwable) {
            XposedBridge.log("[DualQuickPanel] reapply contrast failed: $t")
        }
    }

    private fun shadeForegroundColor(): Int =
        if (shadeForegroundLight) Color.WHITE else Color.BLACK

    private fun setupShadeContrast(app: Application) {
        appContextRef = app.applicationContext
        homePackage = try {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            app.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName
        } catch (_: Throwable) {
            null
        }
        refreshWallpaperLight(app)
        try {
            val wallpaperManager = WallpaperManager.getInstance(app)
            val listener = object : WallpaperManager.OnColorsChangedListener {
                override fun onColorsChanged(colors: WallpaperColors?, which: Int) {
                    refreshWallpaperLight(app)
                    refreshShadeForeground(force = true)
                    reapplyContrastViews()
                }
            }
            wallpaperManager.addOnColorsChangedListener(
                listener,
                Handler(Looper.getMainLooper()),
            )
            wallpaperListener = listener
        } catch (t: Throwable) {
            XposedBridge.log("[DualQuickPanel] wallpaper contrast listener failed: $t")
        }
        if (foregroundTicker == null) {
            val handler = Handler(Looper.getMainLooper())
            foregroundHandler = handler
            val ticker = object : Runnable {
                override fun run() {
                    refreshShadeForeground()
                    handler.postDelayed(this, 500L)
                }
            }
            foregroundTicker = ticker
            handler.postDelayed(ticker, 500L)
        }
        refreshShadeForeground(force = true)
    }

    private fun refreshWallpaperLight(app: Application) {
        try {
            val manager = WallpaperManager.getInstance(app)
            val drawable = manager.drawable
            if (drawable != null) {
                val size = 32
                val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                drawable.setBounds(0, 0, size, size)
                drawable.draw(canvas)
                var sum = 0.0
                var count = 0
                for (y in 0 until size step 2) {
                    for (x in 0 until size step 2) {
                        val pixel = bitmap.getPixel(x, y)
                        val alpha = (pixel ushr 24) and 0xff
                        if (alpha < 24) continue
                        val red = ((pixel shr 16) and 0xff) / 255.0
                        val green = ((pixel shr 8) and 0xff) / 255.0
                        val blue = (pixel and 0xff) / 255.0
                        sum += 0.2126 * red + 0.7152 * green + 0.0722 * blue
                        count++
                    }
                }
                bitmap.recycle()
                if (count > 0) {
                    wallpaperLightBackground = (sum / count) >= 0.5
                    XposedBridge.log(
                        "[DualQuickPanel] wallpaper avg luminance=" +
                            "%.2f".format(sum / count) +
                            " light=${wallpaperLightBackground}",
                    )
                    return
                }
            }
            val colors = manager.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
            val candidates = listOfNotNull(
                colors?.primaryColor,
                colors?.secondaryColor,
                colors?.tertiaryColor,
            )
            if (candidates.isNotEmpty()) {
                var sum = 0.0
                for (color in candidates) {
                    val red = color.red().toDouble()
                    val green = color.green().toDouble()
                    val blue = color.blue().toDouble()
                    sum += 0.2126 * red + 0.7152 * green + 0.0722 * blue
                }
                wallpaperLightBackground = (sum / candidates.size) >= 0.5
            }
        } catch (t: Throwable) {
            XposedBridge.log("[DualQuickPanel] wallpaper luminance failed: $t")
        }
    }

    private fun refreshShadeForeground(force: Boolean = false) {
        val app = appContextRef ?: return
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastForegroundCheck < 300L) return
        lastForegroundCheck = now
        val previous = shadeForegroundLight
        dualShadeOn = try {
            Settings.Secure.getInt(app.contentResolver, SETTING_DUAL_SHADE, 0) == 1
        } catch (_: Throwable) {
            false
        }
        if (!transparentShadePanel) {
            shadeForegroundLight = false
            return
        }
        val night = (app.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val keyguard = try {
            (app.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)
                ?.isKeyguardLocked == true
        } catch (_: Throwable) {
            false
        }
        val keyguardChanged = lastKeyguardForSample != null &&
            lastKeyguardForSample != keyguard
        lastKeyguardForSample = keyguard
        if (keyguardChanged) {
            // Lock/unlock changes the backdrop under an already-open shade
            // (e.g. lock-screen wallpaper -> unlocked chat wallpaper). Start
            // a fresh sampling window instead of keeping the previous value.
            measuredBackgroundLight = null
            lastShadeSeenAt = now
            lastSampleAttemptAt = 0L
        }
        var launcher = false
        var topPackage: String? = null
        var taskNight = night
        if (!keyguard) {
            try {
                val activityManager = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                val task = activityManager?.getRunningTasks(1)?.firstOrNull()
                topPackage = task?.topActivity?.packageName
                launcher = topPackage != null && topPackage == homePackage
                if (task != null) {
                    try {
                        val configuration = XposedHelpers.getObjectField(task, "configuration")
                            as? Configuration
                        if (configuration != null) {
                            taskNight = (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                                Configuration.UI_MODE_NIGHT_YES
                        }
                    } catch (_: Throwable) {
                    }
                }
            } catch (t: Throwable) {
                if (!loggedTaskLookupFailure) {
                    loggedTaskLookupFailure = true
                    XposedBridge.log("[DualQuickPanel] top-task lookup failed: $t")
                }
            }
        }
        val heuristicLight = if (keyguard || launcher) {
            !wallpaperLightBackground
        } else {
            taskNight
        }
        val measured = measuredBackgroundLight
        shadeForegroundLight = if (measured != null) !measured else heuristicLight
        val decisionKey = "$keyguard|$launcher|$taskNight|$topPackage|" +
            "$wallpaperLightBackground|$transparentShadePanel|$dualShadeOn|$measured"
        if (previous != shadeForegroundLight || decisionKey != lastForegroundDecisionKey) {
            lastForegroundDecisionKey = decisionKey
            XposedBridge.log(
                "[DualQuickPanel] shade foreground -> " +
                    "${if (shadeForegroundLight) "light" else "dark"} " +
                    "(keyguard=$keyguard launcher=$launcher night=$night taskNight=$taskNight " +
                    "top=$topPackage " +
                    "wallpaperLight=$wallpaperLightBackground dual=$dualShadeOn " +
                    "heuristicLight=$heuristicLight measuredBackgroundLight=$measured)",
            )
        }
        publishHeaderForegroundState(shadeForegroundLight)
        if (previous != shadeForegroundLight) {
            reapplyContrastViews()
        }
        maybeSampleBackground()
    }

    private fun noteShadeVisible() {
        if (!transparentShadePanel) return
        val now = SystemClock.uptimeMillis()
        lastShadeSeenAt = now
        maybeSampleBackground()
    }

    /**
     * A large screenshot behind the shade is a better signal than the app's
     * uiMode: chat wallpapers and media apps can be dark even in a light
     * themed app. The left/right edge strips stay outside the rounded cards
     * and the header/footer chips, so their average follows the blurred
     * backdrop without being biased by our own light cards.
     */
    private fun maybeSampleBackground() {
        if (!transparentShadePanel) return
        val now = SystemClock.uptimeMillis()
        if (now - lastShadeSeenAt > 3500L) return
        if (now - lastShadeSeenAt < 800L) return
        if (now - lastSampleAttemptAt < 450L) return
        if (!samplingInProgress.compareAndSet(false, true)) return
        lastSampleAttemptAt = now
        Thread({
            try {
                val bitmap = captureDisplayForLuminance()
                if (bitmap != null) {
                    val average = averageEdgeLuminance(bitmap)
                    bitmap.recycle()
                    // WCAG relative luminance: the midpoint where black and
                    // white have equal contrast is ~0.179, not sRGB 0.5.
                    val light = average >= 0.179
                    Handler(Looper.getMainLooper()).post {
                        measuredBackgroundLight = light
                        if (!loggedSampleResult) {
                            loggedSampleResult = true
                            XposedBridge.log(
                                "[DualQuickPanel] sampled backdrop relative luminance=" +
                                    "%.3f".format(average) +
                                    " light=$light",
                            )
                        }
                        refreshShadeForeground(force = true)
                    }
                }
            } catch (t: Throwable) {
                if (!loggedSampleError) {
                    loggedSampleError = true
                    XposedBridge.log(
                        "[DualQuickPanel] backdrop luminance capture failed: " +
                            t.stackTraceToString(),
                    )
                }
            } finally {
                samplingInProgress.set(false)
            }
        }, "PPT-BackdropLuminance").apply { isDaemon = true }.start()
    }

    private fun captureDisplayForLuminance(): Bitmap? {
        var capture = imageCaptureInstance
        var method = captureDisplayMethod
        if (capture == null || method == null) {
            val serviceManager = Class.forName("android.os.ServiceManager")
            val binder = serviceManager.getMethod("getService", String::class.java)
                .invoke(null, "window") as IBinder
            val iwmClass = Class.forName("android.view.IWindowManager")
            val iwm = Class.forName("android.view.IWindowManager\$Stub")
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder)
            val dispatchersClass = Class.forName(
                "kotlinx.coroutines.Dispatchers",
                true,
                classLoader,
            )
            val dispatcher = dispatchersClass.getField("Default").get(null)
            val captureClass = Class.forName(
                "com.android.systemui.screenshot.ImageCaptureImpl",
                true,
                classLoader,
            )
            val ctor = captureClass.getConstructor(
                iwmClass,
                Class.forName(
                    "kotlinx.coroutines.CoroutineDispatcher",
                    true,
                    classLoader,
                ),
            )
            capture = ctor.newInstance(iwm, dispatcher)
            method = captureClass.getMethod(
                "captureDisplay",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Rect::class.java,
            )
            imageCaptureInstance = capture
            captureDisplayMethod = method
        }
        val raw = method.invoke(capture, 0, 0, null) as? Bitmap ?: return null
        if (raw.config == Bitmap.Config.HARDWARE) {
            val copy = raw.copy(Bitmap.Config.ARGB_8888, false)
            raw.recycle()
            return copy
        }
        return raw
    }

    private fun averageEdgeLuminance(bitmap: Bitmap): Double {
        val width = bitmap.width
        val height = bitmap.height
        val strip = maxOf(8, (width * 0.02f).toInt())
        var sum = 0.0
        var count = 0
        for (x in 0 until strip step 2) {
            for (y in 0 until height step 4) {
                for (px in intArrayOf(x, width - 1 - x)) {
                    val pixel = bitmap.getPixel(px, y)
                    val red = linearize(((pixel shr 16) and 0xff) / 255.0)
                    val green = linearize(((pixel shr 8) and 0xff) / 255.0)
                    val blue = linearize((pixel and 0xff) / 255.0)
                    sum += 0.2126 * red + 0.7152 * green + 0.0722 * blue
                    count++
                }
            }
        }
        return if (count > 0) sum / count else 0.5
    }

    private fun linearize(channel: Double): Double {
        return if (channel <= 0.04045) {
            channel / 12.92
        } else {
            Math.pow((channel + 0.055) / 1.055, 2.4)
        }
    }

    private fun setupPanelSettingObserver(app: Application) {
        if (panelSettingObserver != null) return
        try {
            transparentShadePanel = readTransparentShadePanel(app)
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    transparentShadePanel = readTransparentShadePanel(app)
                    XposedBridge.log(
                        "[DualQuickPanel] transparent shade panel = $transparentShadePanel",
                    )
                    refreshShadeForeground(force = true)
                    reapplyContrastViews()
                }
            }
            app.contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(SETTING_TRANSPARENT_SHADE_PANEL),
                false,
                observer,
            )
            panelSettingObserver = observer
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] transparent shade panel observer failed: ${t.stackTraceToString()}",
            )
        }
    }

    private fun readTransparentShadePanel(context: Context): Boolean {
        return try {
            Settings.Secure.getInt(
                context.contentResolver,
                SETTING_TRANSPARENT_SHADE_PANEL,
                1,
            ) == 1
        } catch (_: Throwable) {
            true
        }
    }

    private fun hookPingReceiver() {
        XposedHelpers.findAndHookMethod(
            Application::class.java,
            "onCreate",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                    val app = param.thisObject as? Application ?: return
                    setupPanelSettingObserver(app)
                    setupVpnIconSettingObserver(app)
                    setupShadeContrast(app)
                    try {
                        val receiver = object : BroadcastReceiver() {
                            override fun onReceive(context: Context?, intent: Intent?) {
                                if (intent?.action != ACTION_HOOK_PING) return
                                val active = configHookInstalled && stateAccess.isDualNow()
                                setResultCode(if (active) Activity.RESULT_OK else Activity.RESULT_CANCELED)
                                setResultData(if (active) "active" else "inactive")
                            }
                        }
                        pingReceiver = receiver
                        val filter = IntentFilter(ACTION_HOOK_PING)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                        } else {
                            app.registerReceiver(receiver, filter)
                        }
                    } catch (t: Throwable) {
                        XposedBridge.log(
                            "[DualQuickPanel] ping receiver failed: ${t.stackTraceToString()}",
                        )
                    }
                    try {
                        setupLauncherIconSync(app)
                    } catch (t: Throwable) {
                        XposedBridge.log(
                            "[DualQuickPanel] launcher icon sync failed: ${t.stackTraceToString()}",
                        )
                    }
                }
            },
        )
    }

    /**
     * Pixel Launcher caches one adaptive-icon bitmap per package and does not
     * refresh it for a night-qualified adaptive-icon resource when only the
     * system theme flips. Our manifest has fixed light/dark launcher aliases;
     * SystemUI has CHANGE_COMPONENT_ENABLED_STATE and is always alive, so it
     * switches the aliases on every UI-mode configuration change.
     */
    private fun setupLauncherIconSync(app: Application) {
        syncLauncherIcon(app, app.resources.configuration)
        app.registerComponentCallbacks(
            object : ComponentCallbacks2 {
                override fun onConfigurationChanged(newConfig: Configuration) {
                    syncLauncherIcon(app, newConfig)
                }

                override fun onLowMemory() = Unit

                override fun onTrimMemory(level: Int) = Unit
            },
        )
    }

    private fun syncLauncherIcon(app: Application, configuration: Configuration) {
        val night = (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        if (lastLauncherNight == night) return

        val pkg = "com.panl.hook.pixel.plugin.tuner"
        val light = ComponentName(pkg, "$pkg.LauncherLight")
        val dark = ComponentName(pkg, "$pkg.LauncherDark")
        val enable = if (night) dark else light
        val disable = if (night) light else dark
        try {
            val pm = app.packageManager
            pm.setComponentEnabledSetting(
                disable,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
            pm.setComponentEnabledSetting(
                enable,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
            lastLauncherNight = night
            XposedBridge.log(
                "[DualQuickPanel] launcher icon -> ${if (night) "dark" else "light"}",
            )
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] launcher icon sync failed: ${t.stackTraceToString()}",
            )
        }
    }

    companion object {
        /**
         * Keeps the dynamically registered receiver strongly reachable.
         */
        @Volatile
        private var pingReceiver: BroadcastReceiver? = null

        @Volatile
        private var lastLauncherNight: Boolean? = null

        @Volatile
        private var transparentShadePanel: Boolean = true

        @Volatile
        private var panelSettingObserver: ContentObserver? = null

        @Volatile
        private var vpnIconSettingObserver: ContentObserver? = null

        private val vpnBlockedSlotHosts = mutableListOf<Any>()

        private const val WHITE_COMPOSE = -4294967296L
        private const val BLACK_COMPOSE = -72057594037927936L

        @Volatile
        private var appContextRef: Context? = null

        @Volatile
        private var homePackage: String? = null

        @Volatile
        private var wallpaperLightBackground: Boolean = true

        @Volatile
        private var shadeForegroundLight: Boolean = false

        @Volatile
        private var dualShadeOn: Boolean = false

        @Volatile
        private var lastForegroundCheck: Long = 0L

        @Volatile
        private var loggedTaskLookupFailure: Boolean = false

        @Volatile
        private var wallpaperListener: WallpaperManager.OnColorsChangedListener? = null

        @Volatile
        private var foregroundTicker: Runnable? = null

        @Volatile
        private var foregroundHandler: Handler? = null

        @Volatile
        private var lastForegroundDecisionKey: String? = null

        @Volatile
        private var headerForegroundState: Any? = null

        @Volatile
        private var loggedHeaderStateFailure: Boolean = false

        @Volatile
        private var loggedEditButtonFailure: Boolean = false

        @Volatile
        private var loggedUnavailableTileFailure: Boolean = false

        @Volatile
        private var measuredBackgroundLight: Boolean? = null

        @Volatile
        private var lastShadeSeenAt: Long = 0L

        @Volatile
        private var lastSampleAttemptAt: Long = 0L

        @Volatile
        private var lastKeyguardForSample: Boolean? = null

        private val samplingInProgress = AtomicBoolean(false)

        @Volatile
        private var imageCaptureInstance: Any? = null

        @Volatile
        private var captureDisplayMethod: Method? = null

        @Volatile
        private var loggedSampleResult: Boolean = false

        @Volatile
        private var loggedSampleError: Boolean = false

        private val sectionLabels = WeakHashMap<TextView, Int>()
        private val sectionButtons = WeakHashMap<ImageView, ColorStateList?>()
        private val pageIndicators = WeakHashMap<View, Unit>()
    }
}

/**
 * Reads the same Compose state that ShadeConfigRepository exposes. Reading the
 * MutableState objects (rather than only querying SettingsProvider) is important:
 * the snapshotFlow lambdas observe these reads and emit new Single/Dual modes as
 * soon as the setting or configuration changes.
 */
private class ShadeStateAccess(classLoader: ClassLoader) {
    val implClass: Class<*> = XposedHelpers.findClass(
        "com.android.systemui.shade.domain.interactor.ShadeModeInteractorImpl",
        classLoader,
    )
    private val repoClass = XposedHelpers.findClass(
        "com.android.systemui.shade.data.repository.ShadeConfigRepository",
        classLoader,
    )
    private val stateClass = XposedHelpers.findClass(
        "androidx.compose.runtime.State",
        classLoader,
    )
    private val valueMethod: Method = stateClass.getMethod("getValue").apply {
        isAccessible = true
    }

    private val repoField: Field = implClass.getDeclaredField("shadeConfigRepository").apply {
        isAccessible = true
    }
    private val fullWidthState: Field = field("isFullWidthShade\$delegate")
    private val defaultState: Field = field("isDualShadeEnabledByDefault\$delegate")
    private val settingState: Field = field("isDualShadeSettingEnabled\$delegate")
    private val useSettingState: Field = field("useDualShadeSetting\$delegate")
    private val legacySplitState: Field = field("legacyUseSplitShade\$delegate")

    private val dualClass = XposedHelpers.findClass(
        "com.android.systemui.shade.shared.model.ShadeMode\$Dual",
        classLoader,
    )
    private val singleClass = XposedHelpers.findClass(
        "com.android.systemui.shade.shared.model.ShadeMode\$Single",
        classLoader,
    )
    private val splitClass = XposedHelpers.findClass(
        "com.android.systemui.shade.shared.model.ShadeMode\$Split",
        classLoader,
    )
    private val dualInstance = XposedHelpers.getStaticObjectField(dualClass, "INSTANCE")
    private val singleInstance = XposedHelpers.getStaticObjectField(singleClass, "INSTANCE")
    private val splitInstance = XposedHelpers.getStaticObjectField(splitClass, "INSTANCE")

    private fun field(name: String): Field = repoClass.getDeclaredField(name).apply {
        isAccessible = true
    }

    private fun readState(field: Field, repo: Any): Boolean {
        val state = field.get(repo) ?: return false
        return valueMethod.invoke(state) as? Boolean ?: false
    }

    private data class RepoState(
        val dualRequested: Boolean,
        val fullWidth: Boolean,
        val legacySplit: Boolean,
    )

    private fun read(impl: Any): RepoState {
        val repo = repoField.get(impl) ?: return RepoState(false, true, false)
        val useSetting = readState(useSettingState, repo)
        val dualRequested = if (useSetting) {
            readState(settingState, repo)
        } else {
            readState(defaultState, repo)
        }
        return RepoState(
            dualRequested = dualRequested,
            fullWidth = readState(fullWidthState, repo),
            legacySplit = readState(legacySplitState, repo),
        )
    }

    fun shadeMode(impl: Any, allowDual: Boolean): Any {
        val state = read(impl)
        return when {
            allowDual && state.dualRequested -> dualInstance
            state.legacySplit -> splitInstance
            else -> singleInstance
        }
    }

    fun isFullWidth(impl: Any, allowDual: Boolean): Boolean {
        val state = read(impl)
        return if (allowDual && state.dualRequested) {
            state.fullWidth
        } else {
            !state.legacySplit
        }
    }

    fun isDualNow(): Boolean {
        return try {
            dualInstance != null
        } catch (_: Throwable) {
            false
        }
    }
}
