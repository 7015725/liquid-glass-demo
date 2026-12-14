package com.flowglass.demo.xposed.method

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Process
import android.os.UserHandle
import android.util.Log
import com.flowglass.demo.system.log.DiagnosticChannel
import com.flowglass.demo.system.log.DiagnosticLevel
import com.flowglass.demo.system.log.FlowLog
import com.flowglass.engine.log.TraceRedaction
import com.flowglass.engine.methodhook.MethodHookNames
import com.flowglass.engine.methodhook.MethodHookStatus
import com.flowglass.engine.methodhook.MethodHookVariables
import com.flowglass.engine.methodhook.MethodHookWireEnvelope
import com.flowglass.engine.methodhook.MethodHookWireJson
import com.flowglass.engine.methodhook.MethodHookWirePacket
import java.io.File

/**
 * Exported on purpose: the target app must be able to bind without holding our signature
 * permission. The Binder entry validates the calling UID/user/package, the per-hook HMAC and the
 * session/sequence before accepting anything. There is no other exported method surface.
 */
class MethodHookEventService : Service() {
    private val secrets by lazy { MethodHookSecrets(this) }
    private val guard = MethodHookReplayGuard()
    /**
     * 按调用方 UID 的粗粒度入口预算：在解析包体、读配置之前生效，未知 hookId 也计入。
     * 单个目标应用最多 8 个进程是文档支持的范围，这里给到 8 × 300 的余量。
     */
    private val uidLimiter = MethodHookIngressLimiter(defaultBudgetPerMinute = 2_400)
    private val controlLimiter = MethodHookIngressLimiter(defaultBudgetPerMinute = 600)
    private val runtimeSpecs = RuntimeSpecCache(load = { MethodHookConfigPublisher.readRuntime(this) })
    private val verifier by lazy {
        MethodHookEventVerifier(
            specFor = { hookId -> runtimeSpecs.spec(hookId) },
            tokenFor = { hookId -> secrets.token(hookId) },
            onEvent = { hookId, variables ->
                MethodHookEventSink.publish(hookId, variables)
            },
            onStatus = { report ->
                MethodHookStatusRegistry.update(
                    MethodHookStatusRegistry.Entry(
                        hookId = report.hookId,
                        packageName = report.packageName,
                        userId = report.userId,
                        processName = report.processName,
                        status = report.status,
                        detail = report.detail,
                        updatedAt = System.currentTimeMillis(),
                    )
                )
            },
        )
    }

    private val binder = object : IMethodHookEvent.Stub() {
        override fun send(packet: String?): Boolean {
            if (packet == null || packet.length > MAX_PACKET_CHARS) return true
            return try {
                val callingUid = Binder.getCallingUid()
                val helloPacket = isHello(packet)
                // 预算在解析/配置解码之前扣：超量包直接出队，不再消耗宿主 CPU。
                // hello 单独走控制桶并允许重试（false），否则目标端会把唯一的 hello 出队后永久失联；
                // 数据包超量返回 true，让客户端出队而不是卡在队首重试。
                if (helloPacket) {
                    if (!controlLimiter.tryAcquire("ctl:$callingUid")) {
                        if (FlowLog.isChannelEnabled(DiagnosticChannel.HOOK)) {
                            FlowLog.hook(DiagnosticLevel.WARN, "MethodHook", "入口限流丢弃 uid=$callingUid hello=true")
                        }
                        return false
                    }
                } else if (!uidLimiter.tryAcquire("uid:$callingUid")) {
                    if (FlowLog.isChannelEnabled(DiagnosticChannel.HOOK)) {
                        FlowLog.hook(DiagnosticLevel.WARN, "MethodHook", "入口限流丢弃 uid=$callingUid hello=false")
                    }
                    return true
                }
                val caller = MethodHookCaller(
                    uid = callingUid,
                    userId = MethodHookUser.idOfUid(callingUid),
                    packages = packageManager.getPackagesForUid(callingUid)?.toSet().orEmpty(),
                )
                val result = verifier.verify(caller, packet, guard)
                if (result is MethodHookVerification.Rejected) {
                    Log.w(TAG, "rejected method-hook packet: ${result.reason.take(120)}")
                }
                // 永久性拒绝（含入口限流）返回 true，让目标端把数据包出队；但 hello 被拒绝时绝不能返回 true，
                // 否则目标端会误认为握手已成功并把该 hook 记为 greeted，导致后续数据包永久被重放保护拒绝。
                result is MethodHookVerification.Accepted ||
                    (!helloPacket && result is MethodHookVerification.Rejected && !result.retryable)
            } catch (failure: Throwable) {
                Log.w(TAG, "method-hook packet failed: ${failure.javaClass.simpleName}")
                if (FlowLog.isChannelEnabled(DiagnosticChannel.HOOK)) {
                    FlowLog.hook(DiagnosticLevel.ERROR, "MethodHook", "处理异常：${failure.javaClass.simpleName}", failure)
                }
                false
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // The App process can be started by this bind before the UI exists. Publish the current
        // hooks so a target app that starts later reads a consistent token/spec pair.
        runCatching { MethodHookConfigPublisher.publish(this) }
        runtimeSpecs.invalidate()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    /** hello 是每个 hook/进程唯一的会话建立包，用紧凑 JSON 里的类型字段做廉价判定。 */
    private fun isHello(packet: String): Boolean =
        packet.contains("\"type\":\"hello\"") || packet.contains("\\\"type\\\":\\\"hello\\\"")

    private companion object {
        const val TAG = "FlowGlass/MethodHook"
        const val MAX_PACKET_CHARS = 64 * 1024
    }
}

/** PR-5 replaces this no-op with the trigger event bus subscription. */
object MethodHookEventSink {
    @Volatile
    var listener: ((String, Map<String, String>) -> Unit)? = null

    fun publish(hookId: String, variables: Map<String, String>) {
        runCatching { listener?.invoke(hookId, variables) }
    }
}

internal sealed interface MethodHookVerification {
    data object Accepted : MethodHookVerification
        /** [retryable] 为 false 时目标端应直接把包出队，而不是保留队首无限重试。 */
    data class Rejected(val reason: String, val retryable: Boolean = false) : MethodHookVerification
}

internal class MethodHookEventVerifier(
    private val specFor: (String) -> com.flowglass.engine.methodhook.MethodHookSpec?,
    private val tokenFor: (String) -> String?,
    private val onEvent: (String, Map<String, String>) -> Unit,
    private val onStatus: (StatusReport) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ingress: MethodHookIngressLimiter = MethodHookIngressLimiter(),
) {
    data class StatusReport(
        val hookId: String,
        val packageName: String,
        val userId: Int,
        val processName: String,
        val status: String,
        val detail: String?,
    )

    fun verify(
        caller: MethodHookCaller,
        packetText: String,
        guard: MethodHookReplayGuard,
    ): MethodHookVerification {
        val packet = runCatching { MethodHookWireJson.decodePacket(packetText) }
            .getOrElse { return reject(caller, "packet 不是合法 JSON") }
        if (packet.body.length > MAX_BODY_CHARS || packet.body.isEmpty()) {
            return reject(caller, "body 过大或为空", hookId = packet.hookId)
        }
        val spec = specFor(packet.hookId)
            ?: return reject(
                caller = caller,
                reason = "未知应用方法调用",
                // hello 允许重试：配置可能刚发布、缓存还没刷新，丢掉 hello 会让这个进程永久失联。
                retryable = isHelloBody(packet.body, packetText),
                hookId = packet.hookId,
            )
        // 调用方校验是廉价的，必须先做：否则任意外部应用都能用猜到的 hookId 消耗目标应用
        // 的配额，把合法事件挤掉。
        if (!MethodHookCallerValidator.matches(caller, spec)) {
            return reject(caller, "调用方 UID/user/包名不匹配", hookId = spec.id)
        }
        // 预算按「spec 上限 × 8 个进程」给足，避免多进程聚合被误伤；UID 级桶另有总量上限。
        if (!ingress.tryAcquire(spec.id, spec.maxCallsPerMinute * 8)) {
            return reject(
                caller = caller,
                reason = "入口限流：该钩子超出每分钟预算",
                retryable = isHelloBody(packet.body, packetText),
                hookId = spec.id,
            )
        }
        val token = tokenFor(spec.id)
            ?: return reject(caller, "没有应用方法调用 token", hookId = spec.id)
        if (!MethodHookHmac.verify(token, packet.body, packet.mac)) {
            return reject(caller, "HMAC 校验失败", hookId = spec.id)
        }
        val envelope = runCatching { MethodHookWireJson.decodeEnvelope(packet.body) }
            .getOrElse { return reject(caller, "body 不是合法 JSON", hookId = spec.id) }
        if (envelope.hookId != spec.id) {
            return reject(caller, "body 调用标识不匹配", hookId = spec.id)
        }
        if (envelope.packageName != spec.packageName || envelope.userId != spec.userId) {
            return reject(caller, "包名或用户与配置不匹配", hookId = spec.id)
        }
        if (!isValidProcessName(envelope.processName, spec.packageName)) {
            return reject(caller, "进程名不匹配", hookId = spec.id)
        }
        val key = MethodHookReplayGuard.Key(
            hookId = spec.id,
            packageName = spec.packageName,
            userId = spec.userId,
            processName = envelope.processName,
        )
        when (envelope.type) {
            MethodHookWireEnvelope.TYPE_HELLO -> {
                if (!guard.hello(key, envelope.session, envelope.timestamp)) {
                    return reject(caller, "hello 时间戳或会话无效", hookId = spec.id)
                }
                if (FlowLog.isChannelEnabled(DiagnosticChannel.HOOK)) {
                    FlowLog.hook(
                        DiagnosticLevel.INFO,
                        "MethodHook",
                        "握手成功 hook=${spec.id} pkg=${spec.packageName} proc=${envelope.processName}",
                    )
                }
                return MethodHookVerification.Accepted
            }
            MethodHookWireEnvelope.TYPE_INSTALL, TYPE_RATE -> {
                if (!guard.accept(key, envelope.session, envelope.seq, envelope.timestamp)) {
                    return reject(caller, "安装状态 seq/session 无效", hookId = spec.id)
                }
                val status = envelope.status
                    ?.takeIf { it in allowedStatuses }
                    ?: return reject(caller, "未知安装状态", hookId = spec.id)
                val trimmedDetail = envelope.detail?.take(MAX_DETAIL_CHARS)
                onStatus(
                    StatusReport(
                        hookId = spec.id,
                        packageName = spec.packageName,
                        userId = spec.userId,
                        processName = envelope.processName,
                        status = status,
                        detail = trimmedDetail,
                    )
                )
                if (FlowLog.isChannelEnabled(DiagnosticChannel.HOOK)) {
                    val detailPart = trimmedDetail?.take(160)?.takeIf { it.isNotBlank() }?.let { " detail=$it" }.orEmpty()
                    FlowLog.hook(
                        DiagnosticLevel.INFO,
                        "MethodHook",
                        "状态变更 hook=${spec.id} pkg=${spec.packageName} status=$status$detailPart",
                    )
                }
                return MethodHookVerification.Accepted
            }
            MethodHookWireEnvelope.TYPE_EVENT -> {
                if (!guard.accept(key, envelope.session, envelope.seq, envelope.timestamp)) {
                    return reject(caller, "事件 seq/session 无效", hookId = spec.id)
                }
                // 变量名在发送侧做过 trim，接收侧必须用同一套归一化比较，否则合法名字会被当成未声明。
                val expected = buildSet {
                    addAll(MethodHookVariables.reserved)
                    spec.extractions.mapTo(this) { MethodHookNames.normalizeExtractionName(it.name) }
                }
                // 上限按「保留元数据 + 本钩子声明的提取项」计算：固定 40 会在提取项较多时
                // 把合法事件判成「变量过多」，而模型本身允许更多提取项。
                if (envelope.variables.size > expected.size) {
                    return reject(caller, "变量过多", hookId = spec.id)
                }
                val normalized = LinkedHashMap<String, String>(envelope.variables.size)
                for ((key, value) in envelope.variables) {
                    normalized[MethodHookNames.normalizeExtractionName(key)] = value
                }
                if (normalized.keys.any { it !in expected }) {
                    return reject(caller, "包含未声明的变量", hookId = spec.id)
                }
                if (normalized.values.any { it.length > MAX_VALUE_CHARS }) {
                    return reject(caller, "变量值过长", hookId = spec.id)
                }
                onEvent(spec.id, normalized)
                if (FlowLog.isChannelEnabled(DiagnosticChannel.HOOK)) {
                    val safeVars = normalized.entries.joinToString(", ") { (k, v) ->
                        "$k=${TraceRedaction.text(k, v).take(160)}"
                    }
                    val suffix = if (safeVars.isNotEmpty()) " vars={$safeVars}" else ""
                    FlowLog.hook(
                        DiagnosticLevel.INFO,
                        "MethodHook",
                        "触发事件 hook=${spec.id} pkg=${spec.packageName}$suffix",
                    )
                }
                return MethodHookVerification.Accepted
            }
            else -> return reject(caller, "未知包类型", hookId = spec.id)
        }
    }

    private fun reject(
        caller: MethodHookCaller,
        reason: String,
        retryable: Boolean = false,
        hookId: String? = null,
    ): MethodHookVerification.Rejected {
        if (FlowLog.isChannelEnabled(DiagnosticChannel.HOOK)) {
            val detail = buildString {
                append("拒绝包：").append(reason)
                append(" uid=").append(caller.uid)
                if (!hookId.isNullOrBlank()) append(" hook=").append(hookId)
                if (retryable) append(" retryable=true")
            }
            FlowLog.hook(DiagnosticLevel.WARN, "MethodHook", detail)
        }
        return MethodHookVerification.Rejected(reason, retryable)
    }

    /** 只用于决定「能否重试」：body 已受长度限制，紧凑 JSON 的类型字段可直接判定。 */
    private fun isHelloBody(body: String, packetText: String): Boolean =
        body.contains("\"type\":\"hello\"") || packetText.contains("\"type\":\"hello\"")

    private fun isValidProcessName(processName: String, packageName: String): Boolean =
        processName == packageName || processName.startsWith("$packageName:")

    private companion object {
        const val MAX_BODY_CHARS = 48 * 1024
        const val MAX_VALUE_CHARS = 512
        const val MAX_DETAIL_CHARS = 300
        const val TYPE_RATE = "rate"
        val allowedStatuses = setOf(
            MethodHookStatus.INSTALLED,
            MethodHookStatus.NOT_FOUND,
            MethodHookStatus.AMBIGUOUS,
            MethodHookStatus.FAILED,
            MethodHookStatus.BLOCKED,
            MethodHookStatus.RATE_LIMITED,
        )
    }
}
