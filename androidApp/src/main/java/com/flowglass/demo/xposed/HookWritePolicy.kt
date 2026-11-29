package com.flowglass.demo.xposed

/**
 * 唯一的「是否允许跳过原方法」判定。任何拦截都必须同时满足：
 *  1. 没有开启全局只观察模式
 *  2. spec 声明 INTERCEPT
 *  3. spec 在注册表里被标为 interceptAllowed
 *
 * 按键的业务条件（电源键排除、订阅掩码）仍由 KeyInterceptPolicy 决定，两者串联。
 */
internal object HookWritePolicy {

    /** 由安装期从偏好读取；true 时所有拦截降级为观察。 */
    @Volatile
    var observeOnly: Boolean = false

    /** App 侧（或 adb）写入 system_runtime 偏好即可关掉全部拦截，不需重装模块。 */
    const val KEY_OBSERVE_ONLY = "hook_observe_only"

    /** 安装期调用：偏好缺失、读失败或值非法一律视为「允许拦截」，保持既有行为。 */
    fun apply(preferences: Map<String, String>) {
        observeOnly = preferences[KEY_OBSERVE_ONLY]?.trim().equals("true", ignoreCase = true)
    }

    fun allowsIntercept(spec: HookSpec): Boolean =
        !observeOnly && spec.intent == HookIntent.INTERCEPT && spec.interceptAllowed
}
