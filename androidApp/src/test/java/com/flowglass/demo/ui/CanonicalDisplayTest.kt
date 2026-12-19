package com.flowglass.demo.ui

import com.flowglass.engine.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule as JUnitRule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanonicalDisplayTest {
    @get:JUnitRule val folder = TemporaryFolder()

    @Test fun actualCommandItemsDisplayV05NamesAndParameterLabels() {
        val expected = listOf("时间：08:00 · 每天", "时段内随机：08:00 · 22:00 · 每天",
            "时段内定时：08:00 · 22:00 · 12:00 · 每天", "亮屏", "熄屏", "解锁", "首次解锁",
            "插入充电器", "拔出充电器", "电量：低于 20%", "开机完成",
            "电池充满", "电池过热：45", "电池温度变化：任意变化 · 40",
            "存储卡挂载/卸载：任意", "存储空间不足：10%",
            "系统时间/时区变更：任意", "下一个闹钟变化", "设备关闭", "区域设置变更", "壁纸已更改",
            "系统设置变更：system|screen_brightness", "无障碍服务变更", "应用安装/卸载/更新：任意", "周期滴答：30",
            "移动数据开关：任意", "定位开关：任意", "免打扰开关：任意", "深色模式开关：任意",
            "省电模式开关：任意", "USB 插入/拔出：任意", "屏幕旋转：任意",
            "电量低于：20%", "充电状态：开始充电",
            "WiFi 连接/断开：已连接 · 精确", "蓝牙连接/断开：已连接 · 包含",
            "WiFi 开关：任意", "WiFi 信号变化：任意", "蓝牙开关：任意",
            "VPN 连接状态：任意", "收到通知：任意 · 包含",
            "应用前台/离开：切到前台 · 应用包名",
            "任意应用前台/离开：切到前台",
            "应用进程启动/结束：进程启动",
            "应用崩溃 / ANR：崩溃 · 应用包名",
            "Activity 生命周期：启动/回到前台",
            "任务从最近列表移除",
            "锁屏 / 解锁：已锁屏",
            "状态栏拉出 / 收起：已拉出（含部分）",
            "媒体播放状态：正在播放 · 应用包名",
            "前台服务：进入前台 · 应用包名",
            "应用方法调用",
            "耳机插入/拔出：已插入 · 任意耳机",
            "进入地点：500", "离开地点：500",
            "收到广播", "收到 Intent", "HTTP 请求：8765 · 任意 · 仅本机 127.0.0.1",
            "快速设置点击", "接收到分享：任意",
            "通话状态：任意", "收到短信：包含", "未接来电", "通知已移除：任意 · 包含", "通知更新：任意 · 包含",
            "媒体曲目变化", "日历变更", "剪贴板发生变化",
            "按键：音量上", "按键（高级）：音量上 · 单击", "组合键：音量上 + 音量下",
            "窗口焦点：获得焦点", "音频焦点：获得焦点", "输入法显示/隐藏：已显示",
            "屏幕节点匹配：包含", "Logcat 匹配：任意",
            "边缘手势：任意边缘 · 整条边 · 任意方向 · 8% · 关闭", "屏幕手势：任意方向 · 8%",
            "角落滑动：任意角落 · 任意方向 · 5% · 关闭", "返回导航：手势或按键 · 任意侧",
            "快速设置磁贴：包含", "点击界面元素：包含", "浏览器地址：应用包名 · 任意",
            "桌面快捷方式：包含",
            "返回导航开始", "返回导航完成：任意", "动态快捷方式", "浏览器拦截：任意",
            "时间段：08:00–22:00", "星期：工作日", "日期类型：工作日", "电量范围：20%–80%", "充电状态：充电中", "充电方式：交流充电",
            "屏幕状态：已亮屏", "锁屏状态：已锁屏", "屏幕方向：竖屏", "铃音模式：响铃", "勿扰状态：已关闭",
            "飞行模式：已开启", "通话状态：通话或响铃中", "耳机连接：任意耳机 · 已连接", "可用内存：小于 · 1024 MB",
            "手电筒状态：已开启", "屏幕常亮状态：已开启", "传感器隐私开关：传感器已禁用", "亮屏时长：大于等于 · 60 分钟 · 今日累计",
            "网络类型：WiFi", "WiFi 连接：已连接 · 精确匹配", "WiFi 信号等级：大于等于 · 3 级",
            "蓝牙连接：已连接 · 包含", "附近存在蓝牙设备：包含 · 5 秒", "移动数据开关：已开启", "VPN 状态：已连接",
            "前台应用：应用包名 · 正在前台", "当前页面（Activity）：包含",
            "应用进程状态：应用包名 · 运行中", "服务正在运行：应用包名 · 正在运行",
            "应用存在最近任务：应用包名 · 存在于最近任务", "应用存在通知：包含",
            "应用窗口焦点：应用包名", "应用音频焦点：应用包名 · 持有音频焦点",
            "输入法可见：已弹出", "通知栏展开：已展开", "快捷磁贴状态：已开启",
            "屏幕存在节点：包含", "屏幕节点文本：包含", "屏幕取色匹配：16 · 全部点匹配",
            "屏幕存在图像：85", "屏幕区域静止：400 · 2", "屏幕存在文字(OCR)：包含",
            "变量判断：请选择变量", "指令开关状态：已启用", "JavaScript 表达式：JavaScript · 1 行",
            "周期计数条件：今日 · 不超过（≤） · 1 次", "恒为真：始终满足",
            "开关 WiFi：开启", "开关蓝牙：开启", "开关勿扰：开启", "调节亮度：50%", "调节音量：50%", "启动应用：应用包名",
            "强制停止应用：应用包名",
            "发送通知：任务已完成", "复制到剪贴板：待复制文本", "输入文本：待输入文本", "全局剪贴板", "延时等待：1 秒", "执行 Shell(Root)：echo 流光",
            "执行 JavaScript：JavaScript · 2 行", "执行 Java 代码：Java · 2 行", "HTTP 请求：GET https://example.com",
            "振动：500 毫秒", "手电筒：切换", "响铃模式：响铃", "媒体控制：播放", "打开网页：https://example.com",
            "文字朗读：你好，流光", "Toast 提示：任务已完成", "屏幕超时：30 秒", "自动旋转：开启", "系统导航：主页",
            "飞行模式：开启", "移动数据：开启",
            // Expanded actions (Phase 1–3).
            "自动亮度：开启", "深色模式：开启", "定位开关：开启", "NFC 开关：开启", "个人热点：开启",
            "自动同步：开启", "屏幕电源：锁定屏幕", "保持屏幕常亮：开启|5 分钟",
            "精细音量控制：媒体|设为百分比|50%|隐藏", "固定屏幕方向：竖屏（0°）",
            "播放提示音：系统通知音|3 秒", "音频焦点控制：申请独占焦点|0 秒",
            "停用传感器：开启", "连接或断开 WiFi：连接网络||WPA/WPA2|", "SIM 与网络模式：切换 5G|1",
            "启动页面与 Intent：指定组件|||", "应用管控：|冻结应用", "启停应用服务：启动服务|",
            "切换上一个应用", "获取应用信息", "通知栏与快捷面板：展开通知栏",
            "移除通知：||仅移除匹配通知", "点击通知或按钮：||", "读取剪贴板",
            "正则匹配：||区分大小写", "正则替换：|||替换全部|区分大小写", "文本处理：|去除首尾空白|",
            "开关自动指令：|开启", "停止所有指令",
            "点击坐标：500|500|50 毫秒", "滑动屏幕：500|1400|500|600|300 毫秒", "模拟按键：单击|4|0",
            "点击屏幕节点：|按文字|包含|3 秒", "读取节点文本：|按视图 ID|包含", "页面滚动：向下滚动",
            "文本编辑操作：粘贴", "等待界面稳定：600 毫秒|8 秒", "截屏并保存",
            "查找屏幕颜色：#FFFFFF|16||仅查找", "查找屏幕图像：|85||仅查找",
            "屏幕文字识别：|包含|", "识别文字并点击：|包含|", "离线语音转文字：5",
            "交互对话框：确认对话框|提示|||30 秒", "悬浮弹幕提示：任务已触发|3 秒",
            "屏幕闪光提醒：#38BDF8|2", "悬浮预览图片：|5 秒",
            "下载文件：https://example.com/file.bin|", "系统分享：分享文本||分享",
            "获取当前位置：解析文字地址", "地图导航：系统默认地图||驾车",
            "发送短信：打开短信草稿||", "设置壁纸：|桌面与锁屏",
            "录音控制：开始录音|1 分钟", "获取亮屏时长",
            "生物识别验证：身份验证|请验证指纹或面容以继续执行",
            "二维码生成与解析：生成二维码图片||512",
            "打开快捷面板",
            "显示悬浮工具：tool_1 · 1 个按钮 · 横向",
            "关闭悬浮工具",
            // v0.7+ blocks.
            "如果", "循环：按次数|3", "等待直到：30 秒|1 秒", "跳出循环", "停止任务：按成功结束|",
            "设置变量：|文本||设为|本指令|关闭", "执行另一条指令：|等它执行完再继续",
            "删除变量：|自动查找", "遍历列表：|自动（换行/逗号）|,", "多分支匹配：|精确匹配", "空动作与备注")
        val metas = BuiltInComponents.all
        fun components(kind: ComponentKind) = metas.filter { it.kind == kind }.map { RuleComponent(it.typeId, it.params.associate { p -> p.key to p.defaultValue }) }
        val state = RuleDocument(rules = listOf(com.flowglass.engine.Rule("golden", name = "显示",
            triggers = components(ComponentKind.TRIGGER), conditions = components(ComponentKind.CONDITION), actions = components(ComponentKind.ACTION))))
            .toPersistedAppState()
        val command = state.autoCmds.single()
        assertEquals(expected, (command.triggers + command.conditions + command.actions).map { it.display })
        assertEquals(expected.size, metas.size)
    }

    @Test fun malformedCanonicalValuesFailClosedAndLeaveSourceBytesUnchanged() {
        val samples = listOf(
            RuleComponent("action.set_brightness", mapOf("value" to JsonPrimitive("50%"))),
            RuleComponent("action.wifi_switch", mapOf("mode" to JsonPrimitive("开启"))),
            RuleComponent("action.delay", mapOf("duration" to JsonPrimitive(-1))),
            RuleComponent("action.copy_clipboard", mapOf("text" to JsonNull)),
            RuleComponent("condition.time_range", mapOf("range" to JsonPrimitive("08:00–22:00"))),
            RuleComponent("condition.battery_range", mapOf("range" to RuleJson.format.parseToJsonElement("{\"min\":80,\"max\":20}"))),
        )
        for ((index, component) in samples.withIndex()) {
            val document = RuleDocument(rules = listOf(com.flowglass.engine.Rule("bad-$index", actions = listOf(component))))
            val source = RuleJson.format.encodeToString(document)
            val file = File(folder.newFolder(), "commands.json").apply { writeText(source) }
            val store = CommandStore(file)
            val loaded = store.load()
            assertNotNull(loaded.error)
            assertNull(loaded.saved)
            assertFalse(store.canSave)
            assertEquals(source, file.readText())
            assertTrue(runCatching { store.save(AppState().snapshot()) }.isFailure)
        }
    }

    @Test fun realStoreMigrationProducesReviewableJsonFixture() {
        val source = requireNotNull(javaClass.getResource("/canonical-v1.json")).readText()
        val file = File(folder.root, "commands.json").apply { writeText(source) }
        val store = CommandStore(file)
        val loaded = store.load()
        assertNull(loaded.error)
        assertEquals(source, File(folder.root, "commands.v1.bak.json").readText())
        val generated = file.readText()
        val document = RuleJson.decode(generated)
        val rule = document.rules.single()
        assertEquals(JsonPrimitive("on"), rule.actions[0].params["mode"])
        assertEquals(JsonPrimitive(50), rule.actions[1].params["value"])
        assertEquals(JsonPrimitive(1500), rule.actions[2].params["duration"])
        assertEquals(JsonPrimitive("wifi"), rule.conditions[2].params["network"])
        assertEquals("legacy.unknown", rule.actions.last().type)
        store.save(requireNotNull(loaded.saved))
        assertEquals(generated, file.readText())
        assertEquals(document, RuleJson.decode(file.readText()))
        val artifact = File("build/reports/migration/commands.v2.json")
        requireNotNull(artifact.parentFile).mkdirs()
        artifact.writeText(generated)
        println("MIGRATED_V2=$generated")
    }
}
