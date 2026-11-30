package com.flowglass.demo.system.a11y

/**
 * The whole "should the watchdog write this component back" decision, with no Android
 * dependency. The checked list is the only source of truth: there is no master-switch input at
 * all, because the system switch turns itself off when the only service is unchecked, and turning
 * it off must not silently stop the keep-alive.
 */
internal object A11yEnforcePolicy {
    const val REASON_NOT_TARGET = "not_target"
    const val REASON_ENABLED = "enabled"
    const val REASON_NOT_INSTALLED = "not_installed"
    const val REASON_APP_STOPPED = "app_stopped"
    const val REASON_THROTTLED = "throttled"

    const val THROTTLE_MS = 60_000L

    data class Decision(val enable: Boolean, val reason: String)

    fun decide(
        isTarget: Boolean,
        componentEnabled: Boolean,
        installed: Boolean,
        appStopped: Boolean,
        lastAttemptAt: Long,
        now: Long,
        throttleMs: Long = THROTTLE_MS,
    ): Decision = when {
        !isTarget -> Decision(false, REASON_NOT_TARGET)
        componentEnabled -> Decision(false, REASON_ENABLED)
        !installed -> Decision(false, REASON_NOT_INSTALLED)
        appStopped -> Decision(false, REASON_APP_STOPPED)
        now - lastAttemptAt < throttleMs -> Decision(false, REASON_THROTTLED)
        else -> Decision(true, "")
    }
}
