package com.flowglass.demo.system.compat

import android.app.ActivityManager
import android.app.NotificationManager
import android.app.KeyguardManager
import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import com.flowglass.demo.system.DeviceCompatProfile
import com.flowglass.demo.system.EngineDiagnostics
import com.flowglass.demo.system.FlowAccessibilityService
import com.flowglass.demo.system.KeepAlive
import com.flowglass.demo.system.Perms
import com.flowglass.demo.system.Root
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.system.SystemUiSettings
import com.flowglass.demo.system.exec.LayerStatus
import com.flowglass.demo.system.trigger.FlowNotificationListener
import com.flowglass.demo.ui.GlassGrainShader
import com.flowglass.demo.xposed.ModuleStatus
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.ComponentMeta
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Passive (<50ms) and user-triggered read-only deep probes for the compatibility report.
 *
 * Passive collection never prompts for Root, never touches another app and never writes system
 * state. Deep probing runs on IO with a hard timeout and executes only read-only shell commands.
 */
object DeviceCapabilityProbe {
    private const val DEEP_PROBE_TIMEOUT_MS = 15_000L
    private const val ROOT_PROBE_TIMEOUT_MS = 6_000L
    private const val ROOT_OUTPUT_LIMIT = 64 * 1024
    private const val CMD_MARKER = "FLOWGLASS_CMD_LIST"
    private const val BIN_MARKER = "FLOWGLASS_BINARIES"
    private const val INPUT_MARKER = "FLOWGLASS_INPUT_NODES"
    private const val RESTRICTED_MARKER = "FLOWGLASS_RESTRICTED_SETTINGS"
    private const val RESUMED_MARKER = "FLOWGLASS_RESUMED_ACTIVITY"

    fun readOnlyRootProbeScript(packageName: String): String =
        ComponentCompatCatalog.readOnlyRootProbeScript(packageName)

    /**
     * Main-thread-safe passive snapshot. Root state comes from the cached layer snapshot (never
     * from a new su request); `Root.findSu()` is only a file existence check.
     */
    fun collectPassive(context: Context): PassiveDeviceEnv {
        val app = context.applicationContext ?: context
        val pm = app.packageManager
        val snapshot = DeviceCompatProfile.snapshot(app)
        val layer = LayerStatus.current()
        val permissions = runCatching {
            Perms.all.filter { runCatching { it.check(app) }.getOrDefault(false) }.map { it.key }.toSet()
        }.getOrDefault(emptySet())
        val permissionLabels = runCatching {
            Perms.all.associate { it.key to it.name }
        }.getOrDefault(emptyMap())
        val hookCandidates = runCatching {
            SystemHookSettings.candidateCounts(app) + SystemUiSettings.candidateCounts(app)
        }.getOrDefault(emptyMap())
        val rootReady = layer.stateOf(com.flowglass.engine.ExecutionLayer.ROOT) ==
            com.flowglass.demo.system.exec.LayerState.READY
        val lsposedActive = runCatching { ModuleStatus.isActive() }.getOrDefault(false)
        return PassiveDeviceEnv(
            sdkInt = Build.VERSION.SDK_INT,
            hardware = detectHardware(app, pm),
            permissionsGranted = permissions,
            permissionLabels = permissionLabels,
            normalReady = true,
            rootReady = rootReady,
            rootSuFound = rootReady || runCatching { Root.findSu() != null }.getOrDefault(false),
            lsposedActive = lsposedActive,
            systemHookLoaded = runCatching { SystemHookSettings.isLoaded(app) }.getOrDefault(false),
            systemHookFamilies = runCatching { SystemHookSettings.availableFamilies(app) }
                .getOrDefault(com.flowglass.demo.xposed.SystemHookFamily.defaultMask),
            systemUiLoaded = runCatching { SystemUiSettings.isLoaded(app) }.getOrDefault(false),
            systemUiFamilies = runCatching { SystemUiSettings.availableFamilies(app) }.getOrDefault(0),
            bridgeType = runCatching { SystemHookSettings.bridgeType(app) }
                .getOrDefault(BRIDGE_API102),
            candidateCounts = hookCandidates,
            romFamily = snapshot.rom.label,
            deviceFingerprintHash = fingerprintHash(app),
            renderTier = snapshot.glassTier.label,
            deepProbe = null,
            evidence = runCatching { ComponentCompatEvidenceStore.evidence(app) }.getOrDefault(emptyMap()),
        )
    }

    /**
     * Refreshes the passive layer snapshot off the main thread, then collects without prompting.
     * Used when entering the settings/health pages so a remembered Root grant is reflected.
     */
    suspend fun collectPassiveRefreshed(context: Context): PassiveDeviceEnv = withContext(Dispatchers.IO) {
        runCatching {
            LayerStatus.refresh(
                requestRoot = false,
                systemHookReady = SystemHookSettings.isAlive(context),
            )
        }
        collectPassive(context)
    }

    private fun detectHardware(context: Context, pm: PackageManager): HardwareProfile {
        val nfc = pm.hasSystemFeature(PackageManager.FEATURE_NFC)
        val flashlight = pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH)
        val telephony = pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY) ||
            pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_GSM) ||
            pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_CDMA)
        val bluetooth = pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH) ||
            pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
        val microphone = pm.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)
        val locationFeature = pm.hasSystemFeature(PackageManager.FEATURE_LOCATION) ||
            pm.hasSystemFeature(PackageManager.FEATURE_LOCATION_GPS) ||
            pm.hasSystemFeature(PackageManager.FEATURE_LOCATION_NETWORK)
        val location = locationFeature && runCatching {
            val manager = context.getSystemService(LocationManager::class.java)
            manager != null && manager.allProviders.isNotEmpty()
        }.getOrDefault(true)
        val vibrator = runCatching {
            if (Build.VERSION.SDK_INT >= 31) {
                val manager = context.getSystemService(VibratorManager::class.java)
                manager?.defaultVibrator?.hasVibrator() == true
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Vibrator::class.java)?.hasVibrator() == true
            }
        }.getOrDefault(false)
        val biometric = runCatching {
            val hasSensor = pm.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT) ||
                pm.hasSystemFeature(PackageManager.FEATURE_FACE) ||
                pm.hasSystemFeature(PackageManager.FEATURE_IRIS)
            val keyguard = context.getSystemService(KeyguardManager::class.java)
            hasSensor && keyguard?.isDeviceSecure == true
        }.getOrDefault(false)
        val tts = runCatching {
            val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
            val engineServices = pm.queryIntentServices(intent, 0)
            if (engineServices.isNotEmpty()) {
                true
            } else {
                // Package visibility can still hide the service list on some ROMs; a configured
                // default engine package is independent proof that TTS is usable.
                val defaultSynth = Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.TTS_DEFAULT_SYNTH,
                ).orEmpty()
                defaultSynth.isNotBlank() &&
                    runCatching { pm.getApplicationInfo(defaultSynth, 0); true }.getOrDefault(false)
            }
        }.getOrDefault(false)
        return HardwareProfile(
            nfc = nfc,
            flashlight = flashlight,
            telephony = telephony,
            bluetooth = bluetooth,
            microphone = microphone,
            location = location,
            vibrator = vibrator,
            biometric = biometric,
            tts = tts,
        )
    }

    private fun fingerprintHash(context: Context): String = runCatching {
        val raw = "${Build.FINGERPRINT}:${ComponentCompatEvidenceStore.currentVersionCode(context)}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        digest.take(12).joinToString("") { "%02x".format(it) }
    }.getOrDefault("")

    fun assessments(
        context: Context,
        deepProbe: DeepProbeResult? = null,
    ): List<ComponentCompatAssessment> {
        val env = collectPassive(context)
        return DeviceCompatEvaluator.evaluateAll(
            components = BuiltInComponents.registry().all(),
            env = env,
            deepProbe = deepProbe,
            evidence = env.evidence,
        )
    }

    fun assessmentsByType(
        context: Context,
        deepProbe: DeepProbeResult? = null,
    ): Map<String, ComponentCompatAssessment> = assessments(context, deepProbe).associateBy { it.typeId }

    fun quickSummary(context: Context): String =
        DeviceCompatEvaluator.summarize(assessments(context))

    fun assessType(context: Context, meta: ComponentMeta): ComponentCompatAssessment? =
        DeviceCompatEvaluator.evaluateComponent(meta, collectPassive(context))

    fun buildReport(
        context: Context,
        deepProbe: DeepProbeResult? = null,
        env: PassiveDeviceEnv? = null,
        generatedAtEpochMs: Long = System.currentTimeMillis(),
    ): DeviceCompatReport {
        val base = env ?: collectPassive(context)
        val components = DeviceCompatEvaluator.evaluateAll(
            components = BuiltInComponents.registry().all(),
            env = base,
            deepProbe = deepProbe,
            evidence = base.evidence,
        )
        return DeviceCompatEvaluator.buildReport(
            env = base,
            components = components,
            deepProbe = deepProbe,
            generatedAtEpochMs = generatedAtEpochMs,
        )
    }

    fun reportJson(context: Context, deepProbe: DeepProbeResult? = null): String =
        DeviceCompatEvaluator.renderJson(buildReport(context, deepProbe))

    fun reportMarkdown(context: Context, deepProbe: DeepProbeResult? = null): String =
        DeviceCompatEvaluator.renderMarkdown(buildReport(context, deepProbe))

    /** User-triggered, strictly read-only deep probe with a hard 15 second ceiling. */
    suspend fun runDeepProbe(context: Context): DeepProbeResult = withContext(Dispatchers.IO) {
        withTimeoutOrNull(DEEP_PROBE_TIMEOUT_MS) {
            collectDeepProbe(context)
        } ?: DeepProbeResult(
            completed = false,
            checks = listOf(
                SystemProbeCheck(
                    id = "deep.timeout",
                    category = "体检",
                    title = "只读深度体检",
                    status = CompatStatus.DEGRADED,
                    summary = "超时未完成",
                    detail = "只读体检超过 15 秒已中止，未执行任何写操作；可直接重试。",
                ),
            ),
            runtimeWarnings = listOf("只读体检超时"),
        )
    }

    private suspend fun collectDeepProbe(context: Context): DeepProbeResult {
        val app = context.applicationContext ?: context
        val checks = mutableListOf<SystemProbeCheck>()
        val warnings = mutableListOf<String>()

        // 1. AGSL real shader compilation on Android 13+.
        val shaderOk: Boolean? = if (Build.VERSION.SDK_INT >= 33) {
            runCatching {
                android.graphics.RuntimeShader(GlassGrainShader)
                true
            }.getOrElse {
                warnings += "AGSL 着色器编译失败：${it.javaClass.simpleName}"
                false
            }
        } else null
        checks += SystemProbeCheck(
            id = "graphics.agsl",
            category = "图形渲染",
            title = "AGSL 玻璃着色器",
            status = when (shaderOk) {
                true -> CompatStatus.READY
                false -> CompatStatus.DEGRADED
                null -> CompatStatus.DEGRADED
            },
            summary = when (shaderOk) {
                true -> "着色器可编译"
                false -> "驱动不兼容，玻璃已降级"
                null -> "Android 13 以下不使用 AGSL"
            },
            detail = "只读编译 GlassGrain 着色器；失败时界面自动走不透明安全填充，不影响其他功能。",
        )

        // 2. OEM settings-page reachability via resolveActivity (never starts the activity).
        val pages = linkedMapOf<String, Boolean>()
        fun page(key: String, label: String, intent: Intent) {
            pages[key] = runCatching {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                app.packageManager.resolveActivity(intent, 0) != null
            }.getOrDefault(false)
        }
        page("autoStart", "自启动管理", Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.parse("package:${app.packageName}")))
        pages["autoStartOem"] = runCatching { KeepAlive.autoStartReachable(app) }.getOrDefault(false)
        pages["backgroundPopup"] = runCatching { KeepAlive.backgroundPopupReachable(app) }.getOrDefault(false)
        page("batteryOptimization", "电池优化", KeepAlive.batteryIntent(app))
        page("accessibility", "无障碍设置", Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        page("notificationAccess", "通知使用权", Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        page("exactAlarm", "精确闹钟", Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).setData(Uri.parse("package:${app.packageName}")))
        if (Build.VERSION.SDK_INT >= 29) {
            page("wifiPanel", "Wi-Fi 设置面板", Intent(Settings.Panel.ACTION_WIFI))
        }
        val reachable = pages.values.count { it }
        checks += SystemProbeCheck(
            id = "settings.reachability",
            category = "系统设置",
            title = "OEM 设置页可达性",
            status = if (reachable > 0) CompatStatus.READY else CompatStatus.DEGRADED,
            summary = "$reachable/${pages.size} 个设置入口可达",
            detail = pages.entries.joinToString("；") { (key, value) -> "$key=${if (value) "可达" else "不可达"}" },
        )

        // 3. Live accessibility / notification listener state and engine breadcrumbs.
        val a11yEnabled = runCatching {
            Perms.all.firstOrNull { it.key == "a11y" }?.check(app) == true
        }.getOrDefault(false)
        val a11yLive = runCatching { FlowAccessibilityService.instance != null }.getOrDefault(false)
        checks += SystemProbeCheck(
            id = "a11y.live",
            category = "无障碍 / ECM",
            title = "无障碍服务活体状态",
            status = when {
                a11yLive -> CompatStatus.READY
                a11yEnabled -> CompatStatus.DEGRADED
                else -> CompatStatus.NEEDS_PERMISSION
            },
            summary = when {
                a11yLive -> "已连接"
                a11yEnabled -> "已启用但服务未连接"
                else -> "未启用"
            },
            detail = "只读取当前进程内的服务引用，不触发系统开关；已启用但未连接时可重新打开无障碍开关或重启服务。",
        )
        val listenerEnabled = runCatching {
            Perms.all.firstOrNull { it.key == "notification_listener" }?.check(app) == true
        }.getOrDefault(false)
        var listenerLive = runCatching { FlowNotificationListener.instance != null }.getOrDefault(false)
        if (listenerEnabled && !listenerLive) {
            // Permission is granted but the system may have left the listener unbound (common
            // right after an APK update or on aggressive OEM backgrounds). Request a rebind
            // repeatedly and allow the binder/OEM enough time to deliver onListenerConnected.
            listenerLive = runCatching {
                FlowNotificationListener.ensureConnected(app, 3_000L, allowRootRepair = true)
            }.getOrDefault(false)
        }
        val listenerComponent = ComponentName(app, FlowNotificationListener::class.java)
        val listenerDiag = buildString {
            if (Build.VERSION.SDK_INT >= 27) {
                val apiGranted = runCatching {
                    app.getSystemService(NotificationManager::class.java)
                        ?.isNotificationListenerAccessGranted(listenerComponent)
                }.getOrNull()
                append("systemGranted=").append(apiGranted)
            } else {
                append("systemGranted=n/a")
            }
            val raw = runCatching {
                Settings.Secure.getString(app.contentResolver, "enabled_notification_listeners")
                    .orEmpty().split(':').filter { it.contains(app.packageName) }
            }.getOrDefault(emptyList())
            append(" raw=").append(raw)
            val componentState = runCatching {
                app.packageManager.getComponentEnabledSetting(listenerComponent)
            }.getOrNull()
            append(" componentState=").append(componentState)
            append(' ').append(FlowNotificationListener.lastConnectDiagnostic)
        }
        checks += SystemProbeCheck(
            id = "notification.listener",
            category = "通知使用权",
            title = "通知监听连接",
            status = when {
                listenerLive -> CompatStatus.READY
                listenerEnabled -> CompatStatus.DEGRADED
                else -> CompatStatus.NEEDS_PERMISSION
            },
            summary = when {
                listenerLive -> "已连接"
                listenerEnabled -> "已启用但监听未连接"
                else -> "未启用"
            },
            detail = "用于收到通知、通知移除与媒体曲目变化等触发器，以及通知相关条件与动作。" +
                " 诊断：$listenerDiag",
        )
        val engine = runCatching { EngineDiagnostics.snapshot(app) }.getOrNull()
        checks += SystemProbeCheck(
            id = "engine.breadcrumbs",
            category = "保活与退因",
            title = "启动诊断记录",
            status = if (engine != null && (engine.serviceAt > 0L || engine.bootAt > 0L)) {
                CompatStatus.READY
            } else {
                CompatStatus.DEGRADED
            },
            summary = if (engine == null) "尚无记录" else {
                "启动=${engine.bootAt > 0} · 决策=${engine.decision.ifBlank { "无" }} · 服务=${engine.serviceAt > 0}"
            },
            detail = "只读取引擎启动诊断的本地记录，用于定位 OEM 拦截自启动或后台启动。",
        )
        val exitWarning = latestExitWarning(app)
        if (exitWarning != null) warnings += exitWarning
        checks += SystemProbeCheck(
            id = "process.exits",
            category = "保活与退因",
            title = "最近异常进程退出",
            status = if (exitWarning == null) CompatStatus.READY else CompatStatus.DEGRADED,
            summary = exitWarning?.take(80) ?: "无异常退出记录",
            detail = "读取系统保留的本应用最近退出原因；有强杀记录时建议检查电池优化与自启动。",
        )

        // 4. Strictly read-only root probe, only when Root is already granted.
        val rootProbe: RootProbeSnapshot
        val rootInfo = runCatching { Root.check(request = false) }.getOrNull()
        if (rootInfo?.granted == true) {
            val script = readOnlyRootProbeScript(app.packageName)
            val result = withTimeoutOrNull(ROOT_PROBE_TIMEOUT_MS) {
                runCatching {
                    Root.runProcess(
                        arguments = listOf(rootInfo.suPath, "-c", script),
                        timeoutMs = ROOT_PROBE_TIMEOUT_MS,
                        outputLimit = ROOT_OUTPUT_LIMIT,
                    )
                }.getOrNull()
            }
            rootProbe = if (result != null && !result.timedOut) {
                parseRootProbeOutput(result.output).copy(executed = true)
            } else {
                warnings += if (result?.timedOut == true) "Root 只读体检超时" else "Root 只读体检未能执行"
                RootProbeSnapshot(executed = false)
            }
            checks += SystemProbeCheck(
                id = "root.readonly",
                category = "Root 只读服务",
                title = "Root 只读命令清单",
                status = if (rootProbe.executed) CompatStatus.READY else CompatStatus.DEGRADED,
                summary = if (rootProbe.executed) {
                    "服务 ${rootProbe.cmdServices.size} 项 · 触摸节点=${if (rootProbe.touchInputNodes) "有" else "无"}"
                } else {
                    "未完成只读探测"
                },
                detail = "仅执行 cmd -l、command -v、ls /dev/input/event*、appops get 与 dumpsys 只读查询，超时 6 秒。",
            )
            if (rootProbe.restrictedSettingsAllowed == false) {
                warnings += "受限设置尚未允许（ACCESS_RESTRICTED_SETTINGS 被拒），可能被 ECM 拦截"
            }
            if (rootProbe.executed && !rootProbe.touchInputNodes) {
                warnings += "未发现 /dev/input/event*，Root 手势触发器不可用"
            }
            val daemonPing = com.flowglass.demo.system.privileged.PrivilegedDaemons.ping(
                root = rootInfo,
                forceRetry = true,
                timeoutMs = 4_000L,
            )
            checks += when (daemonPing) {
                is com.flowglass.demo.system.privileged.PrivilegedResult.Ok -> SystemProbeCheck(
                    id = "root.privileged_daemon",
                    category = "Root 只读服务",
                    title = "特权常驻通道（app_process）",
                    status = CompatStatus.READY,
                    summary = "已握手（pid=${daemonPing.value.pid}，uid=${daemonPing.value.uid}）",
                    detail = "可用快通道：${com.flowglass.demo.system.privileged.PrivilegedCapability.describe(daemonPing.value.capabilities)}；不可用项会自动回退 Shell。",
                )
                is com.flowglass.demo.system.privileged.PrivilegedResult.Unsupported -> SystemProbeCheck(
                    id = "root.privileged_daemon",
                    category = "Root 只读服务",
                    title = "特权常驻通道（app_process）",
                    status = CompatStatus.DEGRADED,
                    summary = "当前系统不支持快通道，已自动回退 Shell",
                    detail = daemonPing.reason,
                )
                is com.flowglass.demo.system.privileged.PrivilegedResult.Failed -> SystemProbeCheck(
                    id = "root.privileged_daemon",
                    category = "Root 只读服务",
                    title = "特权常驻通道（app_process）",
                    status = CompatStatus.DEGRADED,
                    summary = "未就绪，已自动回退 Shell",
                    detail = daemonPing.reason,
                )
            }
        } else {
            rootProbe = RootProbeSnapshot(executed = false)
            checks += SystemProbeCheck(
                id = "root.readonly",
                category = "Root 只读服务",
                title = "Root 只读命令清单",
                status = CompatStatus.NEEDS_PRIVILEGE,
                summary = "未授权 Root，已跳过",
                detail = "只在 Root 已授权时执行单条只读命令；不会主动弹出授权框。",
            )
        }

        // 4b. Shizuku privileged channel (no prompts; one-click authorize lives on the UI row).
        val shizukuClient = com.flowglass.demo.system.privileged.PrivilegedDaemons.shizukuClientForProbe()
        val shizukuState = runCatching { shizukuClient?.state() }.getOrNull()
        checks += when (shizukuState) {
            com.flowglass.demo.system.privileged.ShizukuBackendState.CONNECTED -> {
                val ping = withTimeoutOrNull(3_000L) {
                    runCatching { shizukuClient?.ping(forceRetry = true, timeoutMs = 2_500L) }.getOrNull()
                }
                when (ping) {
                    is com.flowglass.demo.system.privileged.PrivilegedResult.Ok -> SystemProbeCheck(
                        id = "shizuku.privileged_service",
                        category = "特权通道",
                        title = "Shizuku 特权通道（UserService）",
                        status = CompatStatus.READY,
                        summary = "已握手（pid=${ping.value.pid}，uid=${ping.value.uid}，" +
                            "${if (ping.value.uid == 0) "Root" else if (ping.value.uid == 2000) "Shell" else "uid=${ping.value.uid}"}）",
                        detail = "可用快通道：${com.flowglass.demo.system.privileged.PrivilegedCapability.describe(ping.value.capabilities)}；复用 PrivilegedOps，不注入系统进程。",
                    )
                    is com.flowglass.demo.system.privileged.PrivilegedResult.Unsupported -> SystemProbeCheck(
                        id = "shizuku.privileged_service",
                        category = "特权通道",
                        title = "Shizuku 特权通道（UserService）",
                        status = CompatStatus.DEGRADED,
                        summary = "Shizuku 已授权但特权通道不支持",
                        detail = ping.reason,
                    )
                    is com.flowglass.demo.system.privileged.PrivilegedResult.Failed -> SystemProbeCheck(
                        id = "shizuku.privileged_service",
                        category = "特权通道",
                        title = "Shizuku 特权通道（UserService）",
                        status = CompatStatus.DEGRADED,
                        summary = "Shizuku 已授权但 UserService 握手失败",
                        detail = ping.reason,
                    )
                    null -> SystemProbeCheck(
                        id = "shizuku.privileged_service",
                        category = "特权通道",
                        title = "Shizuku 特权通道（UserService）",
                        status = CompatStatus.DEGRADED,
                        summary = "Shizuku 已授权但握手超时",
                        detail = "UserService 在 2.5 秒内未完成握手，可重试。",
                    )
                }
            }
            com.flowglass.demo.system.privileged.ShizukuBackendState.UNAUTHORIZED -> SystemProbeCheck(
                id = "shizuku.privileged_service",
                category = "特权通道",
                title = "Shizuku 特权通道（UserService）",
                status = CompatStatus.NEEDS_PERMISSION,
                summary = "Shizuku 服务已运行但未授权",
                detail = "点按本行请求 Shizuku 授权；授权后可用于内存截屏、输入注入、后台剪贴板与 force_stop。",
            )
            com.flowglass.demo.system.privileged.ShizukuBackendState.NOT_RUNNING -> SystemProbeCheck(
                id = "shizuku.privileged_service",
                category = "特权通道",
                title = "Shizuku 特权通道（UserService）",
                status = CompatStatus.DEGRADED,
                summary = "已安装 Shizuku，但服务未启动",
                detail = "请打开 Shizuku 并通过无线调试/ADB 启动服务后重新运行体检。",
            )
            else -> SystemProbeCheck(
                id = "shizuku.privileged_service",
                category = "特权通道",
                title = "Shizuku 特权通道（UserService）",
                status = CompatStatus.NEEDS_PRIVILEGE,
                summary = "未安装 Shizuku / 未启用 Sui",
                detail = "未 Root 设备可安装 Shizuku 并启动服务后使用特权通道；不可用时自动降级到无障碍/普通层。",
            )
        }

        val dexKitSummary = runCatching {
            com.flowglass.demo.system.dexkit.SystemHookDexResolver.probeSummary(app)
        }.getOrNull()
        if (dexKitSummary != null) {
            val stats = dexKitSummary.cacheStats
            val missingLabel = if (dexKitSummary.missingReadOnlyFamilies.isEmpty()) {
                "当前无待补位只读钩子家族"
            } else {
                "待补位只读家族：${dexKitSummary.missingReadOnlyFamilies.joinToString("、")}"
            }
            checks += SystemProbeCheck(
                id = "lsposed.dexkit_assist",
                category = "LSPosed / Hook",
                title = "DexKit 跨 ROM 字节码定位（主进程只读）",
                status = if (dexKitSummary.nativeAvailable) CompatStatus.READY else CompatStatus.DEGRADED,
                summary = if (dexKitSummary.nativeAvailable) {
                    "引擎已就绪（本机系统缓存命中 ${stats.resolvedSystemHits}/${stats.validSystemEntries}，应用缓存 ${stats.appEntries}）"
                } else {
                    "未加载 libdexkit.so（仅使用静态候选名称）"
                },
                detail = "仅在 Flowglass 主进程按需扫描，绝不注入 system_server 或目标应用；$missingLabel；services.jar 直接可读=${dexKitSummary.servicesJarReadable}。",
            )
        }

        return DeepProbeResult(
            completed = true,
            root = rootProbe,
            shaderCompiled = OptionalFlag(shaderOk),
            settingsPages = pages,
            checks = checks,
            runtimeWarnings = warnings,
        )
    }

    private fun latestExitWarning(context: Context): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        return runCatching {
            val am = context.getSystemService(ActivityManager::class.java) ?: return null
            val exits = am.getHistoricalProcessExitReasons(context.packageName, 0, 10)
            // USER_REQUESTED / USER_STOPPED / package updates are normal lifecycle events, not
            // system kills; only scan for genuinely abnormal exits so the health page stays honest.
            val abnormal = exits.firstOrNull { isAbnormalExitReason(it.reason) } ?: return null
            "${exitReasonLabel(abnormal.reason)}（原因码=${abnormal.reason}，" +
                "状态=${abnormal.status}，重要性=${abnormal.importance}）"
        }.getOrNull()
    }

    internal fun isAbnormalExitReason(reason: Int): Boolean = when (reason) {
        2, 3, 4, 5, 6, 7, 9, 12, 14 -> true // signal, LMK, crash, ANR, init, resource, dep, freezer
        else -> false
    }

    internal fun exitReasonLabel(reason: Int): String = when (reason) {
        1 -> "应用主动退出"
        2 -> "系统信号终止"
        3 -> "低内存回收"
        4 -> "Java 崩溃"
        5 -> "Native 崩溃"
        6 -> "无响应（ANR）"
        7 -> "初始化失败"
        8 -> "权限变更"
        9 -> "资源使用过高"
        10 -> "用户主动移除"
        11 -> "用户强行停止"
        12 -> "依赖进程退出"
        13 -> "系统其他原因"
        14 -> "系统冻结/强杀"
        15 -> "包状态变更"
        16 -> "应用更新"
        17 -> "应用卸载"
        else -> "未知退出原因"
    }

    /**
     * Pure parser for the read-only root script output; unit tests exercise every section without
     * needing a rooted device.
     */
    internal fun parseRootProbeOutput(output: String): RootProbeSnapshot {
        val services = mutableSetOf<String>()
        val binaries = mutableSetOf<String>()
        var touchNodes = false
        var restricted: Boolean? = null
        var resumed = ""
        var section = ""
        for (rawLine in output.lineSequence()) {
            val line = rawLine.trim()
            when (line) {
                CMD_MARKER -> { section = "cmd"; continue }
                BIN_MARKER -> { section = "bin"; continue }
                INPUT_MARKER -> { section = "input"; continue }
                RESTRICTED_MARKER -> { section = "restricted"; continue }
                RESUMED_MARKER -> { section = "resumed"; continue }
            }
            if (line.isEmpty()) continue
            when (section) {
                "cmd" -> line.split(Regex("[,\\s]+")).forEach { token ->
                    val name = token.trim().trimEnd(':')
                    if (name.isNotEmpty() && !name.startsWith("-")) services += name
                }
                "bin" -> when {
                    line.endsWith("/getevent") -> binaries += "getevent"
                    line.endsWith("/cmd") -> binaries += "cmd"
                }
                "input" -> if (Regex("""/dev/input/event\d+""").containsMatchIn(line)) touchNodes = true
                "restricted" -> {
                    val lower = line.lowercase()
                    restricted = when {
                        "allow" in lower && "disallow" !in lower -> true
                        "deny" in lower || "ignore" in lower || "error" in lower ||
                            "not allowed" in lower || "disallow" in lower -> false
                        else -> restricted
                    }
                }
                "resumed" -> if (resumed.isBlank()) resumed = line
            }
        }
        return RootProbeSnapshot(
            executed = false,
            cmdServices = services,
            binaries = binaries,
            touchInputNodes = touchNodes,
            restrictedSettingsAllowed = restricted,
            resumedActivity = resumed,
        )
    }
}
