package com.flowglass.demo.xposed

/**
 * 钩子的读写意图。判定标准不是「before/after」，而是回调体里有没有改返回值、跳过原方法、
 * 替换系统对象。OBSERVE 的回调拿不到跳过能力；INTERCEPT 必须同时满足 HookWritePolicy。
 */
internal enum class HookIntent {
    OBSERVE,
    INTERCEPT,
}

/**
 * 一条钩子声明的唯一真源：目标方法、归属 family、事件来源、意图、是否允许拦截。
 *
 * @param expectedHooks 该 spec 在目标类上期望命中的重载数量；用于安装后自检与日志。
 * @param interceptAllowed 注册表层面的白名单：即使 intent=INTERCEPT，这里为 false 也不得跳过。
 * @param alsoFamily 同一个检测点同时服务的另一个 family；安装计数要把它一并记上，
 *   否则应用会以为该 family 在当前 ROM 上不可用。
 */
internal data class HookSpec(
    val label: String,
    val className: String,
    val methodName: String,
    val source: HookEventSource,
    val family: SystemHookFamily,
    val kind: String,
    val intent: HookIntent = HookIntent.OBSERVE,
    val interceptAllowed: Boolean = false,
    val expectedHooks: Int = 1,
    val alsoFamily: SystemHookFamily? = null,
) {
    init {
        require(label.isNotBlank()) { "hook spec needs a label" }
        require(className.isNotBlank() && methodName.isNotBlank()) { "hook spec needs a target" }
        require(intent != HookIntent.INTERCEPT || interceptAllowed) {
            "intercept spec $label must set interceptAllowed=true"
        }
    }
}

/**
 * 注册表之外的只读钩子（系统上下文 bootstrap、无障碍保活、用户方法 Hook）的声明。
 * 这些目标不携带事件对象，也不投递系统事件：source 固定为 NONE，family/kind 只用于日志归类。
 */
internal fun observeOnlySpec(
    label: String,
    className: String,
    methodName: String,
): HookSpec = HookSpec(
    label = label,
    className = className,
    methodName = methodName,
    source = HookEventSource.NONE,
    family = SystemHookFamily.FOREGROUND,
    kind = SystemHookProtocol.EVENT_FOREGROUND,
)
