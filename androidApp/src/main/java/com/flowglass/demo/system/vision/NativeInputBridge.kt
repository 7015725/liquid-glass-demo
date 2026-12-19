package com.flowglass.demo.system.vision

import com.flowglass.demo.system.trigger.InputRange

/**
 * JNI bridge to `libflowglass_input.so` for Linux `evdev` touch device probing and `/dev/uinput`
 * virtual touchscreen gesture injection (when running in a privileged context).
 */
internal object NativeInputBridge {
    val isNativeLoaded: Boolean = runCatching {
        System.loadLibrary("flowglass_input")
        true
    }.getOrDefault(false)

    fun probeTouchDevices(): Map<String, InputRange> {
        if (!isNativeLoaded) return emptyMap()
        val raw = runCatching { nativeProbeTouchDevices() }.getOrDefault("")
        return parseTouchProbeLines(raw)
    }

    internal fun parseTouchProbeLines(raw: String): Map<String, InputRange> {
        if (raw.isBlank()) return emptyMap()
        val result = linkedMapOf<String, InputRange>()
        for (line in raw.lineSequence()) {
            val parts = line.trim().split('|')
            if (parts.size != 5) continue
            val path = parts[0]
            val minX = parts[1].toFloatOrNull() ?: continue
            val maxX = parts[2].toFloatOrNull() ?: continue
            val minY = parts[3].toFloatOrNull() ?: continue
            val maxY = parts[4].toFloatOrNull() ?: continue
            if (maxX > minX && maxY > minY) {
                result[path] = InputRange(maxX = maxX, maxY = maxY, minX = minX, minY = minY)
            }
        }
        return result
    }

    fun canOpenUinput(): Boolean =
        isNativeLoaded && runCatching { nativeCanOpenUinput() }.getOrDefault(false)

    fun uinputSwipe(
        screenWidth: Int,
        screenHeight: Int,
        startX: Int,
        startY: Int,
        endX: Int,
        endY: Int,
        durationMs: Int,
    ): Boolean {
        if (!isNativeLoaded) return false
        return runCatching {
            nativeUinputSwipe(screenWidth, screenHeight, startX, startY, endX, endY, durationMs)
        }.getOrDefault(false)
    }

    @JvmStatic
    private external fun nativeProbeTouchDevices(): String

    @JvmStatic
    private external fun nativeCanOpenUinput(): Boolean

    @JvmStatic
    private external fun nativeUinputSwipe(
        screenW: Int,
        screenH: Int,
        sx: Int,
        sy: Int,
        ex: Int,
        ey: Int,
        durationMs: Int,
    ): Boolean
}
