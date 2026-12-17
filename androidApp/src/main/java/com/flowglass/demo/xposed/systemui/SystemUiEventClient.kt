package com.flowglass.demo.xposed.systemui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import com.flowglass.demo.xposed.HookEvent
import com.flowglass.demo.xposed.HookFailureGuard
import com.flowglass.demo.xposed.method.MethodHookHmac
import java.util.ArrayDeque
import java.util.UUID

/**
 * SystemUI-side transport. It never talks to system_server: it binds to the app's exported,
 * HMAC-validated Binder and sends bounded event packets. All work happens on a dedicated thread so
 * a slow app process cannot block the QS/status-bar callback that produced the event.
 */
internal class SystemUiEventClient(
    context: Context,
    private val log: (String) -> Unit,
    private val config: () -> Config,
    private val stats: () -> Stats,
) {
    internal data class Config(
        val enabled: Boolean,
        val token: String,
        val families: Int,
    )

    internal data class Stats(
        val hooks: Int,
        val availableFamilies: Int,
        val candidateReport: String = "",
        val bridgeType: String = "",
    )

    private val appContext = context.applicationContext ?: context
    private val lock = Any()
    private val pending = ArrayDeque<HookEvent>(QUEUE_CAPACITY)
    private var session = UUID.randomUUID().toString()
    private var seq = 0L
    private var binder: ISystemUiEvent? = null
    private var binding = false
    private var lastBindAttempt = -REBIND_DELAY_MS
    private val worker = HandlerThread("FlowGlass-SystemUI").apply { start() }
    private val handler = Handler(worker.looper)
    private val heartbeatTask = object : Runnable {
        override fun run() {
            HookFailureGuard.run("systemui heartbeat", log) { sendHeartbeat() }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val target = ISystemUiEvent.Stub.asInterface(service)
            synchronized(lock) {
                binder = target
                binding = false
            }
            log("systemui binder connected")
            handler.post {
                sendHello()
                scheduleHeartbeat()
            }
            scheduleDrain()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            synchronized(lock) { binder = null }
            cancelHeartbeat()
            log("systemui binder disconnected; rebinding")
            scheduleRebind()
        }

        override fun onBindingDied(name: ComponentName?) {
            synchronized(lock) {
                binder = null
                binding = false
            }
            cancelHeartbeat()
            scheduleRebind()
        }
    }

    fun onConfigChanged() {
        val current = config()
        if (!current.enabled || current.token.isBlank()) {
            synchronized(lock) { pending.clear() }
            cancelHeartbeat()
            return
        }
        ensureBound()
        scheduleDrain()
    }

    fun send(event: HookEvent) {
        val current = config()
        if (!current.enabled) return
        synchronized(lock) {
            if (pending.size >= QUEUE_CAPACITY) pending.removeFirst()
            pending.addLast(event)
        }
        ensureBound()
        scheduleDrain()
    }

    fun close() {
        cancelHeartbeat()
        runCatching { appContext.unbindService(connection) }
        synchronized(lock) { binder = null }
        worker.quitSafely()
    }

    private fun ensureBound() {
        val current = config()
        if (!current.enabled || current.token.isBlank()) return
        var shouldBind = false
        synchronized(lock) {
            if (binder != null || binding) return
            val now = SystemClock.elapsedRealtime()
            if (now - lastBindAttempt < REBIND_DELAY_MS) return
            lastBindAttempt = now
            binding = true
            shouldBind = true
        }
        if (!shouldBind) return
        var started = false
        try {
            HookFailureGuard.run("bind systemui app service", log) {
                val intent = Intent().setComponent(
                    ComponentName(SystemUiProtocol.APP_PACKAGE, SystemUiProtocol.SERVICE_CLASS),
                )
                val accepted = appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
                started = accepted
                if (!accepted) {
                    log("systemui bindService returned false")
                }
            }
        } finally {
            if (!started) {
                synchronized(lock) { binding = false }
            }
        }
    }

    private fun scheduleRebind() {
        handler.postDelayed({ ensureBound() }, REBIND_DELAY_MS)
    }

    private fun scheduleDrain() {
        handler.post {
            HookFailureGuard.run("drain systemui events", log) { drain() }
        }
    }

    private fun drain() {
        val target = synchronized(lock) { binder } ?: return
        while (true) {
            val event = synchronized(lock) { pending.pollFirst() } ?: return
            if (!sendEvent(target, event)) {
                synchronized(lock) {
                    if (pending.size >= QUEUE_CAPACITY) pending.removeFirst()
                    pending.addFirst(event)
                }
                return
            }
        }
    }

    private fun sendHello() {
        val target = synchronized(lock) { binder } ?: return
        val current = config()
        if (current.token.isBlank()) return
        // Every (re)connection must use a fresh session and reset seq so the receiver's
        // seenSessions replay guard accepts the new handshake and subsequent events.
        session = UUID.randomUUID().toString()
        seq = 0L
        val stats = stats()
        val packet = SystemUiPacket(
            type = SystemUiProtocol.TYPE_HELLO,
            session = session,
            seq = 0L,
            atEpochMs = System.currentTimeMillis(),
            hooks = stats.hooks,
            families = stats.availableFamilies,
            candidateReport = stats.candidateReport,
            bridgeType = stats.bridgeType,
        )
        sendPacket(target, packet, current.token)
    }

    private fun scheduleHeartbeat() {
        handler.removeCallbacks(heartbeatTask)
        handler.postDelayed(heartbeatTask, HEARTBEAT_INTERVAL_MS)
    }

    private fun cancelHeartbeat() {
        handler.removeCallbacks(heartbeatTask)
    }

    private fun sendHeartbeat() {
        val target = synchronized(lock) { binder } ?: return
        val current = config()
        if (!current.enabled || current.token.isBlank()) return
        val stats = stats()
        val packet = SystemUiPacket(
            type = SystemUiProtocol.TYPE_HEARTBEAT,
            session = session,
            seq = ++seq,
            atEpochMs = System.currentTimeMillis(),
            hooks = stats.hooks,
            families = stats.availableFamilies,
            candidateReport = stats.candidateReport,
            bridgeType = stats.bridgeType,
        )
        if (sendPacket(target, packet, current.token)) {
            scheduleHeartbeat()
        }
    }

    private fun sendEvent(target: ISystemUiEvent, event: HookEvent): Boolean {
        val current = config()
        if (current.token.isBlank()) return false
        val stats = stats()
        val packet = SystemUiPacket(
            type = SystemUiProtocol.TYPE_EVENT,
            session = session,
            seq = ++seq,
            atEpochMs = event.atEpochMs,
            kind = kindOf(event),
            label = event.label.orEmpty().take(MAX_LABEL_CHARS),
            state = stateOf(event),
            hooks = stats.hooks,
            families = stats.availableFamilies,
        )
        return sendPacket(target, packet, current.token)
    }

    private fun sendPacket(target: ISystemUiEvent, packet: SystemUiPacket, token: String): Boolean {
        return runCatching {
            val body = SystemUiPacketCodec.encodeBody(packet)
            if (body.length > SystemUiProtocol.MAX_BODY_CHARS) return false
            val envelope = SystemUiPacketCodec.encodeEnvelope(body, MethodHookHmac.sign(token, body))
            target.send(envelope)
        }.onFailure {
            log("systemui send failed: ${it.javaClass.simpleName}")
            synchronized(lock) { binder = null }
            scheduleRebind()
        }.getOrDefault(false)
    }

    private fun kindOf(event: HookEvent): String = when (event.family) {
        com.flowglass.demo.xposed.SystemHookFamily.QS_TILE -> SystemUiProtocol.KIND_QS_TILE
        com.flowglass.demo.xposed.SystemHookFamily.SHADE -> SystemUiProtocol.KIND_SHADE
        else -> SystemUiProtocol.KIND_KEYGUARD
    }

    private fun stateOf(event: HookEvent): String = when (event.kind) {
        "keyguard_locked" -> "locked"
        "keyguard_unlocked" -> "unlocked"
        else -> event.payload.orEmpty()
    }

    private companion object {
        const val QUEUE_CAPACITY = 64
        const val REBIND_DELAY_MS = 2_000L
        const val HEARTBEAT_INTERVAL_MS = 30_000L
        const val MAX_LABEL_CHARS = 256
    }
}
