package com.flowglass.demo.xposed

/**
 * Read-only single-key gesture recogniser for the system-server key hook.
 *
 * It mirrors the parts of AOSP `SingleKeyGestureDetector` that Flowglass needs: a multi-press
 * window and a long-press threshold per key. It never touches the KeyEvent and never changes
 * what the system does with the key.
 *
 * Pure Kotlin on purpose: the caller injects the monotonic clock, so every rule below is
 * covered by a plain JVM test.
 */
internal class KeyGestureTracker(
    private val uptime: () -> Long,
    private val wallClock: () -> Long,
    private val subscriptions: () -> Map<Int, Int>,
    private val emit: (KeyGesture) -> Unit,
    /** Long-press threshold in ms; user-configurable, defaults to [LONG_PRESS_MS]. */
    private val longPressMs: () -> Long = { LONG_PRESS_MS },
    /** Multi-press window in ms; user-configurable, defaults to [MULTI_PRESS_MS]. */
    private val multiPressMs: () -> Long = { MULTI_PRESS_MS },
) {
    enum class Kind { PLAIN, SINGLE, DOUBLE, TRIPLE, LONG, COMBINE }

    data class KeyGesture(
        val keyCode: Int,
        val kind: Kind,
        val pressTimes: Int = 1,
        val secondKeyCode: Int? = null,
        val atEpochMs: Long = 0,
    )

    private class State {
        var pressCount = 0
        var isDown = false
        var longFired = false
        var chordConsumed = false
        var longDeadline: Long? = null
        var multiDeadline: Long? = null
    }

    private val lock = Any()
    private val states = HashMap<Int, State>()
    private val downKeys = LinkedHashSet<Int>()
    private val firedChords = HashSet<Long>()
    private val delivered = LinkedHashSet<ObservedKeyDelivery>()

    fun onDelivery(delivery: ObservedKeyDelivery) =
        track(delivery.keyCode, delivery.action, delivery.repeatCount, delivery)

    fun onKey(keyCode: Int, action: Int, repeatCount: Int) = track(keyCode, action, repeatCount, null)

    private fun track(keyCode: Int, action: Int, repeatCount: Int, delivery: ObservedKeyDelivery?) {
        if (keyCode <= 0) return
        if (action != ACTION_DOWN && action != ACTION_UP) return
        synchronized(lock) {
            val masks = subscriptions()[keyCode] ?: 0
            if (masks == 0) return
            // Repeats never drive anything: long press is a timer, not a repeat counter.
            if (repeatCount > 0) return
            if (delivery?.identity != null) {
                if (!delivered.add(delivery)) return
                if (delivered.size > MAX_DELIVERIES) delivered.remove(delivered.first())
            }
            when (action) {
                ACTION_DOWN -> onDown(keyCode, masks)
                ACTION_UP -> onUp(keyCode, masks)
            }
        }
    }

    /** Earliest pending deadline, or null when no timer is needed. */
    fun nextDeadline(): Long? = synchronized(lock) {
        var best: Long? = null
        for (state in states.values) {
            for (deadline in listOfNotNull(state.longDeadline, state.multiDeadline)) {
                if (best == null || deadline < best) best = deadline
            }
        }
        best
    }

    fun onDeadline() {
        synchronized(lock) {
            val now = uptime()
            val all = subscriptions()
            for ((code, state) in states) {
                val masks = all[code] ?: 0
                val long = state.longDeadline
                if (long != null && now >= long) {
                    state.longDeadline = null
                    if (state.isDown && !state.longFired) {
                        state.longFired = true
                        if (masks and KeySubscriptionSpec.LONG != 0) {
                            emit(KeyGesture(code, Kind.LONG, atEpochMs = wallClock()))
                        }
                    }
                }
                val multi = state.multiDeadline
                if (multi != null && now >= multi) {
                    state.multiDeadline = null
                    val count = state.pressCount
                    state.pressCount = 0
                    val kind = when {
                        count >= 3 && masks and KeySubscriptionSpec.TRIPLE != 0 -> Kind.TRIPLE
                        count == 2 && masks and KeySubscriptionSpec.DOUBLE != 0 -> Kind.DOUBLE
                        count == 1 && masks and KeySubscriptionSpec.SINGLE != 0 -> Kind.SINGLE
                        else -> null
                    }
                    if (kind != null) {
                        emit(KeyGesture(code, kind, count.coerceAtMost(3), atEpochMs = wallClock()))
                    }
                }
            }
        }
    }

    fun reset() {
        synchronized(lock) {
            states.clear()
            downKeys.clear()
            firedChords.clear()
            delivered.clear()
        }
    }

    private fun onDown(keyCode: Int, masks: Int) {
        val now = uptime()
        val state = states.getOrPut(keyCode) { State() }
        if (state.isDown) {
            // A DOWN without an UP (ROM quirk): restart the sequence instead of stacking.
            state.pressCount = 0
            state.longFired = false
            state.chordConsumed = false
        }
        state.pressCount += 1
        state.isDown = true
        state.multiDeadline = null
        state.longDeadline =
            if (masks and KeySubscriptionSpec.LONG != 0) now + longPressMs() else null
        if (masks and KeySubscriptionSpec.PLAIN != 0) {
            emit(KeyGesture(keyCode, Kind.PLAIN, atEpochMs = wallClock()))
        }
        trackChord(keyCode, masks)
    }

    private fun onUp(keyCode: Int, masks: Int) {
        val now = uptime()
        val state = states.getOrPut(keyCode) { State() }
        state.isDown = false
        state.longDeadline = null
        downKeys.remove(keyCode)
        val chords = firedChords.iterator()
        while (chords.hasNext()) {
            if (chordContains(chords.next(), keyCode)) chords.remove()
        }
        if (state.chordConsumed) {
            state.chordConsumed = false
            state.pressCount = 0
            state.longFired = false
            state.multiDeadline = null
            return
        }
        if (masks and KeySubscriptionSpec.LONG != 0 && state.longFired) {
            state.pressCount = 0
            state.longFired = false
            return
        }
        if (masks and (KeySubscriptionSpec.DOUBLE or KeySubscriptionSpec.TRIPLE) != 0) {
            state.multiDeadline = now + multiPressMs()
            return
        }
        if (masks and KeySubscriptionSpec.SINGLE != 0 && state.pressCount >= 1) {
            emit(KeyGesture(
                keyCode, Kind.SINGLE, state.pressCount.coerceAtMost(3), atEpochMs = wallClock(),
            ))
        }
        state.pressCount = 0
    }

    private fun trackChord(keyCode: Int, masks: Int) {
        if (masks and KeySubscriptionSpec.COMBINE == 0) return
        downKeys.add(keyCode)
        val all = subscriptions()
        val earlier = downKeys.filter {
            it != keyCode && (all[it] ?: 0) and KeySubscriptionSpec.COMBINE != 0
        }
        for (other in earlier) {
            val id = chordId(minOf(other, keyCode), maxOf(other, keyCode))
            if (!firedChords.add(id)) continue
            for (code in intArrayOf(other, keyCode)) {
                states[code]?.apply {
                    chordConsumed = true
                    pressCount = 0
                    longFired = false
                    longDeadline = null
                    multiDeadline = null
                }
            }
            emit(KeyGesture(other, Kind.COMBINE, secondKeyCode = keyCode, atEpochMs = wallClock()))
        }
    }

    private fun chordId(first: Int, second: Int): Long =
        (first.toLong() shl 11) or second.toLong()

    private fun chordContains(id: Long, keyCode: Int): Boolean =
        (id shr 11).toInt() == keyCode || (id and 0x7FF).toInt() == keyCode

    internal companion object {
        private const val MAX_DELIVERIES = 64
        /** android.view.KeyEvent.ACTION_DOWN / ACTION_UP, copied to keep this file Android-free. */
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1

        /** AOSP config_globalActionsKeyTimeout. */
        const val LONG_PRESS_MS = 500L

        /** AOSP ViewConfiguration#getMultiPressTimeout. */
        const val MULTI_PRESS_MS = 300L
    }
}
