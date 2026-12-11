package com.flowglass.demo.system

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShortcutPinsTest {
    @Test
    fun issuedTokenVerifiesOnlyForMatchingCommandAndToken() {
        val context = RuntimeEnvironment.getApplication()
        val tokenA = ShortcutPins.issueToken(context, 101L)
        val tokenB = ShortcutPins.issueToken(context, 202L)

        assertTrue(tokenA.isNotBlank())
        assertNotEquals(tokenA, tokenB)
        assertTrue(ShortcutPins.verifyToken(context, 101L, tokenA))
        assertTrue(ShortcutPins.verifyToken(context, 202L, tokenB))

        assertFalse(ShortcutPins.verifyToken(context, 101L, null))
        assertFalse(ShortcutPins.verifyToken(context, 101L, ""))
        assertFalse(ShortcutPins.verifyToken(context, 101L, tokenB))
        assertFalse(ShortcutPins.verifyToken(context, 101L, "forged-token"))
        assertFalse(ShortcutPins.verifyToken(context, 999L, tokenA))
    }
}
