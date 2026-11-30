package com.flowglass.demo.system.clipboard

import android.content.ClipData

// The wire key is also used by apps targeting Android versions before the SDK constant existed.
private const val SENSITIVE = "android.content.extra.IS_SENSITIVE"

/** Examine metadata only. Do not read a label, item, URI, or text to decide whether to keep it. */
internal fun ClipData.mayCaptureForHistory(): Boolean {
    return try {
        val description = description ?: return false
        val extras = description.extras ?: return true
        !extras.containsKey(SENSITIVE) || !extras.getBoolean(SENSITIVE, true)
    } catch (_: RuntimeException) {
        // Unreadable metadata cannot establish that this clip is safe to persist or forward.
        false
    }
}
