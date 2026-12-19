# LSPosed 钩子读写面（观察 / 拦截 / Binder）

本文件说明系统侧方法钩子的读写边界与入口契约。项目允许在受控前提下**观察、拦截和 Binder 调用**；
所有拦截必须来自显式 `HookSpec`、`interceptAllowed` 和规则/配置来源，具体规范见
`hook-write-policy.md`；用户态方法 Hook 见 `method-hooks.md`。

## 判定标准

一个钩子是「只观察」，当且仅当回调体里没有做下面三件事：

1. 改返回值 / 改异常（`setResult`、`setThrowable`、`BeforeHookDecision.swallow(value)`）；
2. 跳过原方法（不调用 `chain.proceed()`、提前返回）；
3. 替换系统对象 / 注入实例 / 改权限判定。

两个常见误解必须避免：

- **after ≠ 只读**：after 阶段同样能改返回值，所以「时机」不能当判据。
- **before ≠ 改写**：before 里只读参数是允许且常见的（按键事件就是在 before 里读的）。

判据只有「回调体里做了什么」。代码里用类型把这条规则固化：

- `ObserveCallback` 只有 `after`，拿不到任何跳过能力；
- `InterceptCallback` 继承观察能力，额外有 `before`；只有声明 `HookIntent.INTERCEPT` 且
  注册表标了 `interceptAllowed = true` 的 spec 才能拿到这个入口。

## 入口与 `HookBridge` 适配层

核心钩子逻辑不直接依赖特定 Xposed 框架 API，统一通过窄接口 `HookBridge`（仅暴露日志、类查找、钩子安装、只读字段/方法读取；参数数组防御性拷贝，回调异常双层 guard 不外泄）：

- **Modern API 102（主路径）**：`META-INF/xposed/module.prop` 声明 `minApiVersion=101`、`targetApiVersion=102`、`staticScope=false`、`autoHotReload=false`；`java_init.list` 为 `Api102Entry`；`scope.list` 包含 `com.flowglass.demo`、`system`（modern 框架不再用 `android`）和 `com.android.systemui`。通过 `XposedServiceHelper` 判定激活状态。
- **Classic 兼容入口**：`XposedEntry`（`assets/xposed_init`），供旧框架及 Android 8/9 兜底；不支持跳过原方法，`LegacyHookBridge` 对拦截点自动降级为观察。不生成 API 100 stub，不拆多 flavor。

## SystemUI 独立面

`SystemUiHook` 不在 `SystemHookCandidates.allSpecs()` 里：它运行在 `com.android.systemui`
进程，必须单独勾选作用域，且只实现 `ObserveCallback`。候选类名是 AOSP 公开类名，按方法名
hook 全部重载；OEM 对重载的差异不会写进仓库。它不使用系统框架的受保护广播，而是通过
`SystemUiEventService`（导出 Binder，调用方校验 + HMAC + session/seq）回传，详见
`systemui-hooks.md`。

## 注册表清单

唯一真源是 `SystemHookCandidates.allSpecs()`。安装期日志里的清单由
`HookInventory.describe()` 生成，当前输出：

```
FOREGROUND(obs=5,int=0); PROCESS(obs=4,int=0); CRASH(obs=2,int=0); KEYGUARD(obs=1,int=0); MEDIA(obs=2,int=0); FOREGROUND_SERVICE(obs=1,int=0); CLIPBOARD(obs=1,int=0); KEYS(obs=1,int=1); TASK(obs=1,int=0); AUDIO(obs=2,int=0); IME(obs=4,int=0); BACK_NAV(obs=3,int=0); SHORTCUT(obs=2,int=0); GESTURE(obs=1,int=1)
```

`ACTIVITY` 拐点不单独占一行：它与 `FOREGROUND` 共用 `activityRecord.setState` 这一个检测点，
安装计数会同时记到两个 family。

| label | family | intent | 可拦截 |
| --- | --- | --- | --- |
| `atms.setResumedActivityUncheckLocked` | FOREGROUND | OBSERVE | 否 |
| `atms.setLastResumedActivityUncheckLocked` | FOREGROUND | OBSERVE | 否 |
| `task.setResumedActivity` | FOREGROUND | OBSERVE | 否 |
| `taskFragment.setResumedActivity` | FOREGROUND | OBSERVE | 否 |
| `activityRecord.setState` | FOREGROUND / ACTIVITY | OBSERVE | 否 |
| `ats.onRecentTaskRemoved` | TASK | OBSERVE | 否 |
| `mediaFocusControl.requestAudioFocus` | AUDIO | OBSERVE | 否 |
| `mediaFocusControl.abandonAudioFocus` | AUDIO | OBSERVE | 否 |
| `imms.showSoftInput` | IME | OBSERVE | 否 |
| `imms.hideSoftInput` | IME | OBSERVE | 否 |
| `imms.showCurrentInputLocked` | IME | OBSERVE | 否 |
| `imms.hideCurrentInputLocked` | IME | OBSERVE | 否 |
| `imms.setInputShown` | IME | OBSERVE | 否 |
| `imms.updateSystemUiLocked` | IME | OBSERVE | 否 |
| `legacyImms.showSoftInput` | IME | OBSERVE | 否 |
| `legacyImms.hideSoftInput` | IME | OBSERVE | 否 |
| `backNav.startBackNavigation` | BACK_NAV | OBSERVE | 否 |
| `backNav.onBackNavigationDone` | BACK_NAV | OBSERVE | 否 |
| `backNav.doneLambda` | BACK_NAV | OBSERVE | 否 |
| `shortcutService.startShortcut` | SHORTCUT | OBSERVE | 否 |
| `launcherApps.startShortcut` | SHORTCUT | OBSERVE | 否 |
| `inputManager.start` | GESTURE | OBSERVE | 否（捕获 InputManagerService） |
| `inputFilter.sendInputEvent` | GESTURE | INTERCEPT | 是（区域手势链式消费） |
| `ams.startProcessLocked` | PROCESS | OBSERVE | 否 |
| `processList.startProcessLocked` | PROCESS | OBSERVE | 否 |
| `ams.cleanUpApplicationRecordLocked` | PROCESS | OBSERVE | 否 |
| `ams.handleAppDiedLocked` | PROCESS | OBSERVE | 否 |
| `ams.handleApplicationCrashInner` | CRASH | OBSERVE | 否 |
| `anrHelper.appNotResponding` | CRASH | OBSERVE | 否 |
| `keyguard.setKeyguardShown` | KEYGUARD | OBSERVE | 否 |
| `media.onSessionPlaybackStateChanged` | MEDIA | OBSERVE | 否 |
| `media.onSessionDied` | MEDIA | OBSERVE | 否 |
| `services.setServiceForegroundInnerLocked` | FOREGROUND_SERVICE | OBSERVE | 否 |
| `clipboard.setPrimaryClip` | CLIPBOARD | OBSERVE | 否 |
| `pwm.interceptKeyBeforeQueueing` | KEYS | INTERCEPT | 是（按键写面） |
| `ims.interceptKeyBeforeDispatching` | KEYS | OBSERVE | 否 |

注册表之外还有只读观察点（系统上下文 bootstrap、用户态方法 Hook），以及无障碍保活的连接
重绑与设置写回。前者用 `observeOnlySpec(...)` 声明，`source = NONE`，不参与事件投递，也不
允许拦截；后者不跳过任何方法，只调用框架自己的 `bindLocked()` 与写 `Settings.Secure`（见下节）。

## 写面

### 1. 方法级写面（两个受控点）

1. `pwm.interceptKeyBeforeQueueing`：跳过原方法吞按键。
2. `inputFilter.sendInputEvent`：跳过系统 filter 的放行调用，消费配置区域内的整段手势。
   它只在**已有外来 filter**（通常是 `AccessibilityInputFilter`）时启用；没有 filter 时才退回
   自己安装 `IInputFilter`。这样不会顶掉无障碍手势注入。

三层闸门串联，缺一不可：

1. `HookWritePolicy.allowsIntercept(spec)`：spec 必须声明 INTERCEPT、注册表必须
   `interceptAllowed = true`，且全局 `observeOnly` 必须为 false。
2. 规则来源：按键必须被订阅规则覆盖；手势必须由 `gestureZones != 0` 的拦截规则驱动。
3. 硬排除：按键对电源键永远返回 false；手势对未命中区域的 MotionEvent 永远放行。

`observeOnly` 是给未来设置页预留的总开关，默认 false；当前没有 UI 入口。打开后所有拦截在
安装期降级为观察，日志里会出现一行 `hook <label>: intercept refused`。

### 2. 状态写面：无障碍设置回写

`A11yKeepAliveHook` 观察连接解绑（`unbindLocked`）与 `AccessibilityManagerService` 的设置
观察者 `onChange`，在变化落定 1.5 秒后核对勾选列表；发现勾选组件不在
`enabled_accessibility_services` 里就写回（同时确保总开关为 1）。它只改这一条 secure 设置，
不跳过、不改写任何方法返回值。

三道限制：

1. 仅在勾选列表非空时运行（取消全部勾选或点击「清空全部保活勾选」会清空列表）；
2. force-stop 的包不碰，未安装的包跳过；
3. 每个组件 60 秒最多写一次，避免被 ROM 反复丢弃时变成写循环。

系统无障碍总开关不作为停止信号：关闭唯一的服务会连带把它置 0，而勾选列表才是用户意图。
要停止请在应用里关闭保活开关，它会取消全部勾选。

`HookSurfaceAuditTest.settingsWritesAreLimitedToTheAccessibilityWriteBack` 把
`Settings.Secure.putString` 限定在 `A11yDirectWriter.kt`（应用内路径）与
`A11yKeepAliveHook.kt`（system_server 路径）两个文件。ECM 等厂商策略仍可能在读到列表后丢弃
组件，此时回写不会生效，只能依赖「受限设置」放行或手动勾选。

### 失败语义（fail-open）

- `before` 抛异常 → 按 `CONTINUE` 继续，原方法照常执行。
- 注册表拒绝（intent 不是 INTERCEPT 或未 allowlist）→ 装成观察，不装 before。
- 桥不支持跳过（classic Xposed）→ `LegacyHookBridge` 降级为观察并记一条
  `hook <label>: classic bridge cannot skip`。
- `after` 抛异常 → 只记日志，不影响目标方法。

原则：规则出错只能「不生效」，不能吃掉按键或把异常带进 system_server。

## 如何审计

```bash
./gradlew :androidApp:testDebugUnitTest --tests 'com.flowglass.demo.xposed.HookSurfaceAuditTest' --no-configuration-cache
./gradlew :androidApp:testDebugUnitTest --tests 'com.flowglass.demo.xposed.*' --no-configuration-cache
```

`HookSurfaceAuditTest` 是边界测试，五条分别锁定：

- 全仓库只有 `SystemHook.kt` 允许出现 `BeforeHookDecision.swallow(`；
- `HookBridge` 不暴露改返回值 / 改参数的 API；
- `xposed/method/**` 不出现 `InterceptCallback` / `BeforeHookDecision`；
- `xposed/a11y/**` 不出现 `BeforeHookDecision`；
- `Settings.Secure.putString` 只出现在应用内写入器与无障碍回写钩子两个文件。

现场审计安装日志：`adb logcat -d | grep "hook inventory"`，期望包含 `KEYS(obs=1,int=1)` 与 `observeOnly=false`；单条候选 `hooks=0` 表示该 ROM 无对应方法，属于预期降级。

## 明确禁止

以下做法禁止进入本仓库，审计测试与评审须拦下：

1. 伪造系统服务返回值（权限检查、包可见性、电量统计等）；
2. 放宽系统权限判定或绕过系统签名校验；
3. 无规则依据地消费输入，或绕过 `HookSurfaceAuditTest` 白名单新增写钩子。

用户态方法 Hook 保持只读；无障碍保活只做连接重绑与 `enabled_accessibility_services` 回写。新增任何写钩子必须先改 `HookSurfaceAuditTest` 白名单并在评审中说明理由。

## 主进程 DexKit 跨 ROM 只读补位（Phase 5）

当特定 ROM 对公开 AOSP 方法改名导致某条只读系统观察家族回报 `hooks=0` 时，由 `com.flowglass.demo.system.dexkit.SystemHookDexResolver` 在 **Flowglass 主进程内** 按需使用 `libdexkit.so` 扫描 `/system/framework/services.jar`：

- **零注入进程隔离**：`libdexkit.so` 仅加载于 `com.flowglass.demo` 主进程，**严禁**在 `xposed/**` 导入或注入 `system_server`、`SystemUI` 及任何目标应用进程（由 `DexKitResolutionTest` 静态源码扫描断言）。
- **只读白名单硬约束**：`SystemHookDexResolver.isAllowedFamily` 硬排除所有包含 `HookIntent.INTERCEPT` 的家族（如 `KEYS`、`GESTURE`），绝不放宽 `HookSurfaceAuditTest` 拦截白名单。
- **指纹与负缓存**：结果按 `Build.FINGERPRINT` 持久化于 `filesDir/dexkit/hook-resolution-cache.json`，OTA/ROM 更新自动失效；未命中也会写入负缓存防止反复全量扫描。

