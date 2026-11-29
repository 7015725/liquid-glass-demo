package com.flowglass.demo.xposed

/**
 * The only framework surface the hook runtime is allowed to use.
 *
 * Entry adapters translate the classic de.robv API, libxposed API 101 and (future) API 100
 * callbacks into this small interface. The runtime and candidate tables must not import a
 * framework type directly; this keeps the read-only checks and event queue testable and prevents
 * an entry-specific callback shape from leaking into the hook logic.
 *
 * The bridge itself still has no method for replacing a result, changing arguments or skipping:
 * skipping lives on [InterceptCallback.before], and only a spec that declares
 * [HookIntent.INTERCEPT] and is allowlisted can reach it ([HookWritePolicy] is the final gate).
 */
internal interface HookBridge {
    val apiLevel: Int

    fun log(message: String)

    fun findClass(name: String, loader: ClassLoader): Class<*>

    /**
     * Hooks every method with this name on [clazz] and returns the number installed. Missing
     * methods must return 0 rather than throw; callers use that count for the loaded heartbeat.
     * The callback is an observer and has no skip capability.
     */
    fun hookAllMethods(
        clazz: Class<*>,
        methodName: String,
        spec: HookSpec,
        callback: ObserveCallback,
    ): Int

    /**
     * 只接受 intent=INTERCEPT 且 interceptAllowed 的 spec；否则降级为观察并记一条日志。
     * 返回值同 [hookAllMethods]：安装成功的重载数量，缺失方法返回 0。
     */
    fun hookAllMethodsIntercept(
        clazz: Class<*>,
        methodName: String,
        spec: HookSpec,
        callback: InterceptCallback,
    ): Int

    /**
     * Hooks one already-resolved method. Returning false (for example because the framework
     * rejected a native/abstract method) must not throw. Method-hook installers use this after
     * [com.flowglass.engine.methodhook.MethodHookResolver] has selected a unique overload.
     */
    fun hookMethod(
        method: java.lang.reflect.Method,
        spec: HookSpec,
        callback: ObserveCallback,
    ): Boolean

    fun getObjectField(instance: Any?, name: String): Any?

    fun callMethod(instance: Any?, name: String, vararg args: Any?): Any?

    fun callStaticMethod(clazz: Class<*>, name: String, vararg args: Any?): Any?

    /**
     * Reads the framework-provided configuration group. Classic uses XSharedPreferences; modern
     * uses XposedInterface.getRemotePreferences. Missing groups return an empty map, never throw.
     */
    fun readPreferences(name: String): Map<String, String>
}

/**
 * 观察回调：只能读参数与返回值，拿不到任何跳过能力。
 *
 * [args] 是原始实参数组的防御性副本，改它不会影响目标方法；[result] 是原方法（或被拦截后）的
 * 返回值，同样只读。
 */
internal fun interface ObserveCallback {
    fun after(thisObject: Any?, args: Array<Any?>, result: Any?)
}

/**
 * 拦截回调：额外拥有 before 阶段。只有 HookSpec.intent=INTERCEPT 且 HookWritePolicy 放行时
 * 桥才会接受它。
 *
 * before 抛异常时按 [BeforeHookDecision.CONTINUE] 继续，fail-open；skip 时 after 仍会执行，
 * 手势跟踪依赖这一点看到每一次按键。
 */
internal interface InterceptCallback : ObserveCallback {
    fun before(thisObject: Any?, args: Array<Any?>): BeforeHookDecision
}

/** Outcome of [InterceptCallback.before]: either continue into the method or return [result]. */
internal data class BeforeHookDecision(val skip: Boolean, val result: Any?) {
    companion object {
        val CONTINUE = BeforeHookDecision(skip = false, result = null)

        /** Skip the method body and return [result] instead (an Integer for PWM). */
        fun swallow(result: Any?): BeforeHookDecision = BeforeHookDecision(skip = true, result = result)
    }
}
