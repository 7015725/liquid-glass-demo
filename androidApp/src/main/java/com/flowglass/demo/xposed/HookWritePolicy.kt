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

    fun allowsIntercept(spec: HookSpec): Boolean =
        !observeOnly && spec.intent == HookIntent.INTERCEPT && spec.interceptAllowed
}
