# 手势、转场与 Monet：采用/拒绝矩阵

> 本文件记录 Flowglass 对 2026-12-09 仓库清单的取舍。目标不是“能跑”，而是与当前单 Activity、`AppState` 状态导航、Miuix 默认主题和 `UiDesignSpecTest` 相容。

## 采用

| 能力 | 方案 | 落地位置 |
| --- | --- | --- |
| Predictive Back | `androidx.activity.compose.PredictiveBackHandler`，进度只驱动当前页 48dp 位移；提交时仍调用原有状态关闭 | `androidApp/src/main/java/com/flowglass/demo/ui/PredictiveBack.kt` |
| 页面转场 | Compose `AnimatedContent` 小幅方向滑入 + 淡入淡出 | `androidApp/src/main/java/com/flowglass/demo/ui/App.kt` |
| 官方参考 | `android/platform-samples` 的 predictiveback 仅参考 API 用法 | 不引入依赖 |

平台开关已在 `androidApp/src/main/AndroidManifest.xml` 中设置：`android:enableOnBackInvokedCallback="true"`。

## 拒绝

| 内容 | 原因 |
| --- | --- |
| `euuungb/eungabi` | 停更的 Compose Multiplatform 导航库；Flowglass 已有自己的页面状态，第二套返回栈会冲突 |
| `Transitions-Everywhere` | 2020 年停更，能力已被 Compose animation / `androidx.transition` 覆盖 |
| 所有 `SwipeBackLayout` / `SwipeBackHelper` | 与 edge-to-edge、系统返回手势和 Predictive Back 抢边缘事件，容易双触发 |
| `colorosicons`、`HomeTint`、`WeType_Monet` | 图标包/重打包流水线，不是 Flowglass 自身 UI |
| `BiliMonet`、`Monet-All` | 针对单个第三方 App 的 LSPosed 模块或 Magisk 系统模块 |
| `materialyoucolor-python` | 离线色板生成工具，不进入 APK |
| `AndroidEasterEggs`、`MaterialGallery`、`pineapple` | Material3 参考工程，不能直接套到 Miuix + `C.*` 固定 token 上 |

## Monet：暂不接

`material-color-utilities` 只是算法库，不是 UI 方案。Flowglass 的颜色由 `Tokens.kt` 的 `C`/`Palette` 固定提供，`MiuixTheme` 通过 `miuixColorScheme(C.palette, dark)` 派生；`UiDesignSpecTest` 还会检查对比度、明度阶梯和禁止写死颜色。直接把 Material3 动态色接进来会造成：

- Miuix 控件与业务卡片各用一套颜色；
- 玻璃风格的半透明层和阴影失去原有的明度关系；
- 现有设计规范测试失败。

如果未来要做 Monet，应该单独立项：基于 Miuix `ThemeController` 实现，先解决 `C.*`、Miuix 颜色、玻璃/Miuix 双风格的同步，再决定是否默认开启。不要引入本清单中的图标包、LSPosed 或 Magisk 仓库。

## 验证

- 设置子页按返回键/返回手势只关闭一层，回到设置主页。
- 页面切换有轻微方向感，不遮挡内容，不改变滚动位置。
- 不新增 Gradle 依赖；不引入 Navigation Compose、SwipeBack 库、Material3 主题库或 LSPosed/Magisk 仓库。
- 全量 app 测试、engine 测试、lint 通过。
