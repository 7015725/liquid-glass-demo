package com.flowglass.demo.system.script

/**
 * JNI bridge to `libflowglass_native.so` (16 KB ELF page-aligned arm64-v8a core).
 *
 * Host JVM / Robolectric runs do not load the Android arm64 shared library; callers check
 * [isLoaded] before invoking native functions.
 */
internal object NativeRuntimeBridge {
    val isLoaded: Boolean = runCatching {
        System.loadLibrary("flowglass_native")
        true
    }.getOrDefault(false)

    fun pageSizeOrDefault(): Int = if (isLoaded) runCatching { nativePageSize() }.getOrDefault(4096) else 4096

    fun abiOrUnknown(): String = if (isLoaded) runCatching { nativeAbi() }.getOrDefault("unknown") else "jvm-host"

    @JvmStatic
    private external fun nativePageSize(): Int

    @JvmStatic
    private external fun nativeAbi(): String
}
