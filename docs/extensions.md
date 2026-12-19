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
| `pack.ocr.rapid` | RapidOCR / PP-OCRv4 (`OcrEngineProvider`) | `action.ocr_screen`、`action.click_ocr_text`、`condition.screen_text_ocr` |
| `pack.speech.sherpa` | sherpa-onnx (`SpeechEngineProvider`) | `action.speech_to_text` |

设置入口位于「设置 → 运行环境 → 扩展能力」（`SettingsPage.Extensions`，纯平无卡片三主题适配），支持在线下载（GitHub Releases `extensions-v1`）、本地 `.fgpack` 离线导入与二次确认卸载。
