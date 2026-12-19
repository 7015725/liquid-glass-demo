package com.flowglass.demo.system.ext

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.flowglass.demo.system.FlowAccessibilityService
import com.flowglass.demo.system.RootInfo
import com.flowglass.demo.system.exec.RootSessions
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.demo.system.exec.TaskOutcome
import com.flowglass.demo.system.exec.parseActionParams
import com.flowglass.demo.system.exec.str
import com.flowglass.demo.system.privileged.PrivilegedDaemons
import com.flowglass.demo.system.privileged.PrivilegedResult
import com.flowglass.demo.system.vision.ScreenVisionActions
import com.flowglass.engine.ExecutionLayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * Runtime handlers for Phase 4 optional extension-backed actions and conditions:
 * - `action.ocr_screen` / `action.click_ocr_text` / `condition.screen_text_ocr` (`pack.ocr.rapid`)
 * - `action.speech_to_text` (`pack.speech.sherpa`)
 */
internal object ExtensionRuntimeActions {

    @Volatile
    internal var ocrOverrideForTests: OcrEngineProvider? = null

    @Volatile
    internal var speechOverrideForTests: SpeechEngineProvider? = null

    private fun resolveOcr(context: Context): OcrEngineProvider? =
        ocrOverrideForTests ?: runCatching {
            ExtensionPackManager.of(context).loadProvider(
                context,
                ExtensionCatalog.PACK_OCR_RAPID,
                OcrEngineProvider::class.java,
            )
        }.getOrNull()

    private fun resolveSpeech(context: Context): SpeechEngineProvider? =
        speechOverrideForTests ?: runCatching {
            ExtensionPackManager.of(context).loadProvider(
                context,
                ExtensionCatalog.PACK_SPEECH_SHERPA,
                SpeechEngineProvider::class.java,
            )
        }.getOrNull()

    suspend fun ocrScreenNormal(context: Context, raw: String): TaskOutcome =
        runOcr(context, raw, ExecutionLayer.NORMAL, null, clickMatch = false)

    suspend fun ocrScreenRoot(context: Context, raw: String, root: RootInfo): TaskOutcome =
        runOcr(context, raw, ExecutionLayer.ROOT, root, clickMatch = false)

    suspend fun clickOcrTextNormal(context: Context, raw: String): TaskOutcome =
        runOcr(context, raw, ExecutionLayer.NORMAL, null, clickMatch = true)

    suspend fun clickOcrTextRoot(context: Context, raw: String, root: RootInfo): TaskOutcome =
        runOcr(context, raw, ExecutionLayer.ROOT, root, clickMatch = true)

    private suspend fun runOcr(
        context: Context,
        raw: String,
        layer: ExecutionLayer,
        root: RootInfo?,
        clickMatch: Boolean,
    ): TaskOutcome = withContext(Dispatchers.IO) {
        val typeId = if (clickMatch) "action.click_ocr_text" else "action.ocr_screen"
        val params = parseActionParams(typeId, raw)
        val query = params.str("query").trim()
        val matchMode = params.str("matchMode", "contains")
        val regionRaw = params.str("region").trim()
        if (clickMatch && query.isEmpty()) {
            return@withContext TaskOutcome(StepStatus.FAILURE, "目标文字不能为空")
        }
        val region = if (regionRaw.isNotEmpty()) {
            ScreenVisionActions.parseRegion(regionRaw)
                ?: return@withContext TaskOutcome(StepStatus.FAILURE, "识别区域格式应为 left,top,right,bottom")
        } else {
            null
        }
        val provider = resolveOcr(context)
            ?: return@withContext TaskOutcome(
                StepStatus.FAILURE,
                "尚未安装离线 OCR 扩展包（pack.ocr.rapid），请前往「设置 → 运行环境 → 扩展能力」下载或导入",
            )
        val frame = ScreenVisionActions.captureScreenRgba(context, region, layer, root)
            ?: return@withContext TaskOutcome(
                StepStatus.FAILURE,
                if (layer == ExecutionLayer.ROOT) "Root 截屏识别失败" else "无障碍截屏识别失败（需要 Android 11+）",
            )
        val blocks = provider.recognizeRgba(frame.rgba, frame.width, frame.height)
        val matched = if (query.isEmpty()) {
            blocks.firstOrNull()
        } else {
            blocks.firstOrNull { block -> matchesText(block.text, query, matchMode) }
        }
        val fullText = blocks.joinToString("\n") { it.text }
        val found = matched != null
        val absX = if (matched != null) frame.offsetX + matched.centerX else -1
        val absY = if (matched != null) frame.offsetY + matched.centerY else -1

        if (clickMatch && found) {
            if (layer == ExecutionLayer.ROOT && root != null) {
                val fast = PrivilegedDaemons.tap(root, absX.toFloat(), absY.toFloat(), 50L, 5_000L)
                if (fast !is PrivilegedResult.Ok) {
                    RootSessions.run(root, "input tap $absX $absY", timeoutMs = 5_000)
                }
            } else {
                FlowAccessibilityService.instance?.dispatchTap(absX.toFloat(), absY.toFloat(), 50L)
            }
        }

        if (clickMatch) {
            TaskOutcome(
                status = if (found) StepStatus.SUCCESS else StepStatus.FAILURE,
                detail = if (found) "已识别并点击「${matched!!.text}」($absX, $absY)" else "屏幕上未识别到目标文字：$query",
                outputs = mapOf(
                    "ocr.found" to found,
                    "ocr.x" to absX.toLong(),
                    "ocr.y" to absY.toLong(),
                ),
            )
        } else {
            TaskOutcome(
                status = StepStatus.SUCCESS,
                detail = if (blocks.isEmpty()) "屏幕未识别到文字" else "识别到 ${blocks.size} 段文字：${fullText.take(80)}",
                outputs = mapOf(
                    "ocr.text" to fullText,
                    "ocr.found" to found,
                    "ocr.x" to absX.toLong(),
                    "ocr.y" to absY.toLong(),
                    "ocr.count" to blocks.size.toLong(),
                ),
            )
        }
    }

    fun screenTextOcrExists(
        context: Context,
        query: String,
        matchMode: String,
        regionRaw: String,
        layer: ExecutionLayer?,
    ): Boolean? {
        val provider = resolveOcr(context) ?: return null
        val region = ScreenVisionActions.parseRegion(regionRaw)
        val frame = runBlocking { ScreenVisionActions.captureScreenRgba(context, region, layer) } ?: return null
        val blocks = provider.recognizeRgba(frame.rgba, frame.width, frame.height)
        return blocks.any { matchesText(it.text, query, matchMode) }
    }

    suspend fun speechToTextNormal(context: Context, raw: String): TaskOutcome = withContext(Dispatchers.IO) {
        val params = parseActionParams("action.speech_to_text", raw)
        val durationSec = (params.str("duration", "5").toIntOrNull() ?: 5).coerceIn(1, 30)
        val provider = resolveSpeech(context)
            ?: return@withContext TaskOutcome(
                StepStatus.FAILURE,
                "尚未安装离线语音扩展包（pack.speech.sherpa），请前往「设置 → 运行环境 → 扩展能力」下载或导入",
            )
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            return@withContext TaskOutcome(StepStatus.FAILURE, "缺少麦克风录音权限")
        }
        val sampleRate = 16_000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(sampleRate / 2)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2,
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return@withContext TaskOutcome(StepStatus.FAILURE, "无法初始化麦克风录音设备")
        }
        val totalSamples = sampleRate * durationSec
        val buffer = ShortArray(totalSamples)
        var offset = 0
        try {
            recorder.startRecording()
            while (offset < totalSamples) {
                val read = recorder.read(buffer, offset, (totalSamples - offset).coerceAtMost(4096))
                if (read <= 0) break
                offset += read
            }
        } finally {
            runCatching { recorder.stop() }.getOrNull()
            recorder.release()
        }
        val pcm = if (offset == totalSamples) buffer else buffer.copyOf(offset)
        val text = provider.transcribePcm16(pcm, sampleRate).trim()
        TaskOutcome(
            status = StepStatus.SUCCESS,
            detail = if (text.isEmpty()) "离线语音转写结果为空" else "识别结果：${text.take(80)}",
            outputs = mapOf("speech.text" to text),
        )
    }

    internal fun matchesText(actual: String, query: String, matchMode: String): Boolean = when (matchMode) {
        "exact" -> actual == query
        "regex" -> runCatching { Regex(query).containsMatchIn(actual) }.getOrDefault(false)
        else -> actual.contains(query, ignoreCase = true)
    }
}
