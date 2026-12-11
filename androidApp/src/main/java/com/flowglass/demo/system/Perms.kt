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
            "感知应用切换；优先使用无障碍服务，其次使用情况访问", true,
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
            "感知前台应用切换，作为指令触发条件", false,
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
    }

    fun isA11yEnabled(ctx: Context): Boolean {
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

class FlowAccessibilityService : android.accessibilityservice.AccessibilityService() {
    @Volatile private var lastPackage: String? = null
    @Volatile private var lastActivity: Pair<String, String>? = null
    @Volatile private var lastFocusKey: String? = null
    @Volatile private var lastFocusInfo: AccessibilityFocus? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        lastPackage = null
        lastActivity = null
        lastFocusKey = null
        lastFocusInfo = null
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) {
        val change = event ?: return
        when (change.eventType) {
            android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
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
            }
            android.view.accessibility.AccessibilityEvent.TYPE_WINDOWS_CHANGED ->
                notifyWindowFocus(change)
            android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ->
                notifyNodes(change)
            android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED ->
                notifyClick(change)
        }
    }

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
        windows.any { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }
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

    fun capturePixelRgb(points: List<com.flowglass.engine.ColorPointSpec>): IntArray? {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return null
        val latch = java.util.concurrent.CountDownLatch(1)
        var pixels: IntArray? = null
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
                            val swBitmap = hwBitmap.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                            hwBitmap.recycle()
                            if (swBitmap != null) {
                                try {
                                    pixels = IntArray(points.size) { index ->
                                        val p = points[index]
                                        if (p.x in 0 until swBitmap.width && p.y in 0 until swBitmap.height) {
                                            swBitmap.getPixel(p.x, p.y) and 0x00FFFFFF
                                        } else -1
                                    }
                                } finally {
                                    swBitmap.recycle()
                                }
                            }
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
            latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
            return pixels
        } catch (_: Throwable) {
            return null
        } finally {
            executor.shutdownNow()
        }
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
    }
}
