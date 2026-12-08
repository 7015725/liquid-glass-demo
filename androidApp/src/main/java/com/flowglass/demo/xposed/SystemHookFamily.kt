package com.flowglass.demo.xposed

/**
 * One independently subscribed family of read-only system observations. Most families come from
 * system_server; [QS_TILE] and [SHADE] come from the SystemUI process and negotiate separately.
 *
 * The bit values are part of the protected app <-> system-hook protocol; do not renumber an
 * existing family. New families must be appended so an older hook and a newer app can still
 * negotiate the subset they both understand.
 */
internal enum class SystemHookFamily(
    val mask: Int,
    val label: String,
    /** False for events produced by the SystemUI process instead of system_server. */
    val systemServer: Boolean = true,
) {
    FOREGROUND(1 shl 0, "前台应用"),
    PROCESS(1 shl 1, "应用进程"),
    CRASH(1 shl 2, "崩溃 / ANR"),
    KEYGUARD(1 shl 3, "锁屏 / 解锁"),
    MEDIA(1 shl 4, "媒体会话"),
    FOREGROUND_SERVICE(1 shl 5, "前台服务"),
    CLIPBOARD(1 shl 6, "剪贴板"),
    KEYS(1 shl 7, "按键"),
    ACTIVITY(1 shl 8, "Activity 生命周期"),
    TASK(1 shl 9, "任务移除"),
    AUDIO(1 shl 10, "音频焦点"),
    IME(1 shl 11, "输入法显隐"),
    BACK_NAV(1 shl 12, "返回导航"),
    SHORTCUT(1 shl 13, "动态快捷方式"),
    GESTURE(1 shl 14, "手势拦截"),
    QS_TILE(1 shl 15, "QS 磁贴", systemServer = false),
    SHADE(1 shl 16, "状态栏展开", systemServer = false),
    ;

    companion object {
        val defaultMask: Int = FOREGROUND.mask

        /** Families installed by the system_server hook; SystemUI families negotiate separately. */
        val systemServerMask: Int = entries
            .filter { it.systemServer }
            .fold(0) { result, family -> result or family.mask }

        val systemUiMask: Int = entries
            .filterNot { it.systemServer }
            .fold(0) { result, family -> result or family.mask }

        fun fromMask(mask: Int): Set<SystemHookFamily> =
            entries.filter { mask and it.mask != 0 }.toSet()

        fun maskOf(families: Iterable<SystemHookFamily>): Int =
            families.fold(0) { result, family -> result or family.mask }
    }
}
