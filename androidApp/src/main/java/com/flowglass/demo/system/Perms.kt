package com.flowglass.demo.system

import android.Manifest
import android.app.AlarmManager
import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import com.flowglass.demo.ui.Ic

/** How a permission is granted: a runtime dialog, or a system settings page. */
sealed interface Grant {
    /** Some Android 12 builds ignore a fine-only request; ask for both levels together. */
    data class Runtime(val permissions: List<String>) : Grant {
        constructor(permission: String) : this(listOf(permission))
    }
    data class Page(val intent: (Context) -> Intent) : Grant
}

data class PermItem(
    val key: String,
    val ic: Ic,
    val name: String,
    val purpose: String,
    val required: Boolean,
    val check: (Context) -> Boolean,
    val grant: Grant,
)

object Perms {
    private fun pkgUri(ctx: Context) = Uri.parse("package:${ctx.packageName}")

    val all: List<PermItem> = buildList {
        add(PermItem(
            "notify", Ic.Bell, "通知",
            "显示常驻通知、指令执行结果提醒", true,
            { c -> (Build.VERSION.SDK_INT < 33 || c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
                c.getSystemService(android.app.NotificationManager::class.java)?.areNotificationsEnabled() == true },
            if (Build.VERSION.SDK_INT >= 33) Grant.Runtime(Manifest.permission.POST_NOTIFICATIONS)
            else Grant.Page { c -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName) }
        ))
        add(PermItem(
            "write_settings", Ic.Gauge, "修改系统设置",
            "调节屏幕亮度并切换手动亮度模式", false,
            { c -> Settings.System.canWrite(c) },
            Grant.Page { c -> Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkgUri(c)) }
        ))
        add(PermItem(
            "dnd", Ic.Moon, "勿扰权限",
            "读取勿扰状态，或开启、关闭、切换勿扰模式", false,
            { c -> c.getSystemService(android.app.NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true },
            Grant.Page { Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS) }
        ))
        if (Build.VERSION.SDK_INT >= 31) add(PermItem(
            "bluetooth_connect", Ic.Bluetooth, "蓝牙连接",
            "切换蓝牙时读取当前开关状态；自动切换仍需要 Root", false,
            { c -> c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED },
            Grant.Runtime(Manifest.permission.BLUETOOTH_CONNECT)
        ))
        add(PermItem(
            "bluetooth_scan", Ic.Bluetooth, "蓝牙扫描",
            "扫描附近蓝牙设备以判断设备是否在附近", false,
            { c ->
                if (Build.VERSION.SDK_INT >= 31) {
                    c.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                } else {
                    c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                }
            },
            if (Build.VERSION.SDK_INT >= 31) Grant.Runtime(Manifest.permission.BLUETOOTH_SCAN)
            else Grant.Runtime(listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        ))
        // Android 17 起访问局域网/.local 地址需要运行时授权；低于 37 没有这个权限，按已满足处理，
        // 但目录条目必须始终存在，否则组件声明与权限目录会对不上。
        add(PermItem(
            "local_network", Ic.Wifi, "本地网络",
            "访问局域网设备与 .local 服务（Android 17+ 默认阻断）", false,
            { c -> Build.VERSION.SDK_INT < 37 ||
                c.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED },
            if (Build.VERSION.SDK_INT >= 37) Grant.Runtime(Manifest.permission.ACCESS_LOCAL_NETWORK)
            else Grant.Page { c -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri(c)) }
        ))
        add(PermItem(
            "battery", Ic.Battery, "忽略电池优化",
            "防止系统省电策略冻结后台服务", true,
            { c -> KeepAlive.isIgnoringBattery(c) },
            Grant.Page { c -> KeepAlive.batteryIntent(c) }
        ))
        add(PermItem(
            "a11y", Ic.Accessibility, "无障碍服务",
            "识别界面元素，执行自动点击与滑动", true,
            { c -> isA11yEnabled(c) },
            Grant.Page { Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS) }
        ))
        add(PermItem(
            "notification_listener", Ic.Bell, "通知使用权",
            "读取新通知的标题与内容，触发通知相关指令", false,
            { c -> isNotificationListenerEnabled(c) },
            Grant.Page { Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) }
        ))
        add(PermItem(
            "phone_state", Ic.Phone, "电话状态",
            "感知来电响铃、接通和空闲，触发通话与未接来电事件", false,
            { c -> c.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED },
            Grant.Runtime(Manifest.permission.READ_PHONE_STATE)
        ))
        add(PermItem(
            "sms", Ic.Message, "接收短信",
            "读取新到短信的发送方和正文，触发收到短信事件", false,
            { c -> c.checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED },
            Grant.Runtime(Manifest.permission.RECEIVE_SMS)
        ))
        add(PermItem(
            "calendar", Ic.Clock, "读取日历",
            "感知日历事件新增、修改或删除，触发日历变更事件", false,
            { c -> c.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED },
            Grant.Runtime(Manifest.permission.READ_CALENDAR)
        ))
        add(PermItem(
            "foreground_app", Ic.Grid, "前台应用",
            "感知应用切换；优先无障碍服务，其次使用情况访问权限", true,
            { c -> isA11yEnabled(c) || hasUsageAccess(c) },
            Grant.Page { Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS) }
        ))
        add(PermItem(
            "overlay", Ic.Grid, "悬浮窗",
            "显示悬浮控制球与执行进度", false,
            { c -> Settings.canDrawOverlays(c) },
            Grant.Page { c -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri(c)) }
        ))
        add(PermItem(
            "usage", Ic.Gauge, "使用情况访问",
            "感知前台应用切换与统计今日亮屏时长", false,
            { c -> hasUsageAccess(c) },
            Grant.Page { Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS) }
        ))
        add(PermItem(
            "alarm", Ic.Timer, "精确闹钟",
            "让定时指令准点触发", false,
            { c -> Build.VERSION.SDK_INT < 31 || c.getSystemService(AlarmManager::class.java).canScheduleExactAlarms() },
            Grant.Page { c ->
                if (Build.VERSION.SDK_INT >= 31) Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkgUri(c))
                else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri(c))
            }
        ))
        add(PermItem(
            "location", Ic.Location, "位置信息",
            "到达 / 离开某地时触发指令；前台服务内使用，不需要后台定位权限", false,
            { c -> c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED },
            Grant.Runtime(
                listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            )
        ))
        add(PermItem(
            "record_audio", Ic.Bell, "麦克风录音",
            "仅在用户执行「录音控制」动作时采集音频", false,
            { c -> c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED },
            Grant.Runtime(Manifest.permission.RECORD_AUDIO)
        ))
        add(PermItem(
            "send_sms", Ic.Message, "发送短信",
            "「发送短信」动作选择后台直发模式时需要；草稿模式无需此权限", false,
            { c -> c.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED },
            Grant.Runtime(Manifest.permission.SEND_SMS)
        ))
    }

    fun isA11yEnabled(ctx: Context): Boolean {
        val master = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED)
        if (master == "0") return false
        val enabled = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(ctx, FlowAccessibilityService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    fun isNotificationListenerEnabled(ctx: Context): Boolean {
        val enabled = Settings.Secure.getString(
            ctx.contentResolver, "enabled_notification_listeners",
        ) ?: return false
        val me = ComponentName(ctx, com.flowglass.demo.system.trigger.FlowNotificationListener::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    @Suppress("DEPRECATION")
    fun hasUsageAccess(ctx: Context): Boolean {
        val ops = ctx.getSystemService(AppOpsManager::class.java) ?: return false
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        } else {
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun open(ctx: Context, intent: Intent) {
        try {
            ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Throwable) {
            KeepAlive.openAppDetails(ctx)
        }
    }
}

/** Focused application window reported by the accessibility service. */
internal data class AccessibilityFocus(
    val packageName: String?,
    val title: String?,
)

/** Snapshot of one visible accessibility node used by the interactive screen picker. */
data class PickedNodeInfo(
    val packageName: String,
    val viewId: String,
    val text: String,
    val contentDesc: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

class FlowAccessibilityService : android.accessibilityservice.AccessibilityService() {
    @Volatile private var lastPackage: String? = null
    @Volatile private var lastActivity: Pair<String, String>? = null
    @Volatile private var lastFocusKey: String? = null
    @Volatile private var lastFocusInfo: AccessibilityFocus? = null
    @Volatile private var lastImeVisible: Boolean? = null
    @Volatile var lastUiEventElapsedMs: Long = 0L
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        lastPackage = null
        lastActivity = null
        lastFocusKey = null
        lastFocusInfo = null
        lastImeVisible = isImeWindowVisible() ?: false
        lastUiEventElapsedMs = android.os.SystemClock.elapsedRealtime()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) {
        val change = event ?: return
        when (change.eventType) {
            android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                lastUiEventElapsedMs = android.os.SystemClock.elapsedRealtime()
                val packageName = change.packageName?.toString()
                val className = change.className?.toString().orEmpty()
                if (!packageName.isNullOrBlank() && className.isNotBlank() &&
                    !className.startsWith("android.widget.") && !className.startsWith("android.view.")
                ) {
                    lastActivity = packageName to className
                }
                if (packageName != null && packageName != lastPackage) {
                    lastPackage = packageName
                    foregroundListeners.forEach { listener ->
                        runCatching { listener(packageName) }
                    }
                }
                notifyWindowFocus(change)
                notifyNodes(change)
                notifyImeVisibility()
            }
            android.view.accessibility.AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                lastUiEventElapsedMs = android.os.SystemClock.elapsedRealtime()
                notifyWindowFocus(change)
                notifyImeVisibility()
            }
            android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                lastUiEventElapsedMs = android.os.SystemClock.elapsedRealtime()
                notifyNodes(change)
            }
            android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED ->
                notifyClick(change)
        }
    }

    private fun notifyImeVisibility() {
        val snapshot = readImeWindowSnapshot() ?: return
        val previous = lastImeVisible
        lastImeVisible = snapshot.first
        if (imeVisibilityListeners.isEmpty()) return
        if (previous != null && previous == snapshot.first) return
        if (previous == null && !snapshot.first) return
        imeVisibilityListeners.forEach { listener ->
            runCatching { listener(snapshot.first, snapshot.second) }
        }
    }

    private fun readImeWindowSnapshot(): Pair<Boolean, String>? = runCatching {
        val imeWindow = windows.firstOrNull { window ->
            window.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
                isImeWindowVisibleOnScreen(window)
        }
        val visible = imeWindow != null
        val pkg = runCatching { imeWindow?.root?.packageName?.toString() }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: defaultImePackage()
        visible to pkg
    }.getOrNull()

    private fun isImeWindowVisibleOnScreen(
        window: android.view.accessibility.AccessibilityWindowInfo,
    ): Boolean {
        val rect = android.graphics.Rect()
        window.getBoundsInScreen(rect)
        return rect.width() > 0 && rect.height() > 0
    }

    private fun defaultImePackage(): String = runCatching {
        android.provider.Settings.Secure.getString(
            contentResolver,
            android.provider.Settings.Secure.DEFAULT_INPUT_METHOD,
        )?.substringBefore('/')?.trim().orEmpty()
    }.getOrDefault("").ifEmpty { "android" }

    /**
     * Computes the currently focused application window. The raw window list is filtered so the
     * status bar, navigation bar and IME do not look like app window focus changes.
     */
    private fun notifyWindowFocus(event: android.view.accessibility.AccessibilityEvent) {
        val windows = runCatching { windows }.getOrNull().orEmpty()
        val focused = windows.firstOrNull {
            it.isFocused && it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
        } ?: windows.firstOrNull { it.isFocused } ?: return
        val packageName = runCatching { focused.root?.packageName?.toString() }.getOrNull()
            ?: event.packageName?.toString()
        val title = focused.title?.toString()
        val info = AccessibilityFocus(packageName, title)
        lastFocusInfo = info
        if (windowFocusListeners.isEmpty()) return
        val key = "${packageName.orEmpty()}|${title.orEmpty()}"
        if (key == lastFocusKey) return
        lastFocusKey = key
        windowFocusListeners.forEach { listener ->
            runCatching { listener(info) }
        }
    }

    private fun notifyNodes(event: android.view.accessibility.AccessibilityEvent) {
        if (nodeListeners.isEmpty()) return
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return
        nodeListeners.forEach { listener ->
            runCatching { listener(root, event) }
        }
    }

    private fun notifyClick(event: android.view.accessibility.AccessibilityEvent) {
        if (clickListeners.isEmpty()) return
        val source = runCatching { event.source }.getOrNull()
        clickListeners.forEach { listener ->
            runCatching { listener(event, source) }
        }
    }

    override fun onInterrupt() {}

    fun perform(action: Int): Boolean = performGlobalAction(action)

    fun currentForegroundPackage(): String? =
        runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: lastPackage

    fun currentActivitySnapshot(): Pair<String, String>? = lastActivity

    fun currentFocusSnapshot(): Pair<String, String>? {
        val live = runCatching {
            val win = windows.firstOrNull {
                it.isFocused && it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
            } ?: windows.firstOrNull { it.isFocused }
            val pkg = win?.root?.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return@runCatching null
            pkg to win.title?.toString().orEmpty()
        }.getOrNull()
        if (live != null) return live
        val cached = lastFocusInfo ?: return null
        val pkg = cached.packageName?.takeIf { it.isNotBlank() } ?: return null
        return pkg to cached.title.orEmpty()
    }

    fun isImeWindowVisible(): Boolean? = runCatching {
        windows.any { window ->
            window.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
                isImeWindowVisibleOnScreen(window)
        }
    }.getOrNull()

    fun hasMatchingScreenNode(
        packageName: String,
        text: String,
        viewId: String,
        matchMode: String,
    ): Boolean {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return false
        val regexText = if (matchMode == "regex" && text.isNotEmpty()) {
            runCatching { Regex(text, RegexOption.IGNORE_CASE) }.getOrNull() ?: return false
        } else null
        val regexId = if (matchMode == "regex" && viewId.isNotEmpty()) {
            runCatching { Regex(viewId, RegexOption.IGNORE_CASE) }.getOrNull() ?: return false
        } else null

        fun match(pattern: String, value: String, compiled: Regex?): Boolean = when (matchMode) {
            "regex" -> compiled?.containsMatchIn(value) == true
            "exact" -> value.equals(pattern, ignoreCase = true)
            else -> value.contains(pattern, ignoreCase = true)
        }

        val queue = ArrayDeque<Pair<android.view.accessibility.AccessibilityNodeInfo, Int>>()
        queue.addLast(root to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < 300) {
            val (node, depth) = queue.removeFirst()
            visited++
            val nodePkg = node.packageName?.toString().orEmpty()
            val nodeText = node.text?.toString()?.trim().orEmpty()
                .ifEmpty { node.contentDescription?.toString()?.trim().orEmpty() }
            val nodeViewId = node.viewIdResourceName.orEmpty()
            val pkgOk = packageName.isEmpty() || nodePkg == packageName
            val textOk = text.isEmpty() || match(text, nodeText, regexText)
            val idOk = viewId.isEmpty() || match(viewId, nodeViewId, regexId)
            if (pkgOk && textOk && idOk && (text.isNotEmpty() || viewId.isNotEmpty())) {
                return true
            }
            if (depth < 12) {
                for (i in 0 until node.childCount) {
                    runCatching { node.getChild(i) }.getOrNull()?.let { child ->
                        queue.addLast(child to depth + 1)
                    }
                }
            }
        }
        return false
    }

    fun screenNodeTextsById(viewId: String): List<String> {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return emptyList()
        val nodes = runCatching { root.findAccessibilityNodeInfosByViewId(viewId) }.getOrNull().orEmpty()
        return nodes.map { node ->
            node.text?.toString().orEmpty().ifEmpty { node.contentDescription?.toString().orEmpty() }
        }
    }

    fun captureFullBitmap(): android.graphics.Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val latch = java.util.concurrent.CountDownLatch(1)
        var bitmap: android.graphics.Bitmap? = null
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            takeScreenshot(
                android.view.Display.DEFAULT_DISPLAY,
                executor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val buffer = screenshot.hardwareBuffer
                        try {
                            val hwBitmap = android.graphics.Bitmap.wrapHardwareBuffer(
                                buffer, screenshot.colorSpace,
                            ) ?: return
                            bitmap = hwBitmap.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                            hwBitmap.recycle()
                        } catch (_: Throwable) {
                        } finally {
                            buffer.close()
                            latch.countDown()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        latch.countDown()
                    }
                },
            )
            latch.await(3, java.util.concurrent.TimeUnit.SECONDS)
            return bitmap
        } catch (_: Throwable) {
            return null
        } finally {
            executor.shutdownNow()
        }
    }

    fun dispatchTap(x: Float, y: Float, durationMs: Long = 50L): Boolean {
        val safeDuration = durationMs.coerceIn(10L, 10_000L)
        val path = android.graphics.Path().apply { moveTo(x, y) }
        val stroke = android.accessibilityservice.GestureDescription.StrokeDescription(path, 0L, safeDuration)
        val gesture = android.accessibilityservice.GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureBlocking(gesture, safeDuration + 1_500L)
    }

    fun dispatchSwipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 300L,
    ): Boolean {
        val safeDuration = durationMs.coerceIn(50L, 10_000L)
        val path = android.graphics.Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val stroke = android.accessibilityservice.GestureDescription.StrokeDescription(path, 0L, safeDuration)
        val gesture = android.accessibilityservice.GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureBlocking(gesture, safeDuration + 1_500L)
    }

    private fun dispatchGestureBlocking(
        gesture: android.accessibilityservice.GestureDescription,
        waitMs: Long,
    ): Boolean {
        val latch = java.util.concurrent.CountDownLatch(1)
        var completed = false
        val accepted = runCatching {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: android.accessibilityservice.GestureDescription?) {
                        completed = true
                        latch.countDown()
                    }

                    override fun onCancelled(gestureDescription: android.accessibilityservice.GestureDescription?) {
                        latch.countDown()
                    }
                },
                null,
            )
        }.getOrDefault(false)
        if (!accepted) return false
        latch.await(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        return completed
    }

    fun findMatchingNode(
        query: String,
        by: String,
        matchMode: String,
    ): android.view.accessibility.AccessibilityNodeInfo? {
        if (query.isBlank()) return null
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return null
        val compiled = if (matchMode == "regex") {
            runCatching { Regex(query, RegexOption.IGNORE_CASE) }.getOrNull() ?: return null
        } else null

        fun matches(candidate: String): Boolean = when (matchMode) {
            "regex" -> compiled?.containsMatchIn(candidate) == true
            "exact" -> candidate.equals(query, ignoreCase = true)
            else -> candidate.contains(query, ignoreCase = true)
        }

        val queue = ArrayDeque<Pair<android.view.accessibility.AccessibilityNodeInfo, Int>>()
        queue.addLast(root to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < 400) {
            val (node, depth) = queue.removeFirst()
            visited++
            val candidate = when (by) {
                "view_id" -> node.viewIdResourceName.orEmpty()
                "desc" -> node.contentDescription?.toString()?.trim().orEmpty()
                else -> node.text?.toString()?.trim().orEmpty()
                    .ifEmpty { node.contentDescription?.toString()?.trim().orEmpty() }
            }
            if (candidate.isNotEmpty() && matches(candidate)) return node
            if (depth < 16) {
                for (i in 0 until node.childCount) {
                    runCatching { node.getChild(i) }.getOrNull()?.let { child ->
                        queue.addLast(child to depth + 1)
                    }
                }
            }
        }
        return null
    }

    fun clickMatchingNode(query: String, by: String, matchMode: String): Boolean {
        val target = findMatchingNode(query, by, matchMode) ?: return false
        var current: android.view.accessibility.AccessibilityNodeInfo? = target
        var hops = 0
        while (current != null && hops < 6) {
            if (current.isClickable && current.isEnabled) {
                if (current.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
            }
            current = current.parent
            hops++
        }
        val bounds = android.graphics.Rect()
        target.getBoundsInScreen(bounds)
        if (bounds.width() > 0 && bounds.height() > 0) {
            return dispatchTap(bounds.exactCenterX(), bounds.exactCenterY(), 50L)
        }
        return false
    }

    fun readMatchingNodeText(query: String, by: String, matchMode: String): String? {
        val node = findMatchingNode(query, by, matchMode) ?: return null
        return node.text?.toString()?.takeIf { it.isNotEmpty() }
            ?: node.contentDescription?.toString().orEmpty()
    }

    fun scrollActivePage(direction: String): Boolean {
        val root = runCatching { rootInActiveWindow }.getOrNull()
        val scrollable = root?.let { findFirstScrollable(it) }
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat().coerceAtLeast(360f)
        val h = metrics.heightPixels.toFloat().coerceAtLeast(640f)

        if (direction == "top" || direction == "bottom") {
            val action = if (direction == "bottom") {
                android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            } else {
                android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            }
            var moved = false
            repeat(6) {
                val ok = scrollable?.performAction(action) == true
                if (!ok) return@repeat
                moved = true
                Thread.sleep(120)
            }
            if (moved) return true
            val fromY = if (direction == "bottom") h * 0.8f else h * 0.25f
            val toY = if (direction == "bottom") h * 0.2f else h * 0.82f
            var gestureOk = false
            repeat(3) {
                if (dispatchSwipe(w * 0.5f, fromY, w * 0.5f, toY, 220L)) gestureOk = true
            }
            return gestureOk
        }

        val nodeAction = when (direction) {
            "down" -> android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            "up" -> android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else -> null
        }
        if (nodeAction != null && scrollable?.performAction(nodeAction) == true) return true

        return when (direction) {
            "down" -> dispatchSwipe(w * 0.5f, h * 0.75f, w * 0.5f, h * 0.25f, 300L)
            "up" -> dispatchSwipe(w * 0.5f, h * 0.25f, w * 0.5f, h * 0.75f, 300L)
            "left" -> dispatchSwipe(w * 0.8f, h * 0.5f, w * 0.2f, h * 0.5f, 300L)
            "right" -> dispatchSwipe(w * 0.2f, h * 0.5f, w * 0.8f, h * 0.5f, 300L)
            else -> false
        }
    }

    private fun findFirstScrollable(
        root: android.view.accessibility.AccessibilityNodeInfo,
    ): android.view.accessibility.AccessibilityNodeInfo? {
        val queue = ArrayDeque<Pair<android.view.accessibility.AccessibilityNodeInfo, Int>>()
        queue.addLast(root to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < 200) {
            val (node, depth) = queue.removeFirst()
            visited++
            if (node.isScrollable) return node
            if (depth < 12) {
                for (i in 0 until node.childCount) {
                    runCatching { node.getChild(i) }.getOrNull()?.let { queue.addLast(it to depth + 1) }
                }
            }
        }
        return null
    }

    /**
     * Resolve the editable input node that currently has focus. `findFocus(FOCUS_INPUT)` can be
     * null or point at a non-editable host on some OEM accessibility stacks, so try both the
     * service and active-window lookups and finally scan for a focused editable node.
     */
    private fun findEditableFocus(): android.view.accessibility.AccessibilityNodeInfo? {
        fun accepted(node: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
            val n = node ?: return null
            runCatching { n.refresh() }
            return n.takeIf { it.isEditable && it.isEnabled }
        }
        accepted(runCatching { findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull())?.let { return it }
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return null
        accepted(runCatching { root.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull())?.let { return it }
        accepted(runCatching { root.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) }.getOrNull())?.let { return it }
        val queue = ArrayDeque<Pair<android.view.accessibility.AccessibilityNodeInfo, Int>>()
        queue.addLast(root to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < 400) {
            val (node, depth) = queue.removeFirst()
            visited++
            if (node.isEditable && node.isFocused && node.isEnabled) return node
            if (depth < 20) {
                for (i in 0 until node.childCount) {
                    runCatching { node.getChild(i) }.getOrNull()?.let { queue.addLast(it to depth + 1) }
                }
            }
        }
        return null
    }

    private fun setEditNodeText(node: android.view.accessibility.AccessibilityNodeInfo, text: String): Boolean {
        val args = android.os.Bundle().apply {
            putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun selectionBounds(node: android.view.accessibility.AccessibilityNodeInfo, text: String): IntRange? {
        val start = node.textSelectionStart
        val end = node.textSelectionEnd
        if (start < 0 || end < 0) return null
        val from = minOf(start, end).coerceIn(0, text.length)
        val to = maxOf(start, end).coerceIn(0, text.length)
        return if (from < to) from until to else null
    }

    private fun copyTextToClipboard(text: String): Boolean = runCatching {
        val manager = getSystemService(android.content.ClipboardManager::class.java) ?: return false
        com.flowglass.demo.system.clipboard.ClipboardArchive.suppressNext(text)
        manager.setPrimaryClip(android.content.ClipData.newPlainText("流光文本", text))
        true
    }.getOrDefault(false)

    private fun readClipboardText(): String? = runCatching {
        val manager = getSystemService(android.content.ClipboardManager::class.java) ?: return null
        val item = manager.primaryClip?.getItemAt(0) ?: return null
        item.coerceToText(this)?.toString()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    fun performFocusTextEdit(operation: String): Boolean {
        val focused = findEditableFocus() ?: return false
        val text = focused.text?.toString().orEmpty()
        val selected = selectionBounds(focused, text)
        return when (operation) {
            "select_all" -> {
                val args = android.os.Bundle().apply {
                    putInt(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, text.length)
                }
                focused.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
            }
            "copy" -> {
                if (focused.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_COPY)) {
                    true
                } else {
                    selected?.let { copyTextToClipboard(text.substring(it.first, it.last + 1)) } ?: false
                }
            }
            "cut" -> {
                if (focused.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CUT)) {
                    true
                } else {
                    val range = selected ?: return false
                    val picked = text.substring(range.first, range.last + 1)
                    if (!copyTextToClipboard(picked)) return false
                    setEditNodeText(focused, text.removeRange(range.first, range.last + 1))
                }
            }
            "paste" -> {
                if (focused.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_PASTE)) {
                    true
                } else {
                    val clip = readClipboardText() ?: return false
                    val start = focused.textSelectionStart
                    val end = focused.textSelectionEnd
                    val next = com.flowglass.demo.system.exec.TextInputPlan.insert(text, start, end, clip)
                    setEditNodeText(focused, next)
                }
            }
            "clear" -> setEditNodeText(focused, "")
            else -> false
        }
    }

    fun capturePixelRgb(points: List<com.flowglass.engine.ColorPointSpec>): IntArray? {
        val swBitmap = captureFullBitmap() ?: return null
        return try {
            IntArray(points.size) { index ->
                val p = points[index]
                if (p.x in 0 until swBitmap.width && p.y in 0 until swBitmap.height) {
                    swBitmap.getPixel(p.x, p.y) and 0x00FFFFFF
                } else -1
            }
        } finally {
            swBitmap.recycle()
        }
    }

    /** Captures visible labeled/clickable accessibility nodes for the interactive screen picker. */
    fun snapshotVisibleNodes(): List<PickedNodeInfo> {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return emptyList()
        val result = mutableListOf<PickedNodeInfo>()
        val queue = ArrayDeque<Pair<android.view.accessibility.AccessibilityNodeInfo, Int>>()
        queue.addLast(root to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < 320 && result.size < 120) {
            val (node, depth) = queue.removeFirst()
            visited++
            val bounds = android.graphics.Rect()
            node.getBoundsInScreen(bounds)
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val viewId = node.viewIdResourceName.orEmpty()
            if (bounds.width() > 8 && bounds.height() > 8 &&
                (text.isNotEmpty() || desc.isNotEmpty() || viewId.isNotEmpty() || node.isClickable)
            ) {
                result += PickedNodeInfo(
                    packageName = node.packageName?.toString().orEmpty(),
                    viewId = viewId,
                    text = text,
                    contentDesc = desc,
                    left = bounds.left,
                    top = bounds.top,
                    right = bounds.right,
                    bottom = bounds.bottom,
                )
            }
            if (depth < 16) {
                for (i in 0 until node.childCount) {
                    runCatching { node.getChild(i) }.getOrNull()?.let { child ->
                        queue.addLast(child to depth + 1)
                    }
                }
            }
        }
        return result
    }

    companion object {
        @Volatile
        var instance: FlowAccessibilityService? = null
            private set

        private val foregroundListeners = java.util.concurrent.CopyOnWriteArrayList<(String) -> Unit>()
        private val windowFocusListeners =
            java.util.concurrent.CopyOnWriteArrayList<(AccessibilityFocus) -> Unit>()
        private val nodeListeners = java.util.concurrent.CopyOnWriteArrayList<
            (android.view.accessibility.AccessibilityNodeInfo, android.view.accessibility.AccessibilityEvent) -> Unit
            >()
        private val clickListeners = java.util.concurrent.CopyOnWriteArrayList<
            (android.view.accessibility.AccessibilityEvent, android.view.accessibility.AccessibilityNodeInfo?) -> Unit
            >()
        private val imeVisibilityListeners = java.util.concurrent.CopyOnWriteArrayList<(Boolean, String) -> Unit>()

        fun addForegroundListener(listener: (String) -> Unit) {
            foregroundListeners.addIfAbsent(listener)
        }

        fun removeForegroundListener(listener: (String) -> Unit) {
            foregroundListeners.remove(listener)
        }

        fun hasForegroundListener(listener: (String) -> Unit): Boolean =
            foregroundListeners.contains(listener)

        internal fun addWindowFocusListener(listener: (AccessibilityFocus) -> Unit) {
            windowFocusListeners.addIfAbsent(listener)
        }

        internal fun removeWindowFocusListener(listener: (AccessibilityFocus) -> Unit) {
            windowFocusListeners.remove(listener)
        }

        internal fun hasWindowFocusListener(listener: (AccessibilityFocus) -> Unit): Boolean =
            windowFocusListeners.contains(listener)

        fun addNodeListener(
            listener: (
                android.view.accessibility.AccessibilityNodeInfo,
                android.view.accessibility.AccessibilityEvent,
            ) -> Unit,
        ) {
            nodeListeners.addIfAbsent(listener)
        }

        fun removeNodeListener(
            listener: (
                android.view.accessibility.AccessibilityNodeInfo,
                android.view.accessibility.AccessibilityEvent,
            ) -> Unit,
        ) {
            nodeListeners.remove(listener)
        }

        fun hasNodeListener(
            listener: (
                android.view.accessibility.AccessibilityNodeInfo,
                android.view.accessibility.AccessibilityEvent,
            ) -> Unit,
        ): Boolean = nodeListeners.contains(listener)

        fun addClickListener(
            listener: (
                android.view.accessibility.AccessibilityEvent,
                android.view.accessibility.AccessibilityNodeInfo?,
            ) -> Unit,
        ) {
            clickListeners.addIfAbsent(listener)
        }

        fun removeClickListener(
            listener: (
                android.view.accessibility.AccessibilityEvent,
                android.view.accessibility.AccessibilityNodeInfo?,
            ) -> Unit,
        ) {
            clickListeners.remove(listener)
        }

        fun hasClickListener(
            listener: (
                android.view.accessibility.AccessibilityEvent,
                android.view.accessibility.AccessibilityNodeInfo?,
            ) -> Unit,
        ): Boolean = clickListeners.contains(listener)

        internal fun addImeVisibilityListener(listener: (Boolean, String) -> Unit) {
            imeVisibilityListeners.addIfAbsent(listener)
        }

        internal fun removeImeVisibilityListener(listener: (Boolean, String) -> Unit) {
            imeVisibilityListeners.remove(listener)
        }

        internal fun hasImeVisibilityListener(listener: (Boolean, String) -> Unit): Boolean =
            imeVisibilityListeners.contains(listener)
    }
}
