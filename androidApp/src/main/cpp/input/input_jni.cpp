#include <jni.h>
#include <dirent.h>
#include <fcntl.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <sys/ioctl.h>
#include <unistd.h>
#include <cstring>
#include <string>

namespace {

void emitEvent(int fd, uint16_t type, uint16_t code, int32_t value) {
    struct input_event ev {};
    ev.type = type;
    ev.code = code;
    ev.value = value;
    (void)write(fd, &ev, sizeof(ev));
}

} // namespace

extern "C" {

/**
 * Probes readable Linux evdev touchscreen nodes under `/dev/input/event*` via EVIOCGABS.
 * Returns lines `"path|minX|maxX|minY|maxY"` separated by `\n` (empty when unprivileged).
 */
JNIEXPORT jstring JNICALL
Java_com_flowglass_demo_system_vision_NativeInputBridge_nativeProbeTouchDevices(JNIEnv* env, jclass) {
    DIR* dir = opendir("/dev/input");
    if (!dir) return env->NewStringUTF("");

    std::string out;
    struct dirent* ent = nullptr;
    while ((ent = readdir(dir)) != nullptr) {
        if (std::strncmp(ent->d_name, "event", 5) != 0) continue;
        std::string path = std::string("/dev/input/") + ent->d_name;
        int fd = open(path.c_str(), O_RDONLY | O_NONBLOCK);
        if (fd < 0) continue;

        struct input_absinfo absX {};
        struct input_absinfo absY {};
        bool ok = (ioctl(fd, EVIOCGABS(ABS_MT_POSITION_X), &absX) == 0 &&
                   ioctl(fd, EVIOCGABS(ABS_MT_POSITION_Y), &absY) == 0 &&
                   absX.maximum > absX.minimum && absY.maximum > absY.minimum);
        if (!ok) {
            ok = (ioctl(fd, EVIOCGABS(ABS_X), &absX) == 0 &&
                  ioctl(fd, EVIOCGABS(ABS_Y), &absY) == 0 &&
                  absX.maximum > absX.minimum && absY.maximum > absY.minimum);
        }
        close(fd);
        if (ok) {
            if (!out.empty()) out.push_back('\n');
            out += path + "|" + std::to_string(absX.minimum) + "|" + std::to_string(absX.maximum) +
                   "|" + std::to_string(absY.minimum) + "|" + std::to_string(absY.maximum);
        }
    }
    closedir(dir);
    return env->NewStringUTF(out.c_str());
}

/**
 * Checks whether `/dev/uinput` can be opened for writing in the current process context.
 */
JNIEXPORT jboolean JNICALL
Java_com_flowglass_demo_system_vision_NativeInputBridge_nativeCanOpenUinput(JNIEnv*, jclass) {
    int fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (fd < 0) return JNI_FALSE;
    close(fd);
    return JNI_TRUE;
}

/**
 * Injects a smooth single-finger swipe via Linux `/dev/uinput` MT Protocol B.
 * Requires root/privileged access to `/dev/uinput`; returns JNI_FALSE when unavailable.
 */
JNIEXPORT jboolean JNICALL
Java_com_flowglass_demo_system_vision_NativeInputBridge_nativeUinputSwipe(
    JNIEnv*,
    jclass,
    jint screenW,
    jint screenH,
    jint sx,
    jint sy,
    jint ex,
    jint ey,
    jint durationMs
) {
    if (screenW <= 0 || screenH <= 0) return JNI_FALSE;
    int fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (fd < 0) return JNI_FALSE;

    bool setupOk =
        ioctl(fd, UI_SET_EVBIT, EV_KEY) == 0 &&
        ioctl(fd, UI_SET_KEYBIT, BTN_TOUCH) == 0 &&
        ioctl(fd, UI_SET_EVBIT, EV_ABS) == 0 &&
        ioctl(fd, UI_SET_ABSBIT, ABS_MT_SLOT) == 0 &&
        ioctl(fd, UI_SET_ABSBIT, ABS_MT_TRACKING_ID) == 0 &&
        ioctl(fd, UI_SET_ABSBIT, ABS_MT_POSITION_X) == 0 &&
        ioctl(fd, UI_SET_ABSBIT, ABS_MT_POSITION_Y) == 0;

    if (!setupOk) {
        close(fd);
        return JNI_FALSE;
    }

    struct uinput_user_dev uidev {};
    std::snprintf(uidev.name, UINPUT_MAX_NAME_SIZE, "flowglass_virtual_touch");
    uidev.id.bustype = BUS_VIRTUAL;
    uidev.id.vendor = 0x18D1;
    uidev.id.product = 0x4E42;
    uidev.id.version = 1;
    uidev.absmin[ABS_MT_SLOT] = 0;
    uidev.absmax[ABS_MT_SLOT] = 9;
    uidev.absmin[ABS_MT_TRACKING_ID] = 0;
    uidev.absmax[ABS_MT_TRACKING_ID] = 65535;
    uidev.absmin[ABS_MT_POSITION_X] = 0;
    uidev.absmax[ABS_MT_POSITION_X] = screenW - 1;
    uidev.absmin[ABS_MT_POSITION_Y] = 0;
    uidev.absmax[ABS_MT_POSITION_Y] = screenH - 1;

    if (write(fd, &uidev, sizeof(uidev)) != static_cast<ssize_t>(sizeof(uidev)) ||
        ioctl(fd, UI_DEV_CREATE) != 0) {
        close(fd);
        return JNI_FALSE;
    }

    // Give InputFlinger a brief window to register the new virtual touch device.
    usleep(30000);

    int dur = durationMs < 20 ? 20 : (durationMs > 10000 ? 10000 : durationMs);
    int steps = dur / 8;
    if (steps < 4) steps = 4;
    if (steps > 160) steps = 160;
    useconds_t stepUs = static_cast<useconds_t>((dur * 1000) / steps);

    emitEvent(fd, EV_ABS, ABS_MT_SLOT, 0);
    emitEvent(fd, EV_ABS, ABS_MT_TRACKING_ID, 1);
    emitEvent(fd, EV_ABS, ABS_MT_POSITION_X, sx);
    emitEvent(fd, EV_ABS, ABS_MT_POSITION_Y, sy);
    emitEvent(fd, EV_KEY, BTN_TOUCH, 1);
    emitEvent(fd, EV_SYN, SYN_REPORT, 0);

    for (int i = 1; i <= steps; ++i) {
        usleep(stepUs);
        int cx = sx + ((ex - sx) * i) / steps;
        int cy = sy + ((ey - sy) * i) / steps;
        emitEvent(fd, EV_ABS, ABS_MT_POSITION_X, cx);
        emitEvent(fd, EV_ABS, ABS_MT_POSITION_Y, cy);
        emitEvent(fd, EV_SYN, SYN_REPORT, 0);
    }

    emitEvent(fd, EV_ABS, ABS_MT_TRACKING_ID, -1);
    emitEvent(fd, EV_KEY, BTN_TOUCH, 0);
    emitEvent(fd, EV_SYN, SYN_REPORT, 0);

    ioctl(fd, UI_DEV_DESTROY);
    close(fd);
    return JNI_TRUE;
}

} // extern "C"
