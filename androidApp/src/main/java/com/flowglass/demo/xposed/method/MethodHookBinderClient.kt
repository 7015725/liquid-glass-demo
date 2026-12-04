package com.flowglass.demo.xposed.method

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import com.flowglass.engine.methodhook.MethodHookSpec
import com.flowglass.engine.methodhook.MethodHookWireEnvelope
import com.flowglass.engine.methodhook.MethodHookWireJson
import com.flowglass.engine.methodhook.MethodHookWirePacket
import java.security.SecureRandom
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Target-process side of the Binder channel. Packets are queued and sent off the hooked method's
 * thread; a connection failure never propagates into the target application. The App validates
 * the caller UID and the per-hook HMAC again, so a token leak in a shared-UID process is the only
 * accepted trust boundary.
 */
internal class MethodHookBinderClient(
    context: Context,
    private val packageName: String,
    private val userId: Int,
    private val processName: String,
    private val tokenFor: (String) -> String?,
) : MethodHookEmitter {
    private val appContext = context.applicationContext ?: context
    private val executor = methodHookSenderExecutor()
    private val session = randomSession()
    private val seq = AtomicLong(0L)
    private val greeted = linkedSetOf<String>()
    private var binder: IMethodHookEvent? = null
    // Sender-owned. A fresh identity per registration rejects callbacks queued for retired attempts.
    private var registered: Connection? = null
    private val outbox = MethodHookOutbox(send = ::send)
    private val binding = MethodHookBinding {
        val next = Connection()
        val didBind = runCatching {
            appContext.bindService(
                Intent().setComponent(ComponentName(MODULE_PACKAGE, SERVICE_CLASS)),
                next,
                Context.BIND_AUTO_CREATE,
            )
        }.getOrDefault(false)
        if (didBind) registered = next
        // Even an unsuccessful bind can have allocated a framework-side dispatcher.
        else unbind(next)
        didBind
    }

    private fun unbind(connection: Connection) {
        runCatching { appContext.unbindService(connection) }
    }

    private inner class Connection : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            executor.execute {
                if (registered !== this) return@execute
                binder = service?.let { IMethodHookEvent.Stub.asInterface(it) }
                greeted.clear()
                if (binder != null) outbox.drain()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            executor.execute {
                if (registered !== this) return@execute
                // Android can reconnect this registration; do not bind again or drop pending data.
                binder = null
                greeted.clear()
            }
        }

        override fun onBindingDied(name: ComponentName?) {
            executor.execute {
                if (registered !== this) return@execute
                registered = null
                binder = null
                greeted.clear()
                outbox.clear()
                binding.reset()
                unbind(this)
                binding.ensure()
            }
        }
    }

    override fun emit(
        spec: MethodHookSpec,
        type: String,
        variables: Map<String, String>,
        status: String?,
        detail: String?,
    ) {
        val token = tokenFor(spec.id) ?: return
        executor.execute {
            enqueue(spec, token, type, variables, status, detail)
        }
    }

    private fun enqueue(
        spec: MethodHookSpec,
        token: String,
        type: String,
        variables: Map<String, String>,
        status: String?,
        detail: String?,
    ) {
        val now = System.currentTimeMillis()
        val envelope = MethodHookWireEnvelope(
            hookId = spec.id,
            packageName = packageName,
            userId = userId,
            processName = processName,
            session = session,
            seq = if (type == MethodHookWireEnvelope.TYPE_HELLO) 0L else seq.incrementAndGet(),
            timestamp = now,
            type = type,
            variables = variables,
            status = status,
            detail = detail?.take(300),
        )
        val isHello = type == MethodHookWireEnvelope.TYPE_HELLO
        outbox.add(encode(envelope, token), spec.id, isHello, beforeSend = {
            if (binder == null) false
            else if (isHello || spec.id in greeted) true
            else {
                // Put hello before the first queued packet, with that packet's timestamp so the
                // receiver does not reject retained data as older than its new session.
                val hello = envelope.copy(
                    seq = 0L, type = MethodHookWireEnvelope.TYPE_HELLO,
                    variables = emptyMap(), status = null, detail = null,
                )
                send(encode(hello, token)).also { if (it) greeted.add(spec.id) }
            }
        })
        binding.ensure()
        outbox.drain()
    }

    private fun encode(envelope: MethodHookWireEnvelope, token: String): String {
        val body = MethodHookWireJson.encodeEnvelope(envelope)
        val mac = MethodHookHmac.sign(token, body)
        return MethodHookWireJson.encodePacket(MethodHookWirePacket(envelope.hookId, body, mac))
    }

    private fun send(packet: String): Boolean =
        binder?.let { runCatching { it.send(packet) }.getOrDefault(false) } ?: false

    private fun randomSession(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val MODULE_PACKAGE = "com.flowglass.demo"
        const val SERVICE_CLASS = "com.flowglass.demo.xposed.method.MethodHookEventService"
    }
}

/**
 * 单线程发送器，但队列必须有界：hook 回调在目标应用的主线程/工作线程上，不能阻塞，
 * 所以队列满时丢最旧的待发送任务。此前用的是无界的
 * newSingleThreadExecutor，宿主不可用时可以把目标进程内存吃光。
 */
internal fun methodHookSenderExecutor(): ThreadPoolExecutor = ThreadPoolExecutor(
    1,
    1,
    0L,
    TimeUnit.MILLISECONDS,
    ArrayBlockingQueue(METHOD_HOOK_QUEUE_CAPACITY),
    { runnable -> Thread(runnable, "FlowGlassMethodHookSender").apply { isDaemon = true } },
    ThreadPoolExecutor.DiscardOldestPolicy(),
)

internal const val METHOD_HOOK_QUEUE_CAPACITY = 256
