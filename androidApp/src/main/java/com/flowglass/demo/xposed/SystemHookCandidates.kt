package com.flowglass.demo.xposed

/** Where the event object is carried by a candidate method. */
internal enum class HookEventSource {
    /** The first argument is an ActivityRecord (ActivityTaskManagerService/Task/TaskFragment). */
    FIRST_ARGUMENT_ACTIVITY,

    /** The first argument is a Task whose removal from recents is being cleaned up. */
    FIRST_ARGUMENT_TASK,

    /** Called on the ActivityRecord itself; the first argument is the target state. */
    THIS_ACTIVITY_STATE,

    /** The second argument is an ApplicationInfo (ActivityManagerService#startProcessLocked). */
    SECOND_ARGUMENT_APPLICATION,

    /** The first argument is a boolean (KeyguardController#setKeyguardShown). */
    FIRST_ARGUMENT_BOOLEAN,

    /** The first argument is a MediaSessionRecordImpl, and the third is a PlaybackState. */
    FIRST_ARGUMENT_MEDIA_SESSION_WITH_PLAYBACK_STATE,

    /** The first argument is a MediaSessionRecordImpl (onSessionDied). */
    FIRST_ARGUMENT_MEDIA_SESSION,

    /** The first argument is a ServiceRecord (ActiveServices#setServiceForegroundInnerLocked). */
    FIRST_ARGUMENT_SERVICE_RECORD,

    /** The first argument is a ProcessRecord (AnrHelper#appNotResponding). */
    FIRST_ARGUMENT_PROCESS,

    /** The second argument is a ProcessRecord (ActivityManagerService#handleApplicationCrashInner). */
    SECOND_ARGUMENT_PROCESS,

    /**
     * A process-start method whose identity can be read from an ApplicationInfo or a
     * ProcessRecord depending on the overload. Android 10 moved the real startup into
     * ProcessList#startProcessLocked, which has both String+ApplicationInfo and
     * ProcessRecord/HostingRecord overloads.
     */
    PROCESS_START_ARGUMENTS,

    /** Audio-focus request; the calling package is the last package-shaped String argument. */
    AUDIO_FOCUS_REQUEST,

    /** Audio-focus abandon; the calling package is the last package-shaped String argument. */
    AUDIO_FOCUS_ABANDON,

    /** Input method shown; the service instance carries the current input method id. */
    IME_SHOW,

    /** Input method hidden; the service instance carries the current input method id. */
    IME_HIDE,

    /** InputMethodManagerService#setInputShown(boolean); the boolean argument is the visibility. */
    IME_STATE,

    /** InputMethodManagerService#updateSystemUiLocked(int vis, ...); bit 0x2 is IME_VISIBLE. */
    IME_VISIBILITY_BITS,

    /** Back navigation starts; no stable identity is carried. */
    BACK_NAV_START,

    /** Back navigation finishes; boolean arguments describe whether back actually ran. */
    BACK_NAV_DONE,

    /** ShortcutService#startShortcut; string arguments carry package and shortcut id. */
    SHORTCUT_START,

    /** InputManagerService.start; captures the service instance for the input filter. */
    INPUT_SERVICE_START,

    /** The first argument is a ProcessRecord (ActivityManagerService#cleanUpApplicationRecordLocked). */
    CLEANUP_PROCESS_RECORD,

    /**
     * The first argument is a ProcessRecord and the second is the `restarting` flag
     * (ActivityManagerService#handleAppDiedLocked).
     */
    PROCESS_DIED_RECORD,

    /** The first argument is a ClipData (ClipboardService#setPrimaryClip). */
    FIRST_ARGUMENT_CLIP,

    /** The first argument is a KeyEvent (PhoneWindowManager#interceptKeyBeforeQueueing). */
    FIRST_ARGUMENT_KEY_EVENT,

    /** The second argument is a KeyEvent (InputManagerService#interceptKeyBeforeDispatching). */
    SECOND_ARGUMENT_KEY_EVENT,

    /**
     * 该方法不携带事件对象。注册表之外的只读钩子（系统上下文 bootstrap、无障碍保活、用户方法
     * Hook）用它声明；它们不参与事件提取。
     */
    NONE,
}

/**
 * AOSP methods that are called when the top resumed activity changes. The set is intentionally
 * version-aware; methods that do not exist on a ROM are reported as "hooks=0" instead of being
 * assumed to work.
 *
 * Sources checked (AOSP tags android-12.0.0_r1, android-13.0.0_r1, android-14.0.0_r1,
 * android-15.0.0_r1):
 *  - 12: ActivityTaskManagerService#setResumedActivityUncheckLocked, Task#setResumedActivity
 *  - 13: ActivityTaskManagerService#setResumedActivityUncheckLocked, TaskFragment#setResumedActivity
 *  - 14/15: ActivityTaskManagerService#setLastResumedActivityUncheckLocked,
 *    TaskFragment#setResumedActivity (Task extends TaskFragment since 13)
 *  - 12-15: ActivityRecord#setState(ActivityState/State, String), filtered to RESUMED
 *
 * realStartActivityLocked and onActivityAdded are deliberately absent: background starts also
 * hit them, so they are not proof that the activity is the top resumed one.
 */
internal object SystemHookCandidates {
    val resumed = listOf(
        HookSpec(
            label = "atms.setResumedActivityUncheckLocked",
            className = "com.android.server.wm.ActivityTaskManagerService",
            methodName = "setResumedActivityUncheckLocked",
            source = HookEventSource.FIRST_ARGUMENT_ACTIVITY,
            family = SystemHookFamily.FOREGROUND,
            kind = SystemHookProtocol.EVENT_FOREGROUND,
        ),
        HookSpec(
            label = "atms.setLastResumedActivityUncheckLocked",
            className = "com.android.server.wm.ActivityTaskManagerService",
            methodName = "setLastResumedActivityUncheckLocked",
            source = HookEventSource.FIRST_ARGUMENT_ACTIVITY,
            family = SystemHookFamily.FOREGROUND,
            kind = SystemHookProtocol.EVENT_FOREGROUND,
        ),
        HookSpec(
            label = "task.setResumedActivity",
            className = "com.android.server.wm.Task",
            methodName = "setResumedActivity",
            source = HookEventSource.FIRST_ARGUMENT_ACTIVITY,
            family = SystemHookFamily.FOREGROUND,
            kind = SystemHookProtocol.EVENT_FOREGROUND,
        ),
        HookSpec(
            label = "taskFragment.setResumedActivity",
            className = "com.android.server.wm.TaskFragment",
            methodName = "setResumedActivity",
            source = HookEventSource.FIRST_ARGUMENT_ACTIVITY,
            family = SystemHookFamily.FOREGROUND,
            kind = SystemHookProtocol.EVENT_FOREGROUND,
        ),
        // setState 的重载数随版本变化；expectedHooks 只用于日志，安装数由安装日志复核。
        HookSpec(
            label = "activityRecord.setState",
            className = "com.android.server.wm.ActivityRecord",
            methodName = "setState",
            source = HookEventSource.THIS_ACTIVITY_STATE,
            family = SystemHookFamily.FOREGROUND,
            kind = SystemHookProtocol.EVENT_FOREGROUND,
            // 同一个回调既提供“前台应用”，也提供 Activity 生命周期。
            alsoFamily = SystemHookFamily.ACTIVITY,
        ),
    )

    /**
     * Recent-task removal. `RecentTasks` publishes each removal through its
     * `Callbacks.onRecentTaskRemoved(Task, boolean, boolean)` callback, implemented by
     * `ActivityTaskSupervisor`; this covers swipe, clear-all and system cleanup. The Task carries
     * realActivity (ComponentName) and mUserId, so no Intent or user state has to be reconstructed.
     * (The earlier `ActivityTaskManagerService.cleanUpRemovedTaskLocked` assumption does not exist
     * on current AOSP/ROM builds, which left the task family at hooks=0.)
     */
    val tasks = listOf(
        HookSpec(
            label = "ats.onRecentTaskRemoved",
            className = "com.android.server.wm.ActivityTaskSupervisor",
            methodName = "onRecentTaskRemoved",
            source = HookEventSource.FIRST_ARGUMENT_TASK,
            family = SystemHookFamily.TASK,
            kind = SystemHookProtocol.EVENT_TASK_REMOVED,
        ),
    )

    /**
     * Audio focus requests and abandons. MediaFocusControl is the AOSP owner of the focus stack on
     * Android 10–15; the callback only reads string arguments and the integer result.
     */
    val audioFocus = listOf(
        HookSpec(
            label = "mediaFocusControl.requestAudioFocus",
            className = "com.android.server.audio.MediaFocusControl",
            methodName = "requestAudioFocus",
            source = HookEventSource.AUDIO_FOCUS_REQUEST,
            family = SystemHookFamily.AUDIO,
            kind = SystemHookProtocol.EVENT_AUDIO_FOCUS_GAINED,
            expectedHooks = 2,
        ),
        HookSpec(
            label = "mediaFocusControl.abandonAudioFocus",
            className = "com.android.server.audio.MediaFocusControl",
            methodName = "abandonAudioFocus",
            source = HookEventSource.AUDIO_FOCUS_ABANDON,
            family = SystemHookFamily.AUDIO,
            kind = SystemHookProtocol.EVENT_AUDIO_FOCUS_LOST,
            expectedHooks = 2,
        ),
    )

    /**
     * IME show/hide. Android 10 uses com.android.server.InputMethodManagerService; Android 11+
     * moved it under com.android.server.inputmethod. Both are declared; a missing class is logged
     * and skipped by the installer.
     */
    val ime = listOf(
        HookSpec(
            label = "imms.showSoftInput",
            className = "com.android.server.inputmethod.InputMethodManagerService",
            methodName = "showSoftInput",
            source = HookEventSource.IME_SHOW,
            family = SystemHookFamily.IME,
            kind = SystemHookProtocol.EVENT_IME_SHOWN,
        ),
        HookSpec(
            label = "imms.hideSoftInput",
            className = "com.android.server.inputmethod.InputMethodManagerService",
            methodName = "hideSoftInput",
            source = HookEventSource.IME_HIDE,
            family = SystemHookFamily.IME,
            kind = SystemHookProtocol.EVENT_IME_HIDDEN,
        ),
        HookSpec(
            label = "imms.showCurrentInputLocked",
            className = "com.android.server.inputmethod.InputMethodManagerService",
            methodName = "showCurrentInputLocked",
            source = HookEventSource.IME_SHOW,
            family = SystemHookFamily.IME,
            kind = SystemHookProtocol.EVENT_IME_SHOWN,
        ),
        HookSpec(
            label = "imms.hideCurrentInputLocked",
            className = "com.android.server.inputmethod.InputMethodManagerService",
            methodName = "hideCurrentInputLocked",
            source = HookEventSource.IME_HIDE,
            family = SystemHookFamily.IME,
            kind = SystemHookProtocol.EVENT_IME_HIDDEN,
        ),
        HookSpec(
            label = "imms.setInputShown",
            className = "com.android.server.inputmethod.InputMethodManagerService",
            methodName = "setInputShown",
            source = HookEventSource.IME_STATE,
            family = SystemHookFamily.IME,
            kind = SystemHookProtocol.EVENT_IME_SHOWN,
        ),
        HookSpec(
            label = "imms.updateSystemUiLocked",
            className = "com.android.server.inputmethod.InputMethodManagerService",
            methodName = "updateSystemUiLocked",
            source = HookEventSource.IME_VISIBILITY_BITS,
            family = SystemHookFamily.IME,
            kind = SystemHookProtocol.EVENT_IME_SHOWN,
        ),
        HookSpec(
            label = "legacyImms.showSoftInput",
            className = "com.android.server.InputMethodManagerService",
            methodName = "showSoftInput",
            source = HookEventSource.IME_SHOW,
            family = SystemHookFamily.IME,
            kind = SystemHookProtocol.EVENT_IME_SHOWN,
        ),
        HookSpec(
            label = "legacyImms.hideSoftInput",
            className = "com.android.server.InputMethodManagerService",
            methodName = "hideSoftInput",
            source = HookEventSource.IME_HIDE,
            family = SystemHookFamily.IME,
            kind = SystemHookProtocol.EVENT_IME_HIDDEN,
        ),
    )

    /**
     * Predictive-back lifecycle. AOSP 13–15 keeps this in BackNavigationController; the start
     * callback is the earliest global point to observe a back gesture, and the done callback
     * carries whether the navigation actually ran.
     */
    val backNav = listOf(
        HookSpec(
            label = "backNav.startBackNavigation",
            className = "com.android.server.wm.BackNavigationController",
            methodName = "startBackNavigation",
            source = HookEventSource.BACK_NAV_START,
            family = SystemHookFamily.BACK_NAV,
            kind = SystemHookProtocol.EVENT_BACK_NAV_START,
        ),
        HookSpec(
            label = "backNav.onBackNavigationDone",
            className = "com.android.server.wm.BackNavigationController",
            methodName = "onBackNavigationDone",
            source = HookEventSource.BACK_NAV_DONE,
            family = SystemHookFamily.BACK_NAV,
            kind = SystemHookProtocol.EVENT_BACK_NAV_DONE,
        ),
        // ColorOS 14 merges onBackNavigationDone into this synthetic method; hooking only the
        // original name would silently miss every done event on the target device.
        HookSpec(
            label = "backNav.doneLambda",
            className = "com.android.server.wm.BackNavigationController",
            methodName = "lambda\$startBackNavigation\$1",
            source = HookEventSource.BACK_NAV_DONE,
            family = SystemHookFamily.BACK_NAV,
            kind = SystemHookProtocol.EVENT_BACK_NAV_DONE,
        ),
    )

    /**
     * Dynamic shortcut launches. AOSP 14 exposes startShortcut on
     * LauncherAppsService$LauncherAppsImpl, not ShortcutService; ColorOS/older ROMs may still have
     * the ShortcutService method, so both are declared and the observer dispatches by label.
     */
    val shortcuts = listOf(
        HookSpec(
            label = "launcherApps.startShortcut",
            className = "com.android.server.pm.LauncherAppsService\$LauncherAppsImpl",
            methodName = "startShortcut",
            source = HookEventSource.SHORTCUT_START,
            family = SystemHookFamily.SHORTCUT,
            kind = SystemHookProtocol.EVENT_SHORTCUT_STARTED,
            expectedHooks = 3,
        ),
        HookSpec(
            label = "shortcutService.startShortcut",
            className = "com.android.server.pm.ShortcutService",
            methodName = "startShortcut",
            source = HookEventSource.SHORTCUT_START,
            family = SystemHookFamily.SHORTCUT,
            kind = SystemHookProtocol.EVENT_SHORTCUT_STARTED,
            expectedHooks = 2,
        ),
    )

    /**
     * Captures InputManagerService so the module can install an IInputFilter. While installed the
     * dispatcher routes every device event to the filter, which decides whether to re-inject it.
     *
     * `InputFilter.sendInputEvent` is the chaining write point: AOSP's AccessibilityInputFilter
     * forwards pass-through events through it, so skipping the call consumes a configured zone
     * without replacing the system's single IInputFilter (which would break accessibility gesture
     * injection until the next accessibility toggle or reboot).
     */
    val gesture = listOf(
        HookSpec(
            label = "inputManager.start",
            className = "com.android.server.input.InputManagerService",
            methodName = "start",
            source = HookEventSource.INPUT_SERVICE_START,
            family = SystemHookFamily.GESTURE,
            kind = SystemHookProtocol.EVENT_GESTURE,
        ),
        HookSpec(
            label = "inputFilter.sendInputEvent",
            className = "android.view.InputFilter",
            methodName = "sendInputEvent",
            source = HookEventSource.NONE,
            family = SystemHookFamily.GESTURE,
            kind = SystemHookProtocol.EVENT_GESTURE,
            intent = HookIntent.INTERCEPT,
            interceptAllowed = true,
        ),
    )

    /**
     * Process start/end and app crash/ANR candidates. startProcessLocked is observed after it
     * returns a ProcessRecord; cleanUpApplicationRecordLocked is the actual process-cleanup path.
     * AnrHelper#appNotResponding receives the ProcessRecord on Android 12 through 15.
     */
    val process = listOf(
        HookSpec(
            label = "ams.startProcessLocked",
            className = "com.android.server.am.ActivityManagerService",
            methodName = "startProcessLocked",
            source = HookEventSource.SECOND_ARGUMENT_APPLICATION,
            family = SystemHookFamily.PROCESS,
            kind = SystemHookProtocol.EVENT_PROCESS_STARTED,
        ),
        // Android 10/11 moved the actual process creation from ActivityManagerService into
        // ProcessList. The ActivityManagerService overload above is a thin compatibility wrapper
        // on those releases and is not on every activity-start path, so hooking only AMS silently
        // misses launches (observed on Lenovo L79031 / Android 10).
        HookSpec(
            label = "processList.startProcessLocked",
            className = "com.android.server.am.ProcessList",
            methodName = "startProcessLocked",
            source = HookEventSource.PROCESS_START_ARGUMENTS,
            family = SystemHookFamily.PROCESS,
            kind = SystemHookProtocol.EVENT_PROCESS_STARTED,
            // ProcessList 上同时存在 String+ApplicationInfo 与 ProcessRecord/HostingRecord 重载。
            expectedHooks = 2,
        ),
        HookSpec(
            label = "ams.cleanUpApplicationRecordLocked",
            className = "com.android.server.am.ActivityManagerService",
            methodName = "cleanUpApplicationRecordLocked",
            source = HookEventSource.CLEANUP_PROCESS_RECORD,
            family = SystemHookFamily.PROCESS,
            kind = SystemHookProtocol.EVENT_PROCESS_ENDED,
        ),
        // On Android 10/11 a process can be removed through this path even when the cleanup
        // method is called with a different argument layout. It is an additional read-only
        // detection point; the 750 ms per-package dedupe collapses the overlapping callbacks.
        HookSpec(
            label = "ams.handleAppDiedLocked",
            className = "com.android.server.am.ActivityManagerService",
            methodName = "handleAppDiedLocked",
            source = HookEventSource.PROCESS_DIED_RECORD,
            family = SystemHookFamily.PROCESS,
            kind = SystemHookProtocol.EVENT_PROCESS_ENDED,
        ),
        HookSpec(
            label = "ams.handleApplicationCrashInner",
            className = "com.android.server.am.ActivityManagerService",
            methodName = "handleApplicationCrashInner",
            source = HookEventSource.SECOND_ARGUMENT_PROCESS,
            family = SystemHookFamily.CRASH,
            kind = SystemHookProtocol.EVENT_APP_CRASH,
        ),
        HookSpec(
            label = "anrHelper.appNotResponding",
            className = "com.android.server.am.AnrHelper",
            methodName = "appNotResponding",
            source = HookEventSource.FIRST_ARGUMENT_PROCESS,
            family = SystemHookFamily.CRASH,
            kind = SystemHookProtocol.EVENT_APP_ANR,
        ),
    )

    /**
     * Keyguard transitions. `setKeyguardShown(true)` is the lock edge; `false` is the unlock
     * edge. keyguardGoingAway is deliberately not treated as unlocked: it is a transition while
     * the keyguard may still be showing.
     */
    /**
     * Clipboard writes. Android 10/11 and 12+ have different argument layouts, so the payload
     * reader finds ClipData/package/user by type instead of fixed indexes.
     *
     * AOSP signatures checked 2026-11-27: android-11 setPrimaryClip(ClipData, String callingPackage,
     * int userId); android-14/15 setPrimaryClip(ClipData, String callingPackage,
     * String attributionTag, int userId, int deviceId).
     */
    val clipboard = listOf(
        HookSpec(
            label = "clipboard.setPrimaryClip",
            // setPrimaryClip is declared on the private ClipboardImpl binder, not on the
            // ClipboardService wrapper (AOSP android-10 through android-15).
            className = "com.android.server.clipboard.ClipboardService\$ClipboardImpl",
            methodName = "setPrimaryClip",
            source = HookEventSource.FIRST_ARGUMENT_CLIP,
            family = SystemHookFamily.CLIPBOARD,
            kind = SystemHookProtocol.EVENT_CLIPBOARD_CHANGED,
        ),
    )

    val keyguard = listOf(
        HookSpec(
            label = "keyguard.setKeyguardShown",
            className = "com.android.server.wm.KeyguardController",
            methodName = "setKeyguardShown",
            source = HookEventSource.FIRST_ARGUMENT_BOOLEAN,
            family = SystemHookFamily.KEYGUARD,
            kind = SystemHookProtocol.EVENT_KEYGUARD_LOCKED,
        ),
    )

    /**
     * Media-session playback transitions. AOSP 12–14 pass only (record, shouldUpdatePriority),
     * so the playback state is read from the record; newer releases may pass a PlaybackState
     * argument directly, which is preferred when present. onSessionDied is the explicit stop
     * edge. Both are filtered by package/user before they enter the queue.
     */
    val media = listOf(
        HookSpec(
            label = "media.onSessionPlaybackStateChanged",
            className = "com.android.server.media.MediaSessionService",
            methodName = "onSessionPlaybackStateChanged",
            source = HookEventSource.FIRST_ARGUMENT_MEDIA_SESSION_WITH_PLAYBACK_STATE,
            family = SystemHookFamily.MEDIA,
            kind = SystemHookProtocol.EVENT_MEDIA_PLAYING,
        ),
        HookSpec(
            label = "media.onSessionDied",
            className = "com.android.server.media.MediaSessionService",
            methodName = "onSessionDied",
            source = HookEventSource.FIRST_ARGUMENT_MEDIA_SESSION,
            family = SystemHookFamily.MEDIA,
            kind = SystemHookProtocol.EVENT_MEDIA_STOPPED,
        ),
    )

    /**
     * Foreground-service enter/exit. Argument #2 is the notification id; zero means the service
     * is leaving foreground mode. The notification itself is never read.
     */
    val foregroundService = listOf(
        HookSpec(
            label = "services.setServiceForegroundInnerLocked",
            className = "com.android.server.am.ActiveServices",
            methodName = "setServiceForegroundInnerLocked",
            source = HookEventSource.FIRST_ARGUMENT_SERVICE_RECORD,
            family = SystemHookFamily.FOREGROUND_SERVICE,
            kind = SystemHookProtocol.EVENT_FOREGROUND_SERVICE_STARTED,
        ),
    )

    /**
     * Key observation points, in preference order. Only the first one that installs is used:
     * two live points would report every key twice.
     *
     * PhoneWindowManager#interceptKeyBeforeQueueing is the policy entry for every key, including
     * volume/power while the screen is off and keys the policy consumes; it is public, and an
     * after-hook only reads argument 0. InputManagerService#interceptKeyBeforeDispatching is the
     * fallback for ROMs that moved the policy entry.
     */
    val keys = listOf(
        // 唯一的拦截点：PWM 是按键策略入口，跳过它才能真正吃掉按键；电源键由
        // KeyInterceptPolicy 硬排除。
        HookSpec(
            label = "pwm.interceptKeyBeforeQueueing",
            className = "com.android.server.policy.PhoneWindowManager",
            methodName = "interceptKeyBeforeQueueing",
            source = HookEventSource.FIRST_ARGUMENT_KEY_EVENT,
            family = SystemHookFamily.KEYS,
            kind = SystemHookProtocol.EVENT_KEY_DOWN,
            intent = HookIntent.INTERCEPT,
            interceptAllowed = true,
        ),
        // 回退入口只观察：音量变化发生在 PWM 内部，跳过 IMS 不会阻止它。
        HookSpec(
            label = "ims.interceptKeyBeforeDispatching",
            className = "com.android.server.input.InputManagerService",
            methodName = "interceptKeyBeforeDispatching",
            source = HookEventSource.SECOND_ARGUMENT_KEY_EVENT,
            family = SystemHookFamily.KEYS,
            kind = SystemHookProtocol.EVENT_KEY_DOWN,
        ),
    )

    /** 全部系统侧钩子声明的唯一真源。 */
    fun allSpecs(): List<HookSpec> =
        resumed + tasks + audioFocus + ime + backNav + shortcuts + gesture + process + clipboard +
            keyguard + media + foregroundService + keys
}

internal data class HookIdentity(val packageName: String, val userId: Int) {
    val key: String get() = if (userId == 0) packageName else "$packageName@$userId"
}

/**
 * Validates values read from ActivityRecord/ProcessRecord fields. Missing values are rejected
 * rather than guessed; the caller logs and skips the event.
 */
internal object HookIdentityReader {
    private val PACKAGE_PATTERN = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)*")

    fun of(packageName: String?, userId: Int?): HookIdentity? {
        val name = packageName?.takeIf { it.isNotEmpty() } ?: return null
        if (!PACKAGE_PATTERN.matches(name)) return null
        val user = userId?.takeIf { it in 0..999_999 } ?: return null
        return HookIdentity(name, user)
    }

    /** Parse the protected config's `package` or `package@userId` form. */
    fun fromKey(raw: String?): HookIdentity? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        val at = value.lastIndexOf('@')
        return if (at < 0) {
            of(value, 0)
        } else {
            val user = value.substring(at + 1).toIntOrNull() ?: return null
            of(value.substring(0, at), user)
        }
    }

    fun isValidPackage(packageName: String): Boolean = PACKAGE_PATTERN.matches(packageName)
}
