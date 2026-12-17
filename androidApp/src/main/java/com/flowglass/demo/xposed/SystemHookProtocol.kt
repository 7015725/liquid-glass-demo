package com.flowglass.demo.xposed

/**
 * Channel names shared by the LSPosed system-framework hook and the app process.
 * The hook only reads information and sends these explicit broadcasts; it never changes
 * system-server state.
 */
object SystemHookProtocol {
    const val APP_PACKAGE = "com.flowglass.demo"
    const val ACTION_STATE = "com.flowglass.demo.SYSTEM_HOOK_STATE"
    const val ACTION_CONFIG = "com.flowglass.demo.SYSTEM_HOOK_CONFIG"
    const val ACTION_LOADED = "com.flowglass.demo.SYSTEM_HOOK_LOADED"
    const val ACTION_FOREGROUND = "com.flowglass.demo.SYSTEM_FOREGROUND"
    const val ACTION_EVENT = "com.flowglass.demo.SYSTEM_EVENT"
    const val ACTION_HEARTBEAT = "com.flowglass.demo.SYSTEM_HOOK_HEARTBEAT"
    /**
     * Lightweight "the settings screen is visible" ping. It carries no state; the hook only uses
     * it to keep its liveness heartbeat running while someone is actually looking at it.
     */
    const val ACTION_WATCH = "com.flowglass.demo.SYSTEM_HOOK_WATCH"
    /** Runtime health from the hook: how many rules it holds and what it did with the last key. */
    const val ACTION_RUNTIME_STATUS = "com.flowglass.demo.SYSTEM_RUNTIME_STATUS"
    const val EXTRA_RUNTIME_RULES = "runtime_rules"
    const val EXTRA_RUNTIME_SYSTEM_RULES = "runtime_system_rules"
    const val EXTRA_RUNTIME_VERSION = "runtime_version"
    const val EXTRA_RUNTIME_KEY_AT = "runtime_key_at"
    const val EXTRA_RUNTIME_KEY_LABEL = "runtime_key_label"
    const val EXTRA_RUNTIME_RESULT = "runtime_result"
    /** Tells the hook that the rule snapshot changed and must be re-read. */
    const val ACTION_RULES_UPDATED = "com.flowglass.demo.SYSTEM_RULES_UPDATED"
    /**
     * Inline snapshot carried by [ACTION_RULES_UPDATED]. A modern (API 101+) hook cannot always
     * read the module's normal SharedPreferences, so the payload is delivered directly as well.
     * The extras use the same names as the preference keys.
     */
    const val EXTRA_RULES_JSON = "rules_json"
    const val EXTRA_RULES_HASH = "rules_hash"
    const val EXTRA_RULES_VERSION = "rules_version"
    /**
     * Fail-closed retirement channel. If the app cannot commit a new snapshot, it names the
     * system rules that must stop executing until a later publish succeeds. This is a separate
     * broadcast so a full/read-only prefs store cannot leave revoked actions alive.
     */
    const val ACTION_RETIRE = "com.flowglass.demo.SYSTEM_RULES_RETIRE"
    const val EXTRA_RULE_IDS = "rule_ids"
    /** Result of a rule the system side executed or refused; payload is one JSON extra. */
    const val ACTION_RESULT = "com.flowglass.demo.SYSTEM_RESULT"
    const val EXTRA_RESULT_JSON = "result_json"
    const val EXTRA_ENABLED = "enabled"
    const val EXTRA_APP_KNOWS_LOADED = "app_knows_loaded"
    const val EXTRA_PACKAGE = "package"
    const val EXTRA_USER = "user"
    const val EXTRA_TIME = "time"
    const val EXTRA_HOOKS = "hooks"
    const val EXTRA_FAMILIES = "families"
    /**
     * Subset of [EXTRA_FAMILIES] that comes from enabled trigger rules, without feature-owned
     * auxiliary families. The hook uses it to tell "the app is actually using system events"
     * apart from "clipboard archiving is on", so it can stop its heartbeat when nothing needs it.
     */
    const val EXTRA_TRIGGER_FAMILIES = "trigger_families"
    const val EXTRA_AVAILABLE_FAMILIES = "available_families"
    /**
     * Compact read-only per-candidate install report (`label=count;...`) for compatibility audit.
     * Older hooks do not send it; the app treats a missing report as "not collected".
     */
    const val EXTRA_CANDIDATE_REPORT = "candidate_report"
    /** Active hook bridge kind (`api102` or `classic`), used to report intercept capability. */
    const val EXTRA_BRIDGE_TYPE = "bridge_type"
    const val BRIDGE_API102 = "api102"
    const val BRIDGE_CLASSIC = "classic"
    const val EXTRA_WATCHED = "watched"
    const val EXTRA_WATCH_ALL_PROCESS = "watch_all_process"
    const val EXTRA_EVENT = "event"
    const val EXTRA_SEQ = "seq"
    /** Full activity class name carried by activity lifecycle and task-removal events. */
    const val EXTRA_ACTIVITY_CLASS = "activity_class"
    const val EXTRA_SHORTCUT_ID = "shortcut_id"
    const val EXTRA_PAYLOAD = "payload"
    /** Bitmask of screen edge/corner zones that should be consumed by the input filter. */
    const val EXTRA_GESTURE_ZONES = "gesture_zones"
    const val EXTRA_GESTURE_SEGMENTS = "gesture_segments"
    /** Per-axis edge band thickness, 0..1 of the display dimension. */
    const val EXTRA_GESTURE_THICKNESS = "gesture_thickness"
    /** Centered active edge length, 0..1 of the edge axis. */
    const val EXTRA_GESTURE_LENGTH = "gesture_length"
    const val EXTRA_CLIP_TEXT = "clip_text"
    const val EXTRA_CLIP_MIME = "clip_mime"
    const val EXTRA_CLIP_LABEL = "clip_label"
    const val EXTRA_CLIP_ORIGINAL_LENGTH = "clip_original_length"
    const val EXTRA_CLIP_TRUNCATED = "clip_truncated"

    /** Event names carried by [ACTION_EVENT]. */
    const val EVENT_FOREGROUND = "foreground"
    const val EVENT_PROCESS_STARTED = "process_started"
    const val EVENT_PROCESS_ENDED = "process_ended"
    const val EVENT_APP_CRASH = "app_crash"
    const val EVENT_APP_ANR = "app_anr"
    const val EVENT_KEYGUARD_LOCKED = "keyguard_locked"
    const val EVENT_KEYGUARD_UNLOCKED = "keyguard_unlocked"
    const val EVENT_MEDIA_PLAYING = "media_playing"
    const val EVENT_MEDIA_PAUSED = "media_paused"
    const val EVENT_MEDIA_STOPPED = "media_stopped"
    const val EVENT_FOREGROUND_SERVICE_STARTED = "foreground_service_started"
    const val EVENT_FOREGROUND_SERVICE_STOPPED = "foreground_service_stopped"
    const val EVENT_CLIPBOARD_CHANGED = "clipboard_changed"
    const val EVENT_ACTIVITY_STARTED = "activity_started"
    const val EVENT_ACTIVITY_STOPPED = "activity_stopped"
    const val EVENT_ACTIVITY_DESTROYED = "activity_destroyed"
    const val EVENT_TASK_REMOVED = "task_removed"
    const val EVENT_AUDIO_FOCUS_GAINED = "audio_focus_gained"
    const val EVENT_AUDIO_FOCUS_LOST = "audio_focus_lost"
    const val EVENT_IME_SHOWN = "ime_shown"
    const val EVENT_IME_HIDDEN = "ime_hidden"
    const val EVENT_BACK_NAV_START = "back_nav_start"
    const val EVENT_BACK_NAV_DONE = "back_nav_done"
    const val EVENT_SHORTCUT_STARTED = "shortcut_started"
    const val EVENT_GESTURE = "gesture"
    /** SystemUI-process events; they use the same ACTION_EVENT path as framework events. */
    const val EVENT_UI_QS_TILE = "ui_qs_tile"
    const val EVENT_UI_SHADE = "ui_shade"
    /** Extra marking a keyguard event as produced by the SystemUI hook instead of system_server. */
    const val EXTRA_EVENT_SOURCE = "event_source"
    const val EVENT_SOURCE_SYSTEM_UI = "system_ui"

    const val EXTRA_KEYS = "keys"
    const val EXTRA_KEY_CODE = "key_code"
    const val EXTRA_KEY_CODE2 = "key_code2"
    const val EXTRA_KEY_GESTURE = "key_gesture"
    const val EXTRA_KEY_PRESS = "key_press"
    const val EXTRA_KEY_LONG_PRESS_MS = "key_long_press_ms"
    const val EXTRA_KEY_MULTI_PRESS_MS = "key_multi_press_ms"

    /** Event names carried by [ACTION_EVENT] for the KEYS family. */
    const val EVENT_KEY_DOWN = "key_down"
    const val EVENT_KEY_GESTURE = "key_gesture"
    const val EVENT_KEY_COMBINE = "key_combine"

    /** Gesture tokens shared by the hook, the receiver and the service. */
    val KEY_GESTURES = setOf("press", "double", "triple", "long")

    const val PERMISSION = "com.flowglass.demo.permission.SYSTEM_HOOK"
    const val SYSTEM_RECEIVER = "com.flowglass.demo.system.trigger.SystemHookReceiver"

    /** Deterministic compact wire format for per-candidate hook counts (read-only metadata). */
    fun encodeCandidateCounts(counts: Map<String, Int>): String =
        counts.toSortedMap().entries.joinToString(";") { "${it.key}=${it.value}" }

    fun decodeCandidateCounts(raw: String?): Map<String, Int> {
        if (raw.isNullOrBlank()) return emptyMap()
        return raw.split(';').mapNotNull { part ->
            val separator = part.lastIndexOf('=')
            if (separator <= 0) return@mapNotNull null
            val label = part.substring(0, separator).trim()
            val count = part.substring(separator + 1).trim().toIntOrNull() ?: return@mapNotNull null
            if (label.isEmpty() || count < 0) null else label to count
        }.toMap()
    }
}
