# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile
# LSPosed module entry + status probe
-keep class com.flowglass.demo.xposed.** { *; }
-dontwarn de.robv.android.xposed.**
-dontwarn io.github.libxposed.**

# Modern API 102 entry is loaded by name from META-INF/xposed/java_init.list. Keep the class name
# in the list intact; Java resources under META-INF are not Android resources.
-keep,allowoptimization,allowobfuscation public class * extends io.github.libxposed.api.XposedModule { public <init>(); }
-adaptresourcefilecontents META-INF/xposed/java_init.list

# Rhino loads interpreter classes reflectively; keep the engine intact in release builds.
-keep class org.mozilla.javascript.** { *; }
-dontwarn org.mozilla.javascript.**

# QuickJS-NG JNI bindings and native runtime bridge.
-keep class com.dokar.quickjs.** { *; }
-keep class com.flowglass.demo.system.script.NativeRuntimeBridge { *; }
-keep class com.flowglass.demo.system.vision.NativeVision { *; }
-keep class com.flowglass.demo.system.vision.NativeBarcode { *; }
-keep class com.flowglass.demo.system.vision.NativeInputBridge { *; }

# Extension pack SPI interfaces implemented by dynamically loaded .fgpack dex classes.
-keep interface com.flowglass.demo.system.ext.OcrEngineProvider { *; }
-keep interface com.flowglass.demo.system.ext.SpeechEngineProvider { *; }
-keep class com.flowglass.demo.system.ext.OcrBlock { *; }

# BeanShell 反射加载解释器类；保留核心，并忽略 Android 上不存在的桌面端依赖。
-keep class bsh.** { *; }
-dontwarn bsh.**
-dontwarn javax.script.**
-dontwarn javax.servlet.**
-dontwarn java.awt.**
-dontwarn javax.swing.**

# Java Code scripts call these methods by name; BeanShell resolves them reflectively.
-keep class com.flowglass.demo.system.exec.JavaCodeHost { public *; }

# Privileged app_process daemon entry is launched by class name from base.apk.
-keep class com.flowglass.demo.system.privileged.PrivilegedDaemonMain {
    public static void main(java.lang.String[]);
}

# Shizuku provider + UserService entry (loaded reflectively by Shizuku server) and AIDL stubs.
-keep class rikka.shizuku.** { *; }
-keep class com.flowglass.demo.system.privileged.ShizukuPrivilegedUserService { *; }
-keep class com.flowglass.demo.system.privileged.IPrivilegedUserService { *; }
-keep class com.flowglass.demo.system.privileged.IPrivilegedUserService$Stub { *; }
-keep class com.flowglass.demo.system.privileged.IPrivilegedUserService$Stub$Proxy { *; }
-keep class com.flowglass.demo.system.privileged.ShizukuPrivilegedClient { *; }

# DexKit JNI bridge and FlatBuffers models (loaded strictly in main app process).
-keep class org.luckypray.dexkit.** { *; }
-dontwarn org.luckypray.dexkit.**

# Sora Editor + TextMate + pure-Java Joni Oniguruma (supplements AAR consumer-rules.pro)
-keep class org.eclipse.tm4e.core.internal.theme.** { *; }
-keep class org.eclipse.tm4e.core.internal.oniguruma.** { *; }
-keep class org.eclipse.tm4e.languageconfiguration.internal.model.** { *; }
-keep class io.github.rosemoe.sora.langs.textmate.registry.model.** { *; }
-keep class org.joni.** { *; }
-dontwarn io.github.rosemoe.oniguruma.**
-dontwarn org.eclipse.jdt.annotation.**
-dontwarn org.snakeyaml.**
