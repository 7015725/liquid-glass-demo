package com.flowglass.demo.system.a11y

/**
 * The whole "should the watchdog write this component back" decision, with no Android
 * dependency. The checked list is the source of truth: the system master switch is not consulted,
 * because turning off the only service also turns that switch off — and the user asked for checked
 * services to come back. Stopping is done by turning the keep-alive switch off in the app.
 */
internal object A11yEnforcePolicy {
    const val REASON_NOT_TARGET = "not_target"
    const val REASON_DISABLED = "disabled"
    const val REASON_ENABLED = "enabled"
    const val REASON_NOT_INSTALLED = "not_installed"
    const val REASON_APP_STOPPED = "app_stopped"
    const val REASON_THROTTLED = "throttled"

    const val THROTTLE_MS = 60_000L

    data class Decision(val enable: Boolean, val reason: String)

    fun decide(
        isTarget: Boolean,
        keepAliveEnabled: Boolean,
        componentEnabled: Boolean,
        installed: Boolean,
        appStopped: Boolean,
        lastAttemptAt: Long,
        now: Long,
        throttleMs: Long = THROTTLE_MS,
    ): Decision = when {
        !isTarget -> Decision(false, REASON_NOT_TARGET)
        !keepAliveEnabled -> Decision(false, REASON_DISABLED)
        componentEnabled -> Decision(false, REASON_ENABLED)
        !installed -> Decision(false, REASON_NOT_INSTALLED)
        appStopped -> Decision(false, REASON_APP_STOPPED)
        now - lastAttemptAt < throttleMs -> Decision(false, REASON_THROTTLED)
        else -> Decision(true, "")
    }
}
