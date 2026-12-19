# 按需签名扩展包体系（`.fgpack` / Phase 4）

> 对应源码：`com.flowglass.demo.system.ext`、`ui/ExtensionManagerPage.kt`、`tools/extensions/build_fgpack.py`。重型视觉/语音模型不打进主 APK，一律通过 `.fgpack` 按需下载或本地离线导入，保证主包体积精简。

## 1. 安全校验门禁（`ExtensionVerifier`）

每个 `.fgpack`（标准 ZIP）安装前必须依次通过 5 道校验，任意一项失败立即清理暂存并拒绝激活：

1. **防 Zip Slip**：拒绝含 `..`、`.`、绝对路径 `/`、反斜杠 `\` 或超量条目的归档。
2. **数字签名校验**：使用主包内置只读 ECDSA P-256（`SHA256withECDSA`）公钥验证 `manifest.sig` 对 `manifest.json` 原始字节的签名（兼容 Android API 26–37）。
3. **版本与 ABI 门禁**：要求 `abi == "arm64-v8a"` 且当前 `versionCode >= minAppVersionCode`。
4. **逐文件 SHA-256 校验**：清单声明的每个文件解压字节必须与 `manifest.files` 哈希严格一致。
5. **16 KB ELF 页对齐校验与 Android 14+ 只读约束**：包内全部 `lib/arm64-v8a/*.so` 必须满足 `PT_LOAD p_align >= 16384`；解压后的 `.dex` 与 `.so` 立即设为只读（`setWritable(false, false)`）后原子激活。

## 2. 官方扩展包与关联组件

| 扩展包 ID | 底层引擎 | 驱动组件 |
| --- | --- | --- |
| `pack.ocr.rapid` | ONNX Runtime 1.32.0 + PP-OCRv3 det/rec (`OcrEngineProvider`) | `action.ocr_screen`、`action.click_ocr_text`、`condition.screen_text_ocr` |
| `pack.speech.sherpa` | sherpa-onnx 2.0.4 static ORT + 流式中文 Zipformer CTC int8 (`SpeechEngineProvider`) | `action.speech_to_text` |

设置入口位于「设置 → 运行环境 → 扩展能力」（`SettingsPage.Extensions`，纯平无卡片三主题适配），支持在线下载（GitHub Releases `extensions-v1`）、本地 `.fgpack` 离线导入与二次确认卸载。

## 3. 构建与发布要点

- 提供器源码位于 `tools/extensions/providers/{ocr,speech}/`，以 `d8 --min-api 26 --release --lib android.jar` 与上游 Java 绑定类一起编译为包内 `classes.dex`，再由 `build_fgpack.py --sign-key <本机 PEM>` 生成清单、逐文件 SHA-256 与 ECDSA P-256 签名。私钥仅存放于本机 `~/.flowglass/signing/`，严禁入库。
- **扩展包 dex 必须自给自足**：DexClassLoader 以主包为父加载器，而主包 Release 经 R8 混淆，`kotlin.*` 等类名不可依赖。sherpa-onnx 的 Java 绑定由 Kotlin 编译，因此 `pack.speech.sherpa` 必须把其引用的最小 Kotlin 运行时类一并打入 dex（`kotlin/jvm/internal/{Intrinsics,Intrinsics$Kotlin,DefaultConstructorMarker}`、`kotlin/{Unit,Function,Metadata,KotlinNullPointerException,UninitializedPropertyAccessException}`、`kotlin/jvm/JvmStatic`、`kotlin/jvm/functions/{Function0,Function1}`），否则 `initialize()` 会因 `NoClassDefFoundError: kotlin/jvm/internal/Intrinsics` 返回 `false`。纯 Java 的 ONNX Runtime 绑定（`pack.ocr.rapid`）无此要求。
- 修复提供器或模型后可直接 `gh release upload extensions-v1 <pack> --clobber` 覆盖发布，无需重新出主包；若调整了 SPI 或清单字段，须同步提高 `minAppVersionCode`。
