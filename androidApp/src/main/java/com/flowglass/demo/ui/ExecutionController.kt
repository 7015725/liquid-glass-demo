package com.flowglass.demo.ui

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.flowglass.demo.system.exec.ExecutionEngine
import com.flowglass.demo.system.exec.ExecutionRuntime
import com.flowglass.demo.system.exec.RunResult
import com.flowglass.demo.system.exec.StepResult
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.engine.ActionOutcome
import com.flowglass.engine.RunMode
import com.flowglass.engine.log.TraceSink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Owns execution engine binding, concurrency/run-mode policy, cancellation barriers,
 * and execution history log recording.
 * Must be instantiated synchronously during [AppState] construction on the main thread.
 */
internal class ExecutionController(
    private val doc: AppDocumentState,
    private val variables: VariableStoreController,
) {
    private var executionEngine: ExecutionEngine? = null
    private val jobsLock = Any()
    private val executionTokens = mutableMapOf<Long, MutableSet<Any>>()
    private val executionJobs = mutableMapOf<Long, MutableList<Job>>()
    private val badgeJobs = mutableMapOf<Long, Job>()
    private val pendingVariableWrites = java.util.concurrent.ConcurrentLinkedQueue<Job>()
    /** Cross-rule mutual exclusion lock used only by commands configured with RuleConcurrency.SYNC. */
    private val globalSyncMutex = Mutex()
    /** Monotonic run generation per command id, used by QuitPolicy.ONCE. */
    private val runGenerations = mutableMapOf<Long, Long>()
    /** Last run generation already consumed by QuitPolicy.ONCE. */
    private val quitConsumedGenerations = mutableMapOf<Long, Long>()
    /** Active lifecycle hook keys (`cmdId:event`) used as a re-entrancy guard. */
    private val activeHookKeys = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    val executing: SnapshotStateMap<Long, Int> = mutableStateMapOf() // id -> 1 running, 2 done, 3 failed
    val executionMessages: SnapshotStateMap<Long, String> = mutableStateMapOf()
    /** Most recent execution steps per command ID, keyed by CommandItem.id for inline editor badges. */
    val lastRunSteps: SnapshotStateMap<Long, Map<Long, StepResult>> = mutableStateMapOf()

    fun bindExecutionContext(context: Context, traceSink: TraceSink? = null) {
        variables.bindContext(context)
        val engine = ExecutionRuntime.engine(context)
        if (traceSink != null) engine.traceSink = traceSink
        bindExecutionEngine(engine)
    }

    private fun trackVariableWrite(block: () -> Unit) {
        val writeJob = ExecutionRuntime.scope.launch(Dispatchers.Main.immediate) {
            block()
        }
        if (!writeJob.isCompleted) {
            pendingVariableWrites.add(writeJob)
            writeJob.invokeOnCompletion { pendingVariableWrites.remove(writeJob) }
        }
    }

    private suspend fun awaitPendingVariableWrites() {
        val snapshot = pendingVariableWrites.toList()
        for (writeJob in snapshot) {
            writeJob.join()
        }
    }

    fun bindExecutionEngine(engine: ExecutionEngine) {
        executionEngine = engine
        // Async run_rule starts a normal AppState run: its own log row, job, stop button and budget.
        engine.ruleLookup = { target ->
            doc.allCommands().firstOrNull { it.title.trim() == target.trim() }
        }
        engine.globalsProvider = { doc.engineGlobals to doc.engineGlobalMeta }
        engine.ruleResolver = { cmdId ->
            val ruleId = doc.engineUi.presentation.entries.firstOrNull { it.value.legacyId == cmdId }?.key
            doc.engineRules.firstOrNull { it.id == ruleId }
        }
        engine.ruleLauncher = { target, reason, vars ->
            val cmd = doc.allCommands().firstOrNull { it.title.trim() == target.trim() }
            if (cmd == null) ActionOutcome(
                com.flowglass.engine.StepStatus.FAILURE, "找不到指令：$target",
            ) else if (activeExecutionCount(cmd.id) > 0) ActionOutcome(
                com.flowglass.engine.StepStatus.FAILURE, "「$target」正在运行，已跳过本次调用",
            ) else {
                ExecutionRuntime.scope.launch(Dispatchers.Main.immediate) {
                    execute(cmd, ExecutionRuntime.scope, reason, vars)
                }
                ActionOutcome(com.flowglass.engine.StepStatus.SUCCESS, "已发起「$target」")
            }
        }
        engine.documentEpoch = { doc.documentEpoch }
        engine.variableWriter = { ruleId, ruleWrites, globalWrites, epoch ->
            trackVariableWrite {
                if (epoch == doc.documentEpoch) variables.applyVariableWrites(ruleId, ruleWrites, globalWrites)
            }
        }
        engine.variableDefinitionWriter = { ruleId, locals, globals, epoch ->
            trackVariableWrite {
                if (epoch == doc.documentEpoch) variables.applyVariableDefinitions(ruleId, locals, globals)
            }
        }
        engine.variableDeleter = { ruleId, deletedLocals, deletedGlobals, epoch ->
            trackVariableWrite {
                if (epoch == doc.documentEpoch) variables.applyVariableDeletions(ruleId, deletedLocals, deletedGlobals)
            }
        }
        engine.ruleToggler = { targetName, mode ->
            withContext(Dispatchers.Main.immediate) {
                val target = doc.autoCmds.firstOrNull { it.title.trim() == targetName.trim() }
                if (target == null) {
                    com.flowglass.demo.system.exec.TaskOutcome(
                        StepStatus.FAILURE,
                        "找不到自动指令：$targetName",
                    )
                } else {
                    val next = when (mode) {
                        "off" -> false
                        "toggle" -> !target.enabled
                        else -> true
                    }
                    val changed = target.enabled != next
                    doc.update(target.id) { it.copy(enabled = next) }
                    if (changed) {
                        val updated = doc.find(target.id) ?: target.copy(enabled = next)
                        fireLifecycleHook(updated, if (next) LifecycleHookEvent.ON_ENABLED else LifecycleHookEvent.ON_DISABLED)
                    }
                    com.flowglass.demo.system.exec.TaskOutcome(
                        StepStatus.SUCCESS,
                        if (next) "已启用自动指令「${target.title}」" else "已关闭自动指令「${target.title}」",
                    )
                }
            }
        }
        engine.stopAllRuns = {
            withContext(Dispatchers.Main.immediate) {
                val (jobs, badges) = synchronized(jobsLock) {
                    val all = executionJobs.values.flatten()
                    val allBadges = badgeJobs.values.toList()
                    executionJobs.clear()
                    badgeJobs.clear()
                    executionTokens.clear()
                    all to allBadges
                }
                executing.clear()
                executionMessages.clear()
                badges.forEach { it.cancel() }
                jobs.forEach { it.cancel() }
                jobs.size
            }
        }
    }

    /** Cancels a running execution; the job records no result, matching a manual stop. */
    fun stopExecution(cmdId: Long) {
        val cmd = doc.find(cmdId) ?: return
        cancelExecution(cmdId)
        executing[cmdId] = 0
        executionMessages[cmdId] = "已手动停止"
        doc.logs.add(
            0,
            RunLog(
                newId(), cmd.title, "手动停止", now(), false, cmd.ic, "已手动停止", emptyList(),
                skipped = true, at = nowEpochMs(), iconId = cmd.iconId,
            ),
        )
        if (doc.logs.size > 50) doc.logs.removeAt(doc.logs.lastIndex)
        fireLifecycleHook(cmd, LifecycleHookEvent.ON_STOPPED)
    }

    enum class LifecycleHookEvent(val label: String) {
        ON_ENABLED("钩子 · 被启用时"),
        ON_DISABLED("钩子 · 被禁用时"),
        ON_DELETED("钩子 · 被删除时"),
        ON_UPDATED("钩子 · 更新时"),
        ON_STOPPED("钩子 · 被停止时"),
        ON_START("钩子 · 开始时"),
    }

    /**
     * Runs a command's configured lifecycle hook group asynchronously with a per-(cmd, event)
     * re-entrancy guard so a hook action that toggles/stops the same rule cannot loop forever.
     */
    fun fireLifecycleHook(cmd: Cmd, event: LifecycleHookEvent): Job? {
        val group = when (event) {
            LifecycleHookEvent.ON_ENABLED -> if (cmd.auto) cmd.hooks.onEnabled else HookGroupConfig()
            LifecycleHookEvent.ON_DISABLED -> if (cmd.auto) cmd.hooks.onDisabled else HookGroupConfig()
            LifecycleHookEvent.ON_DELETED -> if (cmd.auto) cmd.hooks.onDeleted else HookGroupConfig()
            LifecycleHookEvent.ON_UPDATED -> if (cmd.auto) cmd.hooks.onUpdated else HookGroupConfig()
            LifecycleHookEvent.ON_STOPPED -> cmd.hooks.onStopped
            LifecycleHookEvent.ON_START -> if (!cmd.auto) cmd.hooks.onStart else HookGroupConfig()
        }
        val activeActions = group.actions.filter { it.enabled }
        if (activeActions.isEmpty()) return null
        val engine = executionEngine ?: return null
        val key = "${cmd.id}:${event.name}"
        if (!activeHookKeys.add(key)) return null
        val hookCmd = cmd.copy(
            title = "${cmd.title} · ${event.label}",
            actions = activeActions,
            actionMode = group.actionMode,
            ruleConcurrency = com.flowglass.engine.RuleConcurrency.ASYNC,
        )
        return ExecutionRuntime.scope.launch {
            try {
                val res = runCatching {
                    engine.run(hookCmd, event.label, emptyMap(), allowParallel = true)
                }.getOrNull() ?: return@launch
                withContext(Dispatchers.Main.immediate) {
                    val t = now()
                    doc.logs.add(
                        0,
                        RunLog(
                            newId(), hookCmd.title, event.label, t, res.ok, cmd.ic, res.detail, res.steps.toList(),
                            at = nowEpochMs(), durationMs = res.durationMs, iconId = cmd.iconId,
                        ),
                    )
                    if (doc.logs.size > 50) doc.logs.removeAt(doc.logs.lastIndex)
                }
            } finally {
                activeHookKeys.remove(key)
            }
        }
    }

    /** Cancels every active run without adding a manual-stop log row (used by RESTART). */
    fun cancelExecution(cmdId: Long) {
        val (jobs, badge) = synchronized(jobsLock) {
            executionTokens.remove(cmdId)
            executionJobs.remove(cmdId) to badgeJobs.remove(cmdId)
        }
        badge?.cancel()
        jobs?.forEach { it.cancel() }
        ExecutionRuntime.scope.launch(Dispatchers.Main.immediate) {
            executing.remove(cmdId)
            executionMessages.remove(cmdId)
        }
    }

    /** Restore barrier: invalidates the previous document epoch and cancels all in-flight runs. */
    fun cancelAllForRestore() {
        doc.documentEpoch++
        val (jobs, badges) = synchronized(jobsLock) {
            val all = executionJobs.values.flatten()
            val allBadges = badgeJobs.values.toList()
            executionJobs.clear()
            badgeJobs.clear()
            executionTokens.clear()
            all to allBadges
        }
        badges.forEach { it.cancel() }
        jobs.forEach { it.cancel() }
        executing.clear()
        executionMessages.clear()
        lastRunSteps.clear()
    }

    fun activeExecutionCount(cmdId: Long): Int = synchronized(jobsLock) { executionJobs[cmdId]?.size ?: 0 }

    suspend fun runAdHocActions(
        title: String,
        sourceCmdId: Long,
        actions: List<com.flowglass.engine.RuleComponent>,
        reason: String,
        capturedVariables: Map<String, Any?> = emptyMap(),
    ) {
        val engine = executionEngine ?: return
        engine.runAdHocActions(
            title = title,
            sourceCmdId = sourceCmdId,
            actions = actions,
            reason = reason,
            capturedVariables = capturedVariables,
        )
    }

    fun execute(
        cmd: Cmd,
        scope: CoroutineScope,
        reason: String = "手动执行",
        variables: Map<String, Any?> = emptyMap(),
        readOnlyNames: Set<String> = emptySet(),
    ): Job? {
        if (!cmd.auto) {
            return executeWithPolicy(
                cmd = cmd,
                scope = scope,
                reason = reason,
                variables = variables,
                mode = cmd.runMode,
                readOnlyNames = readOnlyNames,
            )
        }
        if (activeExecutionCount(cmd.id) > 0) return null
        return launchExecution(cmd, scope, reason, variables, allowParallel = false, readOnlyNames = readOnlyNames)
    }

    /** Runs one action (or block) inside [cmd] using the command's locals/globals without mutating it. */
    fun executeSingleAction(
        cmd: Cmd,
        actionId: Long,
        scope: CoroutineScope,
        variables: Map<String, Any?> = emptyMap(),
        readOnlyNames: Set<String> = emptySet(),
    ): Job? {
        if (activeExecutionCount(cmd.id) > 0) return null
        val target = cmd.actions.findItem(actionId) ?: return null
        val singleCmd = cmd.copy(actions = listOf(target.copy(enabled = true)))
        return launchExecution(
            cmd = singleCmd,
            scope = scope,
            reason = "单步测试 · ${target.name}",
            variables = variables,
            allowParallel = false,
            readOnlyNames = readOnlyNames,
            mergeLastRunSteps = true,
        )
    }

    /**
     * Evaluates the command's [QuitConfig.policy], cancels any running main jobs without firing
     * the manual stop hook, and runs optional post-quit actions.
     */
    @Suppress("UNUSED_PARAMETER")
    fun triggerQuit(
        cmd: Cmd,
        scope: CoroutineScope,
        reason: String,
        variables: Map<String, Any?> = emptyMap(),
        readOnlyNames: Set<String> = emptySet(),
        traceId: String? = null,
    ): Boolean {
        val quit = cmd.quit
        if (!quit.enabled) return false
        val allowed = synchronized(jobsLock) {
            val running = (executionJobs[cmd.id]?.count { it.isActive } ?: 0) > 0
            val gen = runGenerations[cmd.id] ?: 0L
            when (quit.policy) {
                com.flowglass.engine.QuitPolicy.ONLY_WHEN_RUNNING -> running
                com.flowglass.engine.QuitPolicy.ALWAYS -> true
                com.flowglass.engine.QuitPolicy.ONCE -> {
                    if (gen > 0L && quitConsumedGenerations[cmd.id] != gen) {
                        quitConsumedGenerations[cmd.id] = gen
                        true
                    } else {
                        false
                    }
                }
            }
        }
        if (!allowed) return false
        cancelExecution(cmd.id)
        val activeQuitActions = quit.actions.filter { it.enabled }
        if (activeQuitActions.isNotEmpty()) {
            val quitCmd = cmd.copy(
                title = "${cmd.title} · 退出指令",
                actions = activeQuitActions,
                actionMode = quit.actionMode,
                ruleConcurrency = com.flowglass.engine.RuleConcurrency.ASYNC,
            )
            ExecutionRuntime.scope.launch {
                val engine = executionEngine ?: return@launch
                val res = runCatching {
                    engine.run(quitCmd, reason, variables, allowParallel = true, readOnlyNames = readOnlyNames, traceId = traceId)
                }.getOrNull() ?: return@launch
                withContext(Dispatchers.Main.immediate) {
                    val t = now()
                    doc.logs.add(
                        0,
                        RunLog(
                            newId(), quitCmd.title, reason, t, res.ok, cmd.ic, res.detail, res.steps.toList(),
                            at = nowEpochMs(), durationMs = res.durationMs, iconId = cmd.iconId,
                        ),
                    )
                    if (doc.logs.size > 50) doc.logs.removeAt(doc.logs.lastIndex)
                }
            }
        }
        return true
    }

    /** Trigger-host entry point; queue policy is owned by TriggerDispatcher. */
    fun executeWithPolicy(
        cmd: Cmd,
        scope: CoroutineScope,
        reason: String,
        variables: Map<String, Any?>,
        mode: RunMode,
        readOnlyNames: Set<String> = emptySet(),
        traceId: String? = null,
    ): Job? {
        val active = activeExecutionCount(cmd.id)
        return when (mode) {
            RunMode.DROP -> if (active > 0) null
            else launchExecution(cmd, scope, reason, variables, allowParallel = false, readOnlyNames = readOnlyNames, traceId = traceId)
            RunMode.QUEUE -> if (active > 0) null
            else launchExecution(cmd, scope, reason, variables, allowParallel = false, readOnlyNames = readOnlyNames, traceId = traceId)
            RunMode.RESTART -> {
                if (active > 0) cancelExecution(cmd.id)
                launchExecution(cmd, scope, reason, variables, allowParallel = false, readOnlyNames = readOnlyNames, traceId = traceId)
            }
            RunMode.PARALLEL -> if (active >= 3) null
            else launchExecution(cmd, scope, reason, variables, allowParallel = true, readOnlyNames = readOnlyNames, traceId = traceId)
        }
    }

    private fun scheduleBadgeClear(cmdId: Long, token: Any, delayMs: Long) {
        val clearJob = ExecutionRuntime.scope.launch {
            delay(delayMs)
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                val shouldClear = synchronized(jobsLock) {
                    val tokens = executionTokens[cmdId]
                    tokens?.remove(token)
                    if (tokens?.isEmpty() != false) {
                        executionTokens.remove(cmdId)
                        true
                    } else false
                }
                if (shouldClear) {
                    executing.remove(cmdId)
                    executionMessages.remove(cmdId)
                }
            }
        }
        val previous = synchronized(jobsLock) {
            badgeJobs.put(cmdId, clearJob)
        }
        previous?.cancel()
        clearJob.invokeOnCompletion {
            synchronized(jobsLock) {
                if (badgeJobs[cmdId] === clearJob) badgeJobs.remove(cmdId)
            }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private fun launchExecution(
        cmd: Cmd,
        scope: CoroutineScope,
        reason: String,
        variables: Map<String, Any?>,
        allowParallel: Boolean = false,
        readOnlyNames: Set<String> = emptySet(),
        traceId: String? = null,
        mergeLastRunSteps: Boolean = false,
    ): Job {
        val engine = executionEngine
        val token = Any()
        val epoch = doc.documentEpoch
        val prevBadge = synchronized(jobsLock) {
            runGenerations[cmd.id] = (runGenerations[cmd.id] ?: 0L) + 1L
            executionTokens.getOrPut(cmd.id) { mutableSetOf() }.add(token)
            badgeJobs.remove(cmd.id)
        }
        if (!cmd.auto) {
            fireLifecycleHook(cmd, LifecycleHookEvent.ON_START)
        }
        prevBadge?.cancel()
        ExecutionRuntime.scope.launch(Dispatchers.Main.immediate) {
            executionMessages.remove(cmd.id)
            if (!mergeLastRunSteps) lastRunSteps.remove(cmd.id)
            executing[cmd.id] = 1
        }
        val job = ExecutionRuntime.scope.launch {
            var badgeDelayMs: Long? = null
            try {
                val result = try {
                    val runAction: suspend () -> RunResult = {
                        engine?.run(cmd, reason, variables, allowParallel, readOnlyNames, traceId) ?: RunResult(
                            cmd.id,
                            reason,
                            listOf(
                                StepResult(
                                    cmd.id, "执行环境检查", StepStatus.FAILURE,
                                    "执行环境未就绪", 0,
                                ),
                            ),
                            0,
                        )
                    }
                    if (cmd.ruleConcurrency == com.flowglass.engine.RuleConcurrency.SYNC) {
                        globalSyncMutex.withLock { runAction() }
                    } else {
                        runAction()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    internalFailure(cmd.id, reason, failure)
                }
                // Wait for any variable write-backs triggered during this run before releasing
                // executionJobs so follow-up rules immediately observe the committed values.
                awaitPendingVariableWrites()
                if (result.ignored) return@launch
                if (epoch != doc.documentEpoch) return@launch
                withContext(Dispatchers.Main.immediate) {
                    if (epoch != doc.documentEpoch) return@withContext
                    executionMessages[cmd.id] = result.detail
                    val stepMap = result.steps.filter { it.itemId > 0L }.associateBy { it.itemId }
                    lastRunSteps[cmd.id] = if (mergeLastRunSteps) {
                        lastRunSteps[cmd.id].orEmpty() + stepMap
                    } else {
                        stepMap
                    }
                    executing[cmd.id] = if (result.ok) 2 else 3
                    val t = now()
                    doc.update(cmd.id) { it.copy(lastRun = t) }
                    doc.logs.add(
                        0,
                        RunLog(
                            newId(), cmd.title, reason, t, result.ok, cmd.ic, result.detail, result.steps.toList(),
                            at = nowEpochMs(), durationMs = result.durationMs, iconId = cmd.iconId,
                        ),
                    )
                    if (doc.logs.size > 50) doc.logs.removeAt(doc.logs.lastIndex)
                }
                badgeDelayMs = if (result.ok) 1600L else 2000L
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                if (epoch != doc.documentEpoch) return@launch
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    if (epoch == doc.documentEpoch) recordInternalFailure(cmd, reason, failure)
                }
                badgeDelayMs = 2000L
            } finally {
                val delayMs = badgeDelayMs
                if (delayMs != null) {
                    // Detach UI badge retention from executionJobs so activeExecutionCount drops
                    // immediately when execution completes rather than blocking for 1.6-2.0s.
                    scheduleBadgeClear(cmd.id, token, delayMs)
                } else {
                    withContext(NonCancellable + Dispatchers.Main.immediate) {
                        val shouldClear = synchronized(jobsLock) {
                            val tokens = executionTokens[cmd.id]
                            tokens?.remove(token)
                            if (tokens?.isEmpty() != false) {
                                executionTokens.remove(cmd.id)
                                true
                            } else false
                        }
                        if (shouldClear) {
                            executing.remove(cmd.id)
                            executionMessages.remove(cmd.id)
                        }
                    }
                }
            }
        }
        synchronized(jobsLock) {
            executionJobs.getOrPut(cmd.id) { mutableListOf() }.add(job)
        }
        job.invokeOnCompletion {
            synchronized(jobsLock) {
                executionJobs[cmd.id]?.remove(job)
                if (executionJobs[cmd.id]?.isEmpty() == true) executionJobs.remove(cmd.id)
            }
        }
        return job
    }

    /** A condition/support failure is visible in the same list but never counts as an execution. */
    fun recordSkippedRun(cmdId: Long, reason: String, detail: String) {
        val cmd = doc.find(cmdId) ?: return
        val time = now()
        doc.logs.add(
            0,
            RunLog(
                newId(), cmd.title, reason, time, false, cmd.ic, detail,
                emptyList(), skipped = true, at = nowEpochMs(), iconId = cmd.iconId,
            ),
        )
        if (doc.logs.size > 50) doc.logs.removeAt(doc.logs.lastIndex)
    }

    /** A trigger that could not start its background host; a real failure, not a condition skip. */
    fun recordTriggerFailure(cmdId: Long, reason: String, detail: String) {
        val cmd = doc.find(cmdId) ?: return
        val time = now()
        doc.update(cmdId) { it.copy(lastRun = time) }
        doc.logs.add(
            0,
            RunLog(newId(), cmd.title, reason, time, false, cmd.ic, detail, at = nowEpochMs(), iconId = cmd.iconId),
        )
        if (doc.logs.size > 50) doc.logs.removeAt(doc.logs.lastIndex)
    }

    private fun internalFailure(cmdId: Long, reason: String, failure: Throwable): RunResult {
        val detail = internalErrorDetail(failure)
        return RunResult(
            cmdId,
            reason,
            listOf(StepResult(cmdId, "执行", StepStatus.FAILURE, detail, 0)),
            0,
        )
    }

    private fun recordInternalFailure(cmd: Cmd, reason: String, failure: Throwable) {
        val detail = internalErrorDetail(failure)
        executionMessages[cmd.id] = detail
        executing[cmd.id] = 3
        val time = now()
        doc.update(cmd.id) { it.copy(lastRun = time) }
        doc.logs.add(
            0,
            RunLog(
                newId(), cmd.title, reason, time, false, cmd.ic, detail,
                listOf(StepResult(cmd.id, "执行", StepStatus.FAILURE, detail, 0)),
                at = nowEpochMs(), iconId = cmd.iconId,
            ),
        )
        if (doc.logs.size > 50) doc.logs.removeAt(doc.logs.lastIndex)
    }
}

private fun internalErrorDetail(failure: Throwable): String {
    val name = failure.javaClass.simpleName.ifBlank { failure.javaClass.name }
    val message = failure.message?.takeIf { it.isNotBlank() } ?: "无消息"
    return "内部错误：$name: $message"
}
