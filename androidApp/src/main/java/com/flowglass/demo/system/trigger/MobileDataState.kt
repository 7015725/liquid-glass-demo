package com.flowglass.demo.system.trigger

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import android.telephony.TelephonyManager

/**
 * Mobile-data state for `trigger.mobile_data`.
 *
 * `TelephonyManager#isDataEnabled` requires `READ_PHONE_STATE`. Without the grant the call throws
 * `SecurityException`; that is not a failure, it just means the user-facing
 * `Settings.Global.mobile_data` switch is the best available source, and reading it needs no
 * runtime permission. The fallback must sit *outside* the first [runCatching]: a fallback inside
 * the same lambda is skipped when the exception is thrown, which silently turns the condition into
 * "unknown" on every device that never granted the permission.
 */
@SuppressLint("MissingPermission") // Guarded by runCatching; the fallback covers the denial.
internal fun readMobileDataState(context: Context): Boolean? = resolveMobileDataState(
    readTelephony = {
        @Suppress("DEPRECATION")
        context.getSystemService(TelephonyManager::class.java)?.isDataEnabled
    },
    readSettings = { mobileDataFromSettings(context) },
)

/**
 * Ordering contract: telephony wins when it can answer, otherwise the settings switch. Split out
 * so the ordering itself is testable without forging a permission denial.
 */
internal fun resolveMobileDataState(
    readTelephony: () -> Boolean?,
    readSettings: () -> Boolean?,
): Boolean? = runCatching(readTelephony).getOrNull() ?: runCatching(readSettings).getOrNull()

/** `mobile_data` is 1/0 on AOSP; a missing or negative value means "unknown", not "disabled". */
internal fun mobileDataFromSettings(context: Context): Boolean? = runCatching {
    Settings.Global.getInt(context.contentResolver, "mobile_data", -1)
        .takeIf { it >= 0 }
        ?.let { it != 0 }
}.getOrNull()
