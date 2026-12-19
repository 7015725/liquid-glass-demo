package com.flowglass.demo.system.ext

import kotlinx.serialization.Serializable

@Serializable
data class ExtensionPackManifest(
    val packId: String,
    val displayName: String,
    val version: String,
    val minAppVersionCode: Int = 1,
    val abi: String = "arm64-v8a",
    val entryClass: String,
    val description: String = "",
    val sizeBytes: Long = 0L,
    val files: Map<String, String> = emptyMap(),
)

data class OfficialPackSpec(
    val packId: String,
    val displayName: String,
    val summary: String,
    val approxSizeLabel: String,
    val downloadUrl: String,
    val providesComponents: List<String>,
)

internal object ExtensionCatalog {
    const val PACK_OCR_RAPID = "pack.ocr.rapid"
    const val PACK_SPEECH_SHERPA = "pack.speech.sherpa"
    const val RELEASE_BASE_URL = "https://github.com/7015725/liquid-glass-demo/releases/download/extensions-v1"

    val officialPacks: List<OfficialPackSpec> = listOf(
        OfficialPackSpec(
            packId = PACK_OCR_RAPID,
            displayName = "离线文字识别（RapidOCR）",
            summary = "PP-OCR 中英轻量模型 + arm64 ONNX 引擎，支持屏幕识字与识字点击",
            approxSizeLabel = "约 25 MB",
            downloadUrl = "$RELEASE_BASE_URL/pack.ocr.rapid-arm64-v8a.fgpack",
            providesComponents = listOf("action.ocr_screen", "action.click_ocr_text", "condition.screen_text_ocr"),
        ),
        OfficialPackSpec(
            packId = PACK_SPEECH_SHERPA,
            displayName = "离线语音识别（sherpa-onnx）",
            summary = "本地流式中文 Zipformer 模型转文字，无需联网",
            approxSizeLabel = "约 29 MB",
            downloadUrl = "$RELEASE_BASE_URL/pack.speech.sherpa-arm64-v8a.fgpack",
            providesComponents = listOf("action.speech_to_text"),
        ),
    )

    fun find(packId: String): OfficialPackSpec? = officialPacks.firstOrNull { it.packId == packId }
}
