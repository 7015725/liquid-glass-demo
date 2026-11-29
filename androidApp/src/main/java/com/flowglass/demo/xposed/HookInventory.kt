package com.flowglass.demo.xposed

/** 从注册表派生的可读清单；安装时写进 LSPosed 日志，便于现场审计。 */
internal object HookInventory {

    fun describe(specs: List<HookSpec> = SystemHookCandidates.allSpecs()): String =
        specs.groupBy { it.family }
            .toSortedMap(compareBy { it.ordinal })
            .entries
            .joinToString("; ") { (family, list) ->
                val observe = list.count { it.intent == HookIntent.OBSERVE }
                val intercept = list.count { it.intent == HookIntent.INTERCEPT }
                "${family.name}(obs=$observe,int=$intercept)"
            }

    fun intercepting(specs: List<HookSpec> = SystemHookCandidates.allSpecs()): List<HookSpec> =
        specs.filter { it.intent == HookIntent.INTERCEPT }
}
