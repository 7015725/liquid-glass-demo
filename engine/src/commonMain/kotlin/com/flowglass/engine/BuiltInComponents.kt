package com.flowglass.engine

import kotlinx.serialization.json.JsonPrimitive

object BuiltInComponents {
    private fun out(
        key: String,
        label: String,
        type: VariableType,
        defaultName: String,
        description: String = "",
    ) = OutputSpec(key, label, type, defaultName, description)

    private fun param(
        key: String,
        label: String,
        default: String = "",
        type: ParamType = ParamType.TEXT,
        required: Boolean = false,
        options: List<ParamOption> = emptyList(),
        hint: String = "",
        source: ParamSource = ParamSource.NONE,
        editor: ParamEditor = ParamEditor.AUTO,
        applicationScope: ApplicationScope = ApplicationScope.ALL_PROFILES,
    ) = ParamSpec(key, label, type, required, when (type) {
        ParamType.PERCENTAGE -> JsonPrimitive(default.removeSuffix("%").toInt())
        ParamType.TIME_RANGE -> kotlinx.serialization.json.buildJsonObject {
            put("from", JsonPrimitive("08:00")); put("to", JsonPrimitive("22:00"))
        }
        ParamType.INT_RANGE -> kotlinx.serialization.json.buildJsonObject {
            put("min", JsonPrimitive(20)); put("max", JsonPrimitive(80))
        }
        else -> JsonPrimitive(default)
    }, options, hint = hint,
        minValue = if (type == ParamType.INT_RANGE) 0 else null,
        maxValue = if (type == ParamType.INT_RANGE) 100 else null,
        suffix = if (type == ParamType.INT_RANGE) "%" else "",
        source = source,
        editor = editor,
        applicationScope = applicationScope)

    private val allWeekdays = "1,2,3,4,5,6,7"

    /** Declarations for components executed entirely inside the app process. */
    private val normalLayer = listOf(LayerSupport(ExecutionLayer.NORMAL))
    private fun normalSupport(vararg permissions: String) =
        listOf(LayerSupport(ExecutionLayer.NORMAL, permissions.toList()))

    val triggers = listOf(
        ComponentMeta("trigger.time", "时间", "定时", ComponentKind.TRIGGER,
            listOf(
                param("time", "时间", "08:00", ParamType.TIME, required = true),
                param("days", "重复", allWeekdays, ParamType.WEEKDAYS, required = true,
                    hint = "可选每天、工作日、周末，或点选具体星期。"),
            ), supports = normalLayer),
        ComponentMeta("trigger.time_random", "时段内随机", "定时", ComponentKind.TRIGGER,
            listOf(
                param("start", "开始", "08:00", ParamType.TIME, required = true),
                param("end", "结束", "22:00", ParamType.TIME, required = true),
                param("days", "重复", allWeekdays, ParamType.WEEKDAYS, required = true,
                    hint = "所选星期内，每天在时段里重新随机一个时刻。"),
            ), supports = normalLayer,
            description = "在指定时段内随机选择一个时刻触发；不是精确时间点。"),
        ComponentMeta("trigger.time_fixed", "时段内定时", "定时", ComponentKind.TRIGGER,
            listOf(
                param("start", "开始", "08:00", ParamType.TIME, required = true),
                param("end", "结束", "22:00", ParamType.TIME, required = true),
                param("time", "触发时刻", "12:00", ParamType.TIME, required = true),
                param("days", "重复", allWeekdays, ParamType.WEEKDAYS, required = true),
            ), supports = normalLayer,
            description = "在指定时段内按固定时刻触发；时刻必须在时段内。"),
        ComponentMeta("trigger.screen_on", "亮屏", "设备", ComponentKind.TRIGGER, supports = normalLayer),
        ComponentMeta("trigger.screen_off", "熄屏", "设备", ComponentKind.TRIGGER, supports = normalLayer),
        ComponentMeta("trigger.user_present", "解锁", "设备", ComponentKind.TRIGGER, supports = normalLayer),
        ComponentMeta("trigger.first_unlock", "首次解锁", "设备", ComponentKind.TRIGGER, supports = normalLayer,
            description = "设备开机后第一次解锁时触发；如果规则启动时已经解锁，不会补触发。"),
        ComponentMeta("trigger.power_connected", "插入充电器", "设备", ComponentKind.TRIGGER, supports = normalLayer),
        ComponentMeta("trigger.power_disconnected", "拔出充电器", "设备", ComponentKind.TRIGGER, supports = normalLayer),
        ComponentMeta("trigger.battery_level", "电量", "设备", ComponentKind.TRIGGER,
            listOf(
                param("direction", "方向", "below", ParamType.ENUM, required = true,
                    options = listOf(
                        ParamOption("below", "低于"),
                        ParamOption("above", "高于"),
                        ParamOption("any", "任意变化"),
                    ),
                    hint = "选「任意变化」时阈值不生效，30 秒内最多触发一次。"),
                param("threshold", "阈值", "20%", ParamType.PERCENTAGE, required = true),
            ), supports = normalLayer, outputs = listOf(
                out("trigger.battery.level", "电量", VariableType.INT, "电量", "触发时的电池电量（0–100）"),
            )),
        ComponentMeta("trigger.boot_completed", "开机完成", "设备", ComponentKind.TRIGGER, supports = normalLayer),
        ComponentMeta("trigger.battery_full", "电池充满", "设备", ComponentKind.TRIGGER, supports = normalLayer,
            description = "电池状态从充电中变为充满时触发；已在充满状态启动自动化时不会补触发。",
            outputs = listOf(
                out("trigger.battery.level", "电量", VariableType.INT, "电量", "触发时的电池电量（0–100）"),
            )),
        ComponentMeta("trigger.battery_overheat", "电池过热", "设备", ComponentKind.TRIGGER,
            listOf(ParamSpec(
                "temperature", "温度阈值", ParamType.INTEGER, required = true,
                defaultValue = JsonPrimitive(45), minValue = 30, maxValue = 80, suffix = "°C",
                hint = "温度从低于阈值升到阈值以上时触发；部分设备不报告温度。",
            )), supports = normalLayer,
            description = "电池温度越过阈值时触发；同一段过热只触发一次。",
            outputs = listOf(
                out("trigger.battery.temperature", "电池温度", VariableType.INT, "电池温度", "触发时的电池温度（°C）"),
            )),
        ComponentMeta("trigger.battery_temperature", "电池温度变化", "设备", ComponentKind.TRIGGER,
            listOf(
                param("direction", "方向", "any", ParamType.ENUM, options = listOf(
                    ParamOption("any", "任意变化"), ParamOption("above", "达到或超过"),
                    ParamOption("below", "达到或低于"))),
                ParamSpec(
                    "temperature", "温度阈值", ParamType.INTEGER, required = false,
                    defaultValue = JsonPrimitive(40), minValue = 0, maxValue = 100, suffix = "°C",
                    hint = "方向为任意变化时不使用阈值；部分设备不报告温度。",
                ),
            ), supports = normalLayer,
            description = "电池温度变化时触发；可只监听越过指定温度。",
            outputs = listOf(
                out("trigger.battery.temperature", "电池温度", VariableType.INT, "电池温度", "触发时的电池温度（°C）"),
            )),
        ComponentMeta("trigger.storage_media", "存储卡挂载/卸载", "设备", ComponentKind.TRIGGER,
            listOf(param("event", "事件", "any", ParamType.ENUM, options = listOf(
                ParamOption("any", "任意"),
                ParamOption("mounted", "已挂载"),
                ParamOption("unmounted", "已卸载"),
                ParamOption("removed", "已移除"),
            ))), supports = normalLayer,
            description = "可移动存储挂载、卸载或移除时触发；内置存储不会产生这些广播。",
            outputs = listOf(
                out("trigger.storage.path", "存储路径", VariableType.TEXT, "存储路径", "本次事件的挂载点"),
                out("trigger.storage.event", "存储事件", VariableType.TEXT, "存储事件", "mounted、unmounted 或 removed"),
            )),
        ComponentMeta("trigger.storage_low", "存储空间不足", "设备", ComponentKind.TRIGGER,
            listOf(param("threshold", "剩余阈值", "10%", ParamType.PERCENTAGE, required = true)),
            supports = normalLayer,
            description = "系统报告低存储或周期检查低于阈值时触发；低于阈值期间最多每 30 分钟提醒一次。",
            outputs = listOf(
                out("trigger.storage.freePercent", "剩余空间", VariableType.INT, "剩余空间", "触发时内置存储的剩余百分比"),
            )),
        ComponentMeta("trigger.system_time_changed", "系统时间/时区变更", "系统", ComponentKind.TRIGGER,
            listOf(param("event", "变更类型", "any", ParamType.ENUM, options = listOf(
                ParamOption("any", "任意"),
                ParamOption("date", "日期"),
                ParamOption("time", "时间"),
                ParamOption("timezone", "时区"),
            ))), supports = normalLayer,
            description = "系统日期、时间或时区被修改时触发；日期变更每天零点也会发生。",
            outputs = listOf(
                out("trigger.system_time.kind", "变更类型", VariableType.TEXT, "变更类型", "date、time 或 timezone"),
            )),
        ComponentMeta("trigger.next_alarm_changed", "下一个闹钟变化", "系统", ComponentKind.TRIGGER,
            listOf(param("package", "闹钟应用", "", ParamType.APPLICATION, required = false,
                hint = "留空匹配任意应用；填写包名后精确匹配，例如 com.android.deskclock。")),
            supports = normalLayer,
            description = "系统下一个闹钟被设置、修改或取消时触发；取消时输出为空。",
            outputs = listOf(
                out("trigger.alarm.time", "响铃时间", VariableType.TEXT, "响铃时间", "下一个闹钟的本地时间 HH:mm；无闹钟时为空"),
                out("trigger.alarm.package", "闹钟应用", VariableType.TEXT, "闹钟应用", "设置闹钟的应用包名"),
            )),
        ComponentMeta("trigger.shutdown", "设备关闭", "系统", ComponentKind.TRIGGER, supports = normalLayer,
            description = "系统开始关机时触发；触发后可执行时间很短，不适合长任务。"),
        ComponentMeta("trigger.locale_changed", "区域设置变更", "系统", ComponentKind.TRIGGER,
            supports = normalLayer,
            description = "系统语言或区域设置变化时触发。",
            outputs = listOf(
                out("trigger.locale.tag", "区域标签", VariableType.TEXT, "区域标签", "变化后的 BCP 47 标签，例如 zh-CN"),
            )),
        ComponentMeta("trigger.wallpaper_changed", "壁纸已更改", "系统", ComponentKind.TRIGGER,
            supports = normalLayer,
            description = "系统壁纸变化时触发。"),
        ComponentMeta("trigger.setting_changed", "系统设置变更", "系统", ComponentKind.TRIGGER,
            listOf(
                param("namespace", "设置命名空间", "system", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("system", "system"),
                    ParamOption("secure", "secure"),
                    ParamOption("global", "global"),
                )),
                param("key", "设置项", "screen_brightness", ParamType.TEXT, required = true,
                    hint = "填写设置键名，例如 screen_brightness；可在 adb shell settings list 中查看。"),
            ), supports = normalLayer,
            description = "指定系统设置项变化时触发；按命名空间和键名精确匹配。",
            outputs = listOf(
                out("trigger.setting.namespace", "命名空间", VariableType.TEXT, "命名空间", "system、secure 或 global"),
                out("trigger.setting.key", "设置项", VariableType.TEXT, "设置项", "变化的设置键名"),
                out("trigger.setting.value", "设置值", VariableType.TEXT, "设置值", "变化后的值；读取失败时为空"),
            )),
        ComponentMeta("trigger.accessibility_changed", "无障碍服务变更", "系统", ComponentKind.TRIGGER,
            supports = normalLayer,
            description = "系统已启用的无障碍服务列表变化时触发。",
            outputs = listOf(
                out("trigger.accessibility.count", "服务数量", VariableType.INT, "服务数量", "变化后已启用的服务数量"),
                out("trigger.accessibility.services", "服务列表", VariableType.TEXT_LIST, "服务列表", "已启用的无障碍服务组件名"),
            )),
        ComponentMeta("trigger.package_change", "应用安装/卸载/更新", "应用", ComponentKind.TRIGGER,
            listOf(param("event", "事件", "any", ParamType.ENUM, options = listOf(
                ParamOption("any", "任意"),
                ParamOption("added", "新安装"),
                ParamOption("removed", "已卸载"),
                ParamOption("replaced", "已更新"),
            ))), supports = normalLayer,
            description = "应用安装、卸载或更新时触发；更新只触发一次，不会同时报卸载和安装。",
            outputs = listOf(
                out("trigger.package.name", "应用包名", VariableType.TEXT, "应用包名", "发生变化的应用包名"),
                out("trigger.package.label", "应用名称", VariableType.TEXT, "应用名称", "应用显示名称；读取失败时为空"),
                out("trigger.package.event", "应用事件", VariableType.TEXT, "应用事件", "added、removed 或 replaced"),
            )),
        ComponentMeta("trigger.tick", "周期滴答", "定时", ComponentKind.TRIGGER,
            listOf(ParamSpec(
                "interval", "间隔", ParamType.INTEGER, required = true,
                defaultValue = JsonPrimitive(30), minValue = 5, maxValue = 86_400, suffix = "秒",
                hint = "应用进程存活时按间隔触发；强行停止应用后停止，重新打开后恢复。",
            )), supports = normalLayer,
            description = "固定间隔触发，用于轮询或心跳；不是精确闹钟，息屏时可能被系统延后。",
            outputs = listOf(
                out("trigger.tick.interval", "间隔", VariableType.INT, "间隔", "本触发器配置的间隔（秒）"),
            )),

        ComponentMeta("trigger.mobile_data_status", "移动数据开关", "网络", ComponentKind.TRIGGER,
            listOf(param("state", "状态", "any", ParamType.ENUM, required = true, options = listOf(
                ParamOption("any", "任意"), ParamOption("on", "已开启"), ParamOption("off", "已关闭")))),
            supports = normalLayer,
            description = "移动数据总开关变化时触发；不同 ROM 的广播和读取方式可能不同。",
            outputs = listOf(
                out("trigger.mobile_data.enabled", "移动数据开关", VariableType.BOOLEAN, "移动数据开关", "true 或 false"),
            )),
        ComponentMeta("trigger.location_status", "定位开关", "设备", ComponentKind.TRIGGER,
            listOf(param("state", "状态", "any", ParamType.ENUM, required = true, options = listOf(
                ParamOption("any", "任意"), ParamOption("on", "已开启"), ParamOption("off", "已关闭")))),
            supports = normalLayer,
            description = "系统定位总开关变化时触发；不读取具体位置。",
            outputs = listOf(
                out("trigger.location.enabled", "定位开关", VariableType.BOOLEAN, "定位开关", "true 或 false"),
            )),
        ComponentMeta("trigger.dnd_status", "免打扰开关", "设备", ComponentKind.TRIGGER,
            listOf(param("state", "状态", "any", ParamType.ENUM, required = true, options = listOf(
                ParamOption("any", "任意"), ParamOption("on", "已开启"), ParamOption("off", "已关闭")))),
            supports = normalLayer,
            description = "系统免打扰模式变化时触发。",
            outputs = listOf(
                out("trigger.dnd.enabled", "免打扰开关", VariableType.BOOLEAN, "免打扰开关", "true 或 false"),
            )),
        ComponentMeta("trigger.dark_mode_status", "深色模式开关", "设备", ComponentKind.TRIGGER,
            listOf(param("state", "状态", "any", ParamType.ENUM, required = true, options = listOf(
                ParamOption("any", "任意"), ParamOption("on", "已开启"), ParamOption("off", "已关闭")))),
            supports = normalLayer,
            description = "系统深色模式变化时触发；跟随系统主题的应用也会收到配置变化。",
            outputs = listOf(
                out("trigger.dark_mode.enabled", "深色模式开关", VariableType.BOOLEAN, "深色模式开关", "true 或 false"),
            )),
        ComponentMeta("trigger.power_save_status", "省电模式开关", "设备", ComponentKind.TRIGGER,
            listOf(param("state", "状态", "any", ParamType.ENUM, required = true, options = listOf(
                ParamOption("any", "任意"), ParamOption("on", "已开启"), ParamOption("off", "已关闭")))),
            supports = normalLayer,
            description = "系统省电模式变化时触发。",
            outputs = listOf(
                out("trigger.power_save.enabled", "省电模式开关", VariableType.BOOLEAN, "省电模式开关", "true 或 false"),
            )),
        ComponentMeta("trigger.usb_device", "USB 插入/拔出", "设备", ComponentKind.TRIGGER,
            listOf(param("event", "事件", "any", ParamType.ENUM, required = true, options = listOf(
                ParamOption("any", "任意"), ParamOption("attached", "已插入"),
                ParamOption("detached", "已拔出")))),
            supports = normalLayer,
            description = "USB 设备插入或拔出时触发；部分设备不提供产品名或厂商名。",
            outputs = listOf(
                out("trigger.usb.action", "USB 事件", VariableType.TEXT, "USB事件", "attached 或 detached"),
                out("trigger.usb.product", "产品名", VariableType.TEXT, "USB产品", "设备产品名；不可用时为空"),
                out("trigger.usb.manufacturer", "厂商名", VariableType.TEXT, "USB厂商", "设备厂商名；不可用时为空"),
            )),
        ComponentMeta("trigger.screen_rotation", "屏幕旋转", "设备", ComponentKind.TRIGGER,
            listOf(param("rotation", "角度", "any", ParamType.ENUM, options = listOf(
                ParamOption("any", "任意"), ParamOption("rotation_zero", "0°"),
                ParamOption("rotation_ninety", "90°"), ParamOption("rotation_one_eighty", "180°"),
                ParamOption("rotation_two_seventy", "270°")))),
            supports = normalLayer,
            description = "默认屏幕旋转角度变化时触发；不代表应用是否支持旋转。",
            outputs = listOf(
                out("trigger.rotation.degree", "旋转角度", VariableType.INT, "旋转角度", "0、90、180 或 270"),
                out("trigger.rotation.surface", "Surface 旋转值", VariableType.INT, "Surface旋转", "Surface.ROTATION_* 常量值"),
            )),
        // Kept for rules saved by earlier builds. Hidden from the add panel; the runtime maps
        // them onto the new battery / power sources so existing rules keep working.
        ComponentMeta("trigger.battery_low", "电量低于", "设备", ComponentKind.TRIGGER,
            listOf(param("threshold", "电量", "20%", ParamType.PERCENTAGE)), supports = normalLayer,
            outputs = listOf(
                out("trigger.battery.level", "电量", VariableType.INT, "电量", "触发时的电池电量（0–100）"),
            )),
        ComponentMeta("trigger.charging", "充电状态", "设备", ComponentKind.TRIGGER,
            listOf(param("state", "状态", "charging", ParamType.ENUM, options = listOf(
                ParamOption("charging", "开始充电"), ParamOption("stopped", "停止充电")))),
            supports = normalLayer),
        ComponentMeta("trigger.wifi", "WiFi 连接/断开", "网络", ComponentKind.TRIGGER,
            listOf(
                param("state", "状态", "connected", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("connected", "已连接"), ParamOption("disconnected", "已断开"))),
                param("ssid", "网络名称", "", ParamType.TEXT, required = false,
                    hint = "留空匹配任意 WiFi。读取网络名称需要定位权限。",
                    source = ParamSource.WIFI_NETWORKS),
                param("matchMode", "名称匹配方式", "exact", ParamType.ENUM, options = listOf(
                    ParamOption("exact", "精确"), ParamOption("contains", "包含"),
                    ParamOption("regex", "正则表达式")),
                    hint = "默认精确匹配；旧规则保持原有行为。"),
            ), permissions = listOf("location"), supports = normalSupport("location"),
            outputs = listOf(
                out("trigger.wifi.ssid", "WiFi 名称", VariableType.TEXT, "WiFi名称", "本次事件的网络名称"),
                out("trigger.wifi.state", "WiFi 状态", VariableType.TEXT, "WiFi状态", "connected 或 disconnected"),
            )),
        ComponentMeta("trigger.bluetooth", "蓝牙连接/断开", "网络", ComponentKind.TRIGGER,
            listOf(
                param("state", "状态", "connected", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("connected", "已连接"), ParamOption("disconnected", "已断开"))),
                param("name", "设备名称", "", ParamType.TEXT, required = false,
                    hint = "留空匹配任意设备；填写后按名称包含匹配。",
                    source = ParamSource.PAIRED_BLUETOOTH),
                param("matchMode", "名称匹配方式", "contains", ParamType.ENUM, options = listOf(
                    ParamOption("exact", "精确"), ParamOption("contains", "包含"),
                    ParamOption("regex", "正则表达式")),
                    hint = "默认包含匹配；旧规则保持原有行为。"),
            ), permissions = listOf("bluetooth_connect"), supports = normalSupport("bluetooth_connect"),
            outputs = listOf(
                out("trigger.bluetooth.name", "蓝牙名称", VariableType.TEXT, "蓝牙名称", "本次事件的设备名称"),
                out("trigger.bluetooth.state", "蓝牙状态", VariableType.TEXT, "蓝牙状态", "connected 或 disconnected"),
            )),
        ComponentMeta("trigger.wifi_status", "WiFi 开关", "网络", ComponentKind.TRIGGER,
            listOf(param("state", "状态", "any", ParamType.ENUM, required = true, options = listOf(
                ParamOption("any", "任意"), ParamOption("on", "已开启"), ParamOption("off", "已关闭")))),
            supports = normalLayer,
            description = "WiFi 总开关变化时触发；不是连接或断开某个网络。",
            outputs = listOf(
                out("trigger.wifi.enabled", "WiFi 开关", VariableType.BOOLEAN, "WiFi开关", "true 或 false"),
                out("trigger.wifi.state", "WiFi 状态", VariableType.TEXT, "WiFi状态", "on 或 off"),
            )),
        ComponentMeta("trigger.wifi_signal", "WiFi 信号变化", "网络", ComponentKind.TRIGGER,
            listOf(param("minLevel", "最低信号等级", "any", ParamType.ENUM, options = listOf(
                ParamOption("any", "任意"),
                ParamOption("level_zero", "0 级"), ParamOption("level_one", "1 级"),
                ParamOption("level_two", "2 级"), ParamOption("level_three", "3 级"),
                ParamOption("level_four", "4 级"),
            ), hint = "只在信号等级变化时触发；SSID 需要定位权限，读不到时为空。")),
            supports = normalLayer,
            description = "当前 WiFi 的信号等级变化时触发；信号强度回调可能受系统和省电策略影响。",
            outputs = listOf(
                out("trigger.wifi.ssid", "WiFi 名称", VariableType.TEXT, "WiFi名称", "当前网络名称；需要定位权限"),
                out("trigger.wifi.rssi", "信号强度", VariableType.INT, "信号强度", "RSSI，单位 dBm"),
                out("trigger.wifi.level", "信号等级", VariableType.INT, "信号等级", "0–4 级"),
            )),
        ComponentMeta("trigger.bluetooth_status", "蓝牙开关", "网络", ComponentKind.TRIGGER,
            listOf(param("state", "状态", "any", ParamType.ENUM, required = true, options = listOf(
                ParamOption("any", "任意"), ParamOption("on", "已开启"), ParamOption("off", "已关闭")))),
            permissions = listOf("bluetooth_connect"), supports = normalSupport("bluetooth_connect"),
            description = "蓝牙总开关变化时触发；不是连接或断开某个设备。",
            outputs = listOf(
                out("trigger.bluetooth.enabled", "蓝牙开关", VariableType.BOOLEAN, "蓝牙开关", "true 或 false"),
                out("trigger.bluetooth.state", "蓝牙状态", VariableType.TEXT, "蓝牙状态", "on 或 off"),
            )),
        ComponentMeta("trigger.vpn_status", "VPN 连接状态", "网络", ComponentKind.TRIGGER,
            listOf(param("state", "状态", "any", ParamType.ENUM, required = true, options = listOf(
                ParamOption("any", "任意"), ParamOption("on", "已连接"), ParamOption("off", "已断开")))),
            supports = normalLayer,
            description = "系统 VPN 连接出现或消失时触发；不区分类别和配置名。",
            outputs = listOf(
                out("trigger.vpn.enabled", "VPN 状态", VariableType.BOOLEAN, "VPN状态", "true 或 false"),
            )),
        ComponentMeta("trigger.notification", "收到通知", "通知", ComponentKind.TRIGGER,
            listOf(
                param("app", "应用", "", ParamType.APPLICATION, required = false,
                    hint = "留空匹配任意应用。"),
                param("title", "标题关键字", "", ParamType.TEXT, required = false),
                param("text", "内容关键字", "", ParamType.TEXT, required = false),
                param("subtext", "副文本关键字", "", ParamType.TEXT, required = false),
                param("category", "类别", "", ParamType.TEXT, required = false,
                    hint = "留空匹配任意类别；例如 msg、email、call。"),
                param("channel", "渠道 ID", "", ParamType.TEXT, required = false,
                    hint = "留空匹配任意渠道；按通知渠道 ID 精确匹配。"),
                param("ongoing", "常驻通知", "any", ParamType.ENUM, options = listOf(
                    ParamOption("any", "任意"), ParamOption("yes", "是"), ParamOption("no", "否"))),
                param("matchMode", "关键字匹配方式", "contains", ParamType.ENUM, options = listOf(
                    ParamOption("contains", "包含"), ParamOption("exact", "精确"),
                    ParamOption("regex", "正则表达式")),
                    hint = "作用于标题、正文和副文本；类别、渠道和应用仍为精确匹配。"),
            ), permissions = listOf("notification_listener"), supports = normalSupport("notification_listener"),
            outputs = listOf(
                out("trigger.notification.app", "通知应用", VariableType.TEXT, "通知应用", "发出通知的应用包名；分身会带 @用户"),
                out("trigger.notification.user", "通知用户", VariableType.INT, "通知用户", "通知所属的 Android 用户 ID"),
                out("trigger.notification.title", "通知标题", VariableType.TEXT, "通知标题", "收到的通知标题"),
                out("trigger.notification.text", "通知内容", VariableType.TEXT, "通知内容", "收到的通知正文"),
                out("trigger.notification.subtext", "通知副文本", VariableType.TEXT, "通知副文本", "收到的通知副文本"),
                out("trigger.notification.category", "通知类别", VariableType.TEXT, "通知类别", "通知类别"),
                out("trigger.notification.channel", "通知渠道", VariableType.TEXT, "通知渠道", "通知渠道 ID"),
                out("trigger.notification.ongoing", "常驻标记", VariableType.TEXT, "常驻标记", "true 或 false"),
            )),
        ComponentMeta("trigger.app_foreground", "应用前台/离开", "应用", ComponentKind.TRIGGER,
            listOf(
                param("state", "状态", "foreground", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("foreground", "切到前台"), ParamOption("background", "离开前台"))),
                param("package", "应用", "应用包名", ParamType.APPLICATION, required = true,
                    hint = "LSPosed 系统钩子或 Root 可用时支持分身；普通方式只识别主应用。",
                    applicationScope = ApplicationScope.ALL_PROFILES),
            ), permissions = listOf("foreground_app"), supports = listOf(
                LayerSupport(ExecutionLayer.XPOSED),
                LayerSupport(ExecutionLayer.ROOT),
                LayerSupport(ExecutionLayer.NORMAL, permissions = listOf("foreground_app")),
            ),
            applicationCapability = ApplicationCapability.FOREGROUND_EVENTS,
            outputs = listOf(
                out("trigger.app.package", "应用包名", VariableType.TEXT, "应用包名", "事件所属应用包名；分身会带 @用户"),
                out("trigger.app.user", "应用用户", VariableType.INT, "应用用户", "事件所属的 Android 用户 ID"),
            )),
        ComponentMeta("trigger.app_foreground_any", "任意应用前台/离开", "应用", ComponentKind.TRIGGER,
            listOf(
                param("state", "状态", "foreground", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("foreground", "切到前台"), ParamOption("background", "离开前台"))),
                param("package", "应用", "", ParamType.APPLICATION, required = false,
                    hint = "留空匹配任意应用；填写后只匹配该应用。",
                    applicationScope = ApplicationScope.ALL_PROFILES),
            ), permissions = listOf("foreground_app"), supports = listOf(
                LayerSupport(ExecutionLayer.XPOSED),
                LayerSupport(ExecutionLayer.ROOT),
                LayerSupport(ExecutionLayer.NORMAL, permissions = listOf("foreground_app")),
            ),
            applicationCapability = ApplicationCapability.FOREGROUND_EVENTS,
            description = "不预先指定包名，任何应用切换前台或离开前台时触发；离开时输出刚离开的应用。",
            outputs = listOf(
                out("trigger.app.package", "应用包名", VariableType.TEXT, "应用包名", "事件所属应用包名；分身会带 @用户"),
                out("trigger.app.user", "应用用户", VariableType.INT, "应用用户", "事件所属的 Android 用户 ID"),
                out("trigger.app.event", "应用事件", VariableType.TEXT, "应用事件", "foreground 或 background"),
            )),
        ComponentMeta("trigger.app_process", "应用进程启动/结束", "应用", ComponentKind.TRIGGER,
            listOf(
                param("event", "事件", "started", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("started", "进程启动"), ParamOption("ended", "进程结束"))),
                param("package", "应用", "", ParamType.APPLICATION, required = false,
                    hint = "留空匹配任意应用；需要 LSPosed 系统钩子；支持 package@userId 分身。",
                    applicationScope = ApplicationScope.ALL_PROFILES),
            ), supports = listOf(LayerSupport(ExecutionLayer.XPOSED)),
            minTier = Tier.XPOSED,
            description = "观察应用进程的启动和结束，不是只观察前台 Activity。",
            outputs = listOf(
                out("trigger.app.package", "应用包名", VariableType.TEXT, "应用包名", "事件所属应用包名；分身会带 @用户"),
                out("trigger.app.user", "应用用户", VariableType.INT, "应用用户", "事件所属的 Android 用户 ID"),
            ),
        ),
        ComponentMeta("trigger.app_crash", "应用崩溃 / ANR", "应用", ComponentKind.TRIGGER,
            listOf(
                param("event", "事件", "crash", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("crash", "崩溃"), ParamOption("anr", "无响应（ANR）"))),
                param("package", "应用", "应用包名", ParamType.APPLICATION, required = true,
                    hint = "需要 LSPosed 系统钩子；只发送事件类型，不读取堆栈或异常内容。",
                    applicationScope = ApplicationScope.ALL_PROFILES),
            ), supports = listOf(LayerSupport(ExecutionLayer.XPOSED)),
            minTier = Tier.XPOSED,
            description = "应用崩溃或 ANR 时触发；不发送崩溃堆栈。",
            outputs = listOf(
                out("trigger.app.package", "应用包名", VariableType.TEXT, "应用包名", "事件所属应用包名；分身会带 @用户"),
                out("trigger.app.user", "应用用户", VariableType.INT, "应用用户", "事件所属的 Android 用户 ID"),
                out("trigger.app.event", "应用事件", VariableType.TEXT, "应用事件", "crash 或 anr"),
            ),
        ),
        ComponentMeta("trigger.activity", "Activity 生命周期", "应用", ComponentKind.TRIGGER,
            listOf(
                param("event", "事件", "started", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("started", "启动/回到前台"),
                    ParamOption("stopped", "停止"),
                    ParamOption("destroyed", "销毁"),
                    ParamOption("any", "任意事件"))),
                param("package", "应用", "", ParamType.APPLICATION, required = false,
                    hint = "留空匹配任意应用；填写后只匹配该应用。",
                    applicationScope = ApplicationScope.ALL_PROFILES),
                param("className", "Activity 类名", "", ParamType.TEXT, required = false,
                    hint = "留空匹配任意 Activity；填写完整类名，例如 com.example.app.MainActivity。"),
            ), supports = listOf(LayerSupport(ExecutionLayer.XPOSED)),
            minTier = Tier.XPOSED,
            description = "观察 Activity 进入前台、停止和销毁；需要 LSPosed 系统钩子，只读生命周期状态。",
            outputs = listOf(
                out("trigger.app.package", "应用包名", VariableType.TEXT, "应用包名", "事件所属应用包名；分身会带 @用户"),
                out("trigger.app.user", "应用用户", VariableType.INT, "应用用户", "事件所属的 Android 用户 ID"),
                out("trigger.activity.event", "Activity 事件", VariableType.TEXT, "Activity事件", "started、stopped 或 destroyed"),
                out("trigger.activity.class", "Activity 类名", VariableType.TEXT, "Activity类名", "事件的完整 Activity 类名"),
            ),
        ),
        ComponentMeta("trigger.task_removed", "任务从最近列表移除", "应用", ComponentKind.TRIGGER,
            listOf(
                param("package", "应用", "", ParamType.APPLICATION, required = false,
                    hint = "留空匹配任意应用；填写后只匹配该应用。",
                    applicationScope = ApplicationScope.ALL_PROFILES),
            ), supports = listOf(LayerSupport(ExecutionLayer.XPOSED)),
            minTier = Tier.XPOSED,
            description = "任务从最近任务列表移除时触发；需要 LSPosed 系统钩子，不区分是用户滑动还是系统清理。",
            outputs = listOf(
                out("trigger.app.package", "应用包名", VariableType.TEXT, "应用包名", "被移除任务所属应用包名；分身会带 @用户"),
                out("trigger.app.user", "应用用户", VariableType.INT, "应用用户", "任务所属的 Android 用户 ID"),
            ),
        ),
        ComponentMeta("trigger.keyguard", "锁屏 / 解锁", "设备", ComponentKind.TRIGGER,
            listOf(param("state", "状态", "locked", ParamType.ENUM, required = true, options = listOf(
                ParamOption("locked", "已锁屏"), ParamOption("unlocked", "已解锁")))),
            supports = listOf(LayerSupport(ExecutionLayer.XPOSED)),
            minTier = Tier.XPOSED,
            description = "只观察锁屏状态变化；需要 LSPosed 系统钩子。",
            outputs = listOf(
                out("trigger.keyguard.state", "锁屏状态", VariableType.TEXT, "锁屏状态", "locked 或 unlocked"),
            )
        ),
        ComponentMeta("trigger.shade", "状态栏拉出 / 收起", "系统", ComponentKind.TRIGGER,
            listOf(param("state", "状态", "expanded", ParamType.ENUM, required = true, options = listOf(
                ParamOption("expanded", "已拉出（含部分）"), ParamOption("collapsed", "已完全收起")))),
            supports = listOf(LayerSupport(ExecutionLayer.XPOSED)),
            minTier = Tier.XPOSED,
            description = "观察通知栏拉出（含部分拉出）与完全收起；需要 LSPosed，并在作用域中勾选 SystemUI。Android 15 及以上也包含快速设置面板拉出。",
            outputs = listOf(
                out("trigger.shade.state", "状态栏状态", VariableType.TEXT, "状态栏状态", "expanded 或 collapsed"),
            )
        ),
        ComponentMeta("trigger.media", "媒体播放状态", "媒体", ComponentKind.TRIGGER,
            listOf(
                param("state", "状态", "playing", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("playing", "正在播放"),
                    ParamOption("paused", "已暂停"),
                    ParamOption("stopped", "已停止"),
                )),
                param("package", "应用", "应用包名", ParamType.APPLICATION, required = true,
                    hint = "需要 LSPosed 系统钩子；支持 package@userId 分身。",
                    applicationScope = ApplicationScope.ALL_PROFILES),
            ), supports = listOf(LayerSupport(ExecutionLayer.XPOSED)),
            minTier = Tier.XPOSED,
            description = "观察媒体会话的播放 / 暂停 / 停止状态；只读，不控制播放。",
            outputs = listOf(
                out("trigger.app.package", "应用包名", VariableType.TEXT, "应用包名", "事件所属应用包名；分身会带 @用户"),
                out("trigger.app.user", "应用用户", VariableType.INT, "应用用户", "事件所属的 Android 用户 ID"),
                out("trigger.app.event", "应用事件", VariableType.TEXT, "应用事件", "playing、paused 或 stopped"),
            ),
        ),
        ComponentMeta("trigger.foreground_service", "前台服务", "应用", ComponentKind.TRIGGER,
            listOf(
                param("state", "状态", "started", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("started", "进入前台"),
                    ParamOption("stopped", "退出前台"),
                )),
                param("package", "应用", "应用包名", ParamType.APPLICATION, required = true,
                    hint = "需要 LSPosed 系统钩子；只观察前台服务状态。",
                    applicationScope = ApplicationScope.ALL_PROFILES),
            ), supports = listOf(LayerSupport(ExecutionLayer.XPOSED)),
            minTier = Tier.XPOSED,
            description = "观察应用前台服务的进入 / 退出；只读，不读取通知内容。",
            outputs = listOf(
                out("trigger.app.package", "应用包名", VariableType.TEXT, "应用包名", "事件所属应用包名；分身会带 @用户"),
                out("trigger.app.user", "应用用户", VariableType.INT, "应用用户", "事件所属的 Android 用户 ID"),
            ),
        ),
        ComponentMeta("trigger.app_method_call", "应用方法调用", "应用", ComponentKind.TRIGGER,
            listOf(
                param("package", "目标应用", "", ParamType.APPLICATION, required = true,
                    hint = "在 LSPosed 作用域中勾选目标应用；支持 package@userId 分身。",
                    applicationScope = ApplicationScope.ALL_PROFILES),
                param("className", "类名", "", ParamType.TEXT, required = true,
                    hint = "例如 com.example.app.OrderManager；只查目标类自身声明的方法。"),
                param("methodName", "方法名", "", ParamType.TEXT, required = true,
                    hint = "例如 onPaySuccess。"),
                ParamSpec("paramTypes", "参数类型（可选）", ParamType.TEXT, required = false,
                    defaultValue = JsonPrimitive(""),
                    hint = "用逗号分隔，例如 java.lang.String,int；留空 = 所有同名方法都监听。"),
                ParamSpec("extractions", "提取数据", ParamType.MULTILINE_TEXT, required = false,
                    defaultValue = JsonPrimitive(""),
                    hint = "可选。每一项把参数或返回值复制到 {变量名}；只读字段，不执行代码。",
                    editor = ParamEditor.APP_METHOD_EXTRACTIONS),
            ), supports = listOf(LayerSupport(ExecutionLayer.XPOSED)),
            minTier = Tier.XPOSED,
            description = "当指定应用里的某个方法被调用时触发（需 LSPosed）",
            outputs = listOf(
                out("trigger.method.app", "目标应用", VariableType.TEXT, "调用应用", "目标应用包名；分身会带 @用户"),
                out("trigger.method.user", "目标用户", VariableType.INT, "调用用户", "目标应用的 Android 用户 ID"),
                out("trigger.method.process", "触发进程", VariableType.TEXT, "调用进程", "实际触发进程名"),
                out("trigger.method.method", "方法", VariableType.TEXT, "调用方法", "类名#方法名"),
                out("trigger.method.signature", "签名", VariableType.TEXT, "调用签名", "实际匹配的参数签名"),
                out("trigger.method.hookId", "调用标识", VariableType.TEXT, "调用标识", "本规则的钩子标识"),
            ),
        ),
        ComponentMeta("trigger.headset", "耳机插入/拔出", "设备", ComponentKind.TRIGGER,
            listOf(
                param("state", "状态", "plugged", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("plugged", "已插入"), ParamOption("unplugged", "已拔出"))),
                param("kind", "类型", "any", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("any", "任意耳机"), ParamOption("wired", "有线耳机"),
                    ParamOption("bluetooth", "蓝牙音频设备"))),
            ), supports = normalLayer,
            outputs = listOf(
                out("trigger.headset.name", "耳机名称", VariableType.TEXT, "耳机名称", "耳机或蓝牙音频设备名称"),
                out("trigger.headset.kind", "耳机类型", VariableType.TEXT, "耳机类型", "wired 或 bluetooth"),
                out("trigger.headset.state", "耳机状态", VariableType.TEXT, "耳机状态", "plugged 或 unplugged"),
            )),
        ComponentMeta("trigger.location_enter", "进入地点", "位置", ComponentKind.TRIGGER,
            listOf(
                ParamSpec("location", "地点", ParamType.TEXT, defaultValue = JsonPrimitive(""),
                    hint = "纬度,经度，例如 31.2304,121.4737",
                    editor = ParamEditor.LOCATION, source = ParamSource.CURRENT_LOCATION),
                ParamSpec("radius", "半径", ParamType.INTEGER, defaultValue = JsonPrimitive(500),
                    hint = "100–5000 米", minValue = 100, maxValue = 5000),
            ), permissions = listOf("location"), supports = normalSupport("location"),
            outputs = listOf(
                out("trigger.location.lat", "纬度", VariableType.TEXT, "纬度", "位置事件的纬度"),
                out("trigger.location.lng", "经度", VariableType.TEXT, "经度", "位置事件的经度"),
            )),
        ComponentMeta("trigger.location_exit", "离开地点", "位置", ComponentKind.TRIGGER,
            listOf(
                ParamSpec("location", "地点", ParamType.TEXT, defaultValue = JsonPrimitive(""),
                    hint = "纬度,经度，例如 31.2304,121.4737",
                    editor = ParamEditor.LOCATION, source = ParamSource.CURRENT_LOCATION),
                ParamSpec("radius", "半径", ParamType.INTEGER, defaultValue = JsonPrimitive(500),
                    hint = "100–5000 米", minValue = 100, maxValue = 5000),
            ), permissions = listOf("location"), supports = normalSupport("location"),
            outputs = listOf(
                out("trigger.location.lat", "纬度", VariableType.TEXT, "纬度", "位置事件的纬度"),
                out("trigger.location.lng", "经度", VariableType.TEXT, "经度", "位置事件的经度"),
            )),
        ComponentMeta("trigger.broadcast", "收到广播", "系统", ComponentKind.TRIGGER,
            listOf(
                ParamSpec(
                    "actions", "Action 列表", ParamType.MULTILINE_TEXT, required = true,
                    defaultValue = JsonPrimitive(""),
                    hint = "每行一个 action，例如 android.intent.action.HEADSET_PLUG；任意应用都可以发送这些 action。",
                ),
                param("dataScheme", "Data scheme", "", ParamType.TEXT, required = false,
                    hint = "可选，例如 file、https；留空匹配任意 data。"),
            ), supports = normalLayer,
            description = "监听用户指定的广播 action；广播没有来源认证，任何应用都可以伪造。",
            outputs = listOf(
                out("trigger.broadcast.action", "广播 Action", VariableType.TEXT, "广播Action", "收到的 action"),
                out("trigger.broadcast.scheme", "Data scheme", VariableType.TEXT, "广播scheme", "data 的 scheme"),
                out("trigger.broadcast.data", "Data", VariableType.TEXT, "广播Data", "data URI"),
                out("trigger.broadcast.extras", "额外参数", VariableType.TEXT, "广播参数", "字符串/数字/布尔 extras，每行 key=value"),
            )),
        ComponentMeta("trigger.intent_received", "收到 Intent", "系统", ComponentKind.TRIGGER,
            listOf(
                // Hidden from the editor; retained only so old serialized rules still map fields.
                param("token", "令牌", "", ParamType.TEXT, required = false,
                    editor = ParamEditor.TOKEN,
                    hint = "旧规则兼容字段，编辑页不再显示，也不参与匹配。"),
                param("action", "Intent Action", "", ParamType.TEXT, required = false,
                    hint = "留空匹配任意 action；填写后精确匹配。"),
            ), supports = normalLayer,
            description = "其他应用或 adb 向流光发送显式 Intent 时触发；入口不校验令牌。",
            outputs = listOf(
                out("trigger.intent.action", "Action", VariableType.TEXT, "Intent动作", "收到的 Intent action"),
                out("trigger.intent.data", "Data URI", VariableType.TEXT, "Intent数据", "收到的 Intent data URI"),
                out("trigger.intent.extras", "额外参数", VariableType.TEXT, "额外参数", "字符串/数字/布尔额外参数，每行一个 key=value"),
            )),
        ComponentMeta("trigger.http_request", "HTTP 请求", "网络", ComponentKind.TRIGGER,
            listOf(
                // Hidden from the editor; retained only so old serialized rules still map fields.
                param("token", "令牌", "", ParamType.TEXT, required = false,
                    editor = ParamEditor.TOKEN,
                    hint = "旧规则兼容字段，编辑页不再显示，也不参与匹配。"),
                ParamSpec("port", "端口", ParamType.INTEGER, defaultValue = JsonPrimitive(8765),
                    minValue = 1024, maxValue = 65535,
                    hint = "默认 8765；端口被占用时规则不会启动，状态页会显示错误。"),
                param("method", "方法", "any", ParamType.ENUM, options = listOf(
                    ParamOption("any", "任意"), ParamOption("get", "GET"),
                    ParamOption("post", "POST"), ParamOption("put", "PUT"))),
                param("path", "路径", "", ParamType.TEXT, required = false,
                    hint = "留空匹配任意路径；填写后精确匹配，例如 /hook。"),
                param("bind", "监听地址", "loopback", ParamType.ENUM, options = listOf(
                    ParamOption("loopback", "仅本机 127.0.0.1"),
                    ParamOption("lan", "局域网 0.0.0.0"))),
            ), permissions = listOf("local_network"), supports = normalSupport("local_network"),
            description = "在本地启动 HTTP 服务，收到请求时触发；默认只绑定 127.0.0.1，入口不校验令牌。",
            outputs = listOf(
                out("trigger.http.method", "方法", VariableType.TEXT, "方法", "HTTP 方法"),
                out("trigger.http.path", "路径", VariableType.TEXT, "路径", "请求路径，不含查询串"),
                out("trigger.http.query", "查询串", VariableType.TEXT, "查询串", "原始查询串"),
                out("trigger.http.body", "正文", VariableType.TEXT, "正文", "请求正文，最大 64 KiB"),
                out("trigger.http.remote", "来源", VariableType.TEXT, "HTTP来源", "客户端地址"),
            )),
        ComponentMeta("trigger.quick_setting", "快速设置点击", "系统", ComponentKind.TRIGGER,
            supports = normalLayer,
            description = "点击流光自己的快速设置磁贴时触发；需要先把磁贴添加到快捷设置面板。"),
        ComponentMeta("trigger.share_received", "接收到分享", "应用", ComponentKind.TRIGGER,
            listOf(param("kind", "内容类型", "any", ParamType.ENUM, options = listOf(
                ParamOption("any", "任意"), ParamOption("text", "文本"),
                ParamOption("image", "图片")))),
            supports = normalLayer,
            description = "从其他应用分享内容到流光时触发；文本和文件 URI 分别输出。",
            outputs = listOf(
                out("trigger.share.text", "分享文本", VariableType.TEXT, "分享文本", "分享的文本内容"),
                out("trigger.share.uri", "文件 URI", VariableType.TEXT, "分享文件URI", "分享的文件 URI"),
                out("trigger.share.mime", "MIME 类型", VariableType.TEXT, "分享类型", "分享内容的 MIME 类型"),
            )),
        ComponentMeta("trigger.call_state", "通话状态", "电话", ComponentKind.TRIGGER,
            listOf(param("event", "状态", "any", ParamType.ENUM, options = listOf(
                ParamOption("any", "任意"), ParamOption("ringing", "响铃"),
                ParamOption("offhook", "通话中"), ParamOption("idle", "空闲")))),
            permissions = listOf("phone_state"), supports = normalSupport("phone_state"),
            description = "电话响铃、接通或回到空闲时触发；需要电话状态权限。",
            outputs = listOf(
                out("trigger.call.state", "通话状态", VariableType.TEXT, "通话状态", "ringing、offhook 或 idle"),
            )),
        ComponentMeta("trigger.sms_received", "收到短信", "电话", ComponentKind.TRIGGER,
            listOf(
                param("sender", "发送方", "", ParamType.TEXT, required = false,
                    hint = "留空匹配任意发送方；填写后精确匹配号码。"),
                param("keyword", "正文关键字", "", ParamType.TEXT, required = false),
                param("matchMode", "关键字匹配方式", "contains", ParamType.ENUM, options = listOf(
                    ParamOption("contains", "包含"), ParamOption("exact", "精确"),
                    ParamOption("regex", "正则表达式")),
                    hint = "应用于正文关键字；发送方仍为精确匹配。"),
            ), permissions = listOf("sms"), supports = normalSupport("sms"),
            description = "收到短信时触发；默认不读取历史短信，只读取这条广播的内容。",
            outputs = listOf(
                out("trigger.sms.sender", "发送方", VariableType.TEXT, "短信发送方", "短信发送方号码"),
                out("trigger.sms.body", "短信内容", VariableType.TEXT, "短信内容", "短信正文"),
            )),
        ComponentMeta("trigger.missed_call", "未接来电", "电话", ComponentKind.TRIGGER,
            permissions = listOf("phone_state"), supports = normalSupport("phone_state"),
            description = "来电响铃后直接回到空闲时触发；不会读取通话记录。"),
        ComponentMeta("trigger.notification_removed", "通知已移除", "通知", ComponentKind.TRIGGER,
            listOf(
                param("app", "应用", "", ParamType.APPLICATION, required = false,
                    hint = "留空匹配任意应用。"),
                param("title", "标题关键字", "", ParamType.TEXT, required = false),
                param("text", "内容关键字", "", ParamType.TEXT, required = false),
                param("subtext", "副文本关键字", "", ParamType.TEXT, required = false),
                param("category", "类别", "", ParamType.TEXT, required = false,
                    hint = "留空匹配任意类别；例如 msg、email、call。"),
                param("channel", "渠道 ID", "", ParamType.TEXT, required = false,
                    hint = "留空匹配任意渠道；按通知渠道 ID 精确匹配。"),
                param("ongoing", "常驻通知", "any", ParamType.ENUM, options = listOf(
                    ParamOption("any", "任意"), ParamOption("yes", "是"), ParamOption("no", "否"))),
                param("matchMode", "关键字匹配方式", "contains", ParamType.ENUM, options = listOf(
                    ParamOption("contains", "包含"), ParamOption("exact", "精确"),
                    ParamOption("regex", "正则表达式")),
                    hint = "作用于标题、正文和副文本；类别、渠道和应用仍为精确匹配。"),
            ), permissions = listOf("notification_listener"), supports = normalSupport("notification_listener"),
            description = "通知被用户清除、应用取消或被系统移除时触发。",
            outputs = listOf(
                out("trigger.notification.app", "通知应用", VariableType.TEXT, "移除通知应用", "被移除通知的应用包名"),
                out("trigger.notification.title", "通知标题", VariableType.TEXT, "移除通知标题", "被移除通知的标题"),
                out("trigger.notification.text", "通知内容", VariableType.TEXT, "移除通知内容", "被移除通知的正文"),
                out("trigger.notification.subtext", "通知副文本", VariableType.TEXT, "移除通知副文本", "被移除通知的副文本"),
                out("trigger.notification.category", "通知类别", VariableType.TEXT, "移除通知类别", "被移除通知的类别"),
                out("trigger.notification.channel", "通知渠道", VariableType.TEXT, "移除通知渠道", "被移除通知的渠道 ID"),
            )),
        ComponentMeta("trigger.notification_updated", "通知更新", "通知", ComponentKind.TRIGGER,
            listOf(
                param("app", "应用", "", ParamType.APPLICATION, required = false,
                    hint = "留空匹配任意应用。"),
                param("title", "标题关键字", "", ParamType.TEXT, required = false),
                param("text", "内容关键字", "", ParamType.TEXT, required = false),
                param("subtext", "副文本关键字", "", ParamType.TEXT, required = false),
                param("category", "类别", "", ParamType.TEXT, required = false,
                    hint = "留空匹配任意类别；例如 msg、email、call。"),
                param("channel", "渠道 ID", "", ParamType.TEXT, required = false,
                    hint = "留空匹配任意渠道；按通知渠道 ID 精确匹配。"),
                param("ongoing", "常驻通知", "any", ParamType.ENUM, options = listOf(
                    ParamOption("any", "任意"), ParamOption("yes", "是"), ParamOption("no", "否"))),
                param("matchMode", "关键字匹配方式", "contains", ParamType.ENUM, options = listOf(
                    ParamOption("contains", "包含"), ParamOption("exact", "精确"),
                    ParamOption("regex", "正则表达式")),
                    hint = "作用于标题、正文和副文本；类别、渠道和应用仍为精确匹配。"),
            ), permissions = listOf("notification_listener"), supports = normalSupport("notification_listener"),
            description = "已有通知的内容或状态更新时触发；首次发布不算更新。",
            outputs = listOf(
                out("trigger.notification.app", "通知应用", VariableType.TEXT, "通知应用", "发出通知的应用包名；分身会带 @用户"),
                out("trigger.notification.user", "通知用户", VariableType.INT, "通知用户", "通知所属的 Android 用户 ID"),
                out("trigger.notification.title", "通知标题", VariableType.TEXT, "通知标题", "更新后的通知标题"),
                out("trigger.notification.text", "通知内容", VariableType.TEXT, "通知内容", "更新后的通知正文"),
                out("trigger.notification.subtext", "通知副文本", VariableType.TEXT, "通知副文本", "更新后的通知副文本"),
                out("trigger.notification.category", "通知类别", VariableType.TEXT, "通知类别", "通知类别"),
                out("trigger.notification.channel", "通知渠道", VariableType.TEXT, "通知渠道", "通知渠道 ID"),
                out("trigger.notification.ongoing", "常驻标记", VariableType.TEXT, "常驻标记", "true 或 false"),
                out("trigger.notification.updated", "已更新", VariableType.BOOLEAN, "通知已更新", "固定为 true"),
            )),
        ComponentMeta("trigger.media_track", "媒体曲目变化", "媒体", ComponentKind.TRIGGER,
            listOf(param("app", "应用", "", ParamType.APPLICATION, required = false,
                hint = "留空匹配任意媒体应用；填写包名后精确匹配。")),
            permissions = listOf("notification_listener"), supports = normalSupport("notification_listener"),
            description = "当前媒体会话切换曲目时触发；需要通知使用权读取媒体会话。",
            outputs = listOf(
                out("trigger.media.title", "曲目标题", VariableType.TEXT, "曲目标题", "当前曲目标题"),
                out("trigger.media.artist", "艺术家", VariableType.TEXT, "艺术家", "当前曲目艺术家"),
                out("trigger.media.album", "专辑", VariableType.TEXT, "专辑", "当前曲目专辑"),
                out("trigger.media.package", "媒体应用", VariableType.TEXT, "媒体应用", "当前媒体会话的包名"),
            )),
        ComponentMeta("trigger.calendar_changed", "日历变更", "系统", ComponentKind.TRIGGER,
            permissions = listOf("calendar"), supports = normalSupport("calendar"),
            description = "日历事件新增、修改或删除时触发；只监听变化，不读取或上传日程内容。"),
        ComponentMeta("trigger.clipboard_changed", "剪贴板发生变化", "系统", ComponentKind.TRIGGER,
            supports = listOf(
                LayerSupport(ExecutionLayer.XPOSED),
                LayerSupport(ExecutionLayer.NORMAL),
            ),
            description = "系统剪贴板内容被写入时触发。全局后台监听需要 LSPosed 系统钩子；没有钩子时只在应用可见时记录。",
            outputs = listOf(
                out("trigger.clipboard.text", "剪贴板内容", VariableType.TEXT, "剪贴板内容",
                    "本次复制后的剪贴板正文；超过 32 KiB 会截断"),
                out("trigger.clipboard.package", "来源应用", VariableType.TEXT, "剪贴板来源应用",
                    "执行复制操作的应用包名；未知时为空"),
                out("trigger.clipboard.time", "变化时间", VariableType.TEXT, "剪贴板时间",
                    "本次变化的本机时间，格式 yyyy-MM-dd HH:mm:ss"),
                out("trigger.clipboard.mime", "内容类型", VariableType.TEXT, "剪贴板类型",
                    "ClipData 的 MIME 类型，例如 text/plain"),
            )),
        ComponentMeta("trigger.key_event", "按键", "按键", ComponentKind.TRIGGER,
            listOf(
                ParamSpec(
                    "keyCode", "按键", ParamType.INTEGER, required = true,
                    defaultValue = JsonPrimitive(24), minValue = 1, maxValue = 1023,
                    hint = "按下即触发，不区分手势；音量上=24、音量下=25、电源=26。",
                    editor = ParamEditor.KEYCODE,
                ),
                ParamSpec(
                    "intercept", "拦截按键", ParamType.ENUM, required = true,
                    defaultValue = JsonPrimitive("off"),
                    options = listOf(ParamOption("off", "关闭"), ParamOption("on", "开启")),
                    hint = "开启后该键不再执行系统动作（音量不变）。按下时还无法判断手势，" +
                        "所以短按也会被吞掉；电源键不支持拦截。",
                ),
            ),
            supports = listOf(LayerSupport(ExecutionLayer.XPOSED)),
            minTier = Tier.XPOSED,
            description = "指定按键按下时触发；可选择拦截，让该键不再执行系统动作。",
            outputs = listOf(
                out("trigger.key.code", "按键码", VariableType.INT, "按键码", "Android KeyEvent 键码"),
                out("trigger.key.name", "按键名称", VariableType.TEXT, "按键名称", "键码对应的名称"),
            ),
        ),
        ComponentMeta("trigger.key_advanced", "按键（高级）", "按键", ComponentKind.TRIGGER,
            listOf(
                ParamSpec(
                    "keyCode", "按键", ParamType.INTEGER, required = true,
                    defaultValue = JsonPrimitive(24), minValue = 1, maxValue = 1023,
                    hint = "音量上=24、音量下=25、电源=26。",
                    editor = ParamEditor.KEYCODE,
                ),
                ParamSpec(
                    "gesture", "手势", ParamType.ENUM, required = true,
                    defaultValue = JsonPrimitive("press"),
                    options = listOf(
                        ParamOption("press", "单击"),
                        ParamOption("double", "双击"),
                        ParamOption("triple", "三击"),
                        ParamOption("long", "长按"),
                    ),
                    hint = "配置双击或三击时，单击要等多击窗口结束才触发。",
                ),
                ParamSpec(
                    "intercept", "拦截按键", ParamType.ENUM, required = true,
                    defaultValue = JsonPrimitive("off"),
                    options = listOf(ParamOption("off", "关闭"), ParamOption("on", "开启")),
                    hint = "开启后该键不再执行系统动作（音量不变）。按下时还无法判断手势，" +
                        "所以短按也会被吞掉；电源键不支持拦截。",
                ),
            ),
            supports = listOf(LayerSupport(ExecutionLayer.XPOSED)),
            minTier = Tier.XPOSED,
            description = "指定按键的单击/双击/三击/长按；可选择拦截，让该键不再执行系统动作。",
            outputs = listOf(
                out("trigger.key.code", "按键码", VariableType.INT, "按键码", "Android KeyEvent 键码"),
                out("trigger.key.name", "按键名称", VariableType.TEXT, "按键名称", "键码对应的名称"),
                out("trigger.key.gesture", "手势", VariableType.TEXT, "手势", "press、double、triple 或 long"),
                out("trigger.key.press_times", "按压次数", VariableType.INT, "按压次数", "手势对应的按压次数"),
            ),
        ),
        ComponentMeta("trigger.key_combine", "组合键", "按键", ComponentKind.TRIGGER,
            listOf(
                ParamSpec(
                    "keyCode1", "第一个键", ParamType.INTEGER, required = true,
                    defaultValue = JsonPrimitive(24), minValue = 1, maxValue = 1023,
                    hint = "两个键同时按住时触发，先后顺序不影响匹配。",
                    editor = ParamEditor.KEYCODE,
                ),
                ParamSpec(
                    "keyCode2", "第二个键", ParamType.INTEGER, required = true,
                    defaultValue = JsonPrimitive(25), minValue = 1, maxValue = 1023,
                    hint = "不能和第一个键相同。",
                    editor = ParamEditor.KEYCODE,
                ),
            ),
            supports = listOf(LayerSupport(ExecutionLayer.XPOSED)),
            minTier = Tier.XPOSED,
            description = "两个指定按键同时按住时触发；不阻止系统原有行为。",
            outputs = listOf(
                out("trigger.key.code1", "按键码一", VariableType.INT, "按键码一", "先按下的键码"),
                out("trigger.key.code2", "按键码二", VariableType.INT, "按键码二", "后按下的键码"),
            ),
        ),
        ComponentMeta("trigger.window_focus", "窗口焦点", "应用", ComponentKind.TRIGGER,
            listOf(
                param("state", "状态", "gained", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("gained", "获得焦点"),
                    ParamOption("lost", "失去焦点"),
                    ParamOption("any", "任意"))),
                param("package", "应用", "", ParamType.APPLICATION, required = false,
                    hint = "留空匹配任意应用。",
                    applicationScope = ApplicationScope.ALL_PROFILES),
                param("titleContains", "窗口标题包含", "", ParamType.TEXT, required = false,
                    hint = "按无障碍窗口标题做包含匹配；留空不过滤。"),
            ), permissions = listOf("a11y"), supports = normalSupport("a11y"),
            minTier = Tier.NORMAL,
            description = "应用窗口获得或失去焦点时触发；基于无障碍窗口信息，不读取窗口内容。",
            outputs = listOf(
                out("trigger.app.package", "应用包名", VariableType.TEXT, "应用包名", "窗口所属应用包名"),
                out("trigger.window.title", "窗口标题", VariableType.TEXT, "窗口标题", "无障碍报告的窗口标题"),
                out("trigger.window.state", "焦点状态", VariableType.TEXT, "焦点状态", "gained 或 lost"),
            ),
        ),
        ComponentMeta("trigger.audio_focus", "音频焦点", "媒体", ComponentKind.TRIGGER,
            listOf(
                param("state", "状态", "gained", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("gained", "获得焦点"),
                    ParamOption("lost", "失去焦点"),
                    ParamOption("any", "任意"))),
                param("package", "应用", "", ParamType.APPLICATION, required = false,
                    hint = "留空匹配任意应用。",
                    applicationScope = ApplicationScope.ALL_PROFILES),
            ), supports = listOf(LayerSupport(ExecutionLayer.XPOSED)),
            minTier = Tier.XPOSED,
            description = "应用请求或放弃音频焦点时触发；共享焦点场景按最近一次请求近似判断。",
            outputs = listOf(
                out("trigger.app.package", "应用包名", VariableType.TEXT, "应用包名", "请求音频焦点的应用包名"),
                out("trigger.audio.state", "焦点状态", VariableType.TEXT, "焦点状态", "gained 或 lost"),
            ),
        ),
        ComponentMeta("trigger.ime_visibility", "输入法显示/隐藏", "系统", ComponentKind.TRIGGER,
            listOf(
                param("state", "状态", "shown", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("shown", "已显示"),
                    ParamOption("hidden", "已隐藏"),
                    ParamOption("any", "任意"))),
                param("package", "输入法", "", ParamType.APPLICATION, required = false,
                    hint = "留空匹配任意输入法；填写后只匹配该输入法应用。",
                    applicationScope = ApplicationScope.ALL_PROFILES),
            ), permissions = listOf("a11y"),
            supports = listOf(
                LayerSupport(ExecutionLayer.XPOSED),
                LayerSupport(ExecutionLayer.NORMAL, permissions = listOf("a11y")),
            ),
            minTier = Tier.NORMAL,
            description = "系统输入法显示或隐藏时触发；支持 LSPosed 系统钩子与无障碍窗口监听，只读取输入法包名，不读取输入内容。",
            outputs = listOf(
                out("trigger.app.package", "输入法包名", VariableType.TEXT, "输入法包名", "当前输入法应用包名"),
                out("trigger.ime.state", "显示状态", VariableType.TEXT, "显示状态", "shown 或 hidden"),
            ),
        ),
        ComponentMeta("trigger.screen_node", "屏幕节点匹配", "系统", ComponentKind.TRIGGER,
            listOf(
                param("text", "文本", "", ParamType.TEXT, required = false,
                    hint = "匹配节点文本或内容描述；与 viewId 至少填写一项。"),
                param("viewId", "View ID", "", ParamType.TEXT, required = false,
                    hint = "例如 button_ok，按包含匹配；与文本至少填写一项。"),
                param("package", "应用", "", ParamType.APPLICATION, required = false,
                    hint = "留空匹配任意应用。",
                    applicationScope = ApplicationScope.ALL_PROFILES),
                param("matchMode", "匹配方式", "contains", ParamType.ENUM, options = listOf(
                    ParamOption("contains", "包含"), ParamOption("exact", "精确"),
                    ParamOption("regex", "正则表达式"))),
            ), permissions = listOf("a11y"), supports = normalSupport("a11y"),
            minTier = Tier.NORMAL,
            description = "当前窗口出现匹配的界面节点时触发；需要无障碍服务，只读取可见节点文本与 View ID。",
            outputs = listOf(
                out("trigger.node.text", "节点文本", VariableType.TEXT, "节点文本", "节点文本或内容描述"),
                out("trigger.node.viewId", "View ID", VariableType.TEXT, "ViewID", "节点的完整资源 ID"),
                out("trigger.node.class", "节点类型", VariableType.TEXT, "节点类型", "节点类名"),
                out("trigger.node.package", "应用包名", VariableType.TEXT, "应用包名", "节点所属应用包名"),
            ),
        ),
        ComponentMeta("trigger.logcat", "Logcat 匹配", "系统", ComponentKind.TRIGGER,
            listOf(
                param("pattern", "匹配内容", "", ParamType.TEXT, required = true,
                    hint = "正则表达式；只匹配日志正文，最多 4096 字符。"),
                param("tag", "Tag 包含", "", ParamType.TEXT, required = false,
                    hint = "留空匹配所有 Tag。"),
                param("level", "级别", "any", ParamType.ENUM, options = listOf(
                    ParamOption("any", "任意"), ParamOption("v", "Verbose"),
                    ParamOption("d", "Debug"), ParamOption("i", "Info"),
                    ParamOption("w", "Warn"), ParamOption("e", "Error"))),
            ), supports = listOf(LayerSupport(ExecutionLayer.ROOT)),
            minTier = Tier.ROOT,
            description = "读取系统日志并匹配正则；需要 Root，日志可能包含其他应用的敏感信息。",
            outputs = listOf(
                out("trigger.log.line", "日志正文", VariableType.TEXT, "日志正文", "匹配到的日志内容"),
                out("trigger.log.tag", "Tag", VariableType.TEXT, "Tag", "日志 Tag"),
                out("trigger.log.level", "级别", VariableType.TEXT, "级别", "V、D、I、W 或 E"),
                out("trigger.log.pid", "进程 ID", VariableType.INT, "进程ID", "日志来源进程 ID"),
            ),
        ),
        ComponentMeta("trigger.edge_gesture", "边缘手势", "手势", ComponentKind.TRIGGER,
            listOf(
                param("edge", "起始边缘", "any", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("any", "任意边缘"), ParamOption("left", "左侧"),
                    ParamOption("right", "右侧"), ParamOption("top", "顶部"),
                    ParamOption("bottom", "底部"))),
                param("segment", "边内位置", "any", ParamType.ENUM, options = listOf(
                    ParamOption("any", "整条边"),
                    ParamOption("start", "上/左", aliases = listOf("起始段", "上", "左", "上段", "左段")),
                    ParamOption("middle", "中", aliases = listOf("中段")),
                    ParamOption("end", "下/右", aliases = listOf("末端段", "下", "右", "下段", "右段")),
                )),
                param("direction", "滑动方向", "any", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("any", "任意方向"), ParamOption("up", "向上"),
                    ParamOption("down", "向下"), ParamOption("left", "向左"),
                    ParamOption("right", "向右"))),
                param("minDistance", "最小距离", "8%", ParamType.PERCENTAGE),
                param("intercept", "拦截手势", "off", ParamType.ENUM, options = listOf(
                    ParamOption("off", "关闭"), ParamOption("on", "开启"))),
            ), supports = listOf(LayerSupport(ExecutionLayer.ROOT)),
            minTier = Tier.ROOT,
            description = "从屏幕边缘开始的滑动；边内位置将边缘三等分：左/右边缘分为上/中/下，上/下边缘分为左/中/右。通过 Root 读取触摸设备事件。开启拦截后，所选边缘和区段的整段触摸会被消费。",
            outputs = listOf(
                out("trigger.gesture.direction", "滑动方向", VariableType.TEXT, "滑动方向", "up、down、left 或 right"),
                out("trigger.gesture.edge", "起始边缘", VariableType.TEXT, "起始边缘", "left、right、top 或 bottom"),
                out("trigger.gesture.segment", "边内位置", VariableType.TEXT, "边内位置", "start（上/左）、middle（中）或 end（下/右）"),
                out("trigger.gesture.distance", "滑动距离", VariableType.INT, "滑动距离", "相对屏幕短边的百分比"),
            ),
        ),
        ComponentMeta("trigger.screen_gesture", "屏幕手势", "手势", ComponentKind.TRIGGER,
            listOf(
                param("direction", "滑动方向", "any", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("any", "任意方向"), ParamOption("up", "向上"),
                    ParamOption("down", "向下"), ParamOption("left", "向左"),
                    ParamOption("right", "向右"))),
                param("minDistance", "最小距离", "8%", ParamType.PERCENTAGE),
            ), supports = listOf(LayerSupport(ExecutionLayer.ROOT)),
            minTier = Tier.ROOT,
            description = "屏幕任意位置的滑动方向；通过 Root 读取触摸设备事件。",
            outputs = listOf(
                out("trigger.gesture.direction", "滑动方向", VariableType.TEXT, "滑动方向", "up、down、left 或 right"),
                out("trigger.gesture.distance", "滑动距离", VariableType.INT, "滑动距离", "相对屏幕短边的百分比"),
                out("trigger.gesture.duration", "滑动时长", VariableType.INT, "滑动时长", "毫秒"),
            ),
        ),
        ComponentMeta("trigger.corner_swipe", "角落滑动", "手势", ComponentKind.TRIGGER,
            listOf(
                param("corner", "起始角落", "any", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("any", "任意角落"), ParamOption("top_left", "左上"),
                    ParamOption("top_right", "右上"), ParamOption("bottom_left", "左下"),
                    ParamOption("bottom_right", "右下"))),
                param("direction", "滑动方向", "any", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("any", "任意方向"), ParamOption("up", "向上"),
                    ParamOption("down", "向下"), ParamOption("left", "向左"),
                    ParamOption("right", "向右"))),
                param("minDistance", "最小距离", "5%", ParamType.PERCENTAGE),
                param("intercept", "拦截手势", "off", ParamType.ENUM, options = listOf(
                    ParamOption("off", "关闭"), ParamOption("on", "开启"))),
            ), supports = listOf(LayerSupport(ExecutionLayer.ROOT)),
            minTier = Tier.ROOT,
            description = "从屏幕四角之一开始的滑动；开启拦截后，所选角落的整段触摸会被消费。",
            outputs = listOf(
                out("trigger.gesture.direction", "滑动方向", VariableType.TEXT, "滑动方向", "up、down、left 或 right"),
                out("trigger.gesture.corner", "起始角落", VariableType.TEXT, "起始角落", "top_left、top_right、bottom_left 或 bottom_right"),
                out("trigger.gesture.distance", "滑动距离", VariableType.INT, "滑动距离", "相对屏幕短边的百分比"),
            ),
        ),
        ComponentMeta("trigger.back_nav", "返回导航", "手势", ComponentKind.TRIGGER,
            listOf(
                param("mode", "方式", "any", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("any", "手势或按键"), ParamOption("gesture", "手势返回"),
                    ParamOption("button", "返回键"))),
                param("side", "手势侧", "any", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("any", "任意侧"), ParamOption("left", "左侧"),
                    ParamOption("right", "右侧"))),
            ), supports = listOf(LayerSupport(ExecutionLayer.ROOT)),
            minTier = Tier.ROOT,
            description = "返回手势或返回键；手势通过 Root 触摸事件识别，按键通过输入设备事件识别。",
            outputs = listOf(
                out("trigger.back.mode", "返回方式", VariableType.TEXT, "返回方式", "gesture 或 button"),
                out("trigger.back.side", "手势侧", VariableType.TEXT, "手势侧", "left、right 或空"),
            ),
        ),
        ComponentMeta("trigger.qs_tile", "快速设置磁贴", "系统", ComponentKind.TRIGGER,
            listOf(
                param("label", "磁贴文字", "", ParamType.TEXT, required = true,
                    hint = "按磁贴文字匹配，例如 WLAN、蓝牙、飞行模式。无障碍点击与 SystemUI 钩子两条来源都会使用这段文字；钩子来源需开启「SystemUI 钩子」并在 LSPosed 勾选「系统界面」。"),
                param("matchMode", "匹配方式", "contains", ParamType.ENUM, options = listOf(
                    ParamOption("contains", "包含"), ParamOption("exact", "精确"),
                    ParamOption("regex", "正则表达式"))),
            ), permissions = listOf("a11y"),
            // Two independent implementations of the same trigger: accessibility click and the
            // read-only SystemUI hook. Declaring both keeps the catalog honest for hook-only setups.
            supports = listOf(
                LayerSupport(ExecutionLayer.NORMAL, listOf("a11y")),
                LayerSupport(ExecutionLayer.XPOSED),
            ),
            minTier = Tier.NORMAL,
            description = "点击系统 UI 快速设置磁贴时触发；可由无障碍点击或 SystemUI 只读钩子提供，两条来源按磁贴名称去重。包含 / 精确 / 正则三种匹配都只比较第一个逗号（半角或全角）之前的磁贴名称；逗号后的内容（无障碍来源追加的「已开启 / 已关闭」，或名称本身带的逗号）不参与匹配，因此无法按开关状态区分。「点击」不代表磁贴动作已经执行。",
            outputs = listOf(
                out("trigger.click.text", "磁贴文字", VariableType.TEXT, "磁贴文字", "点击控件的文字或内容描述"),
                out("trigger.click.viewId", "View ID", VariableType.TEXT, "ViewID", "点击控件的完整资源 ID"),
                out("trigger.click.class", "控件类型", VariableType.TEXT, "控件类型", "点击控件的类名"),
                out("trigger.click.package", "来源应用", VariableType.TEXT, "来源应用", "通常为 com.android.systemui"),
            ),
        ),
        ComponentMeta("trigger.menu_action", "点击界面元素", "系统", ComponentKind.TRIGGER,
            listOf(
                param("text", "文字", "", ParamType.TEXT, required = false,
                    hint = "匹配被点击控件的文字或内容描述；与 View ID 至少填写一项。"),
                param("viewId", "View ID", "", ParamType.TEXT, required = false,
                    hint = "例如 menu_settings；与文字至少填写一项。"),
                param("package", "应用", "", ParamType.APPLICATION, required = false,
                    hint = "留空匹配任意应用。",
                    applicationScope = ApplicationScope.ALL_PROFILES),
                param("matchMode", "匹配方式", "contains", ParamType.ENUM, options = listOf(
                    ParamOption("contains", "包含"), ParamOption("exact", "精确"),
                    ParamOption("regex", "正则表达式"))),
            ), permissions = listOf("a11y"), supports = normalSupport("a11y"),
            minTier = Tier.NORMAL,
            description = "点击任意应用界面元素时触发；可用于菜单项，但也会匹配其他可点击控件。",
            outputs = listOf(
                out("trigger.click.text", "控件文字", VariableType.TEXT, "控件文字", "点击控件的文字或内容描述"),
                out("trigger.click.viewId", "View ID", VariableType.TEXT, "ViewID", "点击控件的完整资源 ID"),
                out("trigger.click.class", "控件类型", VariableType.TEXT, "控件类型", "点击控件的类名"),
                out("trigger.click.package", "应用包名", VariableType.TEXT, "应用包名", "点击控件所属应用包名"),
            ),
        ),
        ComponentMeta("trigger.browser_url", "浏览器地址", "系统", ComponentKind.TRIGGER,
            listOf(
                param("package", "浏览器", "应用包名", ParamType.APPLICATION, required = true,
                    hint = "填写浏览器包名，例如 com.android.chrome；避免扫描其他应用。",
                    applicationScope = ApplicationScope.ALL_PROFILES),
                param("contains", "地址包含", "", ParamType.TEXT, required = false,
                    hint = "按地址文本包含匹配；留空不过滤。"),
                param("scheme", "协议", "any", ParamType.ENUM, options = listOf(
                    ParamOption("any", "任意"), ParamOption("http", "http"),
                    ParamOption("https", "https"))),
            ), permissions = listOf("a11y"), supports = normalSupport("a11y"),
            minTier = Tier.NORMAL,
            description = "浏览器地址栏出现 URL 时触发；基于无障碍节点文本，只读取可见地址栏。",
            outputs = listOf(
                out("trigger.url.url", "地址", VariableType.TEXT, "地址", "地址栏中的 URL 或域名"),
                out("trigger.url.package", "浏览器包名", VariableType.TEXT, "浏览器包名", "地址栏所属应用包名"),
                out("trigger.url.viewId", "View ID", VariableType.TEXT, "ViewID", "地址栏节点的资源 ID"),
            ),
        ),
        ComponentMeta("trigger.shortcut", "桌面快捷方式", "应用", ComponentKind.TRIGGER,
            listOf(
                param("label", "快捷方式文字", "", ParamType.TEXT, required = true,
                    hint = "按桌面图标的文字或内容描述匹配；无法区分动态快捷方式和普通应用图标。"),
                param("matchMode", "匹配方式", "contains", ParamType.ENUM, options = listOf(
                    ParamOption("contains", "包含"), ParamOption("exact", "精确"),
                    ParamOption("regex", "正则表达式"))),
            ), permissions = listOf("a11y"), supports = normalSupport("a11y"),
            minTier = Tier.NORMAL,
            description = "点击桌面图标或快捷方式时触发；基于无障碍点击事件，无法区分快捷方式类型。",
            outputs = listOf(
                out("trigger.click.text", "图标文字", VariableType.TEXT, "图标文字", "点击控件或图标标签"),
                out("trigger.click.class", "控件类型", VariableType.TEXT, "控件类型", "点击控件的类名"),
                out("trigger.click.package", "桌面包名", VariableType.TEXT, "桌面包名", "桌面应用包名"),
            ),
        ),
        ComponentMeta("trigger.back_nav_start", "返回导航开始", "手势", ComponentKind.TRIGGER,
            supports = listOf(LayerSupport(ExecutionLayer.XPOSED)),
            minTier = Tier.XPOSED,
            description = "系统开始一次返回导航时触发；需要 LSPosed 系统钩子。",
            outputs = listOf(
                out("trigger.back.state", "返回状态", VariableType.TEXT, "返回状态", "固定为 started"),
            ),
        ),
        ComponentMeta("trigger.back_nav_done", "返回导航完成", "手势", ComponentKind.TRIGGER,
            listOf(
                param("triggerBack", "是否触发返回", "any", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("any", "任意"), ParamOption("yes", "已触发返回"),
                    ParamOption("no", "未触发返回"))),
                param("backType", "返回类型", "", ParamType.TEXT, required = false,
                    hint = "按 ROM 上报的 backType 精确匹配；留空不过滤。AOSP 14 为 int。"),
            ), supports = listOf(LayerSupport(ExecutionLayer.XPOSED)),
            minTier = Tier.XPOSED,
            description = "系统完成一次返回导航时触发；可区分是否真的执行了返回，并读取 ROM 的 backType。",
            outputs = listOf(
                out("trigger.back.triggered", "是否返回", VariableType.BOOLEAN, "是否返回", "true 或 false"),
                out("trigger.back.type", "返回类型", VariableType.INT, "返回类型", "ROM 上报的 backType"),
            ),
        ),
        ComponentMeta("trigger.dynamic_shortcut", "动态快捷方式", "应用", ComponentKind.TRIGGER,
            listOf(
                param("package", "目标应用", "", ParamType.APPLICATION, required = false,
                    hint = "留空匹配任意应用。",
                    applicationScope = ApplicationScope.ALL_PROFILES),
                param("shortcutId", "快捷方式 ID 包含", "", ParamType.TEXT, required = false,
                    hint = "按 ShortcutService 上报的 shortcutId 做包含匹配；留空不过滤。"),
            ), supports = listOf(LayerSupport(ExecutionLayer.XPOSED)),
            minTier = Tier.XPOSED,
            description = "动态快捷方式启动时触发；需要 LSPosed 系统钩子，读取目标应用和 shortcutId。",
            outputs = listOf(
                out("trigger.app.package", "目标应用", VariableType.TEXT, "目标应用", "快捷方式所属应用包名"),
                out("trigger.shortcut.id", "快捷方式 ID", VariableType.TEXT, "快捷方式ID", "系统上报的 shortcutId"),
            ),
        ),
        ComponentMeta("trigger.browser_intercept", "浏览器拦截", "系统", ComponentKind.TRIGGER,
            listOf(
                param("contains", "地址包含", "", ParamType.TEXT, required = false,
                    hint = "匹配 URL 或 host；留空不过滤。"),
                param("scheme", "协议", "any", ParamType.ENUM, options = listOf(
                    ParamOption("any", "任意"), ParamOption("http", "http"),
                    ParamOption("https", "https"))),
            ), supports = normalLayer,
            minTier = Tier.NORMAL,
            description = "其他应用以 ACTION_VIEW 打开 http/https 链接时触发；会先拦截再转发给默认浏览器。",
            outputs = listOf(
                out("trigger.browser.url", "地址", VariableType.TEXT, "地址", "完整 URL"),
                out("trigger.browser.host", "Host", VariableType.TEXT, "Host", "URL host"),
                out("trigger.browser.scheme", "协议", VariableType.TEXT, "协议", "http 或 https"),
                out("trigger.browser.source", "来源", VariableType.TEXT, "来源", "调用方包名；可能为空"),
            ),
        ),
    )

    private fun intParam(
        key: String,
        label: String,
        default: Long,
        minValue: Long? = null,
        maxValue: Long? = null,
        suffix: String = "",
        hint: String = "",
        required: Boolean = true,
    ) = ParamSpec(
        key = key,
        label = label,
        type = ParamType.INTEGER,
        required = required,
        defaultValue = JsonPrimitive(default),
        minValue = minValue,
        maxValue = maxValue,
        suffix = suffix,
        hint = hint,
    )

    private val textMatchModeOptions = listOf(
        ParamOption("contains", "包含"),
        ParamOption("exact", "精确匹配"),
        ParamOption("regex", "正则表达式"),
    )

    private val compareOptions = listOf(
        ParamOption("ge", "大于等于"),
        ParamOption("gt", "大于"),
        ParamOption("le", "小于等于"),
        ParamOption("lt", "小于"),
        ParamOption("eq", "等于"),
    )

    val conditions = listOf(
        // --- 定时 ---
        ComponentMeta("condition.time_range", "时间段", "定时", ComponentKind.CONDITION,
            listOf(param("range", "时间范围", "08:00–22:00", ParamType.TIME_RANGE)), supports = normalLayer),
        ComponentMeta("condition.weekday", "星期", "定时", ComponentKind.CONDITION,
            listOf(param("days", "星期", "1,2,3,4,5", ParamType.WEEKDAYS, required = true,
                hint = "可选每天、工作日、周末，或自定义点选具体星期。")), supports = normalLayer),
        ComponentMeta("condition.calendar_day_type", "日期类型", "定时", ComponentKind.CONDITION,
            listOf(param("dayType", "日期类型", "workday", ParamType.ENUM, options = listOf(
                ParamOption("workday", "工作日"), ParamOption("weekend", "周末"),
                ParamOption("month_start", "每月首日"), ParamOption("month_end", "每月末日"),
                ParamOption("odd_day", "单号日"), ParamOption("even_day", "双号日")))),
            supports = normalLayer, description = "按本地日历判断今天是否属于指定日期类型。"),

        // --- 设备 ---
        ComponentMeta("condition.battery_range", "电量范围", "设备", ComponentKind.CONDITION,
            // A range keeps both numeric endpoints and uses the range text editor.
            listOf(param("range", "电量范围", "20%–80%", ParamType.INT_RANGE)), supports = normalLayer),
        ComponentMeta("condition.charging", "充电状态", "设备", ComponentKind.CONDITION,
            listOf(param("state", "状态", "charging", ParamType.ENUM, options = listOf(
                ParamOption("charging", "充电中"), ParamOption("not_charging", "未充电")))), supports = normalLayer),
        ComponentMeta("condition.charge_type", "充电方式", "设备", ComponentKind.CONDITION,
            listOf(param("plug", "方式", "ac", ParamType.ENUM, options = listOf(
                ParamOption("ac", "交流充电"), ParamOption("usb", "USB 充电"),
                ParamOption("wireless", "无线充电"), ParamOption("unplugged", "未插电")))),
            supports = normalLayer, description = "判断当前连接的充电电源类型。"),
        ComponentMeta("condition.screen_state", "屏幕状态", "设备", ComponentKind.CONDITION,
            listOf(param("state", "屏幕状态", "on", ParamType.ENUM, options = listOf(
                ParamOption("on", "已亮屏"), ParamOption("off", "已熄屏")))), supports = normalLayer),
        ComponentMeta("condition.keyguard_locked", "锁屏状态", "设备", ComponentKind.CONDITION,
            listOf(param("state", "状态", "locked", ParamType.ENUM, options = listOf(
                ParamOption("locked", "已锁屏"), ParamOption("unlocked", "已解锁")))),
            supports = normalLayer, description = "判断设备当前是否处于锁屏界面。"),
        ComponentMeta("condition.screen_orientation", "屏幕方向", "设备", ComponentKind.CONDITION,
            listOf(param("orientation", "方向", "portrait", ParamType.ENUM, options = listOf(
                ParamOption("portrait", "竖屏"), ParamOption("landscape", "横屏"),
                ParamOption("rot_zero", "0°（默认）"), ParamOption("rot_ninety", "90°"),
                ParamOption("rot_one_eighty", "180°"), ParamOption("rot_two_seventy", "270°")))),
            supports = normalLayer, description = "判断屏幕横竖屏或具体旋转角度。"),
        ComponentMeta("condition.ringer_mode", "铃音模式", "设备", ComponentKind.CONDITION,
            listOf(param("mode", "模式", "normal", ParamType.ENUM, options = listOf(
                ParamOption("normal", "响铃"), ParamOption("vibrate", "振动"),
                ParamOption("silent", "静音")))),
            supports = normalLayer, description = "判断系统当前铃音模式。"),
        ComponentMeta("condition.dnd_state", "勿扰状态", "设备", ComponentKind.CONDITION,
            listOf(param("state", "勿扰状态", "off", ParamType.ENUM, options = listOf(
                ParamOption("on", "已开启"), ParamOption("off", "已关闭")))),
            permissions = listOf("dnd"), supports = normalSupport("dnd")),
        ComponentMeta("condition.airplane_mode", "飞行模式", "设备", ComponentKind.CONDITION,
            listOf(param("state", "状态", "on", ParamType.ENUM, options = listOf(
                ParamOption("on", "已开启"), ParamOption("off", "已关闭")))),
            supports = normalLayer, description = "判断系统飞行模式开关状态。"),
        ComponentMeta("condition.call_state", "通话状态", "设备", ComponentKind.CONDITION,
            listOf(param("state", "状态", "in_call", ParamType.ENUM, options = listOf(
                ParamOption("in_call", "通话或响铃中"), ParamOption("ringing", "来电响铃中"),
                ParamOption("offhook", "已接通通话"), ParamOption("idle", "空闲")))),
            supports = normalLayer, description = "判断当前是否处于来电或通话状态。"),
        ComponentMeta("condition.headset_connected", "耳机连接", "设备", ComponentKind.CONDITION,
            listOf(
                param("kind", "类型", "any", ParamType.ENUM, options = listOf(
                    ParamOption("any", "任意耳机"), ParamOption("wired", "有线耳机"),
                    ParamOption("bluetooth", "蓝牙耳机"))),
                param("state", "状态", "connected", ParamType.ENUM, options = listOf(
                    ParamOption("connected", "已连接"), ParamOption("disconnected", "未连接"))),
            ), supports = normalLayer, description = "判断有线或蓝牙音频输出设备是否已连接。"),
        ComponentMeta("condition.available_memory", "可用内存", "设备", ComponentKind.CONDITION,
            listOf(
                param("op", "比较方式", "lt", ParamType.ENUM, options = compareOptions),
                intParam("thresholdMb", "阈值", 1024, minValue = 1, maxValue = 65536, suffix = "MB",
                    hint = "系统当前可用运行内存（MB）。"),
            ), supports = normalLayer, description = "判断设备当前可用 RAM 是否满足阈值。"),
        ComponentMeta("condition.flashlight_state", "手电筒状态", "设备", ComponentKind.CONDITION,
            listOf(param("state", "状态", "on", ParamType.ENUM, options = listOf(
                ParamOption("on", "已开启"), ParamOption("off", "已关闭")))),
            supports = normalLayer, description = "监听并读取相机闪光灯（手电筒）当前开关状态。"),
        ComponentMeta("condition.screen_stay_awake", "屏幕常亮状态", "设备", ComponentKind.CONDITION,
            listOf(param("state", "状态", "on", ParamType.ENUM, options = listOf(
                ParamOption("on", "已开启"), ParamOption("off", "未开启")))),
            supports = normalLayer, description = "判断系统充电保持屏幕常亮设置是否开启。"),
        ComponentMeta("condition.sensors_off", "传感器隐私开关", "设备", ComponentKind.CONDITION,
            listOf(param("state", "状态", "off", ParamType.ENUM, options = listOf(
                ParamOption("off", "传感器已禁用"), ParamOption("on", "传感器正常开启")))),
            supports = listOf(
                LayerSupport(ExecutionLayer.ROOT),
                LayerSupport(ExecutionLayer.NORMAL),
            ),
            description = "判断系统“停用传感器”隐私开关状态；部分系统需 Root 读取。"),
        ComponentMeta("condition.screen_on_duration", "亮屏时长", "设备", ComponentKind.CONDITION,
            listOf(
                param("op", "比较方式", "ge", ParamType.ENUM, options = compareOptions),
                intParam("minutes", "时长", 60, minValue = 0, maxValue = 1440, suffix = "分钟",
                    hint = "按所选统计口径比较亮屏分钟数。"),
                param("since", "统计口径", "today", ParamType.ENUM, required = false, options = listOf(
                    ParamOption("today", "今日累计"), ParamOption("session", "本次亮屏"))),
            ), supports = normalLayer, description = "判断今日累计或本次连续亮屏时长是否满足条件。"),

        // --- 网络 ---
        ComponentMeta("condition.network_type", "网络类型", "网络", ComponentKind.CONDITION,
            listOf(param("network", "网络类型", "wifi", ParamType.ENUM, options = listOf(
                ParamOption("wifi", "WiFi"), ParamOption("mobile", "移动网络"),
                ParamOption("none", "无网络")))), supports = normalLayer),
        ComponentMeta("condition.wifi_connected", "WiFi 连接", "网络", ComponentKind.CONDITION,
            listOf(
                param("state", "状态", "connected", ParamType.ENUM, options = listOf(
                    ParamOption("connected", "已连接"), ParamOption("disconnected", "未连接"))),
                param("ssid", "WiFi 名称", "", ParamType.TEXT, required = false,
                    hint = "留空则匹配任意 WiFi；按名称匹配需要定位权限。",
                    source = ParamSource.WIFI_NETWORKS),
                param("matchMode", "匹配方式", "exact", ParamType.ENUM, options = textMatchModeOptions),
            ), supports = normalLayer, description = "判断是否连接 WiFi，或是否连接到指定 SSID。"),
        ComponentMeta("condition.wifi_signal", "WiFi 信号等级", "网络", ComponentKind.CONDITION,
            listOf(
                param("op", "比较方式", "ge", ParamType.ENUM, options = compareOptions),
                intParam("level", "信号等级", 3, minValue = 0, maxValue = 4, suffix = "级",
                    hint = "范围 0–4 级，数值越大信号越强。"),
            ), supports = normalLayer, description = "判断当前已连接 WiFi 的信号强度等级（0–4）。"),
        ComponentMeta("condition.bluetooth_connected", "蓝牙连接", "网络", ComponentKind.CONDITION,
            listOf(
                param("state", "状态", "connected", ParamType.ENUM, options = listOf(
                    ParamOption("connected", "已连接"), ParamOption("disconnected", "未连接"))),
                param("device", "设备名称", "", ParamType.TEXT, required = false,
                    hint = "留空则判断是否有任意已连接蓝牙设备。",
                    source = ParamSource.PAIRED_BLUETOOTH),
                param("matchMode", "匹配方式", "contains", ParamType.ENUM, options = textMatchModeOptions),
            ), permissions = listOf("bluetooth_connect"), supports = normalSupport("bluetooth_connect"),
            description = "判断当前是否连接了蓝牙设备（或指定名称的设备）。"),
        ComponentMeta("condition.bluetooth_nearby", "附近存在蓝牙设备", "网络", ComponentKind.CONDITION,
            listOf(
                param("device", "设备名称", "", ParamType.TEXT, required = false,
                    hint = "与蓝牙 MAC 地址至少填一项，支持 {变量}。",
                    source = ParamSource.PAIRED_BLUETOOTH),
                param("address", "蓝牙 MAC 地址", "", ParamType.TEXT, required = false,
                    hint = "可选，例如 AA:BB:CC:DD:EE:FF。"),
                param("matchMode", "名称匹配", "contains", ParamType.ENUM, options = textMatchModeOptions),
                intParam("timeout", "扫描超时", 5, minValue = 2, maxValue = 15, suffix = "秒",
                    hint = "扫描会短暂等待，建议避免挂在高频触发器上。"),
            ), permissions = listOf("bluetooth_scan"), supports = normalSupport("bluetooth_scan"),
            description = "在指定时间内扫描附近低功耗蓝牙广播，判断目标设备是否在附近。"),
        ComponentMeta("condition.mobile_data", "移动数据开关", "网络", ComponentKind.CONDITION,
            listOf(
                param("state", "状态", "on", ParamType.ENUM, options = listOf(
                    ParamOption("on", "已开启"), ParamOption("off", "已关闭"))),
                param("slot", "SIM 卡槽", "default", ParamType.ENUM, required = false, options = listOf(
                    ParamOption("default", "默认"), ParamOption("sim_one", "SIM 卡 1"),
                    ParamOption("sim_two", "SIM 卡 2"))),
            ),
            supports = normalLayer, description = "判断系统移动数据总开关或指定 SIM 卡槽数据是否开启。"),
        ComponentMeta("condition.vpn_connected", "VPN 状态", "网络", ComponentKind.CONDITION,
            listOf(param("state", "状态", "connected", ParamType.ENUM, options = listOf(
                ParamOption("connected", "已连接"), ParamOption("disconnected", "未连接")))),
            supports = normalLayer, description = "判断当前活跃网络是否走 VPN 通道。"),

        // --- 应用 ---
        ComponentMeta("condition.foreground_app", "前台应用", "应用", ComponentKind.CONDITION,
            listOf(
                ParamSpec("package", "应用", ParamType.APPLICATION, defaultValue = JsonPrimitive("应用包名"),
                    hint = "优先读取 LSPosed 前台缓存，依次回退 Root 与无障碍/使用情况。",
                    applicationScope = ApplicationScope.ALL_PROFILES,
                    source = ParamSource.LAUNCHER_APPS),
                param("state", "状态", "in_foreground", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("in_foreground", "正在前台"), ParamOption("not_in_foreground", "不在前台"))),
            ),
            applicationCapability = ApplicationCapability.FOREGROUND_EVENTS,
            supports = listOf(
                LayerSupport(ExecutionLayer.XPOSED),
                LayerSupport(ExecutionLayer.ROOT),
                LayerSupport(ExecutionLayer.NORMAL),
            ),
            description = "判断指定应用当前是否位于前台。"),
        ComponentMeta("condition.current_activity", "当前页面（Activity）", "应用", ComponentKind.CONDITION,
            listOf(
                ParamSpec("package", "应用", ParamType.APPLICATION, required = false,
                    defaultValue = JsonPrimitive(""),
                    hint = "可选；留空则仅按页面类名匹配。",
                    source = ParamSource.LAUNCHER_APPS),
                param("activity", "页面名称", "", ParamType.TEXT, required = false,
                    hint = "完整类名或后缀，如 MainActivity。"),
                param("matchMode", "匹配方式", "contains", ParamType.ENUM, options = textMatchModeOptions),
            ),
            supports = listOf(
                LayerSupport(ExecutionLayer.XPOSED),
                LayerSupport(ExecutionLayer.ROOT),
                LayerSupport(ExecutionLayer.NORMAL),
            ),
            description = "判断当前顶层 Activity 是否匹配指定包名或类名。"),
        ComponentMeta("condition.app_process_state", "应用进程状态", "应用", ComponentKind.CONDITION,
            listOf(
                ParamSpec("package", "应用", ParamType.APPLICATION, defaultValue = JsonPrimitive("应用包名"),
                    hint = "需要 LSPosed 进程事件；数据过期时按不满足处理。",
                    applicationScope = ApplicationScope.ALL_PROFILES,
                    source = ParamSource.LAUNCHER_APPS),
                param("state", "状态", "running", ParamType.ENUM, required = true, options = listOf(
                    ParamOption("running", "运行中"), ParamOption("not_running", "未运行"))),
            ), supports = normalLayer,
            description = "读取最近一次 LSPosed 进程事件缓存；缓存过期返回不满足。",
        ),
        ComponentMeta("condition.service_running", "服务正在运行", "应用", ComponentKind.CONDITION,
            listOf(
                ParamSpec("package", "应用", ParamType.APPLICATION, defaultValue = JsonPrimitive("应用包名"),
                    hint = "支持多包名逗号分隔或 {变量}；查询其他应用需要 Root。",
                    source = ParamSource.LAUNCHER_APPS),
                param("service", "服务类名", "", ParamType.TEXT, required = false,
                    hint = "可选；留空检查该应用任意活跃服务，或填类名后缀。"),
                param("state", "状态", "running", ParamType.ENUM, options = listOf(
                    ParamOption("running", "正在运行"), ParamOption("not_running", "未运行"))),
            ),
            supports = listOf(
                LayerSupport(ExecutionLayer.ROOT),
                LayerSupport(ExecutionLayer.NORMAL),
            ),
            description = "检查指定应用的后台服务是否正在运行；优先 Root 查询。"),
        ComponentMeta("condition.app_has_task", "应用存在最近任务", "应用", ComponentKind.CONDITION,
            listOf(
                ParamSpec("package", "应用", ParamType.APPLICATION, defaultValue = JsonPrimitive("应用包名"),
                    hint = "支持分身 pkg@userId、多包名逗号分隔或 {变量}。",
                    applicationScope = ApplicationScope.ALL_PROFILES,
                    source = ParamSource.LAUNCHER_APPS),
                param("state", "状态", "present", ParamType.ENUM, options = listOf(
                    ParamOption("present", "存在于最近任务"), ParamOption("absent", "不在最近任务"))),
            ),
            minTier = Tier.ROOT,
            supports = listOf(LayerSupport(ExecutionLayer.ROOT)),
            description = "通过 Root 检查指定应用是否仍在系统最近任务列表中。"),
        ComponentMeta("condition.app_has_notification", "应用存在通知", "应用", ComponentKind.CONDITION,
            listOf(
                ParamSpec("package", "应用", ParamType.APPLICATION, required = false,
                    defaultValue = JsonPrimitive(""),
                    hint = "留空则检查状态栏中所有应用的通知。",
                    source = ParamSource.LAUNCHER_APPS),
                param("title", "标题包含", "", ParamType.TEXT, required = false, hint = "可选"),
                param("text", "正文包含", "", ParamType.TEXT, required = false, hint = "可选"),
                param("matchMode", "匹配方式", "contains", ParamType.ENUM, options = textMatchModeOptions),
            ), permissions = listOf("notification_listener"), supports = normalSupport("notification_listener"),
            description = "检查当前状态栏中是否存在匹配条件的活跃通知。"),
        ComponentMeta("condition.app_window_focus", "应用窗口焦点", "应用", ComponentKind.CONDITION,
            listOf(
                ParamSpec("package", "应用", ParamType.APPLICATION, defaultValue = JsonPrimitive("应用包名"),
                    hint = "需要开启无障碍服务以读取当前焦点窗口。",
                    source = ParamSource.LAUNCHER_APPS),
                param("title", "窗口标题包含", "", ParamType.TEXT, required = false, hint = "可选"),
            ), permissions = listOf("a11y"), supports = normalSupport("a11y"),
            description = "判断指定应用窗口当前是否拥有输入焦点。"),
        ComponentMeta("condition.app_audio_focus", "应用音频焦点", "应用", ComponentKind.CONDITION,
            listOf(
                ParamSpec("package", "应用", ParamType.APPLICATION, defaultValue = JsonPrimitive("应用包名"),
                    hint = "需要 LSPosed 音频焦点钩子。",
                    source = ParamSource.LAUNCHER_APPS),
                param("state", "状态", "playing", ParamType.ENUM, options = listOf(
                    ParamOption("playing", "持有音频焦点"), ParamOption("not_playing", "未持有焦点"))),
            ), minTier = Tier.XPOSED, supports = listOf(LayerSupport(ExecutionLayer.XPOSED)),
            description = "判断指定应用当前是否持有系统音频焦点。"),
        ComponentMeta("condition.ime_visible", "输入法可见", "应用", ComponentKind.CONDITION,
            listOf(param("state", "状态", "visible", ParamType.ENUM, options = listOf(
                ParamOption("visible", "已弹出"), ParamOption("hidden", "未弹出")))),
            supports = listOf(
                LayerSupport(ExecutionLayer.XPOSED),
                LayerSupport(ExecutionLayer.NORMAL, listOf("a11y")),
            ),
            description = "判断软键盘（输入法）当前是否显示在屏幕上。"),
        ComponentMeta("condition.notification_panel", "通知栏展开", "应用", ComponentKind.CONDITION,
            listOf(param("state", "状态", "expanded", ParamType.ENUM, options = listOf(
                ParamOption("expanded", "已展开"), ParamOption("collapsed", "已收起")))),
            minTier = Tier.XPOSED, supports = listOf(LayerSupport(ExecutionLayer.XPOSED)),
            description = "判断系统通知栏/控制中心当前是否展开（需要 SystemUI 钩子）。"),
        ComponentMeta("condition.qs_tile_state", "快捷磁贴状态", "应用", ComponentKind.CONDITION,
            listOf(
                param("tile", "磁贴标识", "", ParamType.TEXT, required = true,
                    hint = "磁贴 spec 或名称，如 wifi、bt、flashlight。"),
                param("state", "状态", "active", ParamType.ENUM, options = listOf(
                    ParamOption("active", "已开启"), ParamOption("inactive", "已关闭"),
                    ParamOption("unavailable", "不可用"))),
            ), minTier = Tier.XPOSED, supports = listOf(LayerSupport(ExecutionLayer.XPOSED)),
            description = "判断指定系统快捷磁贴的最新状态（需要 SystemUI 钩子）。"),

        // --- 屏幕 ---
        ComponentMeta("condition.screen_node_exists", "屏幕存在节点", "屏幕", ComponentKind.CONDITION,
            listOf(
                ParamSpec("package", "限定应用", ParamType.APPLICATION, required = false,
                    defaultValue = JsonPrimitive(""), hint = "可选，留空不限包名。",
                    source = ParamSource.LAUNCHER_APPS),
                param("text", "节点文本", "", ParamType.TEXT, required = false,
                    hint = "匹配文本或无障碍描述；与视图 ID 至少填一项。"),
                param("viewId", "视图 ID", "", ParamType.TEXT, required = false,
                    hint = "例如 com.example:id/btn_ok。"),
                param("matchMode", "匹配方式", "contains", ParamType.ENUM, options = textMatchModeOptions),
            ), permissions = listOf("a11y"), supports = normalSupport("a11y"),
            description = "通过无障碍检查当前活跃窗口中是否存在匹配的界面元素。"),
        ComponentMeta("condition.screen_node_text", "屏幕节点文本", "屏幕", ComponentKind.CONDITION,
            listOf(
                param("viewId", "视图 ID", "", ParamType.TEXT, required = true,
                    hint = "完整资源 ID，例如 com.example:id/title。"),
                param("op", "判断方式", "contains", ParamType.ENUM, options = listOf(
                    ParamOption("contains", "包含"), ParamOption("exact", "等于"),
                    ParamOption("regex", "正则匹配"), ParamOption("not_empty", "不为空"),
                    ParamOption("empty", "为空"))),
                param("value", "期望文本", "", ParamType.TEXT, required = false,
                    hint = "选择为空/不为空时可留空。"),
            ), permissions = listOf("a11y"), supports = normalSupport("a11y"),
            description = "按视图 ID 查找当前屏幕节点并判断其文本内容。"),
        ComponentMeta("condition.screen_color_match", "屏幕取色匹配", "屏幕", ComponentKind.CONDITION,
            listOf(
                param("points", "取色坐标与颜色", "", ParamType.MULTILINE_TEXT, required = true,
                    hint = "格式：x,y:#RRGGBB；多点用分号或换行分隔，最多 16 点。"),
                intParam("tolerance", "色差容差", 16, minValue = 0, maxValue = 255,
                    hint = "RGB 单通道允许的最大差值（0–255）。"),
                param("matchMode", "多点匹配", "all", ParamType.ENUM, options = listOf(
                    ParamOption("all", "全部点匹配"), ParamOption("any", "任一点匹配"))),
            ),
            supports = listOf(
                LayerSupport(ExecutionLayer.ROOT),
                LayerSupport(ExecutionLayer.NORMAL, listOf("a11y")),
            ),
            description = "截取当前屏幕并检查指定坐标的像素颜色是否匹配；优先 Root 截屏，其次 Android 11+ 无障碍截屏。"),
        ComponentMeta("condition.screen_image_exists", "屏幕存在图像", "屏幕", ComponentKind.CONDITION,
            listOf(
                param("templatePath", "模板图片路径", "", ParamType.TEXT, required = true,
                    hint = "本地 PNG/JPG 模板图绝对路径，支持 {变量}。"),
                intParam("threshold", "相似度阈值", 85, minValue = 30, maxValue = 100,
                    hint = "归一化互相关匹配阈值（30–100%），默认 85%。"),
                param("region", "查找区域", "", ParamType.TEXT, required = false,
                    hint = "可选 left,top,right,bottom 像素坐标，留空查找全屏。"),
            ),
            supports = listOf(
                LayerSupport(ExecutionLayer.ROOT),
                LayerSupport(ExecutionLayer.NORMAL, listOf("a11y")),
            ),
            description = "使用原生 C++ 模板匹配判断当前屏幕或区域是否存在指定图像。"),
        ComponentMeta("condition.screen_region_stable", "屏幕区域静止", "屏幕", ComponentKind.CONDITION,
            listOf(
                intParam("intervalMs", "采样间隔（毫秒）", 400, minValue = 100, maxValue = 5000,
                    hint = "两次截屏对比间隔（100–5000 毫秒），默认 400 毫秒。"),
                intParam("maxDiffPercent", "允许变化比例", 2, minValue = 0, maxValue = 100,
                    hint = "变化像素百分比不超过该阈值时判定为静止（0–100%），默认 2%。"),
                param("region", "监测区域", "", ParamType.TEXT, required = false,
                    hint = "可选 left,top,right,bottom 像素坐标，留空监测全屏。"),
            ),
            supports = listOf(
                LayerSupport(ExecutionLayer.ROOT),
                LayerSupport(ExecutionLayer.NORMAL, listOf("a11y")),
            ),
            description = "对比间隔前后两帧屏幕区域像素变化比例，判断画面是否已趋于静止。"),
        ComponentMeta("condition.screen_text_ocr", "屏幕存在文字(OCR)", "屏幕", ComponentKind.CONDITION,
            listOf(
                param("query", "目标文字", "", ParamType.TEXT, required = true,
                    hint = "屏幕中期望出现的文字，支持 {变量}。"),
                param("matchMode", "匹配方式", "contains", ParamType.ENUM, options = listOf(
                    ParamOption("contains", "包含"),
                    ParamOption("exact", "精确等于"),
                    ParamOption("regex", "正则匹配"),
                )),
                param("region", "识别区域", "", ParamType.TEXT, required = false,
                    hint = "可选 left,top,right,bottom 像素坐标，留空识别全屏。"),
            ),
            supports = listOf(
                LayerSupport(ExecutionLayer.ROOT),
                LayerSupport(ExecutionLayer.NORMAL, listOf("a11y")),
            ),
            description = "通过按需安装的离线 OCR 扩展包判断当前屏幕或指定区域是否存在目标文字。"),

        // --- 流程控制 ---
        ComponentMeta("condition.variable", "变量判断", "流程控制", ComponentKind.CONDITION,
            listOf(
                param("left", "变量", "", ParamType.TEXT,
                    hint = "从内置、局部或全局变量中选择，也可手动填写 {名字}；文件判断可直接填写路径。"),
                param("op", "判断方式", "eq", ParamType.ENUM, options = listOf(
                    ParamOption("gt", "大于"), ParamOption("ge", "大于等于"),
                    ParamOption("lt", "小于"), ParamOption("le", "小于等于"),
                    ParamOption("eq", "等于"), ParamOption("ne", "不等于"),
                    ParamOption("contains", "包含"), ParamOption("not_contains", "不包含"),
                    ParamOption("starts_with", "前缀为"), ParamOption("ends_with", "后缀为"),
                    ParamOption("regex", "正则匹配"), ParamOption("not_regex", "正则不匹配"),
                    ParamOption("unset", "未设置"), ParamOption("set", "已设置"),
                    ParamOption("empty", "为空"), ParamOption("not_empty", "不为空"),
                    ParamOption("file_exists", "文件存在"), ParamOption("file_not_exists", "文件不存在"),
                )),
                param("right", "比较值", "", ParamType.TEXT,
                    hint = "只有需要第二个值的判断才显示；文本不需要加引号。"),
            ),
            description = "按数值（含小数）、真假、文本、正则、状态或文件判断变量；文件判断优先使用 Root 执行层。",
            supports = listOf(
                LayerSupport(ExecutionLayer.ROOT),
                LayerSupport(ExecutionLayer.NORMAL),
            ),
        ),
        ComponentMeta("condition.rule_enabled", "指令开关状态", "流程控制", ComponentKind.CONDITION,
            listOf(
                param("rule", "目标指令", "", ParamType.TEXT, required = true,
                    editor = ParamEditor.RULE, source = ParamSource.RULES,
                    hint = "选择要检查开关状态的指令。"),
                param("state", "状态", "enabled", ParamType.ENUM, options = listOf(
                    ParamOption("enabled", "已启用"), ParamOption("disabled", "已关闭"))),
            ), supports = normalLayer, description = "判断另一条自动指令当前是否处于启用状态。"),
        ComponentMeta("condition.js_expression", "JavaScript 表达式", "流程控制", ComponentKind.CONDITION,
            listOf(
                ParamSpec("script", "表达式脚本", ParamType.TEXT, required = true,
                    defaultValue = JsonPrimitive("true"),
                    hint = "最后一条表达式的真假值将作为条件结果，支持直接访问变量；只读执行。",
                    expansion = ParamExpansion.SCRIPT, editor = ParamEditor.CODE),
                intParam("timeout", "超时", 3, minValue = 1, maxValue = 10, suffix = "秒",
                    hint = "单次条件求值超时上限（1–10 秒）。"),
            ), supports = normalLayer,
            description = "运行只读 JavaScript 表达式并按返回值真假判断条件；与脚本动作共享 Rhino 引擎。"),
        ComponentMeta("condition.trigger_count", "周期计数条件", "流程控制", ComponentKind.CONDITION,
            listOf(
                param("period", "统计周期", "day", ParamType.ENUM, options = listOf(
                    ParamOption("day", "今日"), ParamOption("week", "本周"),
                    ParamOption("month", "本月"), ParamOption("total", "累计"))),
                param("op", "比较方式", "le", ParamType.ENUM, options = listOf(
                    ParamOption("le", "不超过（≤）"), ParamOption("eq", "恰好第 N 次"),
                    ParamOption("ge", "不少于（≥）"), ParamOption("mod", "每 N 次满足一次"))),
                intParam("count", "次数 N", 1, minValue = 1, maxValue = 100000, suffix = "次",
                    hint = "条件集合整体通过后才递增 1，用于限频或第 N 次触发。"),
            ), supports = normalLayer,
            description = "按日/周/月/累计统计当前条件触发次数，用于每日限次或间隔执行。"),
        ComponentMeta("condition.always_true", "恒为真", "流程控制", ComponentKind.CONDITION,
            emptyList(), supports = normalLayer,
            description = "始终满足的条件占位项；开启“条件取反”后可表达恒不满足。"),
    )

    val all: List<ComponentMeta> = triggers + conditions + BuiltInActions.metadata + BuiltInBlocks.metadata

    fun registry(): ComponentRegistry = ComponentRegistry().also { registry ->
        all.forEach(registry::register)
    }
}
