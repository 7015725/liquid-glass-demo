package com.flowglass.demo.system.log

import com.flowglass.engine.log.TraceKind
import com.flowglass.engine.log.TraceLevel
import com.flowglass.engine.log.TraceStatus

data class LogFilter(
    val minLevel: TraceLevel = TraceLevel.INFO,
    val kinds: Set<TraceKind> = emptySet(),
    val statuses: Set<TraceStatus> = emptySet(),
    val search: String = "",
    val traceId: String? = null,
    val beforeMs: Long? = null,
    val offset: Int = 0,
    val limit: Int = 500,
)
