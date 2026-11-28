package com.flowglass.demo.system

import android.view.KeyEvent

/** Chinese labels for the keys a rule can realistically bind; unknown codes fall back to AOSP. */
object KeyCodeNames {
    private val labels = mapOf(
        KeyEvent.KEYCODE_VOLUME_UP to "音量上",
        KeyEvent.KEYCODE_VOLUME_DOWN to "音量下",
        KeyEvent.KEYCODE_POWER to "电源",
        KeyEvent.KEYCODE_CAMERA to "相机",
        KeyEvent.KEYCODE_HEADSETHOOK to "耳机键",
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE to "播放/暂停",
        KeyEvent.KEYCODE_MEDIA_NEXT to "下一首",
        KeyEvent.KEYCODE_MEDIA_PREVIOUS to "上一首",
        KeyEvent.KEYCODE_MEDIA_STOP to "停止",
        KeyEvent.KEYCODE_BACK to "返回",
        KeyEvent.KEYCODE_HOME to "主页",
        KeyEvent.KEYCODE_MENU to "菜单",
        KeyEvent.KEYCODE_APP_SWITCH to "最近任务",
        KeyEvent.KEYCODE_MUTE to "静音",
        KeyEvent.KEYCODE_SLEEP to "休眠",
        KeyEvent.KEYCODE_WAKEUP to "唤醒",
        KeyEvent.KEYCODE_SYSRQ to "截屏",
        KeyEvent.KEYCODE_FOCUS to "对焦",
        KeyEvent.KEYCODE_ASSIST to "助理",
        KeyEvent.KEYCODE_VOICE_ASSIST to "语音助手",
    )

    fun label(code: Int): String = labels[code] ?: runCatching {
        KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")
    }.getOrDefault("").ifBlank { "键码 $code" }

    /** Ordered picker entries shown by the editor. */
    val picker: List<Pair<Int, String>>
        get() = labels.entries.sortedBy { it.key }.map { it.key to it.value }
}
