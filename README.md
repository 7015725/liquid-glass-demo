# 流光自动化 · Liquid Glass Demo

安卓自动化 App 的界面 Demo。Jetpack Compose，两套界面风格可切换：

- **Miuix（默认）**：扁平卡片、原生控件与系统化排版。
- **液态玻璃（Liquid Glass）**：Material 3 Expressive 视觉语言 + 折射/模糊/颗粒效果。

在 设置 → 外观 → 界面风格 中切换，选择会持久化。

- 液态玻璃效果来自 [Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)（Apache-2.0），`backdrop/` 目录为其库源码（精简为仅安卓目标），`androidApp/.../liquid/` 下的玻璃组件改编自其示例。Apache-2.0 许可证副本随 APK 一起分发（`assets/licenses/AndroidLiquidGlass-LICENSE.txt`），仓库内原件在 `backdrop/LICENSE`。
- M3E 异形（扇贝、太阳花、四叶草）用 `androidx.graphics:graphics-shapes` 生成。
- 推送到 `main` 后，GitHub Actions 自动编译 APK，发布在 Releases 的 `latest` 中。

玻璃折射效果（仅玻璃模式）需要 Android 13 及以上，Android 12 只有模糊，更低版本降级为半透明；
Miuix 模式不依赖渲染特效。
