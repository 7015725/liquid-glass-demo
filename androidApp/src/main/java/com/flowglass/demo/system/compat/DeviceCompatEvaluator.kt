package com.flowglass.demo.system.compat

import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.ComponentKind
import com.flowglass.engine.ComponentMeta
import com.flowglass.engine.ExecutionLayer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Pure compatibility evaluator. Every decision is derived from a passive snapshot, an optional
 * deep probe result and version-anchored failure evidence; nothing here calls Android or blocks.
 */
object DeviceCompatEvaluator {
    private val reportJson = Json {
        encodeDefaults = true
        prettyPrint = true
        explicitNulls = false
    }

    fun evaluateAll(
        components: List<ComponentMeta> = BuiltInComponents.registry().all(),
        env: PassiveDeviceEnv,
        deepProbe: DeepProbeResult? = env.deepProbe,
        evidence: Map<String, CompatFailureEvidence> = env.evidence,
    ): List<ComponentCompatAssessment> = components
        .filterNot { it.comingSoon }
        .map { evaluateComponent(it, env, deepProbe, evidence) }

    fun evaluateTypeId(
        typeId: String,
        env: PassiveDeviceEnv,
        deepProbe: DeepProbeResult? = env.deepProbe,
        evidence: Map<String, CompatFailureEvidence> = env.evidence,
    ): ComponentCompatAssessment? = BuiltInComponents.registry().find(typeId)
        ?.let { evaluateComponent(it, env, deepProbe, evidence) }

    fun evaluateComponent(
        meta: ComponentMeta,
        env: PassiveDeviceEnv,
        deepProbe: DeepProbeResult? = env.deepProbe,
        evidence: Map<String, CompatFailureEvidence> = env.evidence,
    ): ComponentCompatAssessment {
        val constraint = ComponentCompatCatalog.constraint(meta.typeId)
        fun result(
            status: CompatStatus,
            reason: CompatReasonCode,
            summary: String,
            detail: String = "",
            hint: String = "",
            layer: ExecutionLayer? = null,
        ) = ComponentCompatAssessment(
            typeId = meta.typeId,
            name = meta.name,
            category = meta.category,
            kind = meta.kind.name,
            status = status,
            reasonCode = reason,
            selectedLayer = layer,
            summary = summary,
            detail = detail.ifBlank { summary },
            actionHint = hint,
        )

        // 1. Hardware / system services are decisive: no privilege layer can invent them.
        val missingHardware = constraint?.hardware
            .orEmpty()
            .filterNot { env.hardware.supports(it) }
        if (missingHardware.isNotEmpty()) {
            val names = missingHardware.joinToString("/") { it.label }
            val alternative = constraint?.alternativeHint?.takeIf { it.isNotBlank() }
            val noLabel = if (names.firstOrNull()?.code?.let { it < 128 } == true) "无 $names" else "无$names"
            return result(
                status = CompatStatus.UNSUPPORTED,
                reason = CompatReasonCode.HARDWARE_MISSING,
                summary = noLabel,
                detail = "本机未检测到 ${missingHardware.joinToString("、") { it.label }} 硬件或系统服务，无法执行「${meta.name}」。",
                hint = alternative ?: "请移除该步骤或改用不依赖该硬件的替代组件。",
            )
        }

        // 2. Filter declared execution layers by their Android API floors.
        val supported = meta.supports
        if (supported.isEmpty()) {
            return result(
                CompatStatus.UNSUPPORTED,
                CompatReasonCode.SDK_TOO_LOW,
                "没有可用执行层",
                "该组件未声明任何执行层。",
            )
        }
        val feasibleSupport = supported.filter { support ->
            val floor = constraint?.minSdkByLayer?.get(support.layer)
            floor == null || env.sdkInt >= floor
        }
        if (feasibleSupport.isEmpty()) {
            val floor = supported
                .mapNotNull { constraint?.minSdkByLayer?.get(it.layer) }
                .maxOrNull()
                ?: 26
            return result(
                status = CompatStatus.UNSUPPORTED,
                reason = CompatReasonCode.SDK_TOO_LOW,
                summary = "需 Android ${ComponentCompatCatalog.sdkLabel(floor)}+",
                detail = "本机为 Android ${ComponentCompatCatalog.sdkLabel(env.sdkInt)}（API ${env.sdkInt}），" +
                    "该组件的所有可行执行层都需要 Android ${ComponentCompatCatalog.sdkLabel(floor)}+。",
                hint = constraint?.alternativeHint?.takeIf { it.isNotBlank() }
                    ?: "请升级系统，或在更新的设备上使用该组件。",
            )
        }

        // 3. Try layers in the same priority as runtime execution.
        val priority = when (meta.kind) {
            ComponentKind.ACTION -> listOf(ExecutionLayer.ROOT, ExecutionLayer.NORMAL)
            ComponentKind.TRIGGER -> listOf(ExecutionLayer.XPOSED, ExecutionLayer.ROOT, ExecutionLayer.NORMAL)
            ComponentKind.CONDITION -> listOf(ExecutionLayer.XPOSED, ExecutionLayer.ROOT, ExecutionLayer.NORMAL)
        }
        val ordered = priority.mapNotNull { layer ->
            feasibleSupport.firstOrNull { it.layer == layer }
        }
        data class LayerOutcome(
            val layer: ExecutionLayer,
            val usable: Boolean,
            val status: CompatStatus? = null,
            val reason: CompatReasonCode? = null,
            val summary: String = "",
            val detail: String = "",
            val hint: String = "",
        )

        fun evaluateLayer(layer: ExecutionLayer): LayerOutcome = when (layer) {
            ExecutionLayer.NORMAL -> {
                if (env.normalReady) {
                    LayerOutcome(ExecutionLayer.NORMAL, usable = true)
                } else {
                    LayerOutcome(
                        ExecutionLayer.NORMAL,
                        usable = false,
                        status = CompatStatus.UNSUPPORTED,
                        reason = CompatReasonCode.LAYER_DEGRADED,
                        summary = "普通层不可用",
                        detail = "应用进程内的普通执行层当前不可用。",
                    )
                }
            }

            ExecutionLayer.ROOT -> {
                if (!env.rootReady) {
                    LayerOutcome(
                        ExecutionLayer.ROOT,
                        usable = false,
                        status = CompatStatus.NEEDS_PRIVILEGE,
                        reason = CompatReasonCode.PRIVILEGE_REQUIRED,
                        summary = if (env.rootSuFound) "需 Root（待授权）" else "需 Root",
                        detail = if (env.rootSuFound) {
                            "本机检测到 su，但尚未授权；该组件仅能通过 Root 层执行。"
                        } else {
                            "该组件仅能通过 Root 层执行，本机尚未检测到可用的 Root 授权。"
                        },
                        hint = "前往「设置 → 运行环境 → Root 与 LSPosed」完成授权。",
                    )
                } else {
                    val probe = deepProbe?.root
                    if (probe?.executed == true) {
                        val missingServices = constraint?.rootCmdServices.orEmpty()
                            .filterNot { it in probe.cmdServices }
                        if (missingServices.isNotEmpty()) {
                            LayerOutcome(
                                ExecutionLayer.ROOT,
                                usable = false,
                                status = CompatStatus.UNSUPPORTED,
                                reason = CompatReasonCode.ROOT_CMD_UNSUPPORTED,
                                summary = "Root 缺少 ${missingServices.joinToString("/")}",
                                detail = "只读体检发现本机 Root 环境缺少系统服务：${missingServices.joinToString("、")}，无法执行「${meta.name}」。",
                                hint = constraint?.alternativeHint?.takeIf { it.isNotBlank() }
                                    ?: "请手动使用系统设置完成相同操作。",
                            )
                        } else {
                            val missingBinaries = constraint?.rootBinaries.orEmpty()
                                .filterNot { it in probe.binaries }
                            val missingTouch = constraint?.touchInputNodes == true && !probe.touchInputNodes
                            if (missingBinaries.isNotEmpty() || missingTouch) {
                                val missing = buildList {
                                    addAll(missingBinaries)
                                    if (missingTouch) add("/dev/input/event*")
                                }.joinToString("、")
                                LayerOutcome(
                                    ExecutionLayer.ROOT,
                                    usable = false,
                                    status = CompatStatus.UNSUPPORTED,
                                    reason = CompatReasonCode.ROOT_CMD_UNSUPPORTED,
                                    summary = "Root 缺少 $missing",
                                    detail = "只读体检发现本机 Root 环境缺少触摸输入能力（$missing），无法执行「${meta.name}」。",
                                    hint = "请改用无障碍手势或系统设置中的替代操作。",
                                )
                            } else {
                                LayerOutcome(ExecutionLayer.ROOT, usable = true)
                            }
                        }
                    } else {
                        LayerOutcome(ExecutionLayer.ROOT, usable = true)
                    }
                }
            }

            ExecutionLayer.XPOSED -> {
                val family = ComponentCompatCatalog.hookFamilyOf(meta.typeId)
                val hook = checkXposedHook(env, family)
                when (hook) {
                    XposedCheck.Ok -> LayerOutcome(ExecutionLayer.XPOSED, usable = true)
                    is XposedCheck.Privilege -> LayerOutcome(
                        layer = ExecutionLayer.XPOSED,
                        usable = false,
                        status = CompatStatus.NEEDS_PRIVILEGE,
                        reason = CompatReasonCode.PRIVILEGE_REQUIRED,
                        summary = hook.summary,
                        detail = hook.detail,
                        hint = hook.hint,
                    )
                    is XposedCheck.Unsupported -> LayerOutcome(
                        layer = ExecutionLayer.XPOSED,
                        usable = false,
                        status = CompatStatus.UNSUPPORTED,
                        reason = CompatReasonCode.HOOK_FAMILY_UNAVAILABLE,
                        summary = hook.summary,
                        detail = hook.detail,
                        hint = hook.hint,
                    )
                }
            }
        }

        val outcomes = ordered.map { evaluateLayer(it.layer) }
        val selected = outcomes.firstOrNull { it.usable }
        if (selected == null) {
            // Prefer an explicit UNSUPPORTED blocker (ROM hook missing / Root services missing)
            // over a privilege prompt; otherwise report the highest layer that needs unlocking.
            val unsupported = outcomes.firstOrNull { it.status == CompatStatus.UNSUPPORTED }
            val fallback = unsupported ?: outcomes.firstOrNull { it.status == CompatStatus.NEEDS_PRIVILEGE }
                ?: outcomes.first()
            return result(
                status = fallback.status ?: CompatStatus.UNSUPPORTED,
                reason = fallback.reason ?: CompatReasonCode.SDK_TOO_LOW,
                summary = fallback.summary,
                detail = fallback.detail,
                hint = fallback.hint,
                layer = null,
            )
        }

        val layer = selected.layer

        // 4. Runtime / special permissions for the selected layer.
        val required = requiredPermissions(meta, layer)
        val relevant = required.filter { isPermissionRelevant(it, env.sdkInt) }
        val missingPermissions = relevant.filterNot { it in env.permissionsGranted }
        if (missingPermissions.isNotEmpty()) {
            val names = missingPermissions.joinToString("、") { key ->
                env.permissionLabels[key]?.takeIf { it.isNotBlank() } ?: permissionLabel(key)
            }
            return result(
                status = CompatStatus.NEEDS_PERMISSION,
                reason = CompatReasonCode.PERMISSION_MISSING,
                summary = "待授权",
                detail = "「${meta.name}」还需要：$names。",
                hint = "前往「设置 → 运行环境 → 权限管理」授权后重试。",
                layer = layer,
            )
        }

        // 5. Verified environment failure recorded by the runtime for this OS + app version.
        val failure = evidence[meta.typeId]
        if (failure != null) {
            return result(
                status = CompatStatus.UNSUPPORTED,
                reason = CompatReasonCode.RUNTIME_VERIFIED_FAILED,
                summary = "本机实测失败",
                detail = "最近一次真实执行已失败：${failure.detail.ifBlank { "环境不支持" }}。" +
                    "该记录仅对当前系统指纹与版本有效，系统或应用更新后会自动重检。",
                hint = constraint?.alternativeHint?.takeIf { it.isNotBlank() }
                    ?: "请改用替代组件，或等待系统/应用更新后重新体检。",
                layer = layer,
            )
        }

        // 6. A deep-probe check can surface a transient live-service problem that permissions
        // alone cannot see (e.g. notification access enabled but the listener is not bound yet).
        val transientHint = liveServiceHint(required, deepProbe)
        if (transientHint != null) {
            return result(
                status = CompatStatus.DEGRADED,
                reason = CompatReasonCode.LAYER_DEGRADED,
                summary = "降级可用",
                detail = transientHint,
                hint = "请按提示重新启用对应系统服务，或重启应用后再次运行深度体检。",
                layer = layer,
            )
        }

        // 7. High-OEM-variance paths need one deep probe (or a previous run) before READY.
        if (constraint?.highOemRisk == true && deepProbe?.completed != true) {
            return result(
                status = CompatStatus.UNVERIFIED_ROM,
                reason = CompatReasonCode.ROM_UNVERIFIED,
                summary = "待深度体检",
                detail = "该能力依赖 ${env.romFamily} 的 OEM 实现，尚未在本机验证；请运行一次只读深度体检。",
                hint = "前往「设备兼容体检」运行只读深度体检，不会修改任何系统设置。",
                layer = layer,
            )
        }

        // 7. Known capability degradation for the selected layer.
        if (layer == ExecutionLayer.XPOSED &&
            constraint?.requiresIntercept == true &&
            env.bridgeType == BRIDGE_CLASSIC
        ) {
            return result(
                status = CompatStatus.DEGRADED,
                reason = CompatReasonCode.HOOK_BRIDGE_CLASSIC_NO_INTERCEPT,
                summary = "降级可用",
                detail = "当前使用 Classic Xposed 桥接，只能观察事件，无法拦截按键或手势；Classic 桥接不可吞事件。",
                hint = "升级到支持 API 102 桥接的 LSPosed 后即可恢复完整拦截能力。",
                layer = layer,
            )
        }
        val degradedHint = constraint?.degradedByLayer?.get(layer)
        if (!degradedHint.isNullOrBlank()) {
            return result(
                status = CompatStatus.DEGRADED,
                reason = CompatReasonCode.LAYER_DEGRADED,
                summary = "降级可用",
                detail = degradedHint,
                hint = if (layer == ExecutionLayer.NORMAL) {
                    "授予 Root 后可由 Root 层静默执行，当前普通层仍可完成操作。"
                } else "",
                layer = layer,
            )
        }

        return result(
            status = CompatStatus.READY,
            reason = CompatReasonCode.OK,
            summary = "已就绪",
            detail = "在 ${layer.name} 层可用，硬件、系统版本、权限与 Hook 条件均满足。",
            layer = layer,
        )
    }

    private sealed interface XposedCheck {
        data object Ok : XposedCheck
        data class Privilege(val summary: String, val detail: String, val hint: String) : XposedCheck
        data class Unsupported(val summary: String, val detail: String, val hint: String) : XposedCheck
    }

    private fun checkXposedHook(env: PassiveDeviceEnv, family: SystemHookFamily?): XposedCheck {
        if (family == null) {
            return if (env.lsposedActive || env.systemHookLoaded) {
                XposedCheck.Ok
            } else {
                XposedCheck.Privilege(
                    summary = "需 LSPosed",
                    detail = "该组件依赖 LSPosed 模块或方法钩子；本机尚未激活模块。",
                    hint = "在 LSPosed 管理器中启用本模块并勾选作用域。",
                )
            }
        }
        if (family.systemServer) {
            if (env.systemHookLoaded) {
                if ((env.systemHookFamilies and family.mask) != 0) return XposedCheck.Ok
                if (family == SystemHookFamily.KEYGUARD &&
                    env.systemUiLoaded &&
                    (env.systemUiFamilies and family.mask) != 0
                ) return XposedCheck.Ok
                return XposedCheck.Unsupported(
                    summary = "ROM 缺钩子",
                    detail = "LSPosed 系统框架已加载，但此 ROM 未命中「${family.label}」钩子族（hooks=0）。",
                    hint = "该 ROM 改写了对应系统方法，请改用普通层或 Root 替代组件。",
                )
            }
            if (family == SystemHookFamily.KEYGUARD &&
                env.systemUiLoaded &&
                (env.systemUiFamilies and family.mask) != 0
            ) return XposedCheck.Ok
            return XposedCheck.Privilege(
                summary = "需 LSPosed 系统框架",
                detail = "该组件依赖系统框架只读钩子（${family.label}）；请启用 LSPosed 系统框架作用域。",
                hint = "在 LSPosed 中勾选「系统框架」作用域并重启。",
            )
        }
        if (env.systemUiLoaded) {
            if ((env.systemUiFamilies and family.mask) != 0) return XposedCheck.Ok
            return XposedCheck.Unsupported(
                summary = "ROM 缺钩子",
                detail = "SystemUI 钩子已连接，但此 ROM 未命中「${family.label}」候选（hooks=0）。",
                hint = "该 ROM 改写了 SystemUI 候选方法，请改用普通层或 Root 替代组件。",
            )
        }
        return XposedCheck.Privilege(
            summary = "需 LSPosed SystemUI",
            detail = "该组件依赖 SystemUI 只读钩子（${family.label}）；请在 LSPosed 中勾选 SystemUI 作用域。",
            hint = "在 LSPosed 中勾选「SystemUI」作用域并重启。",
        )
    }

    /** Mirrors [TriggerLayers.requiredPermissionsFor] semantics without Android dependencies. */
    internal fun requiredPermissions(meta: ComponentMeta, layer: ExecutionLayer): List<String> {
        if (meta.kind != ComponentKind.TRIGGER) {
            val support = meta.supports.firstOrNull { it.layer == layer }
            val layerBound = meta.supports.flatMap { it.permissions }.toSet()
            val unmapped = meta.permissions.filterNot { it in layerBound }
            return (support?.permissions.orEmpty() + unmapped).distinct()
        }
        val support = meta.supports.firstOrNull { it.layer == layer } ?: return meta.permissions
        val normal = meta.supports.firstOrNull { it.layer == ExecutionLayer.NORMAL }?.permissions.orEmpty()
        val layerBound = meta.supports.flatMap { it.permissions }.toSet()
        val unmapped = meta.permissions.filterNot { it in layerBound }
        val fallback = if (layer == ExecutionLayer.XPOSED) emptyList() else normal
        return (support.permissions + fallback + unmapped).distinct()
    }

    private fun liveServiceHint(
        requiredPermissions: List<String>,
        deepProbe: DeepProbeResult?,
    ): String? {
        val checks = deepProbe?.checks.orEmpty().associateBy { it.id }
        if ("notification_listener" in requiredPermissions) {
            val check = checks["notification.listener"]
            if (check?.status == CompatStatus.DEGRADED) {
                return "通知使用权已启用，但监听服务当前未连接；请关闭再开启通知使用权，或重启应用后再试。"
            }
        }
        if ("a11y" in requiredPermissions) {
            val check = checks["a11y.live"]
            if (check?.status == CompatStatus.DEGRADED) {
                return "无障碍服务已启用，但当前进程尚未连接；请重新打开无障碍开关或重启服务。"
            }
        }
        return null
    }

    private fun isPermissionRelevant(key: String, sdkInt: Int): Boolean = when (key) {
        "bluetooth_connect" -> sdkInt >= 31
        "local_network" -> sdkInt >= 37
        "notify" -> sdkInt >= 33
        else -> true
    }

    private fun permissionLabel(key: String): String = when (key) {
        "a11y" -> "无障碍服务"
        "notify" -> "通知权限"
        "foreground_app" -> "使用情况访问"
        "write_settings" -> "修改系统设置"
        "location" -> "定位权限"
        "record_audio" -> "录音权限"
        "phone_state" -> "电话状态权限"
        "sms" -> "短信权限"
        "send_sms" -> "发送短信权限"
        "local_network" -> "本地网络权限"
        "bluetooth_connect" -> "蓝牙连接权限"
        "dnd" -> "勿扰权限"
        else -> key
    }

    fun summarize(assessments: List<ComponentCompatAssessment>): String {
        val ready = assessments.count { it.status == CompatStatus.READY }
        val unsupported = assessments.count { it.status == CompatStatus.UNSUPPORTED }
        val degraded = assessments.count { it.status == CompatStatus.DEGRADED }
        val suffix = if (degraded > 0) " · $degraded 降级" else ""
        return "$ready 就绪 · $unsupported 项不兼容$suffix"
    }

    fun counts(assessments: List<ComponentCompatAssessment>): Map<String, Int> =
        CompatStatus.entries.associate { status ->
            status.name to assessments.count { it.status == status }
        }

    fun buildReport(
        env: PassiveDeviceEnv,
        components: List<ComponentCompatAssessment>,
        deepProbe: DeepProbeResult? = env.deepProbe,
        generatedAtEpochMs: Long = System.currentTimeMillis(),
    ): DeviceCompatReport = DeviceCompatReport(
        generatedAtEpochMs = generatedAtEpochMs,
        deviceFingerprintHash = env.deviceFingerprintHash,
        romFamily = env.romFamily,
        sdkInt = env.sdkInt,
        renderTier = env.renderTier,
        bridgeType = env.bridgeType,
        hookCandidates = env.candidateCounts.toSortedMap(),
        hardwareFlags = env.hardware.asFlags(),
        hardwareLabels = HardwareFeature.entries.associate { feature ->
            feature.name to env.hardware.supports(feature)
        },
        systemCheckItems = deepProbe?.checks.orEmpty(),
        components = components,
        counts = counts(components),
    )

    fun renderJson(report: DeviceCompatReport): String = reportJson.encodeToString(report)

    fun renderMarkdown(report: DeviceCompatReport): String = buildString {
        appendLine("# 设备兼容体检报告")
        appendLine()
        appendLine("- 生成时间：${report.generatedAtEpochMs}")
        appendLine("- 系统指纹哈希：`${report.deviceFingerprintHash.ifBlank { "未采集" }}`")
        appendLine("- ROM 家族：${report.romFamily}")
        appendLine("- Android API：${report.sdkInt}（${ComponentCompatCatalog.sdkLabel(report.sdkInt)}）")
        appendLine("- 图形档位：${report.renderTier.ifBlank { "标准" }}")
        appendLine("- Hook 桥接：${report.bridgeType.ifBlank { "未知" }}")
        appendLine()
        appendLine("## 支持度摘要")
        appendLine()
        report.counts.forEach { (status, count) ->
            appendLine("- $status：$count")
        }
        appendLine()
        if (report.systemCheckItems.isNotEmpty()) {
            appendLine("## 系统能力体检")
            appendLine()
            report.systemCheckItems.forEach { check ->
                val detail = check.detail.takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
                appendLine("- [${check.status.label}] ${check.title}：${check.summary}$detail")
            }
            appendLine()
        }
        val unsupported = report.components.filter { it.status == CompatStatus.UNSUPPORTED }
        val degraded = report.components.filter { it.status == CompatStatus.DEGRADED }
        val privilege = report.components.filter { it.status == CompatStatus.NEEDS_PRIVILEGE }
        val permission = report.components.filter { it.status == CompatStatus.NEEDS_PERMISSION }
        val unverified = report.components.filter { it.status == CompatStatus.UNVERIFIED_ROM }
        appendLine("## 不兼容组件（${unsupported.size}）")
        appendLine()
        if (unsupported.isEmpty()) appendLine("- 无")
        unsupported.forEach { item ->
            appendLine("- ${item.kind} ${item.name}（`${item.typeId}`）：${item.summary} — ${item.detail}")
        }
        appendLine()
        appendLine("## 降级可用（${degraded.size}）")
        appendLine()
        if (degraded.isEmpty()) appendLine("- 无")
        degraded.forEach { item ->
            appendLine("- ${item.kind} ${item.name}（`${item.typeId}`）：${item.detail}")
        }
        appendLine()
        appendLine("## 待解锁层（${privilege.size}）")
        appendLine()
        if (privilege.isEmpty()) appendLine("- 无")
        privilege.forEach { item ->
            appendLine("- ${item.kind} ${item.name}（`${item.typeId}`）：${item.summary}")
        }
        appendLine()
        appendLine("## 待授权（${permission.size}）")
        appendLine()
        if (permission.isEmpty()) appendLine("- 无")
        permission.forEach { item ->
            appendLine("- ${item.kind} ${item.name}（`${item.typeId}`）：${item.detail}")
        }
        appendLine()
        appendLine("## 待体检验证（${unverified.size}）")
        appendLine()
        if (unverified.isEmpty()) appendLine("- 无")
        unverified.forEach { item ->
            appendLine("- ${item.kind} ${item.name}（`${item.typeId}`）：${item.detail}")
        }
        appendLine()
        appendLine("> 本报告由只读体检生成，不包含账号、剪贴板、通知内容或设备唯一标识明文。")
    }
}
