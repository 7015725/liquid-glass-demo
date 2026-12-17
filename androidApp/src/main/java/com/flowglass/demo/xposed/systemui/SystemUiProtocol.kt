package com.flowglass.demo.xposed.systemui

import org.json.JSONObject

/**
 * Wire protocol between the SystemUI process and the app process.
 *
 * SystemUI runs as `android.uid.systemui`, so it cannot hold the app's signature permission. The
 * exported Binder service therefore validates the caller UID/package and an HMAC over the exact
 * body. The token only exists in app-private preferences and in the LSPosed remote preferences
 * group; it is never logged or broadcast.
 */
internal object SystemUiProtocol {
    const val APP_PACKAGE = "com.flowglass.demo"
    const val SYSTEM_UI_PACKAGE = "com.android.systemui"
    const val SERVICE_CLASS = "com.flowglass.demo.xposed.systemui.SystemUiEventService"

    const val PREFS = "system_ui_hook"
    const val KEY_ENABLED = "enabled"
    const val KEY_FAMILIES = "families"
    const val KEY_TOKEN = "token"
    const val KEY_LOADED = "loaded"
    const val KEY_HEARTBEAT = "heartbeat"
    const val KEY_HOOKS = "hooks"
    const val KEY_AVAILABLE_FAMILIES = "available_families"
    const val KEY_CANDIDATE_COUNTS = "candidate_hook_counts"
    const val KEY_BRIDGE_TYPE = "bridge_type"
    const val EXTRA_CANDIDATE_REPORT = "candidate_report"
    const val EXTRA_BRIDGE_TYPE = "bridge_type"

    /** App -> SystemUI nudge; the hook re-reads the prefs group on receipt. Carries no secret. */
    const val ACTION_CONFIG = "com.flowglass.demo.SYSTEM_UI_CONFIG"

    const val TYPE_HELLO = "hello"
    const val TYPE_HEARTBEAT = "heartbeat"
    const val TYPE_EVENT = "event"

    const val KIND_QS_TILE = "qs_tile"
    const val KIND_KEYGUARD = "keyguard"
    const val KIND_SHADE = "shade"

    const val VERSION = 1
    const val MAX_BODY_CHARS = 4 * 1024
    const val MAX_PACKET_CHARS = 8 * 1024
    const val MAX_CLOCK_SKEW_MS = 2 * 60_000L
}

internal data class SystemUiPacket(
    val type: String,
    val session: String,
    val seq: Long,
    val atEpochMs: Long,
    val kind: String = "",
    val label: String = "",
    val state: String = "",
    val hooks: Int = 0,
    val families: Int = 0,
    /** Compact read-only `label=count;...` candidate report; empty for older hooks. */
    val candidateReport: String = "",
    /** `api102` or `classic`; empty for older hooks. */
    val bridgeType: String = "",
)

internal object SystemUiPacketCodec {
    fun encodeBody(packet: SystemUiPacket): String = JSONObject()
        .put("v", SystemUiProtocol.VERSION)
        .put("type", packet.type)
        .put("session", packet.session)
        .put("seq", packet.seq)
        .put("at", packet.atEpochMs)
        .put("kind", packet.kind)
        .put("label", packet.label)
        .put("state", packet.state)
        .put("hooks", packet.hooks)
        .put("families", packet.families)
        .put("candidates", packet.candidateReport)
        .put("bridge", packet.bridgeType)
        .toString()

    fun decodeBody(text: String): SystemUiPacket {
        val json = JSONObject(text)
        require(json.optInt("v", 0) == SystemUiProtocol.VERSION) { "unsupported version" }
        return SystemUiPacket(
            type = json.optString("type"),
            session = json.optString("session"),
            seq = json.optLong("seq", 0L),
            atEpochMs = json.optLong("at", 0L),
            kind = json.optString("kind"),
            label = json.optString("label"),
            state = json.optString("state"),
            hooks = json.optInt("hooks", 0),
            families = json.optInt("families", 0),
            candidateReport = json.optString("candidates"),
            bridgeType = json.optString("bridge"),
        )
    }

    fun encodeEnvelope(body: String, mac: String): String = JSONObject()
        .put("body", body)
        .put("mac", mac)
        .toString()

    fun decodeEnvelope(text: String): Pair<String, String> {
        val json = JSONObject(text)
        return json.optString("body") to json.optString("mac")
    }
}
