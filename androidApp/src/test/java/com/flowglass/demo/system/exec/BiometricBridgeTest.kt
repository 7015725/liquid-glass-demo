package com.flowglass.demo.system.exec

import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BiometricBridgeTest {

    @Test
    fun cancelInvokesRegisteredCallbackAndClearsPending() {
        val id = BiometricBridge.nextId()
        val deferred = CompletableDeferred<Pair<Boolean, String>>()
        BiometricBridge.pending[id] = deferred
        var cancelled = false
        assertTrue(BiometricBridge.registerCancel(id) { cancelled = true })

        BiometricBridge.cancel(id)

        assertTrue(cancelled)
        assertFalse(BiometricBridge.pending.containsKey(id))
    }

    @Test
    fun registerCancelFailsWhenRequestAlreadyTimedOut() {
        val id = BiometricBridge.nextId()
        val deferred = CompletableDeferred<Pair<Boolean, String>>()
        BiometricBridge.pending[id] = deferred
        BiometricBridge.cancel(id)

        var invoked = false
        assertFalse(BiometricBridge.registerCancel(id) { invoked = true })
        assertFalse(invoked)
    }

    @Test
    fun completeClearsCancelCallbackWithoutInvokingIt() {
        val id = BiometricBridge.nextId()
        val deferred = CompletableDeferred<Pair<Boolean, String>>()
        BiometricBridge.pending[id] = deferred
        var cancelled = false
        assertTrue(BiometricBridge.registerCancel(id) { cancelled = true })

        BiometricBridge.complete(id, true, "ok")
        BiometricBridge.cancel(id)

        assertFalse(cancelled)
        assertTrue(deferred.isCompleted)
    }
}
