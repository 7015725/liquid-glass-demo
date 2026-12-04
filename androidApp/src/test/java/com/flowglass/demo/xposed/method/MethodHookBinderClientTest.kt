package com.flowglass.demo.xposed.method

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import com.flowglass.engine.methodhook.MethodHookSpec
import com.flowglass.engine.methodhook.MethodHookWireEnvelope

import com.flowglass.engine.methodhook.MethodHookWireEnvelope.Companion.TYPE_HELLO
import com.flowglass.engine.methodhook.MethodHookWireJson
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class MethodHookBinderClientTest {
    private val component = ComponentName(
        "com.flowglass.demo", "com.flowglass.demo.xposed.method.MethodHookEventService",
    )
    private val spec = MethodHookSpec(
        id = "fixture-hook", packageName = "com.example.fixture", className = "Fixture", methodName = "run",
    )

    // Drive only actual registered callbacks. No call is delegated to Android's binding service.
    private inner class LocalBinding : ContextWrapper(RuntimeEnvironment.getApplication()) {
        val attempts = mutableListOf<ServiceConnection>()
        val operations = mutableListOf<String>()
        var rejectNext = false
        override fun getApplicationContext(): Context = this

        override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
            check(service.component == component && flags == BIND_AUTO_CREATE)
            attempts += conn
            operations += "bind"
            return (!rejectNext).also { rejectNext = false }
        }

        override fun unbindService(conn: ServiceConnection) {
            operations += "unbind:${attempts.indexOf(conn)}"
        }
    }

    // Real local AIDL binder and receiver replay guard; no external process or target app.
    private class Peer : IMethodHookEvent.Stub() {
        private val guard = MethodHookReplayGuard()
        val attempts = mutableListOf<String>()
        val delivered = mutableListOf<String>()
        var rejectData = false
        var deferHello = false

        override fun send(packet: String): Boolean {
            val body = MethodHookWireJson.decodePacket(packet).body
            val e = MethodHookWireJson.decodeEnvelope(body)
            val key = MethodHookReplayGuard.Key(e.hookId, e.packageName, e.userId, e.processName)
            val payload = e.variables["fixture"].orEmpty()
            attempts += if (e.type == TYPE_HELLO) TYPE_HELLO else payload
            if (e.type == TYPE_HELLO) {
                if (deferHello) return false
                guard.hello(key, e.session, e.timestamp)
            } else {
                if (rejectData) return false
                if (guard.accept(key, e.session, e.seq, e.timestamp)) delivered += payload
            }
            return true
        }
    }

    private fun withClient(block: (LocalBinding, MethodHookBinderClient, ThreadPoolExecutor) -> Unit) {
        val context = LocalBinding()
        val client = MethodHookBinderClient(context, spec.packageName, 0, "fixture") { "synthetic" }
        val executor = MethodHookBinderClient::class.java.getDeclaredField("executor").let {
            it.isAccessible = true
            it.get(client) as ThreadPoolExecutor
        }
        try {
            block(context, client, executor)
        } finally {
            executor.shutdownNow()
        }
    }

    private fun ThreadPoolExecutor.idle() {
        submit {}.get(3, TimeUnit.SECONDS)
    }

    private fun MethodHookBinderClient.emit(name: String) {
        emit(spec, MethodHookWireEnvelope.TYPE_EVENT, mapOf("fixture" to name), null, null)
    }

    @Test
    fun connectedAndTemporarilyDisconnectedNeverBindAgain() = withClient { context, client, worker ->
        client.emit("first")
        worker.idle()
        val connection = context.attempts.single()
        val first = Peer()
        connection.onServiceConnected(component, first)
        worker.idle()
        assertEquals(listOf("first"), first.delivered)
        client.emit("while-connected")
        worker.idle()
        connection.onServiceDisconnected(component)
        worker.idle()
        client.emit("while-disconnected")
        worker.idle()
        assertEquals("连接和暂断后的入队不应重复绑定", listOf("bind"), context.operations)
        assertEquals(listOf("first", "while-connected"), first.delivered)
        val next = Peer()
        connection.onServiceConnected(component, next)
        worker.idle()
        assertEquals(listOf("hello", "while-disconnected"), next.attempts)
        assertEquals(listOf("while-disconnected"), next.delivered)
    }

    @Test
    fun reconnectHandshakesBeforeRetainedDataEvenWhenHelloMustRetry() = withClient { context, client, worker ->
        client.emit("first")
        worker.idle()
        val connection = context.attempts.single()
        val first = Peer()
        connection.onServiceConnected(component, first)
        worker.idle()
        assertEquals(listOf("first"), first.delivered)
        first.rejectData = true
        client.emit("retained")
        worker.idle()
        assertEquals("原代理已尝试但未确认该包", "retained", first.attempts.last())
        connection.onServiceDisconnected(component)
        worker.idle()
        val next = Peer().apply { deferHello = true }
        connection.onServiceConnected(component, next)
        worker.idle()
        assertEquals("先尝试握手，不给新代理发送未经握手的积压数据", listOf("hello"), next.attempts)
        next.deferHello = false
        client.emit("new")
        worker.idle()
        assertEquals(listOf("hello", "hello", "retained", "new"), next.attempts)
        assertEquals(listOf("retained", "new"), next.delivered)
    }

    @Test
    fun permanentDeathReplacesOnlyThatRegistrationAndDropsItsQueuedData() = withClient { context, client, worker ->
        client.emit("first")
        worker.idle()
        val old = context.attempts.single()
        val first = Peer()
        old.onServiceConnected(component, first)
        worker.idle()
        assertEquals(listOf("first"), first.delivered)
        first.rejectData = true
        client.emit("stale")
        worker.idle()
        assertEquals("stale", first.attempts.last())
        old.onBindingDied(component)
        worker.idle()
        assertEquals("永久失效必须先解绑再重绑", listOf("bind", "unbind:0", "bind"), context.operations)
        val replacement = context.attempts.last()
        assertNotSame(old, replacement)
        val stalePeer = Peer()
        old.onBindingDied(component)
        old.onServiceConnected(component, stalePeer)
        worker.idle()
        client.emit("fresh")
        worker.idle()
        val next = Peer()
        replacement.onServiceConnected(component, next)
        worker.idle()
        old.onServiceDisconnected(component)
        worker.idle()
        client.emit("after-stale-disconnect")
        worker.idle()
        assertEquals(listOf("bind", "unbind:0", "bind"), context.operations)
        assertEquals(emptyList<String>(), stalePeer.attempts)
        assertEquals(listOf("hello", "fresh", "after-stale-disconnect"), next.attempts)
        assertEquals(listOf("fresh", "after-stale-disconnect"), next.delivered)
    }

    @Test
    fun rejectedRegistrationCannotPublishABinderOrTriggerARebind() = withClient { context, client, worker ->
        context.rejectNext = true
        client.emit("first")
        worker.idle()
        val rejected = context.attempts.first()
        val peer = Peer()
        rejected.onServiceConnected(component, peer)
        rejected.onBindingDied(component)
        worker.idle()
        assertEquals("失败登记的回调不能成为发送代理", emptyList<String>(), peer.attempts)
        assertEquals("失败的登记需要释放自己的 connection", listOf("bind", "unbind:0"), context.operations)
        client.emit("retry")
        worker.idle()
        assertEquals(listOf("bind", "unbind:0", "bind"), context.operations)
        assertNotSame(rejected, context.attempts.last())
    }
}
