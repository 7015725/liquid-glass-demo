package com.flowglass.demo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flowglass.demo.system.exec.JavaCodeGate
import com.flowglass.engine.OutputBinding
import com.flowglass.engine.Rule
import com.flowglass.engine.RuleComponent
import com.flowglass.engine.RuleDocument
import com.flowglass.engine.RuleJson
import com.flowglass.engine.RulePresentation
import com.flowglass.engine.RuleUiMetadata
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive

internal data class CommandTemplate(
    val id: String,
    val title: String,
    val description: String,
    val auto: Boolean,
    val category: String,
    val ic: Ic,
    val tags: List<String>,
    val triggers: List<RuleComponent> = emptyList(),
    val conditions: List<RuleComponent> = emptyList(),
    val actions: List<RuleComponent>,
) {
    fun toRuleDocument(): RuleDocument {
        val ruleId = "tpl_$id"
        val rule = Rule(
            id = ruleId,
            name = title,
            description = description,
            type = if (auto) com.flowglass.engine.RuleType.AUTO else com.flowglass.engine.RuleType.MANUAL,
            // Auto templates always start disabled so users can inspect triggers before enabling.
            enabled = !auto,
            triggers = triggers,
            conditions = conditions,
            actions = actions,
        )
        return RuleDocument(
            rules = listOf(rule),
            ui = RuleUiMetadata(
                presentation = mapOf(
                    ruleId to RulePresentation(
                        icon = ic.name,
                        category = 0,
                    ),
                ),
            ),
        )
    }
}

/** Curated, ready-to-use Flowglass scenario templates validated against BuiltInComponents. */
internal object CommandTemplates {

    private fun comp(
        type: String,
        params: Map<String, JsonPrimitive> = emptyMap(),
        outputs: List<OutputBinding> = emptyList(),
    ) = RuleComponent(type = type, params = params, outputs = outputs)

    val all: List<CommandTemplate> = listOf(
        CommandTemplate(
            id = "night_dnd",
            title = "夜间定时勿扰与调暗屏幕",
            description = "每天 23:00 自动开启勿扰模式并调低屏幕亮度，保护夜间睡眠。",
            auto = true,
            category = "日常作息",
            ic = Ic.Moon,
            tags = listOf("定时", "勿扰", "亮度"),
            triggers = listOf(
                comp(
                    "trigger.time",
                    mapOf("time" to JsonPrimitive("23:00"), "days" to JsonPrimitive("1,2,3,4,5,6,7")),
                ),
            ),
            actions = listOf(
                comp("action.dnd_switch", mapOf("mode" to JsonPrimitive("on"))),
                comp("action.set_brightness", mapOf("value" to JsonPrimitive(15))),
                comp("action.toast", mapOf("text" to JsonPrimitive("已进入夜间勿扰模式"))),
            ),
        ),
        CommandTemplate(
            id = "charge_speak",
            title = "插电语音播报提示",
            description = "插入充电器时弹出提示并语音播报，确认已正常通电。",
            auto = true,
            category = "电量管理",
            ic = Ic.Battery,
            tags = listOf("充电", "语音播报"),
            triggers = listOf(comp("trigger.power_connected")),
            actions = listOf(
                comp("action.toast", mapOf("text" to JsonPrimitive("已连接电源，开始充电"))),
                comp("action.speak", mapOf("text" to JsonPrimitive("已连接电源"))),
            ),
        ),
        CommandTemplate(
            id = "low_battery_save",
            title = "低电量自动降亮度提醒",
            description = "电量低于 20% 时关闭自动亮度、调暗屏幕并发送系统通知。",
            auto = true,
            category = "电量管理",
            ic = Ic.Battery,
            tags = listOf("电量", "亮度", "通知"),
            triggers = listOf(
                comp(
                    "trigger.battery_level",
                    mapOf("direction" to JsonPrimitive("below"), "threshold" to JsonPrimitive(20)),
                ),
            ),
            actions = listOf(
                comp("action.auto_brightness", mapOf("mode" to JsonPrimitive("off"))),
                comp("action.set_brightness", mapOf("value" to JsonPrimitive(25))),
                comp(
                    "action.post_notification",
                    mapOf(
                        "title" to JsonPrimitive("低电量省电"),
                        "content" to JsonPrimitive("电量低于 20%，已自动降低屏幕亮度"),
                        "mode" to JsonPrimitive("system"),
                    ),
                ),
            ),
        ),
        CommandTemplate(
            id = "wifi_home_volume",
            title = "连上 Wi-Fi 恢复响铃音量",
            description = "连接到指定 Wi-Fi 时自动关闭勿扰并将音量调整为舒适档位。",
            auto = true,
            category = "网络场景",
            ic = Ic.Wifi,
            tags = listOf("Wi-Fi", "音量", "勿扰"),
            triggers = listOf(
                comp(
                    "trigger.wifi",
                    mapOf(
                        "state" to JsonPrimitive("connected"),
                        "ssid" to JsonPrimitive(""),
                        "matchMode" to JsonPrimitive("exact"),
                    ),
                ),
            ),
            actions = listOf(
                comp("action.dnd_switch", mapOf("mode" to JsonPrimitive("off"))),
                comp("action.set_volume", mapOf("value" to JsonPrimitive(70))),
                comp("action.toast", mapOf("text" to JsonPrimitive("已连接 Wi-Fi，音量已恢复"))),
            ),
        ),
        CommandTemplate(
            id = "qs_flashlight",
            title = "快捷磁贴开关手电筒",
            description = "点击下拉控制中心里的流光磁贴，快速切换手电筒开关。",
            auto = true,
            category = "快捷入口",
            ic = Ic.Bolt,
            tags = listOf("快捷磁贴", "手电筒"),
            triggers = listOf(comp("trigger.quick_setting")),
            actions = listOf(
                comp("action.flashlight", mapOf("mode" to JsonPrimitive("toggle"))),
            ),
        ),
        CommandTemplate(
            id = "clipboard_to_qr",
            title = "剪贴板文本一键生成二维码",
            description = "读取当前剪贴板文字，生成二维码图片并以悬浮窗预览 15 秒。",
            auto = false,
            category = "效率工具",
            ic = Ic.Search,
            tags = listOf("剪贴板", "二维码", "悬浮预览"),
            actions = listOf(
                comp(
                    "action.read_clipboard",
                    outputs = listOf(OutputBinding("clipboard.text", "剪贴板文本")),
                ),
                comp(
                    "action.qr_code",
                    params = mapOf(
                        "operation" to JsonPrimitive("generate"),
                        "content" to JsonPrimitive("{剪贴板文本}"),
                        "size" to JsonPrimitive(512),
                    ),
                    outputs = listOf(OutputBinding("qr.path", "二维码图片")),
                ),
                comp(
                    "action.display_image",
                    params = mapOf(
                        "path" to JsonPrimitive("{二维码图片}"),
                        "duration" to JsonPrimitive(15_000),
                    ),
                ),
            ),
        ),
        CommandTemplate(
            id = "clipboard_extract_code",
            title = "剪贴板一键提取验证码",
            description = "用正则从剪贴板文本中提取 4~8 位数字验证码，重新复制并弹窗提示。",
            auto = false,
            category = "效率工具",
            ic = Ic.Copy,
            tags = listOf("剪贴板", "正则", "验证码"),
            actions = listOf(
                comp(
                    "action.read_clipboard",
                    outputs = listOf(OutputBinding("clipboard.text", "剪贴板文本")),
                ),
                comp(
                    "action.regex_match",
                    params = mapOf(
                        "text" to JsonPrimitive("{剪贴板文本}"),
                        "pattern" to JsonPrimitive("\\d{4,8}"),
                        "ignoreCase" to JsonPrimitive("off"),
                    ),
                    outputs = listOf(OutputBinding("regex.first", "验证码")),
                ),
                comp("action.copy_clipboard", mapOf("text" to JsonPrimitive("{验证码}"))),
                comp("action.toast", mapOf("text" to JsonPrimitive("已提取并复制：{验证码}"))),
            ),
        ),
        CommandTemplate(
            id = "biometric_guard_demo",
            title = "指纹 / 面容验证保护",
            description = "执行敏感操作前弹出系统原生生物识别验证，通过后再继续后续步骤。",
            auto = false,
            category = "安全隐私",
            ic = Ic.Shield,
            tags = listOf("生物识别", "安全"),
            actions = listOf(
                comp(
                    "action.biometric_verify",
                    mapOf(
                        "title" to JsonPrimitive("流光身份验证"),
                        "subtitle" to JsonPrimitive("验证指纹或面容后继续执行"),
                    ),
                ),
                comp("action.toast", mapOf("text" to JsonPrimitive("身份验证通过，继续执行"))),
            ),
        ),
        CommandTemplate(
            id = "today_screen_time",
            title = "查看今日累计亮屏时长",
            description = "读取本机累计亮屏分钟数并以 Toast 播报，适合绑定到桌面快捷方式。",
            auto = false,
            category = "日常工具",
            ic = Ic.Phone,
            tags = listOf("亮屏时长", "桌面快捷"),
            actions = listOf(
                comp(
                    "action.get_screen_on_time",
                    outputs = listOf(OutputBinding("screen.on_minutes", "亮屏分钟")),
                ),
                comp("action.toast", mapOf("text" to JsonPrimitive("今日已累计亮屏 {亮屏分钟} 分钟"))),
            ),
        ),
        CommandTemplate(
            id = "toggle_dark_mode_root",
            title = "一键切换系统深色模式（Root）",
            description = "通过 Root 立即切换浅色 / 深色主题，适合放在一键指令或控制中心磁贴。",
            auto = false,
            category = "进阶控制",
            ic = Ic.Moon,
            tags = listOf("深色模式", "需 Root"),
            actions = listOf(
                comp("action.dark_mode", mapOf("mode" to JsonPrimitive("toggle"))),
                comp("action.toast", mapOf("text" to JsonPrimitive("已切换深色模式"))),
            ),
        ),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TemplateGalleryPage(
    state: AppState,
    initialAutoFilter: Boolean? = null,
    onClose: () -> Unit,
    onImported: (Long) -> Unit,
) {
    BackHandler { onClose() }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val runtime = remember(ctx) { AppRuntime.of(ctx) }
    var filterTab by remember(initialAutoFilter) {
        mutableIntStateOf(
            when (initialAutoFilter) {
                true -> 1
                false -> 2
                null -> 0
            },
        )
    }
    var busyId by remember { mutableStateOf<String?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val templates = remember(filterTab) {
        when (filterTab) {
            1 -> CommandTemplates.all.filter { it.auto }
            2 -> CommandTemplates.all.filter { !it.auto }
            else -> CommandTemplates.all
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(C.Bg)
            .testTag("template-gallery-page")
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        DetailTopBar(
            onBack = onClose,
            modifier = Modifier.padding(
                start = TopBarPageInset,
                end = TopBarPageInset,
                top = TopBarPageInset,
            ),
            title = { T("场景模板库", Type.Title, FontWeight.Bold, maxLines = 1) },
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val labels = listOf("全部", "自动指令", "一键指令")
            labels.forEachIndexed { idx, label ->
                val selected = filterTab == idx
                Box(
                    modifier = Modifier
                        .clip(Capsule())
                        .background(if (selected) C.Primary else C.Tonal)
                        .pressable { filterTab = idx }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    T(
                        label,
                        Type.Label,
                        FontWeight.SemiBold,
                        if (selected) C.OnPrimary else C.OnSurfaceVar,
                    )
                }
            }
        }

        errorMsg?.let { msg ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedRectangle(Corners.Md))
                    .background(C.BadSoft)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                T(msg, Type.Caption, color = C.Bad)
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            templates.forEach { tpl ->
                val importing = busyId == tpl.id
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedRectangle(Corners.Card))
                        .background(C.Card)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedRectangle(Corners.Md))
                                .background(C.Tonal),
                            contentAlignment = Alignment.Center,
                        ) {
                            LineIcon(tpl.ic, C.OnSurfaceVar, 20.dp)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            T(tpl.title, Type.CardTitle, FontWeight.Bold, C.OnSurface, maxLines = 1)
                            Spacer(Modifier.height(2.dp))
                            T(
                                "${if (tpl.auto) "自动指令" else "一键指令"} · ${tpl.category} · ${tpl.actions.size} 个动作",
                                Type.Caption,
                                color = C.Muted,
                            )
                        }
                    }
                    T(tpl.description, Type.BodySm, color = C.OnSurfaceVar)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FlowRow(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            tpl.tags.forEach { tag ->
                                Box(
                                    modifier = Modifier
                                        .clip(Capsule())
                                        .background(C.Tonal)
                                        .padding(horizontal = 9.dp, vertical = 3.dp),
                                ) {
                                    T(tag, Type.Caption, color = C.OnSurfaceVar)
                                }
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .clip(Capsule())
                                .background(if (importing) C.Tonal else C.Primary)
                                .pressable {
                                    if (busyId != null) return@pressable
                                    busyId = tpl.id
                                    errorMsg = null
                                    scope.launch {
                                        try {
                                            val beforeIds = (state.autoCmds + state.oneTaps).map { it.id }.toSet()
                                            val json = RuleJson.encode(tpl.toRuleDocument())
                                            val parsed = parseImport(json, state, ctx)
                                            runtime.commitCommandImport(
                                                state,
                                                parsed,
                                                beforePublish = {
                                                    JavaCodeGate.markImported(
                                                        ctx,
                                                        parsed.converted.autoCmds + parsed.converted.oneTaps,
                                                    )
                                                },
                                            )
                                            val added = (state.autoCmds + state.oneTaps)
                                                .firstOrNull { it.id !in beforeIds }
                                            if (added != null) {
                                                onImported(added.id)
                                            } else {
                                                onClose()
                                            }
                                        } catch (cancel: CancellationException) {
                                            throw cancel
                                        } catch (error: Throwable) {
                                            errorMsg = "导入模板失败：${error.message.orEmpty()}"
                                        } finally {
                                            busyId = null
                                        }
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            T(
                                if (importing) "添加中…" else "使用模板",
                                Type.Label,
                                FontWeight.SemiBold,
                                if (importing) C.Muted else C.OnPrimary,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
