package com.flowglass.demo.system.exec

import android.accessibilityservice.AccessibilityService
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.flowglass.demo.system.FlowAccessibilityService
import com.flowglass.demo.system.RootInfo
import com.flowglass.demo.system.clipboard.ClipboardArchive
import com.flowglass.demo.system.trigger.FlowNotificationListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Runtime handlers for Phase 1B (App & Intent), Phase 1C (Notification management),
 * and Phase 1D (Read clipboard).
 */
internal object AppControlActions {
    private val COMPONENT_NAME_PATTERN = Regex("^[A-Za-z][A-Za-z0-9_.]*/\\.?[A-Za-z0-9_.$]+$")

    // ── Start Activity / Intent ───────────────────────────────────────────
    suspend fun startActivityNormal(context: Context, raw: String): TaskOutcome =
        withContext(Dispatchers.Main.immediate) {
            val params = parseActionParams("action.start_activity", raw)
            val mode = params.str("mode", "component")
            val target = params.str("target").trim()
            val data = params.str("data").trim()
            val extrasRaw = params.str("extras")
            if (target.isEmpty()) return@withContext TaskOutcome(StepStatus.FAILURE, "启动目标不能为空")
            val intent = try {
                buildIntent(mode, target, data, extrasRaw)
            } catch (error: Throwable) {
                return@withContext TaskOutcome(StepStatus.FAILURE, "Intent 参数无效：${error.message.orEmpty()}")
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching {
                context.startActivity(intent)
                TaskOutcome(StepStatus.SUCCESS, "已启动：$target")
            }.getOrElse {
                TaskOutcome(
                    StepStatus.FAILURE,
                    "启动页面失败：${it.message.orEmpty()}。若目标应用位于后台，请在系统设置允许本应用的后台弹出/悬浮窗权限，或改用 Root 层启动",
                )
            }
        }

    suspend fun startActivityRoot(raw: String, root: RootInfo): TaskOutcome {
        val params = parseActionParams("action.start_activity", raw)
        val mode = params.str("mode", "component")
        val target = params.str("target").trim()
        val data = params.str("data").trim()
        val extrasRaw = params.str("extras")
        if (target.isEmpty()) return TaskOutcome(StepStatus.FAILURE, "启动目标不能为空")
        val cmd = buildString {
            append("am start ")
            when (mode) {
                "component" -> {
                    if (!COMPONENT_NAME_PATTERN.matches(target)) {
                        return TaskOutcome(StepStatus.FAILURE, "组件名格式无效，期望 包名/类名")
                    }
                    append("-n ").append(shellQuote(target))
                    if (data.isNotEmpty()) append(" -d ").append(shellQuote(data))
                }
                "uri" -> append("-a android.intent.action.VIEW -d ").append(shellQuote(target))
                "intent_uri" -> append(shellQuote(target))
                "custom" -> {
                    append("-a ").append(shellQuote(target))
                    if (data.isNotEmpty()) append(" -d ").append(shellQuote(data))
                }
                else -> return TaskOutcome(StepStatus.FAILURE, "未知启动方式：$mode")
            }
            parseExtras(extrasRaw).forEach { (k, v) ->
                when (v) {
                    is Boolean -> append(" --ez ").append(shellQuote(k)).append(' ').append(v)
                    is Int -> append(" --ei ").append(shellQuote(k)).append(' ').append(v)
                    else -> append(" --es ").append(shellQuote(k)).append(' ').append(shellQuote(v.toString()))
                }
            }
        }
        val res = RootSessions.run(root, cmd, timeoutMs = 10_000)
        return SystemControlActions.rootResult(res, "已通过 Root 启动：$target", "Root 启动页面失败")
    }

    internal fun buildIntent(mode: String, target: String, data: String, extrasRaw: String): Intent {
        val intent = when (mode) {
            "component" -> {
                val cn = ComponentName.unflattenFromString(target)
                    ?: throw IllegalArgumentException("组件名格式应为 包名/类名")
                Intent().setComponent(cn).apply {
                    if (data.isNotEmpty()) setData(Uri.parse(data))
                }
            }
            "uri" -> Intent(Intent.ACTION_VIEW, Uri.parse(target))
            "intent_uri" -> Intent.parseUri(target, Intent.URI_INTENT_SCHEME)
            "custom" -> Intent(target).apply {
                if (data.isNotEmpty()) setData(Uri.parse(data))
            }
            else -> throw IllegalArgumentException("未知启动方式：$mode")
        }
        parseExtras(extrasRaw).forEach { (key, value) ->
            when (value) {
                is Boolean -> intent.putExtra(key, value)
                is Int -> intent.putExtra(key, value)
                else -> intent.putExtra(key, value.toString())
            }
        }
        return intent
    }

    internal fun parseExtras(raw: String): List<Pair<String, Any>> = buildList {
        for (line in raw.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || '=' !in trimmed) continue
            val idx = trimmed.indexOf('=')
            val key = trimmed.substring(0, idx).trim()
            val valueStr = trimmed.substring(idx + 1).trim()
            if (key.isEmpty()) continue
            val typed: Any = when {
                valueStr.equals("true", ignoreCase = true) -> true
                valueStr.equals("false", ignoreCase = true) -> false
                valueStr.toIntOrNull() != null -> valueStr.toInt()
                else -> valueStr
            }
            add(key to typed)
        }
    }

    // ── App State Control (Root + ForceStopGuard) ─────────────────────────
    suspend fun appStateRoot(context: Context, raw: String, root: RootInfo): TaskOutcome {
        val params = parseActionParams("action.app_state", raw)
        val op = params.str("operation", "freeze")
        val rawPkg = params.str("package").trim()
        val launchers = ForceStopGuard.launcherPackages(context)

        val resolvedPkg = if (op == "stop_foreground" && rawPkg.isEmpty()) {
            val fg = FlowAccessibilityService.instance?.currentForegroundPackage()
                ?: readForegroundPackageViaRoot(root)
                ?: return TaskOutcome(StepStatus.FAILURE, "无法获取当前前台应用包名")
            fg
        } else {
            rawPkg
        }

        val target = try {
            ForceStopGuard.parse(resolvedPkg, launchers)
        } catch (error: IllegalArgumentException) {
            return TaskOutcome(StepStatus.FAILURE, error.message ?: "应用包名校验未通过")
        }

        val (cmd, okLabel) = when (op) {
            "freeze" -> "pm disable-user --user ${target.userId} ${target.packageName}" to "已冻结 ${target.packageName}"
            "unfreeze" -> "pm enable --user ${target.userId} ${target.packageName}" to "已解冻 ${target.packageName}"
            "suspend" -> "pm suspend --user ${target.userId} ${target.packageName}" to "已暂停使用 ${target.packageName}"
            "unsuspend" -> "pm unsuspend --user ${target.userId} ${target.packageName}" to "已恢复使用 ${target.packageName}"
            "inactive" -> "am set-inactive --user ${target.userId} ${target.packageName} true" to "已将 ${target.packageName} 设为休眠"
            "remove_task" -> "am force-stop --user ${target.userId} ${target.packageName}" to "已结束并移除 ${target.packageName} 任务"
            "stop_foreground" -> "am force-stop --user ${target.userId} ${target.packageName}" to "已结束前台应用 ${target.packageName}"
            else -> return TaskOutcome(StepStatus.FAILURE, "未知应用管控操作：$op")
        }
        val res = RootSessions.run(root, cmd, timeoutMs = 12_000)
        return SystemControlActions.rootResult(res, okLabel, "应用管控操作失败")
    }

    private suspend fun readForegroundPackageViaRoot(root: RootInfo): String? {
        val res = RootSessions.run(root, "dumpsys activity activities | grep -m 1 mResumedActivity", timeoutMs = 5_000)
        val match = Regex("([A-Za-z][A-Za-z0-9_.]*)/").find(res.output) ?: return null
        return match.groupValues[1]
    }

    // ── Service Control (Root + ForceStopGuard) ───────────────────────────
    suspend fun serviceControlRoot(context: Context, raw: String, root: RootInfo): TaskOutcome {
        val params = parseActionParams("action.service_control", raw)
        val op = params.str("operation", "start")
        val component = params.str("component").trim()
        if (!COMPONENT_NAME_PATTERN.matches(component)) {
            return TaskOutcome(StepStatus.FAILURE, "服务组件名格式无效，期望 包名/服务类名")
        }
        val pkg = component.substringBefore('/')
        try {
            ForceStopGuard.parse(pkg, ForceStopGuard.launcherPackages(context))
        } catch (error: IllegalArgumentException) {
            return TaskOutcome(StepStatus.FAILURE, error.message ?: "不允许操作受保护应用的服务")
        }
        val sub = when (op) {
            "start" -> "startservice"
            "start_foreground" -> "start-foreground-service"
            "stop" -> "stopservice"
            else -> return TaskOutcome(StepStatus.FAILURE, "未知服务控制操作：$op")
        }
        val res = RootSessions.run(root, "am $sub -n ${shellQuote(component)}", timeoutMs = 10_000)
        return SystemControlActions.rootResult(res, "已执行服务控制（$sub）：$component", "服务控制失败")
    }

    // ── Switch Last App ───────────────────────────────────────────────────
    suspend fun switchLastAppNormal(): TaskOutcome {
        val a11y = FlowAccessibilityService.instance
            ?: return TaskOutcome(StepStatus.FAILURE, "无障碍服务未启用")
        val first = a11y.perform(AccessibilityService.GLOBAL_ACTION_RECENTS)
        delay(220)
        val second = a11y.perform(AccessibilityService.GLOBAL_ACTION_RECENTS)
        return if (first && second) TaskOutcome(StepStatus.SUCCESS, "已切换到上一个应用")
        else TaskOutcome(StepStatus.FAILURE, "切换上一个应用失败")
    }

    suspend fun switchLastAppRoot(root: RootInfo): TaskOutcome {
        val res = RootSessions.run(
            root,
            "input keyevent KEYCODE_APP_SWITCH && sleep 0.2 && input keyevent KEYCODE_APP_SWITCH",
            timeoutMs = 8_000,
        )
        return SystemControlActions.rootResult(res, "已切换到上一个应用（Root）", "切换上一个应用失败")
    }

    // ── Get App Info ──────────────────────────────────────────────────────
    fun getAppInfo(context: Context, raw: String): TaskOutcome {
        val pkg = raw.trim().substringBefore('@')
        if (pkg.isEmpty()) return TaskOutcome(StepStatus.FAILURE, "应用包名不能为空")
        return runCatching {
            val pm = context.packageManager
            val info = pm.getPackageInfo(pkg, 0)
            val appInfo = info.applicationInfo
            val appName = appInfo?.let { pm.getApplicationLabel(it).toString() }.orEmpty().ifEmpty { pkg }
            val versionName = info.versionName.orEmpty()
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
            val enabled = appInfo?.enabled == true
            TaskOutcome(
                status = StepStatus.SUCCESS,
                detail = "$appName（$versionName）",
                outputs = mapOf(
                    "app.name" to appName,
                    "app.version_name" to versionName,
                    "app.version_code" to versionCode,
                    "app.enabled" to enabled,
                ),
            )
        }.getOrElse {
            TaskOutcome(StepStatus.FAILURE, "未找到应用：$pkg")
        }
    }

    // ── Notification Panel ────────────────────────────────────────────────
    fun expandPanelNormal(raw: String): TaskOutcome {
        val a11y = FlowAccessibilityService.instance
            ?: return TaskOutcome(StepStatus.FAILURE, "无障碍服务未启用")
        val panel = parseActionParams("action.expand_panel", raw).str("panel", "notifications")
        val (action, label) = when (panel) {
            "quick_settings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS to "已展开快捷设置"
            "collapse" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE to "已收起通知栏"
                } else {
                    AccessibilityService.GLOBAL_ACTION_BACK to "已尝试收起通知栏"
                }
            }
            else -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS to "已展开通知栏"
        }
        return if (a11y.perform(action)) TaskOutcome(StepStatus.SUCCESS, label)
        else TaskOutcome(StepStatus.FAILURE, "通知栏操作执行失败")
    }

    suspend fun expandPanelRoot(raw: String, root: RootInfo): TaskOutcome {
        val panel = parseActionParams("action.expand_panel", raw).str("panel", "notifications")
        val (cmd, label) = when (panel) {
            "quick_settings" -> "cmd statusbar expand-settings" to "已展开快捷设置（Root）"
            "collapse" -> "cmd statusbar collapse" to "已收起通知栏（Root）"
            else -> "cmd statusbar expand-notifications" to "已展开通知栏（Root）"
        }
        val res = RootSessions.run(root, cmd, timeoutMs = 8_000)
        return SystemControlActions.rootResult(res, label, "通知栏操作失败")
    }

    // ── Remove Notification ───────────────────────────────────────────────
    fun removeNotification(raw: String): TaskOutcome {
        val params = parseActionParams("action.remove_notification", raw)
        val pkg = params.str("package")
        val keyword = params.str("keyword")
        val clearAll = params.str("all", "matched") == "clear_all"
        val count = FlowNotificationListener.removeNotifications(pkg, keyword, clearAll)
            ?: return TaskOutcome(StepStatus.FAILURE, "通知使用权服务未连接")
        return TaskOutcome(
            status = StepStatus.SUCCESS,
            detail = "已移除 $count 条通知",
            outputs = mapOf("notification.removed_count" to count.toLong()),
        )
    }

    // ── Click Notification ────────────────────────────────────────────────
    fun clickNotification(raw: String): TaskOutcome {
        val params = parseActionParams("action.click_notification", raw)
        val (ok, detail) = FlowNotificationListener.clickNotification(
            packageName = params.str("package"),
            keyword = params.str("keyword"),
            buttonText = params.str("button"),
        )
        return TaskOutcome(if (ok) StepStatus.SUCCESS else StepStatus.FAILURE, detail)
    }

    // ── Read Clipboard ────────────────────────────────────────────────────
    suspend fun readClipboard(context: Context): TaskOutcome {
        val shizuku = com.flowglass.demo.system.privileged.PrivilegedDaemons.shizukuBackendOrNull()
        if (shizuku != null) {
            val remote = shizuku.getClipboard(timeoutMs = 3_000L)
            if (remote is com.flowglass.demo.system.privileged.PrivilegedResult.Ok && !remote.value.isNullOrEmpty()) {
                val text = remote.value
                return TaskOutcome(
                    status = StepStatus.SUCCESS,
                    detail = "已读取剪贴板（${text.length} 字）",
                    outputs = mapOf("clipboard.text" to text),
                )
            }
        }
        val liveText = withContext(Dispatchers.Main.immediate) {
            runCatching {
                val cm = context.getSystemService(ClipboardManager::class.java)
                val clip = cm?.primaryClip
                if (clip != null && clip.itemCount > 0) {
                    clip.getItemAt(0).coerceToText(context)?.toString()
                } else null
            }.getOrNull()
        }
        if (!liveText.isNullOrEmpty()) {
            return TaskOutcome(
                status = StepStatus.SUCCESS,
                detail = "已读取剪贴板（${liveText.length} 字）",
                outputs = mapOf("clipboard.text" to liveText),
            )
        }
        val fallback: String? = withContext(Dispatchers.IO) {
            ClipboardArchive.latestContent(context)
        }
        return if (fallback != null) {
            TaskOutcome(
                status = StepStatus.SUCCESS,
                detail = "已从全局剪贴板历史读取（${fallback.length} 字）",
                outputs = mapOf("clipboard.text" to fallback),
            )
        } else {
            TaskOutcome(
                status = StepStatus.SUCCESS,
                detail = "剪贴板为空或后台受限",
                outputs = mapOf("clipboard.text" to ""),
            )
        }
    }
}
