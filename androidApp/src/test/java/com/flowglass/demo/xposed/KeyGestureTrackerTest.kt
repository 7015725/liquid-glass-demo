package com.flowglass.demo.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyGestureTrackerTest {
    private var now = 1_000L
    private var wall = 1_700_000_000_000L
    private var masks = mapOf(24 to KeySubscriptionSpec.PLAIN)
    private val emitted = mutableListOf<KeyGestureTracker.KeyGesture>()
    private val tracker = KeyGestureTracker(
        uptime = { now },
        wallClock = { wall },
        subscriptions = { masks },
        emit = { emitted += it },
    )

    private fun kinds() = emitted.map { it.kind }

    @Test
    fun plainKeyFiresOnTheFirstDownOnly() {
        tracker.onKey(24, KeyGestureTracker.ACTION_DOWN, 0)
        tracker.onKey(24, KeyGestureTracker.ACTION_DOWN, 1)
        tracker.onKey(24, KeyGestureTracker.ACTION_UP, 0)

        assertEquals(listOf(KeyGestureTracker.Kind.PLAIN), kinds())
        assertEquals(1, emitted.single().pressTimes)
    }

    @Test
    fun unsubscribedKeyIsIgnored() {
        tracker.onKey(26, KeyGestureTracker.ACTION_DOWN, 0)

        assertTrue(emitted.isEmpty())
    }

    @Test
    fun singlePressFiresImmediatelyWhenNoMultiPressIsWanted() {
        masks = mapOf(24 to KeySubscriptionSpec.SINGLE)
        tracker.onKey(24, KeyGestureTracker.ACTION_DOWN, 0)
        tracker.onKey(24, KeyGestureTracker.ACTION_UP, 0)

        assertEquals(listOf(KeyGestureTracker.Kind.SINGLE), kinds())
    }

    @Test
    fun doublePressWaitsForTheMultiPressWindow() {
        masks = mapOf(24 to (KeySubscriptionSpec.SINGLE or KeySubscriptionSpec.DOUBLE))
        tracker.onKey(24, KeyGestureTracker.ACTION_DOWN, 0)
        now += 40
        tracker.onKey(24, KeyGestureTracker.ACTION_UP, 0)
        now += 80
        tracker.onKey(24, KeyGestureTracker.ACTION_DOWN, 0)
        now += 40
        tracker.onKey(24, KeyGestureTracker.ACTION_UP, 0)
        now += KeyGestureTracker.MULTI_PRESS_MS
        tracker.onDeadline()

        assertEquals(listOf(KeyGestureTracker.Kind.DOUBLE), kinds())
        assertEquals(2, emitted.single().pressTimes)
    }

    @Test
    fun slowSecondPressBecomesASinglePress() {
        masks = mapOf(24 to (KeySubscriptionSpec.SINGLE or KeySubscriptionSpec.DOUBLE))
        tracker.onKey(24, KeyGestureTracker.ACTION_DOWN, 0)
        now += 40
        tracker.onKey(24, KeyGestureTracker.ACTION_UP, 0)
        now += KeyGestureTracker.MULTI_PRESS_MS
        tracker.onDeadline()

        assertEquals(listOf(KeyGestureTracker.Kind.SINGLE), kinds())
    }

    @Test
    fun thirdPressBecomesTriple() {
        masks = mapOf(24 to (KeySubscriptionSpec.SINGLE or KeySubscriptionSpec.TRIPLE))
        repeat(3) {
            tracker.onKey(24, KeyGestureTracker.ACTION_DOWN, 0)
            now += 40
            tracker.onKey(24, KeyGestureTracker.ACTION_UP, 0)
            now += 40
        }
        now += KeyGestureTracker.MULTI_PRESS_MS
        tracker.onDeadline()

        assertEquals(listOf(KeyGestureTracker.Kind.TRIPLE), kinds())
        assertEquals(3, emitted.single().pressTimes)
    }

    @Test
    fun longPressFiresAtTheThresholdAndSuppressesThePress() {
        masks = mapOf(24 to (KeySubscriptionSpec.SINGLE or KeySubscriptionSpec.LONG))
        tracker.onKey(24, KeyGestureTracker.ACTION_DOWN, 0)
        now += KeyGestureTracker.LONG_PRESS_MS
        tracker.onDeadline()
        now += 100
        tracker.onKey(24, KeyGestureTracker.ACTION_UP, 0)
        now += KeyGestureTracker.MULTI_PRESS_MS
        tracker.onDeadline()

        assertEquals(listOf(KeyGestureTracker.Kind.LONG), kinds())
    }

    @Test
    fun chordFiresOnceWhileBothKeysStayDown() {
        masks = mapOf(
            24 to KeySubscriptionSpec.COMBINE,
            25 to KeySubscriptionSpec.COMBINE,
        )
        tracker.onKey(24, KeyGestureTracker.ACTION_DOWN, 0)
        tracker.onKey(25, KeyGestureTracker.ACTION_DOWN, 0)
        tracker.onKey(25, KeyGestureTracker.ACTION_DOWN, 1)

        assertEquals(listOf(KeyGestureTracker.Kind.COMBINE), kinds())
        assertEquals(24, emitted.single().keyCode)
        assertEquals(25, emitted.single().secondKeyCode)

        tracker.onKey(25, KeyGestureTracker.ACTION_UP, 0)
        tracker.onKey(25, KeyGestureTracker.ACTION_DOWN, 0)
        assertEquals(2, emitted.size)
    }

    @Test
    fun deadlineIsNullWhenNothingIsPending() {
        masks = mapOf(24 to KeySubscriptionSpec.PLAIN)
        tracker.onKey(24, KeyGestureTracker.ACTION_DOWN, 0)

        assertEquals(null, tracker.nextDeadline())
    }

    @Test
    fun customLongPressThresholdIsHonoured() {
        masks = mapOf(24 to KeySubscriptionSpec.LONG)
        val custom = KeyGestureTracker(
            uptime = { now },
            wallClock = { wall },
            subscriptions = { masks },
            emit = { emitted += it },
            longPressMs = { 800L },
        )
        custom.onKey(24, KeyGestureTracker.ACTION_DOWN, 0)
        now += 799
        custom.onDeadline()
        assertEquals(emptyList<KeyGestureTracker.Kind>(), emitted.map { it.kind })

        now += 1
        custom.onDeadline()
        assertEquals(listOf(KeyGestureTracker.Kind.LONG), emitted.map { it.kind })
    }

    @Test
    fun customMultiPressWindowIsHonoured() {
        masks = mapOf(24 to (KeySubscriptionSpec.SINGLE or KeySubscriptionSpec.DOUBLE))
        val custom = KeyGestureTracker(
            uptime = { now },
            wallClock = { wall },
            subscriptions = { masks },
            emit = { emitted += it },
            multiPressMs = { 150L },
        )
        custom.onKey(24, KeyGestureTracker.ACTION_DOWN, 0)
        now += 40
        custom.onKey(24, KeyGestureTracker.ACTION_UP, 0)
        now += 100
        custom.onKey(24, KeyGestureTracker.ACTION_DOWN, 0)
        now += 40
        custom.onKey(24, KeyGestureTracker.ACTION_UP, 0)
        now += 149
        custom.onDeadline()
        assertEquals(emptyList<KeyGestureTracker.Kind>(), emitted.map { it.kind })

        now += 1
        custom.onDeadline()
        assertEquals(listOf(KeyGestureTracker.Kind.DOUBLE), emitted.map { it.kind })
    }

    @Test
    fun chordSuppressesSingleAndLongPressOnRelease() {
        masks = mapOf(
            24 to (KeySubscriptionSpec.COMBINE or KeySubscriptionSpec.SINGLE or KeySubscriptionSpec.LONG),
            25 to (KeySubscriptionSpec.COMBINE or KeySubscriptionSpec.SINGLE or KeySubscriptionSpec.LONG),
        )
        tracker.onKey(24, KeyGestureTracker.ACTION_DOWN, 0)
        now += 50
        tracker.onKey(25, KeyGestureTracker.ACTION_DOWN, 0)
        assertEquals(listOf(KeyGestureTracker.Kind.COMBINE), kinds())

        now += 50
        tracker.onKey(25, KeyGestureTracker.ACTION_UP, 0)
        now += 50
        tracker.onKey(24, KeyGestureTracker.ACTION_UP, 0)
        now += 1_000
        tracker.onDeadline()

        assertEquals(
            "组合键触发后松开不应再补发单击或长按",
            listOf(KeyGestureTracker.Kind.COMBINE),
            kinds(),
        )
    }
}
