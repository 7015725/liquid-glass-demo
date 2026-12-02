package com.flowglass.demo.xposed

/**
 * Wire format for the key allowlist carried by the system-hook config broadcast.
 *
 * `"24:33,25:1"` means VOLUME_UP is watched for a plain press and as a chord member, while
 * VOLUME_DOWN is watched for a plain press only. Bits are append-only: an older hook ignores
 * bits it does not know, and an older app never sends them.
 */
internal object KeySubscriptionSpec {
    /** trigger.key_event: report the first ACTION_DOWN of this key. */
    const val PLAIN = 1

    /** trigger.key_advanced, gesture = press. */
    const val SINGLE = 2
    const val DOUBLE = 4
    const val TRIPLE = 8
    const val LONG = 16

    /** trigger.key_combine: this key participates in a two-key hold. */
    const val COMBINE = 32

    /**
     * The rule asks to swallow this key. The hook skips the whole policy method instead of only
     * clearing the returned flags, which is the only way to stop the volume change.
     */
    const val INTERCEPT = 64

    const val MAX_KEYS = 16
    const val MAX_CODE = 1023
    private const val MASK = 0x7F

    fun encode(specs: Map<Int, Int>, priorityCodes: Set<Int> = emptySet()): String =
        admittedEntries(specs, priorityCodes)
            .joinToString(",") { (code, mask) -> "$code:${mask and MASK}" }

    fun admittedCodes(specs: Map<Int, Int>, priorityCodes: Set<Int> = emptySet()): Set<Int> =
        admittedEntries(specs, priorityCodes).mapTo(LinkedHashSet()) { it.key }

    private fun admittedEntries(
        specs: Map<Int, Int>,
        priorityCodes: Set<Int>,
    ): List<Map.Entry<Int, Int>> = specs.entries
        .filter { it.key in 1..MAX_CODE && it.value and MASK != 0 }
        .sortedWith(compareBy({ it.key !in priorityCodes }, { it.key }))
        .take(MAX_KEYS)

    fun decode(raw: String?): Map<Int, Int> {
        if (raw.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<Int, Int>()
        for (part in raw.split(',')) {
            if (result.size >= MAX_KEYS) break
            val code = part.substringBefore(':', "").trim().toIntOrNull() ?: continue
            val mask = part.substringAfter(':', "").trim().toIntOrNull() ?: continue
            if (code !in 1..MAX_CODE || mask and MASK == 0) continue
            result[code] = (result[code] ?: 0) or (mask and MASK)
        }
        return result
    }
}
