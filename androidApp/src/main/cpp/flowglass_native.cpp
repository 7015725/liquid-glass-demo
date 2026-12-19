#include <jni.h>
#include <unistd.h>
#include <cstdint>

extern "C" {

JNIEXPORT jint JNICALL
Java_com_flowglass_demo_system_script_NativeRuntimeBridge_nativePageSize(JNIEnv*, jclass) {
    long pageSize = sysconf(_SC_PAGESIZE);
    return static_cast<jint>(pageSize > 0 ? pageSize : 4096);
}

JNIEXPORT jstring JNICALL
Java_com_flowglass_demo_system_script_NativeRuntimeBridge_nativeAbi(JNIEnv* env, jclass) {
#if defined(__aarch64__)
    return env->NewStringUTF("arm64-v8a");
#elif defined(__arm__)
    return env->NewStringUTF("armeabi-v7a");
#elif defined(__x86_64__)
    return env->NewStringUTF("x86_64");
#else
    return env->NewStringUTF("unknown");
#endif
}

} // extern "C"
