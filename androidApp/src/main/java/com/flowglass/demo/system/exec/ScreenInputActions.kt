package com.flowglass.demo.system.exec

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.util.DisplayMetrics
import android.view.WindowManager
import com.flowglass.demo.system.FlowAccessibilityService
import com.flowglass.demo.system.RootInfo
import com.flowglass.demo.system.privileged.CaptureFormat
import com.flowglass.demo.system.privileged.CaptureRegion
import com.flowglass.demo.system.privileged.KeyInjectMode
import com.flowglass.demo.system.privileged.PrivilegedDaemons
import com.flowglass.demo.system.privileged.PrivilegedResult
import com.flowglass.engine.ColorPointSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Runtime handlers for Phase 2 screen automation & input injection actions.
 */
internal object ScreenInputActions {

    /**
     * Resolves a screen coordinate that may be specified as:
     * - percentage: `"50%"` -> `0.5f * axisPixels`
     * - normalized ratio: `"0.5"` (contains `.` and within `0.0..1.0`) -> `value * axisPixels`
     * - absolute pixels: `"540"` -> `540f`
     */
    internal fun resolveCoord(raw: String, axisPixels: Int): Float? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        if (text.endsWith("%")) {
            val pct = text.dropLast(1).trim().toFloatOrNull() ?: return null
            if (axisPixels <= 0) return null
            return (pct / 100f).coerceIn(0f, 1f) * axisPixels
        }
        val value = text.toFloatOrNull() ?: return null
        if ('.' in text && value in 0f..1f && axisPixels > 0) {
            return value * axisPixels
        }
        return value
    }

    internal fun screenMetrics(context: Context?): Pair<Int, Int> {
        if (context == null) return 0 to 0
        return com.flowglass.demo.system.DisplayWindowCompat.fullScreenBoundsPx(context)
    }

    // ── Tap ───────────────────────────────────────────────────────────────
    suspend fun tapNormal(raw: String, context: Context? = null): TaskOutcome = withContext(Dispatchers.IO) {
        val a11y = FlowAccessibilityService.instance
        val shizuku = PrivilegedDaemons.shizukuBackendOrNull()
        if (a11y == null && shizuku == null) {
            return@withContext TaskOutcome(StepStatus.FAILURE, "无障碍服务未启用")
        }
        val (w, h) = screenMetrics(context ?: a11y)
        val params = parseActionParams("action.tap", raw)
        val x = resolveCoord(params.str("x"), w)
            ?: return@withContext TaskOutcome(StepStatus.FAILURE, "横坐标 X 必须是数字或比例（如 540 / 0.5 / 50%）")
        val y = resolveCoord(params.str("y"), h)
            ?: return@withContext TaskOutcome(StepStatus.FAILURE, "纵坐标 Y 必须是数字或比例（如 1200 / 0.5 / 50%）")
        val dur = params.longVal("duration", 50L).coerceIn(10L, 10_000L)
        if (shizuku != null) {
            val fast = shizuku.tap(x, y, dur, timeoutMs = dur + 5_000L)
            if (fast is PrivilegedResult.Ok) {
                return@withContext TaskOutcome(StepStatus.SUCCESS, "已点击坐标 (${x.toInt()}, ${y.toInt()})（Shizuku）")
            }
        }
        val service = a11y ?: return@withContext TaskOutcome(StepStatus.FAILURE, "无障碍服务未启用")
        val ok = service.dispatchTap(x, y, dur)
        if (ok) TaskOutcome(StepStatus.SUCCESS, "已点击坐标 (${x.toInt()}, ${y.toInt()})")
        else TaskOutcome(StepStatus.FAILURE, "无障碍手势点击失败")
    }

    suspend fun tapRoot(raw: String, root: RootInfo, context: Context? = null): TaskOutcome {
        val (w, h) = screenMetrics(context)
        val params = parseActionParams("action.tap", raw)
        val x = resolveCoord(params.str("x"), w)?.toInt()
            ?: return TaskOutcome(StepStatus.FAILURE, "横坐标 X 必须是数字或比例（如 540 / 0.5 / 50%）")
        val y = resolveCoord(params.str("y"), h)?.toInt()
            ?: return TaskOutcome(StepStatus.FAILURE, "纵坐标 Y 必须是数字或比例（如 1200 / 0.5 / 50%）")
        val dur = params.longVal("duration", 50L).coerceIn(10L, 10_000L)
        val fast = PrivilegedDaemons.tap(root, x.toFloat(), y.toFloat(), dur, timeoutMs = dur + 5_000L)
        if (fast is PrivilegedResult.Ok) {
            return TaskOutcome(StepStatus.SUCCESS, "已点击坐标 ($x, $y)（Root）")
        }
        val cmd = if (dur >= 200L) "input swipe $x $y $x $y $dur" else "input tap $x $y"
        val res = RootSessions.run(root, cmd, timeoutMs = (dur + 5_000L))
        return SystemControlActions.rootResult(res, "已点击坐标 ($x, $y)（Root）", "Root 点击坐标失败")
    }

    // ── Swipe ─────────────────────────────────────────────────────────────
    suspend fun swipeNormal(raw: String, context: Context? = null): TaskOutcome = withContext(Dispatchers.IO) {
        val a11y = FlowAccessibilityService.instance
        val shizuku = PrivilegedDaemons.shizukuBackendOrNull()
        if (a11y == null && shizuku == null) {
            return@withContext TaskOutcome(StepStatus.FAILURE, "无障碍服务未启用")
        }
        val (w, h) = screenMetrics(context ?: a11y)
        val params = parseActionParams("action.swipe", raw)
        val sx = resolveCoord(params.str("startX"), w)
            ?: return@withContext TaskOutcome(StepStatus.FAILURE, "起点 X 必须是数字或比例")
        val sy = resolveCoord(params.str("startY"), h)
            ?: return@withContext TaskOutcome(StepStatus.FAILURE, "起点 Y 必须是数字或比例")
        val ex = resolveCoord(params.str("endX"), w)
            ?: return@withContext TaskOutcome(StepStatus.FAILURE, "终点 X 必须是数字或比例")
        val ey = resolveCoord(params.str("endY"), h)
            ?: return@withContext TaskOutcome(StepStatus.FAILURE, "终点 Y 必须是数字或比例")
        val dur = params.longVal("duration", 300L).coerceIn(50L, 10_000L)
        if (shizuku != null) {
            val fast = shizuku.swipe(sx, sy, ex, ey, dur, timeoutMs = dur + 5_000L)
            if (fast is PrivilegedResult.Ok) {
                return@withContext TaskOutcome(StepStatus.SUCCESS, "已滑动 (${sx.toInt()},${sy.toInt()})→(${ex.toInt()},${ey.toInt()})（Shizuku）")
            }
        }
        val service = a11y ?: return@withContext TaskOutcome(StepStatus.FAILURE, "无障碍服务未启用")
        val ok = service.dispatchSwipe(sx, sy, ex, ey, dur)
        if (ok) TaskOutcome(StepStatus.SUCCESS, "已滑动 (${sx.toInt()},${sy.toInt()})→(${ex.toInt()},${ey.toInt()})")
        else TaskOutcome(StepStatus.FAILURE, "无障碍滑动手势失败")
    }

    suspend fun swipeRoot(raw: String, root: RootInfo, context: Context? = null): TaskOutcome {
        val (w, h) = screenMetrics(context)
        val params = parseActionParams("action.swipe", raw)
        val sx = resolveCoord(params.str("startX"), w)?.toInt()
            ?: return TaskOutcome(StepStatus.FAILURE, "起点 X 必须是数字或比例")
        val sy = resolveCoord(params.str("startY"), h)?.toInt()
            ?: return TaskOutcome(StepStatus.FAILURE, "起点 Y 必须是数字或比例")
        val ex = resolveCoord(params.str("endX"), w)?.toInt()
            ?: return TaskOutcome(StepStatus.FAILURE, "终点 X 必须是数字或比例")
        val ey = resolveCoord(params.str("endY"), h)?.toInt()
            ?: return TaskOutcome(StepStatus.FAILURE, "终点 Y 必须是数字或比例")
        val dur = params.longVal("duration", 300L).coerceIn(50L, 10_000L)
        val fast = PrivilegedDaemons.swipe(
            root,
            sx.toFloat(),
            sy.toFloat(),
            ex.toFloat(),
            ey.toFloat(),
            dur,
            timeoutMs = dur + 5_000L,
        )
        if (fast is PrivilegedResult.Ok) {
            return TaskOutcome(StepStatus.SUCCESS, "已滑动 ($sx,$sy)→($ex,$ey)（Root）")
        }
        val res = RootSessions.run(root, "input swipe $sx $sy $ex $ey $dur", timeoutMs = (dur + 5_000L))
        return SystemControlActions.rootResult(res, "已滑动 ($sx,$sy)→($ex,$ey)（Root）", "Root 滑动失败")
    }

    // ── Inject Key (Root) ─────────────────────────────────────────────────
    suspend fun injectKeyRoot(raw: String, root: RootInfo): TaskOutcome {
        val params = parseActionParams("action.inject_key", raw)
        val mode = params.str("mode", "single")
        val key = params.intVal("keyCode", 4).coerceIn(1, 350)
        val second = params.intVal("secondKeyCode", 0).coerceIn(0, 350)
        if (mode == "combo" && second <= 0) {
            return TaskOutcome(StepStatus.FAILURE, "组合键模式必须填写第二按键代码")
        }
        val fast = PrivilegedDaemons.injectKey(root, KeyInjectMode.fromParam(mode), key, second, timeoutMs = 8_000L)
        if (fast is PrivilegedResult.Ok) {
            return TaskOutcome(StepStatus.SUCCESS, "已注入按键事件（KeyCode=$key）")
        }
        val cmd = when (mode) {
            "long_press" -> "input keyevent --longpress $key"
            "double_tap" -> "input keyevent $key && sleep 0.08 && input keyevent $key"
            "combo" -> "input keycombination $key $second"
            else -> "input keyevent $key"
        }
        val res = RootSessions.run(root, cmd, timeoutMs = 8_000)
        return SystemControlActions.rootResult(res, "已注入按键事件（KeyCode=$key）", "模拟按键失败")
    }

    // ── Click Node ────────────────────────────────────────────────────────
    suspend fun clickNode(raw: String): TaskOutcome {
        val a11y = FlowAccessibilityService.instance
            ?: return TaskOutcome(StepStatus.FAILURE, "无障碍服务未启用")
        val params = parseActionParams("action.click_node", raw)
        val query = params.str("query").trim()
        if (query.isEmpty()) return TaskOutcome(StepStatus.FAILURE, "节点目标不能为空")
        val by = params.str("by", "text")
        val matchMode = params.str("matchMode", "contains")
        val timeoutMs = params.longVal("timeout", 3_000L).coerceIn(0L, 60_000L)
        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            val clicked = withContext(Dispatchers.IO) { a11y.clickMatchingNode(query, by, matchMode) }
            if (clicked) return TaskOutcome(StepStatus.SUCCESS, "已点击节点：$query")
            if (android.os.SystemClock.elapsedRealtime() >= deadline) {
                return TaskOutcome(StepStatus.FAILURE, "等待超时，未找到可点击节点：$query")
            }
            delay(200)
        }
    }

    // ── Read Node Text ────────────────────────────────────────────────────
    suspend fun readNodeText(raw: String): TaskOutcome = withContext(Dispatchers.IO) {
        val a11y = FlowAccessibilityService.instance
            ?: return@withContext TaskOutcome(StepStatus.FAILURE, "无障碍服务未启用")
        val params = parseActionParams("action.read_node_text", raw)
        val query = params.str("query").trim()
        if (query.isEmpty()) return@withContext TaskOutcome(StepStatus.FAILURE, "节点目标不能为空")
        val text = a11y.readMatchingNodeText(query, params.str("by", "view_id"), params.str("matchMode", "contains"))
        val found = text != null
        TaskOutcome(
            status = StepStatus.SUCCESS,
            detail = if (found) "读取到节点文本：${text.take(60)}" else "未找到匹配节点：$query",
            outputs = mapOf(
                "node.text" to text.orEmpty(),
                "node.found" to found,
            ),
        )
    }

    // ── Scroll Page ───────────────────────────────────────────────────────
    suspend fun scrollPage(raw: String): TaskOutcome = withContext(Dispatchers.IO) {
        val a11y = FlowAccessibilityService.instance
            ?: return@withContext TaskOutcome(StepStatus.FAILURE, "无障碍服务未启用")
        val direction = parseActionParams("action.scroll_page", raw).str("direction", "down")
        val ok = a11y.scrollActivePage(direction)
        if (ok) TaskOutcome(StepStatus.SUCCESS, "已执行页面滚动（$direction）")
        else TaskOutcome(StepStatus.FAILURE, "页面滚动失败")
    }

    // ── Text Edit Action ──────────────────────────────────────────────────
    suspend fun textEditAction(raw: String): TaskOutcome = withContext(Dispatchers.Main.immediate) {
        val a11y = FlowAccessibilityService.instance
            ?: return@withContext TaskOutcome(StepStatus.FAILURE, "无障碍服务未启用")
        val op = parseActionParams("action.text_edit_action", raw).str("operation", "paste")
        // AccessibilityNodeInfo lookup/actions must stay on the main thread; binding them from
        // Dispatchers.IO can make findFocus/performAction return null/false on some ROMs.
        val ok = a11y.performFocusTextEdit(op)
        if (ok) TaskOutcome(StepStatus.SUCCESS, "已执行文本编辑操作：$op")
        else TaskOutcome(StepStatus.FAILURE, "未找到焦点输入框或操作被拒绝")
    }

    // ── Wait UI Idle ──────────────────────────────────────────────────────
    suspend fun waitUiIdle(raw: String): TaskOutcome {
        val a11y = FlowAccessibilityService.instance
            ?: return TaskOutcome(StepStatus.FAILURE, "无障碍服务未启用")
        val params = parseActionParams("action.wait_ui_idle", raw)
        val quietMs = params.longVal("quietDuration", 600L).coerceIn(100L, 30_000L)
        val timeoutMs = params.longVal("timeout", 8_000L).coerceIn(quietMs, 60_000L)
        val start = android.os.SystemClock.elapsedRealtime()
        while (true) {
            val now = android.os.SystemClock.elapsedRealtime()
            val lastEvent = maxOf(a11y.lastUiEventElapsedMs, start)
            if (now - lastEvent >= quietMs) {
                return TaskOutcome(StepStatus.SUCCESS, "界面已稳定（耗时 ${now - start} 毫秒）")
            }
            if (now - start >= timeoutMs) {
                return TaskOutcome(StepStatus.FAILURE, "等待界面稳定超时（${timeoutMs} 毫秒）")
            }
            delay(100)
        }
    }

    // ── Take Screenshot ───────────────────────────────────────────────────
    suspend fun takeScreenshotNormal(context: Context, raw: String): TaskOutcome = withContext(Dispatchers.IO) {
        val a11y = FlowAccessibilityService.instance
            ?: return@withContext TaskOutcome(StepStatus.FAILURE, "无障碍服务未启用")
        val bitmap = a11y.captureFullBitmap()
            ?: return@withContext TaskOutcome(StepStatus.FAILURE, "无障碍截屏失败（需要 Android 11 及以上）")
        val outFile = buildScreenshotFile(context, raw)
        return@withContext try {
            FileOutputStream(outFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
            TaskOutcome(
                status = StepStatus.SUCCESS,
                detail = "已保存截屏：${outFile.name}",
                outputs = mapOf("screenshot.path" to outFile.absolutePath),
            )
        } catch (error: Throwable) {
            TaskOutcome(StepStatus.FAILURE, "保存截屏失败：${error.message.orEmpty()}")
        } finally {
            bitmap.recycle()
        }
    }

    suspend fun takeScreenshotRoot(context: Context, raw: String, root: RootInfo): TaskOutcome {
        val outFile = buildScreenshotFile(context, raw)
        val fast = PrivilegedDaemons.captureScreen(root, CaptureFormat.PNG, timeoutMs = 8_000L)
        if (fast is PrivilegedResult.Ok && fast.value.bytes.isNotEmpty()) {
            val saved = withContext(Dispatchers.IO) {
                runCatching { outFile.writeBytes(fast.value.bytes) }.isSuccess
            }
            if (saved && outFile.exists() && outFile.length() > 0L) {
                return TaskOutcome(
                    status = StepStatus.SUCCESS,
                    detail = "已保存截屏：${outFile.name}（Root）",
                    outputs = mapOf("screenshot.path" to outFile.absolutePath),
                )
            }
        }
        val quoted = shellQuote(outFile.absolutePath)
        // External storage (/sdcard/Android/data/...) often uses FUSE/sdcardfs where chmod 644
        // fails with EPERM even though screencap succeeded and the file is already readable by app.
        val res = RootSessions.run(
            root,
            "screencap -p $quoted && (chmod 644 $quoted 2>/dev/null || true)",
            timeoutMs = 10_000,
        )
        if (res.timedOut || res.exitCode != 0 || !outFile.exists() || outFile.length() <= 0L) {
            return SystemControlActions.rootResult(res, "", "Root 截屏失败")
        }
        return TaskOutcome(
            status = StepStatus.SUCCESS,
            detail = "已保存截屏：${outFile.name}（Root）",
            outputs = mapOf("screenshot.path" to outFile.absolutePath),
        )
    }

    internal fun extractScreenshotName(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val meta = com.flowglass.engine.BuiltInComponents.registry().find("action.take_screenshot")
        if (meta != null) {
            val parsed = runCatching {
                val params = com.flowglass.engine.ParameterCodec.parseComponent(meta, trimmed)
                (params["fileName"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            }.getOrNull()
            if (parsed != null) return parsed.trim()
        }
        return trimmed
    }

    private fun buildScreenshotFile(context: Context, rawName: String): File {
        val dir = File(
            context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir,
            "screenshots",
        ).apply { mkdirs() }
        val sanitized = extractScreenshotName(rawName)
            .replace(Regex("[^A-Za-z0-9_\\-\\u4e00-\\u9fa5]"), "_")
            .take(48)
        val base = sanitized.ifEmpty {
            "shot_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        }
        return File(dir, "$base.png")
    }

    // ── Find Color ────────────────────────────────────────────────────────
    suspend fun findColorNormal(raw: String): TaskOutcome = withContext(Dispatchers.IO) {
        val a11y = FlowAccessibilityService.instance
            ?: return@withContext TaskOutcome(StepStatus.FAILURE, "无障碍服务未启用")
        val bitmap = a11y.captureFullBitmap()
            ?: return@withContext TaskOutcome(StepStatus.FAILURE, "无法截取屏幕用于找色（需要 Android 11+）")
        try {
            findColorInBitmap(bitmap, raw) { x, y -> a11y.dispatchTap(x.toFloat(), y.toFloat(), 50L) }
        } finally {
            bitmap.recycle()
        }
    }

    suspend fun findColorRoot(context: Context, raw: String, root: RootInfo): TaskOutcome {
        val params = parseActionParams("action.find_color", raw)
        val regionRaw = params.str("region").trim()
        val captureRegion = if (regionRaw.isNotEmpty()) {
            val parts = regionRaw.split(',', '，').mapNotNull { it.trim().toIntOrNull() }
            if (parts.size != 4) {
                return TaskOutcome(StepStatus.FAILURE, "查找区域格式应为 left,top,right,bottom")
            }
            CaptureRegion(parts[0], parts[1], parts[2], parts[3])
        } else {
            null
        }
        val fast = PrivilegedDaemons.captureScreen(
            root = root,
            format = CaptureFormat.RAW_RGBA,
            region = captureRegion,
            timeoutMs = 6_000L,
        )
        if (fast is PrivilegedResult.Ok) {
            val frame = fast.value
            val offsetX = captureRegion?.left?.coerceAtLeast(0) ?: 0
            val offsetY = captureRegion?.top?.coerceAtLeast(0) ?: 0
            return findColorInRgba(
                width = frame.width,
                height = frame.height,
                rgba = frame.bytes,
                offsetX = offsetX,
                offsetY = offsetY,
                raw = raw,
            ) { x, y ->
                val tapped = PrivilegedDaemons.tap(root, x.toFloat(), y.toFloat(), 50L, timeoutMs = 5_000L)
                if (tapped is PrivilegedResult.Ok) {
                    true
                } else {
                    RootSessions.run(root, "input tap $x $y", timeoutMs = 5_000).exitCode == 0
                }
            }
        }
        val temp = File(context.cacheDir, "fg_findcolor_${System.nanoTime()}.png")
        try {
            val q = shellQuote(temp.absolutePath)
            val res = RootSessions.run(root, "screencap -p $q && chmod 644 $q", timeoutMs = 8_000)
            if (res.timedOut || !temp.exists() || temp.length() <= 0L) {
                return TaskOutcome(StepStatus.FAILURE, "Root 截屏找色失败")
            }
            val bitmap = BitmapFactory.decodeFile(temp.absolutePath)
                ?: return TaskOutcome(StepStatus.FAILURE, "截屏图像解码失败")
            return try {
                findColorInBitmap(bitmap, raw) { x, y ->
                    RootSessions.run(root, "input tap $x $y", timeoutMs = 5_000).exitCode == 0
                }
            } finally {
                bitmap.recycle()
            }
        } finally {
            runCatching { temp.delete() }
        }
    }

    internal suspend fun findColorInRgba(
        width: Int,
        height: Int,
        rgba: ByteArray,
        offsetX: Int,
        offsetY: Int,
        raw: String,
        tapper: suspend (Int, Int) -> Boolean,
    ): TaskOutcome {
        val params = parseActionParams("action.find_color", raw)
        val targetRgb = parseHexRgb(params.str("color", "#FFFFFF"))
            ?: return TaskOutcome(StepStatus.FAILURE, "颜色格式无效，期望 #RRGGBB")
        val tolerance = params.intVal("tolerance", 16).coerceIn(0, 255)
        val tapOnFound = params.str("tapOnFound", "off") == "on"
        if (width <= 0 || height <= 0 || rgba.size < width * height * 4) {
            return TaskOutcome(StepStatus.FAILURE, "截屏图像数据无效")
        }
        val area = width.toLong() * height.toLong()
        val step = when {
            area > 500_000L -> 4
            area > 50_000L -> 2
            else -> 1
        }
        val matched = com.flowglass.demo.system.vision.NativeVision.findMultiColor(
            rgba = rgba,
            width = width,
            height = height,
            targetRgb = targetRgb,
            tolerance = tolerance,
            step = step,
        )
        val foundX = if (matched != null) offsetX + matched.x else -1
        val foundY = if (matched != null) offsetY + matched.y else -1
        val found = foundX >= 0
        if (found && tapOnFound) {
            tapper(foundX, foundY)
        }
        return TaskOutcome(
            status = StepStatus.SUCCESS,
            detail = if (found) "找到目标颜色：($foundX, $foundY)" + if (tapOnFound) "，已点击" else ""
            else "指定区域未找到目标颜色",
            outputs = mapOf(
                "color.found" to found,
                "color.x" to foundX.toLong(),
                "color.y" to foundY.toLong(),
            ),
        )
    }

    internal suspend fun findColorInBitmap(
        bitmap: Bitmap,
        raw: String,
        tapper: suspend (Int, Int) -> Boolean,
    ): TaskOutcome {
        val params = parseActionParams("action.find_color", raw)
        val targetRgb = parseHexRgb(params.str("color", "#FFFFFF"))
            ?: return TaskOutcome(StepStatus.FAILURE, "颜色格式无效，期望 #RRGGBB")
        val tolerance = params.intVal("tolerance", 16).coerceIn(0, 255)
        val regionRaw = params.str("region").trim()
        val tapOnFound = params.str("tapOnFound", "off") == "on"

        var left = 0
        var top = 0
        var right = bitmap.width - 1
        var bottom = bitmap.height - 1
        if (regionRaw.isNotEmpty()) {
            val parts = regionRaw.split(',', '，').mapNotNull { it.trim().toIntOrNull() }
            if (parts.size != 4) return TaskOutcome(StepStatus.FAILURE, "查找区域格式应为 left,top,right,bottom")
            left = parts[0].coerceIn(0, bitmap.width - 1)
            top = parts[1].coerceIn(0, bitmap.height - 1)
            right = parts[2].coerceIn(left, bitmap.width - 1)
            bottom = parts[3].coerceIn(top, bitmap.height - 1)
        }

        val area = (right - left + 1).toLong() * (bottom - top + 1).toLong()
        val step = when {
            area > 500_000L -> 4
            area > 50_000L -> 2
            else -> 1
        }
        var foundX = -1
        var foundY = -1
        outer@ for (y in top..bottom step step) {
            for (x in left..right step step) {
                val rgb = bitmap.getPixel(x, y) and 0x00FFFFFF
                if (ColorPointSpec.colorMatches(rgb, targetRgb, tolerance)) {
                    foundX = x
                    foundY = y
                    break@outer
                }
            }
        }
        val found = foundX >= 0
        if (found && tapOnFound) {
            tapper(foundX, foundY)
        }
        return TaskOutcome(
            status = StepStatus.SUCCESS,
            detail = if (found) "找到目标颜色：($foundX, $foundY)" + if (tapOnFound) "，已点击" else ""
            else "指定区域未找到目标颜色",
            outputs = mapOf(
                "color.found" to found,
                "color.x" to foundX.toLong(),
                "color.y" to foundY.toLong(),
            ),
        )
    }

    private fun parseHexRgb(text: String): Int? {
        val hex = text.trim().removePrefix("#")
        if (hex.length != 6) return null
        return hex.toIntOrNull(16)
    }
}
