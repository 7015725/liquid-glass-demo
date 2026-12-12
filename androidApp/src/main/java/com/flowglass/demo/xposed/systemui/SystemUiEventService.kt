package com.flowglass.demo.xposed.systemui

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.flowglass.demo.system.SystemUiSettings
import com.flowglass.demo.system.trigger.SystemHookReceiver
import com.flowglass.demo.system.trigger.TriggerService
import com.flowglass.demo.xposed.HookFailureGuard
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.demo.xposed.SystemHookProtocol
import com.flowglass.demo.xposed.method.MethodHookHmac

/**
 * Exported on purpose: SystemUI runs as `android.uid.systemui` and cannot hold the app's signature
 * permission. The Binder validates the caller package/UID, the HMAC and the session/sequence
 * before parsing or dispatching anything. It exposes only this one method.
 */
class SystemUiEventService : Service() {
    private val limiter = SystemUiIngressLimiter()
    private val verifier by lazy {
        SystemUiEventVerifier(
            tokenProvider = { SystemUiSettings.token(this) },
            onHello = { hooks, families ->
                SystemUiSettings.markLoaded(this, hooks, families)
                SystemUiSettings.markHeartbeat(this, hooks, families)
            },
            onHeartbeat = { hooks, families ->
                SystemUiSettings.markHeartbeat(this, hooks, families)
            },
            onEvent = { packet ->
                SystemUiEventSink.dispatch(this, packet)
            },
        )
    }

    private val binder = object : ISystemUiEvent.Stub() {
        override fun send(packet: String?): Boolean {
            if (packet == null || packet.length > SystemUiProtocol.MAX_PACKET_CHARS) return true
            return try {
                val uid = Binder.getCallingUid()
                val packages = packageManager.getPackagesForUid(uid)?.toSet().orEmpty()
                if (SystemUiProtocol.SYSTEM_UI_PACKAGE !in packages) {
                    Log.w(TAG, "rejected systemui packet from uid=$uid packages=$packages")
                    return true
                }
                if (!limiter.tryAcquire()) {
                    Log.w(TAG, "systemui packet rate limited uid=$uid")
                    return true
                }
                when (val result = verifier.verify(packet)) {
                    is SystemUiVerification.Accepted -> true
                    is SystemUiVerification.Rejected -> {
                        Log.w(TAG, "rejected systemui packet: ${result.reason.take(120)}")
                        !result.retryable
                    }
                }
            } catch (failure: Throwable) {
                Log.w(TAG, "systemui packet failed: ${failure.javaClass.simpleName}")
                false
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // The token is created when the user enables the switch, before SystemUI can bind. Do not
        // generate one here: a second token racing the first would make the hook's HMAC fail.
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private companion object {
        const val TAG = "FlowGlass/SystemUI"
    }
}

internal sealed interface SystemUiVerification {
    data object Accepted : SystemUiVerification
    data class Rejected(val reason: String, val retryable: Boolean = false) : SystemUiVerification
}

/**
 * Validates one self-contained packet. The HMAC covers the exact body string; the sequence is
 * monotonic per SystemUI process session, so a replayed packet cannot execute a trigger twice.
 */
internal class SystemUiEventVerifier(
    private val tokenProvider: () -> String?,
    private val onHello: (hooks: Int, families: Int) -> Unit,
    private val onHeartbeat: (hooks: Int, families: Int) -> Unit,
    private val onEvent: (SystemUiPacket) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var session: String? = null
    private var lastSeq = 0L
    private var lastHelloAt = 0L
    private val seenSessions = LinkedHashSet<String>()

    @Synchronized
    fun verify(packetText: String): SystemUiVerification {
        val (body, mac) = runCatching { SystemUiPacketCodec.decodeEnvelope(packetText) }
            .getOrElse { return SystemUiVerification.Rejected("packet 不是合法 JSON") }
        if (body.isEmpty() || body.length > SystemUiProtocol.MAX_BODY_CHARS) {
            return SystemUiVerification.Rejected("body 过大或为空")
        }
        val token = tokenProvider()
            ?: return SystemUiVerification.Rejected("没有 SystemUI token", retryable = true)
        if (token.isBlank() || !MethodHookHmac.verify(token, body, mac)) {
            return SystemUiVerification.Rejected("HMAC 校验失败")
        }
        val packet = runCatching { SystemUiPacketCodec.decodeBody(body) }
            .getOrElse { return SystemUiVerification.Rejected("body 不是合法 JSON") }
        if (packet.session.isBlank()) return SystemUiVerification.Rejected("session 为空")
        val now = clock()
        if (packet.atEpochMs <= 0L ||
            packet.atEpochMs > now + SystemUiProtocol.MAX_CLOCK_SKEW_MS ||
            packet.atEpochMs < now - SystemUiProtocol.MAX_CLOCK_SKEW_MS
        ) {
            return SystemUiVerification.Rejected("时间戳超出允许范围")
        }
        return when (packet.type) {
            SystemUiProtocol.TYPE_HELLO -> {
                if (packet.session in seenSessions || packet.atEpochMs < lastHelloAt) {
                    return SystemUiVerification.Rejected("HELLO 重放或过旧")
                }
                if (seenSessions.size >= MAX_SEEN_SESSIONS) {
                    seenSessions.iterator().let { it.next(); it.remove() }
                }
                seenSessions += packet.session
                session = packet.session
                lastSeq = 0L
                lastHelloAt = packet.atEpochMs
                onHello(packet.hooks.coerceIn(0, 64), packet.families)
                SystemUiVerification.Accepted
            }
            SystemUiProtocol.TYPE_HEARTBEAT -> {
                if (session != packet.session) {
                    return SystemUiVerification.Rejected("session 不匹配")
                }
                if (packet.seq <= lastSeq) return SystemUiVerification.Rejected("seq 重复或倒退")
                lastSeq = packet.seq
                onHeartbeat(packet.hooks.coerceIn(0, 64), packet.families)
                SystemUiVerification.Accepted
            }
            SystemUiProtocol.TYPE_EVENT -> {
                if (session != packet.session) {
                    return SystemUiVerification.Rejected("session 不匹配")
                }
                if (packet.seq <= lastSeq) return SystemUiVerification.Rejected("seq 重复或倒退")
                if (packet.kind !in ALLOWED_KINDS) {
                    return SystemUiVerification.Rejected("未知事件类型")
                }
                if (packet.label.length > MAX_LABEL_CHARS || packet.state.length > MAX_STATE_CHARS) {
                    return SystemUiVerification.Rejected("字段过长")
                }
                lastSeq = packet.seq
                onHeartbeat(packet.hooks.coerceIn(0, 64), packet.families)
                onEvent(packet)
                SystemUiVerification.Accepted
            }
            else -> SystemUiVerification.Rejected("未知包类型")
        }
    }

    private companion object {
        const val MAX_LABEL_CHARS = 256
        const val MAX_STATE_CHARS = 32
        const val MAX_SEEN_SESSIONS = 32
        val ALLOWED_KINDS = setOf(
            SystemUiProtocol.KIND_QS_TILE,
            SystemUiProtocol.KIND_KEYGUARD,
            SystemUiProtocol.KIND_SHADE,
        )
    }
}

/** Converts a validated SystemUI packet back into the app's existing trigger event pipeline. */
internal object SystemUiEventSink {
    fun dispatch(context: Context, packet: SystemUiPacket) {
        // A packet may have been queued just before the switch went off; do not dispatch it.
        if (!SystemUiSettings.isEnabled(context)) return
        when (packet.kind) {
            SystemUiProtocol.KIND_QS_TILE -> {
                if (!hasFamily(context, SystemHookFamily.QS_TILE)) return
                val label = packet.label.trim()
                if (label.isEmpty()) return
                val state = packet.state.trim()
                if (state in setOf("active", "inactive", "unavailable")) {
                    com.flowglass.demo.system.trigger.SystemEventCache.recordSystemUi(
                        SystemHookProtocol.EVENT_UI_QS_TILE,
                        "$label|$state",
                        packet.atEpochMs,
                    )
                }
                send(context, SystemHookProtocol.EVENT_UI_QS_TILE, packet.atEpochMs) {
                    putExtra(SystemHookProtocol.EXTRA_PAYLOAD, label)
                    putExtra(SystemHookProtocol.EXTRA_TIME, packet.atEpochMs)
                    putExtra(SystemHookProtocol.EXTRA_EVENT_SOURCE, SystemHookProtocol.EVENT_SOURCE_SYSTEM_UI)
                }
            }
            SystemUiProtocol.KIND_SHADE -> {
                if (!hasFamily(context, SystemHookFamily.SHADE)) return
                if (packet.state !in setOf("expanded", "collapsed")) return
                send(context, SystemHookProtocol.EVENT_UI_SHADE, packet.atEpochMs) {
                    putExtra(SystemHookProtocol.EXTRA_PAYLOAD, packet.state)
                    putExtra(SystemHookProtocol.EXTRA_TIME, packet.atEpochMs)
                    putExtra(SystemHookProtocol.EXTRA_EVENT_SOURCE, SystemHookProtocol.EVENT_SOURCE_SYSTEM_UI)
                }
            }
            SystemUiProtocol.KIND_KEYGUARD -> {
                if (!hasFamily(context, SystemHookFamily.KEYGUARD)) return
                val event = when (packet.state) {
                    "locked" -> SystemHookProtocol.EVENT_KEYGUARD_LOCKED
                    "unlocked" -> SystemHookProtocol.EVENT_KEYGUARD_UNLOCKED
                    else -> return
                }
                send(context, event, packet.atEpochMs) {
                    putExtra(SystemHookProtocol.EXTRA_TIME, packet.atEpochMs)
                    putExtra(SystemHookProtocol.EXTRA_EVENT_SOURCE, SystemHookProtocol.EVENT_SOURCE_SYSTEM_UI)
                }
            }
        }
    }

    private fun hasFamily(context: Context, family: SystemHookFamily): Boolean =
        SystemUiSettings.families(context) and family.mask != 0

    private fun send(
        context: Context,
        event: String,
        atEpochMs: Long,
        configure: Intent.() -> Unit,
    ) {
        HookFailureGuard.run("dispatch systemui $event", { Log.w(TAG, it) }) {
            SystemHookReceiver().startOrQueue(
                context = context,
                action = TriggerService.ACTION_SYSTEM_EVENT,
                occurredAtEpochMs = atEpochMs,
                configure = {
                    putExtra(SystemHookProtocol.EXTRA_EVENT, event)
                    configure()
                },
            )
        }
    }

    private const val TAG = "FlowGlass/SystemUI"
}

/** Crude per-process budget; a broken SystemUI hook must not flood the app's Binder. */
internal class SystemUiIngressLimiter(
    private val maxPerMinute: Int = 300,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val timestamps = ArrayDeque<Long>()

    @Synchronized
    fun tryAcquire(): Boolean {
        val now = clock()
        while (timestamps.isNotEmpty() && now - timestamps.first() > WINDOW_MS) {
            timestamps.removeFirst()
        }
        if (timestamps.size >= maxPerMinute) return false
        timestamps.addLast(now)
        return true
    }

    private companion object {
        const val WINDOW_MS = 60_000L
    }
}
