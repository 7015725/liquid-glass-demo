package com.flowglass.demo.xposed.systemui;

/**
 * One signed SystemUI packet. The app validates the calling UID/package and the HMAC over the
 * exact body before anything is parsed or dispatched. No other method is exported.
 */
interface ISystemUiEvent {
    boolean send(String packet);
}
