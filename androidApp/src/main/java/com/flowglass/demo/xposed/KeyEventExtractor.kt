package com.flowglass.demo.xposed

/** 与框架无关的按键字段访问器；测试用假对象即可，不需要真实的 KeyEvent。 */
internal fun interface KeyEventAccess {
    fun call(instance: Any, name: String): Any?
}

internal data class KeySnapshot(val keyCode: Int, val action: Int)
internal data class ObservedKeyDelivery(
    val keyCode: Int,
    val action: Int,
    val repeatCount: Int,
    val identity: Identity?,
) {
    data class Identity(val deviceId: Int, val downTime: Long, val eventTime: Long)
}

internal object KeyEventExtractor {

    fun snapshot(event: Any?, access: KeyEventAccess): KeySnapshot? {
        if (event == null) return null
        val code = (access.call(event, "getKeyCode") as? Number)?.toInt() ?: return null
        val action = (access.call(event, "getAction") as? Number)?.toInt() ?: return null
        return KeySnapshot(code, action)
    }

    /** Observation only: do not change the before-hook field reads or intercept policy. */
    fun observation(event: Any, access: KeyEventAccess, subscribed: (Int) -> Boolean): ObservedKeyDelivery? {
        val code = (access.call(event, "getKeyCode") as? Number)?.toInt() ?: return null
        if (!subscribed(code)) return null
        val action = (access.call(event, "getAction") as? Number)?.toInt() ?: return null
        val repeat = (access.call(event, "getRepeatCount") as? Number)?.toInt() ?: 0
        val identity = runCatching {
            val device = (access.call(event, "getDeviceId") as? Number)?.toInt() ?: return@runCatching null
            val down = (access.call(event, "getDownTime") as? Number)?.toLong() ?: return@runCatching null
            val at = (access.call(event, "getEventTime") as? Number)?.toLong() ?: return@runCatching null
            if (down < 0 || at < down) null else ObservedKeyDelivery.Identity(device, down, at)
        }.getOrNull()
        return ObservedKeyDelivery(code, action, repeat, identity)
    }

    /**
     * 拦截点只可能是 PWM（first argument）。IMS 候选即使拿到 before 也不允许跳过：音量变化发生在
     * PWM 内部，跳过 IMS 不会阻止它，只会制造「按键无效但音量照变」。
     */
    fun interceptable(spec: HookSpec): Boolean =
        spec.intent == HookIntent.INTERCEPT && spec.source == HookEventSource.FIRST_ARGUMENT_KEY_EVENT
}
