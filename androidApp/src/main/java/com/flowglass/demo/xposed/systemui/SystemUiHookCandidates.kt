package com.flowglass.demo.xposed.systemui

import com.flowglass.demo.xposed.HookEventSource
import com.flowglass.demo.xposed.HookSpec
import com.flowglass.demo.xposed.SystemHookFamily

/**
 * Read-only SystemUI observation points.
 *
 * The class names are the public AOSP SystemUI names. OEM builds keep those names but may change
 * an overload (for example `QSTileImpl.click(View)` versus `click(Expandable)`), so every entry is
 * installed by method name and all overloads are observed. Only one entry per event is installed.
 */
internal object SystemUiHookCandidates {
    val qsTile = listOf(
        HookSpec(
            label = "systemui.qs.click",
            className = "com.android.systemui.qs.tileimpl.QSTileImpl",
            methodName = "click",
            source = HookEventSource.NONE,
            family = SystemHookFamily.QS_TILE,
            kind = SystemUiProtocol.KIND_QS_TILE,
        ),
    )

    /**
     * First installed entry wins. Both entries carry the same value: the controller's private
     * callback is the narrow point, and the manager's public fan-out method is the fallback for
     * builds that rename the private one.
     *
     * `setState` is deliberately not used: it is the `StatusBarState` machine, and
     * `StatusBarStateControllerImpl.isExpanded()` returns a flag that only the primary callback
     * updates. On a build where the primary method is missing, that fallback could therefore
     * never observe `expanded=true` and would emit a false `collapsed` on every state change.
     */
    val shade = listOf(
        HookSpec(
            label = "systemui.shade.fully-changed",
            className = "com.android.systemui.statusbar.StatusBarStateControllerImpl",
            methodName = "onShadeExpansionFullyChanged",
            source = HookEventSource.NONE,
            family = SystemHookFamily.SHADE,
            kind = SystemUiProtocol.KIND_SHADE,
        ),
        HookSpec(
            label = "systemui.shade.manager",
            className = "com.android.systemui.shade.ShadeExpansionStateManager",
            methodName = "onShadeExpansionFullyChanged",
            source = HookEventSource.NONE,
            family = SystemHookFamily.SHADE,
            kind = SystemUiProtocol.KIND_SHADE,
        ),
    )

    val keyguard = listOf(
        HookSpec(
            label = "systemui.keyguard.notify",
            className = "com.android.systemui.statusbar.policy.KeyguardStateControllerImpl",
            methodName = "notifyKeyguardState",
            source = HookEventSource.NONE,
            family = SystemHookFamily.KEYGUARD,
            kind = SystemUiProtocol.KIND_KEYGUARD,
        ),
    )

    val all: List<HookSpec> = qsTile + shade + keyguard

    /** Context bootstrap points; they never emit an event. */
    val bootstrap = listOf(
        HookSpec(
            label = "systemui.bootstrap.application",
            className = "com.android.systemui.SystemUIApplication",
            methodName = "onCreate",
            source = HookEventSource.NONE,
            family = SystemHookFamily.FOREGROUND,
            kind = SystemUiProtocol.TYPE_HELLO,
        ),
        HookSpec(
            label = "systemui.bootstrap.service",
            className = "com.android.systemui.SystemUIService",
            methodName = "onCreate",
            source = HookEventSource.NONE,
            family = SystemHookFamily.FOREGROUND,
            kind = SystemUiProtocol.TYPE_HELLO,
        ),
    )
}
