# 原生屏幕视觉引擎与底层触控加速（Phase 3）

> 对应源码：`androidApp/src/main/cpp/vision/`、`androidApp/src/main/cpp/input/` 与 `com.flowglass.demo.system.vision`。全部原生 `.so` 均按 `arm64-v8a` 编译并强制 16 KB ELF 页对齐（`-Wl,-z,max-page-size=16384`），同时提供纯 Kotlin 回退实现以支撑主机端 JVM 单测。

## 1. 屏幕视觉引擎（`libflowglass_vision.so`）

- **高速多点找色（`findMultiColor`）**：锚点 RGB + 可选 N 组相对偏移 `(dx, dy, rgb)` 校验，直接扫描 Phase 1 特权守护进程返回的 `RAW_RGBA` 内存帧（无临时文件、无 PNG 编解码）。
- **粗精两级模板找图（`findTemplate`）**：基于灰度亮度（`Y = (77R + 150G + 29B) >> 8`）的归一化互相关（ZNCC）：先以粗步长筛选 Top-8 候选位置，再在候选邻域像素级精算，返回命中状态、坐标与相似度百分比（`image.found` / `image.x` / `image.y` / `image.score`）。
- **区域画面静止检测（`regionDiffRatio`）**：对采样间隔前后两帧计算通道差值超限的像素比例，驱动 `condition.screen_region_stable`。

## 2. 底层触控加速（`libflowglass_input.so`）

- `nativeProbeTouchDevices`：直接通过 Linux `ioctl(EVIOCGABS)` 探测 `/dev/input/event*` 触摸屏坐标范围。
- `nativeCanOpenUinput` / `nativeUinputSwipe`：特权上下文下通过 `/dev/uinput` 创建虚拟 MT Protocol B 触摸设备执行平滑滑动；不可用时自动保留 Phase 1 `InputManager` 与 `RootSessions` 路径。
