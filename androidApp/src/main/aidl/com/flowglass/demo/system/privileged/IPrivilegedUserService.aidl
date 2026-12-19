package com.flowglass.demo.system.privileged;

import android.os.ParcelFileDescriptor;

/**
 * AIDL contract executed inside the Shizuku UserService process (shell UID 2000 unless Shizuku runs
 * as root). Pixel payloads are returned through a pipe [ParcelFileDescriptor] to avoid the 1 MB
 * Binder transaction limit.
 */
interface IPrivilegedUserService {
    /** Reserved Shizuku destroy transaction id: called on version change / explicit teardown. */
    void destroy() = 16777114;

    /** Encoded DaemonInfo: pid|uid|sdkInt|protocolVersion|capabilities. */
    String ping() = 1;

    ParcelFileDescriptor captureScreen(
        int formatWire,
        int hasRegion,
        int left,
        int top,
        int right,
        int bottom,
        int scaleDiv,
        int maxAgeMs
    ) = 2;

    void tap(float x, float y, long durationMs) = 3;
    void swipe(float startX, float startY, float endX, float endY, long durationMs) = 4;
    void injectKey(int modeWire, int keyCode, int secondKeyCode) = 5;
    String getClipboard() = 6;
    void setClipboard(String text) = 7;
    String getTopActivity() = 8;
    boolean forceStopPackage(String packageName, int userId) = 9;
}
