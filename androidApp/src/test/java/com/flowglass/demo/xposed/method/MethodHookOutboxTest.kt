package com.flowglass.demo.xposed.method

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HOOKS-003/004/005：绑定失败要能重试、队首不能被一条失败的包永久占住、hello 被丢弃后要重新武装。
 */
class MethodHookOutboxTest {
    private var now = 1_000L

    @Test
    fun aFailedBindIsRetriedOnTheNextPacket() {
        var attempts = 0
        val binding = MethodHookBinding {
            attempts++
            attempts >= 3
        }
        assertFalse(binding.ensure())
        assertFalse(binding.ensure())
        assertTrue(binding.ensure())
        assertEquals(3, attempts)
        // 已绑定后不再重复调用 bindService。
        assertTrue(binding.ensure())
        assertEquals(3, attempts)
    }

    @Test
    fun aStuckPacketIsDroppedAfterTheTtlSoOtherHooksKeepFlowing() {
        val sent = mutableListOf<String>()
        var failNext = true
        val outbox = MethodHookOutbox(
            send = { packet ->
                if (packet == "stuck" && failNext) false
                else { sent += packet; true }
            },
            clock = { now },
        )
        val droppedHello = mutableListOf<String>()
        val helloOutbox = MethodHookOutbox(
            send = { false },
            onDropHello = { droppedHello += it },
            clock = { now },
        )

        outbox.add("stuck", "call-1-1", hello = false)
        outbox.add("later", "call-1-2", hello = false)
        outbox.drain()
        assertTrue("失败的包暂时保留在队首", outbox.size == 2)

        // 31 秒后新事件入队：两条旧包都已过期，队首不会继续堵着，新包必须发出去。
        now += 31_000
        failNext = false
        outbox.add("fresh", "call-1-3", hello = false)
        outbox.drain()
        assertEquals(listOf("fresh"), sent)
        assertEquals("过期的包必须被丢弃", 0, outbox.size)

        helloOutbox.add("hello", "call-1-1", hello = true)
        now += 31_000
        helloOutbox.drain()
        assertEquals(listOf("call-1-1"), droppedHello)
    }

    @Test
    fun theQueueIsBoundedEvenWhileNothingCanBeSent() {
        val dropped = mutableListOf<String>()
        val outbox = MethodHookOutbox(
            send = { false },
            onDropHello = { dropped += it },
            clock = { now },
            maxPending = 4,
        )
        outbox.add("hello", "call-1-1", hello = true)
        repeat(10) { index -> outbox.add("packet-$index", "hook", hello = false) }
        assertEquals(4, outbox.size)
        // 上限淘汰队首时如果丢的是 hello，必须重新武装，否则这个钩子永远不会再发 hello。
        assertEquals(listOf("call-1-1"), dropped)
    }

    @Test
    fun theSenderQueueIsBounded() {
        val executor = methodHookSenderExecutor()
        assertTrue(executor.queue is java.util.concurrent.ArrayBlockingQueue<*>)
        assertEquals(METHOD_HOOK_QUEUE_CAPACITY, executor.queue.remainingCapacity())
        val policy = executor.rejectedExecutionHandler
        assertTrue("队列满时必须丢最旧的任务而不是阻塞 hook 回调", policy is java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy)
        executor.shutdownNow()
    }

    private data class Address(val city: String)
    private data class Order(val id: String, val address: Address?, val amount: Int)
    private class Exploding { override fun toString(): String = error("toString must not escape") }
    private class PrivateBox(private val value: String)

    @Test
    fun valueReaderReadsNestedFieldsHandlesFailuresAndTruncates() {
        val order = Order("A-1", Address("Shanghai"), 42)
        assertEquals("A-1", MethodValueReader.read(order, "id"))
        assertEquals("Shanghai", MethodValueReader.read(order, "address.city"))
        assertEquals("42", MethodValueReader.read(order, "amount"))
        assertTrue(MethodValueReader.read(order, "")?.contains("A-1") == true)
        org.junit.Assert.assertNull(MethodValueReader.read(order, "address.missing"))
        org.junit.Assert.assertNull(MethodValueReader.read(Order("A-2", null, 1), "address.city"))
        org.junit.Assert.assertNull(MethodValueReader.read(null, ""))
        org.junit.Assert.assertNull(MethodValueReader.read(Exploding(), ""))
        assertEquals("x", MethodValueReader.read(PrivateBox("x"), "value"))
        org.junit.Assert.assertNull(MethodValueReader.read(PrivateBox("x"), "missing"))
        val long = "x".repeat(MethodValueReader.MAX_TEXT + 100)
        assertEquals(MethodValueReader.MAX_TEXT, MethodValueReader.read(long, "")?.length)
    }
}
