package com.flowglass.demo.system.exec

import com.flowglass.engine.BuiltInActions
import com.flowglass.engine.ComponentMeta
import com.flowglass.engine.ParameterCodec
import kotlinx.serialization.json.jsonPrimitive

internal enum class SwitchMode { ON, OFF, TOGGLE }

internal data class HttpRequestSpec(
    val method: String,
    val url: java.net.URL,
    val body: String?,
    val headers: List<Pair<String, String>> = emptyList(),
    val timeoutMs: Long = 15_000,
    val responseLimitChars: Int = 200,
)
internal data class NotificationSpec(
    val title: String,
    val content: String,
    val mode: String,
    val toastDuration: String,
) {
    val toastText: String get() = when {
        title.isBlank() -> content
        content.isBlank() -> title
        else -> "$title · $content"
    }
}
internal data class ToastSpec(val text: String, val duration: String)

internal object TaskParameters {
    private val httpMeta by lazy {
        BuiltInActions.metadata.single { it.typeId == "action.http_request" }
    }
    private const val HTTP_ACTION_RESPONSE_CHARS = 65_536
    private const val HTTP_MAX_REQUEST_BYTES = 1_048_576
    private val HTTP_BODY_METHODS = setOf("POST", "PUT", "PATCH")
    private val HTTP_HEADER_NAME = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")
    private val HTTP_RESERVED_HEADERS = setOf(
        "host", "content-length", "connection", "transfer-encoding", "accept-encoding",
    )

    fun http(text: String): HttpRequestSpec {
        val params = ParameterCodec.parseComponent(httpMeta, text)
        fun field(key: String) = params[key]?.jsonPrimitive?.content.orEmpty()
        val method = field("method").ifBlank { "GET" }.uppercase(java.util.Locale.ROOT)
        require(method in setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")) {
            "参数格式不正确：不支持的请求方法 $method"
        }
        val rawUrl = field("url").trim()
        val url = try {
            java.net.URL(rawUrl).also { it.toURI() }
        } catch (_: Exception) {
            throw IllegalArgumentException("参数格式不正确：请求地址不是有效的 URL")
        }
        require(url.protocol in listOf("http", "https") && url.host.isNotBlank()) {
            "参数格式不正确：请求地址需以 http:// 或 https:// 开头"
        }
        val headers = httpHeaders(field("headers"))
        val body = field("body")
        require(body.toByteArray(Charsets.UTF_8).size <= HTTP_MAX_REQUEST_BYTES) {
            "参数格式不正确：请求正文最多 1 MiB"
        }
        require(method in HTTP_BODY_METHODS || body.isBlank()) {
            "参数格式不正确：$method 请求不能带请求正文（仅 POST / PUT / PATCH 支持正文）"
        }
        val timeout = field("timeout").toLongOrNull()
        require(timeout != null && timeout in 1..120) {
            "参数格式不正确：超时需在 1–120 秒之间"
        }
        return HttpRequestSpec(
            method = method,
            url = url,
            body = if (method in HTTP_BODY_METHODS) body else null,
            headers = headers,
            timeoutMs = timeout * 1000L,
            responseLimitChars = HTTP_ACTION_RESPONSE_CHARS,
        )
    }

    private fun httpHeaders(text: String): List<Pair<String, String>> {
        val result = ArrayList<Pair<String, String>>()
        for ((index, rawLine) in text.lines().withIndex()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val colon = line.indexOf(':')
            require(colon > 0) { "参数格式不正确：请求头第 ${index + 1} 行应为 名称: 值" }
            val name = line.substring(0, colon).trim()
            val value = line.substring(colon + 1).trim()
            require(HTTP_HEADER_NAME.matches(name)) { "参数格式不正确：请求头名称无效：$name" }
            require(name.lowercase(java.util.Locale.ROOT) !in HTTP_RESERVED_HEADERS) {
                "参数格式不正确：请求头 $name 由应用自动设置，请删除"
            }
            require('\r' !in value && '\n' !in value) { "参数格式不正确：请求头值不能包含换行" }
            result += name to value
        }
        return result
    }

    fun mode(text: String): SwitchMode = when (text.trim().lowercase(java.util.Locale.ROOT)) {
        "开启", "开", "on", "true", "1" -> SwitchMode.ON
        "关闭", "关", "off", "false", "0" -> SwitchMode.OFF
        "切换", "toggle" -> SwitchMode.TOGGLE
        else -> invalid("开启 / 关闭 / 切换")
    }
    private fun invalid(expected: String): Nothing =
        throw IllegalArgumentException("参数格式不正确：期望 $expected")

    fun delayMillis(text: String): Long {
        val expected = "1 秒 / 500 毫秒 / 2 分钟（最多 10 分钟）"
        val value = text.trim()
        if (value.length > 128) invalid(expected)
        val match = Regex("""([0-9]+(?:\.[0-9]+)?)\s*(毫秒|秒|分钟)""").matchEntire(value) ?: invalid(expected)
        val factor = when (match.groupValues[2]) { "秒" -> 1000L; "分钟" -> 60000L; else -> 1L }
        return match.groupValues[1].toBigDecimal()
            .multiply(java.math.BigDecimal.valueOf(factor))
            .min(java.math.BigDecimal.valueOf(600000L)).toLong()
    }

    /** Duration for actions with their own bounds (vibrate / screen timeout), no 10-minute cap. */
    fun durationMillis(text: String): Long {
        val expected = "500 毫秒 / 5 秒 / 2 分钟"
        val value = text.trim()
        if (value.length > 128) invalid(expected)
        val match = Regex("""([0-9]+(?:\.[0-9]+)?)\s*(毫秒|秒|分钟)""").matchEntire(value) ?: invalid(expected)
        val factor = when (match.groupValues[2]) { "秒" -> 1000L; "分钟" -> 60000L; else -> 1L }
        return match.groupValues[1].toBigDecimal()
            .multiply(java.math.BigDecimal.valueOf(factor)).toLong()
    }

    /** Re-reads the canonical value of an enum/switch parameter from its display projection. */
    fun token(meta: ComponentMeta, text: String, key: String): String =
        ParameterCodec.parseComponent(meta, text)[key]?.jsonPrimitive?.content
            ?: invalid("${meta.name} 的参数")

    fun notification(text: String): NotificationSpec {
        val meta = BuiltInActions.metadata.single { it.typeId == "action.post_notification" }
        val params = ParameterCodec.parseComponent(meta, text)
        fun field(key: String) = params[key]?.jsonPrimitive?.content.orEmpty()
        val mode = field("mode").ifBlank { "system" }
        if (mode !in setOf("system", "toast", "both")) invalid("通知方式")
        val duration = field("toastDuration").ifBlank { "short" }
        if (duration !in setOf("short", "long")) invalid("Toast 时长")
        return NotificationSpec(field("title"), field("content"), mode, duration)
    }

    fun toast(text: String): ToastSpec {
        val meta = BuiltInActions.metadata.single { it.typeId == "action.toast" }
        val params = ParameterCodec.parseComponent(meta, text)
        val duration = params["duration"]?.jsonPrimitive?.content ?: "short"
        if (duration !in setOf("short", "long")) invalid("Toast 显示时长")
        return ToastSpec(params["text"]?.jsonPrimitive?.content.orEmpty(), duration)
    }

    fun percent(text: String): Double {
        val expected = "0–100% 的百分比"
        val value = text.trim().removeSuffix("%").removeSuffix("％").trim()
        if (value.length > 128 || !Regex("""[0-9]+(?:\.[0-9]+)?""").matches(value)) invalid(expected)
        val number = value.toBigDecimal()
        if (number < java.math.BigDecimal.ZERO || number > java.math.BigDecimal.valueOf(100)) invalid(expected)
        return number.toDouble()
    }
}
