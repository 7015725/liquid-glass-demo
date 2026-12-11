package com.flowglass.engine

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Pure-Kotlin implementations for text & regex actions so they run identically in KMP host tests
 * and on Android without extra dependencies.
 */
object TextActions {
    private const val MAX_TEXT_LENGTH = 262_144

    fun handlers(): Map<String, Action> = mapOf(
        "action.regex_match" to Action { _, component -> regexMatch(component) },
        "action.regex_replace" to Action { _, component -> regexReplace(component) },
        "action.text_process" to Action { _, component -> textProcess(component) },
    )

    fun regexMatch(component: RuleComponent): ActionOutcome {
        val text = component.stringParam("text")
        val pattern = component.stringParam("pattern")
        if (pattern.isEmpty()) {
            return ActionOutcome(StepStatus.FAILURE, "正则表达式不能为空", layer = ExecutionLayer.NORMAL)
        }
        val ignoreCase = component.stringParam("ignoreCase") == "on"
        val regex = try {
            if (ignoreCase) Regex(pattern, RegexOption.IGNORE_CASE) else Regex(pattern)
        } catch (error: Exception) {
            return ActionOutcome(
                StepStatus.FAILURE,
                "正则表达式无效：${error.message.orEmpty()}",
                layer = ExecutionLayer.NORMAL,
            )
        }
        val match = regex.find(text)
        val matched = match != null
        val first = match?.value.orEmpty()
        val groups = match?.groupValues?.drop(1).orEmpty()
        val detail = if (matched) {
            "正则匹配成功（${first.take(60)}）"
        } else {
            "正则未匹配"
        }
        return ActionOutcome(
            status = StepStatus.SUCCESS,
            detail = detail,
            outputs = mapOf(
                "regex.matched" to matched,
                "regex.first" to first,
                "regex.groups" to groups,
            ),
            layer = ExecutionLayer.NORMAL,
        )
    }

    fun regexReplace(component: RuleComponent): ActionOutcome {
        val text = component.stringParam("text")
        val pattern = component.stringParam("pattern")
        val replacement = component.stringParam("replacement")
        val scope = component.stringParam("scope").ifEmpty { "all" }
        val ignoreCase = component.stringParam("ignoreCase") == "on"
        if (pattern.isEmpty()) {
            return ActionOutcome(StepStatus.FAILURE, "正则表达式不能为空", layer = ExecutionLayer.NORMAL)
        }
        val regex = try {
            if (ignoreCase) Regex(pattern, RegexOption.IGNORE_CASE) else Regex(pattern)
        } catch (error: Exception) {
            return ActionOutcome(
                StepStatus.FAILURE,
                "正则表达式无效：${error.message.orEmpty()}",
                layer = ExecutionLayer.NORMAL,
            )
        }
        val result = try {
            if (scope == "first") {
                regex.replaceFirst(text, replacement)
            } else {
                regex.replace(text, replacement)
            }
        } catch (error: Exception) {
            return ActionOutcome(
                StepStatus.FAILURE,
                "正则替换失败：${error.message.orEmpty()}",
                layer = ExecutionLayer.NORMAL,
            )
        }
        val bounded = if (result.length > MAX_TEXT_LENGTH) result.take(MAX_TEXT_LENGTH) else result
        return ActionOutcome(
            status = StepStatus.SUCCESS,
            detail = "正则替换完成（${bounded.length} 字）",
            outputs = mapOf("regex.result" to bounded),
            layer = ExecutionLayer.NORMAL,
        )
    }

    fun textProcess(component: RuleComponent): ActionOutcome {
        val text = component.stringParam("text")
        val operation = component.stringParam("operation").ifEmpty { "trim" }
        val arg = component.stringParam("arg")
        val result = try {
            when (operation) {
                "trim" -> text.trim()
                "upper" -> text.uppercase()
                "lower" -> text.lowercase()
                "length" -> text.length.toString()
                "split_item" -> splitItem(text, arg)
                "substring" -> substringOf(text, arg)
                "url_encode" -> urlEncode(text)
                "url_decode" -> urlDecode(text)
                "b_encode" -> base64Encode(text.encodeToByteArray())
                "b_decode" -> base64Decode(text).decodeToString()
                "hash_sha" -> sha256Hex(text.encodeToByteArray())
                else -> return ActionOutcome(StepStatus.FAILURE, "未知文本处理操作：$operation", layer = ExecutionLayer.NORMAL)
            }
        } catch (error: IllegalArgumentException) {
            return ActionOutcome(StepStatus.FAILURE, error.message ?: "文本处理失败", layer = ExecutionLayer.NORMAL)
        }
        val bounded = if (result.length > MAX_TEXT_LENGTH) result.take(MAX_TEXT_LENGTH) else result
        return ActionOutcome(
            status = StepStatus.SUCCESS,
            detail = "文本处理完成：${bounded.take(60)}",
            outputs = mapOf("text.result" to bounded),
            layer = ExecutionLayer.NORMAL,
        )
    }

    private fun splitItem(text: String, arg: String): String {
        val sepIdx = arg.lastIndexOf(',')
        val delimiter = if (sepIdx > 0) arg.substring(0, sepIdx) else ","
        val index = (if (sepIdx >= 0) arg.substring(sepIdx + 1) else arg).trim().toIntOrNull()
            ?: throw IllegalArgumentException("按分隔符取值参数格式应为：分隔符,序号（从 0 开始）")
        val parts = if (delimiter.isEmpty()) text.map { it.toString() } else text.split(delimiter)
        val resolved = if (index < 0) parts.size + index else index
        return parts.getOrNull(resolved).orEmpty()
    }

    private fun substringOf(text: String, arg: String): String {
        val parts = arg.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }
        require(parts.isNotEmpty()) { "截取子串参数格式应为：起始位置 或 起始位置,结束位置" }
        val rawStart = parts[0].toIntOrNull() ?: throw IllegalArgumentException("起始位置必须是整数")
        val start = rawStart.coerceIn(0, text.length)
        val end = if (parts.size >= 2) {
            (parts[1].toIntOrNull() ?: throw IllegalArgumentException("结束位置必须是整数")).coerceIn(start, text.length)
        } else {
            text.length
        }
        return text.substring(start, end)
    }

    private fun urlEncode(input: String): String {
        val bytes = input.encodeToByteArray()
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            if ((c in 'a'.code..'z'.code) || (c in 'A'.code..'Z'.code) || (c in '0'.code..'9'.code) ||
                c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
            ) {
                sb.append(c.toChar())
            } else {
                sb.append('%')
                sb.append(HEX[c ushr 4])
                sb.append(HEX[c and 0x0F])
            }
        }
        return sb.toString()
    }

    private fun urlDecode(input: String): String {
        val out = ArrayList<Byte>(input.length)
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            when {
                ch == '+' -> {
                    out.add(' '.code.toByte())
                    i++
                }
                ch == '%' && i + 2 < input.length -> {
                    val hi = hexDigit(input[i + 1])
                    val lo = hexDigit(input[i + 2])
                    if (hi >= 0 && lo >= 0) {
                        out.add(((hi shl 4) or lo).toByte())
                        i += 3
                    } else {
                        out.add('%'.code.toByte())
                        i++
                    }
                }
                else -> {
                    for (b in ch.toString().encodeToByteArray()) out.add(b)
                    i++
                }
            }
        }
        return out.toByteArray().decodeToString()
    }

    private fun base64Encode(data: ByteArray): String {
        val out = StringBuilder(((data.size + 2) / 3) * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i++].toInt() and 0xFF
            val has1 = i < data.size
            val b1 = if (has1) data[i++].toInt() and 0xFF else 0
            val has2 = i < data.size
            val b2 = if (has2) data[i++].toInt() and 0xFF else 0
            out.append(B64[(b0 ushr 2) and 0x3F])
            out.append(B64[((b0 shl 4) or (b1 ushr 4)) and 0x3F])
            out.append(if (has1) B64[((b1 shl 2) or (b2 ushr 6)) and 0x3F] else '=')
            out.append(if (has2) B64[b2 and 0x3F] else '=')
        }
        return out.toString()
    }

    private fun base64Decode(raw: String): ByteArray {
        val clean = raw.filterNot { it.isWhitespace() }
        require(clean.length % 4 == 0) { "Base64 长度无效" }
        val out = ArrayList<Byte>((clean.length / 4) * 3)
        var i = 0
        while (i < clean.length) {
            val c0 = b64Index(clean[i])
            val c1 = b64Index(clean[i + 1])
            val p2 = clean[i + 2] == '='
            val p3 = clean[i + 3] == '='
            val c2 = if (p2) 0 else b64Index(clean[i + 2])
            val c3 = if (p3) 0 else b64Index(clean[i + 3])
            require(c0 >= 0 && c1 >= 0 && c2 >= 0 && c3 >= 0) { "Base64 包含非法字符" }
            out.add(((c0 shl 2) or (c1 ushr 4)).toByte())
            if (!p2) out.add((((c1 and 0x0F) shl 4) or (c2 ushr 2)).toByte())
            if (!p3) out.add((((c2 and 0x03) shl 6) or c3).toByte())
            i += 4
        }
        return out.toByteArray()
    }

    private fun b64Index(ch: Char): Int = when (ch) {
        in 'A'..'Z' -> ch - 'A'
        in 'a'..'z' -> ch - 'a' + 26
        in '0'..'9' -> ch - '0' + 52
        '+', '-' -> 62
        '/', '_' -> 63
        else -> -1
    }

    private fun hexDigit(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }

    private fun sha256Hex(message: ByteArray): String {
        val bitLen = message.size.toLong() * 8L
        val paddedLen = ((message.size + 9 + 63) / 64) * 64
        val padded = ByteArray(paddedLen)
        message.copyInto(padded)
        padded[message.size] = 0x80.toByte()
        for (i in 0 until 8) {
            padded[paddedLen - 1 - i] = ((bitLen ushr (i * 8)) and 0xFF).toByte()
        }
        var h0 = 0x6a09e667
        var h1 = 0xbb67ae85.toInt()
        var h2 = 0x3c6ef372
        var h3 = 0xa54ff53a.toInt()
        var h4 = 0x510e527f
        var h5 = 0x9b05688c.toInt()
        var h6 = 0x1f83d9ab
        var h7 = 0x5be0cd19
        val w = IntArray(64)
        var offset = 0
        while (offset < paddedLen) {
            for (i in 0 until 16) {
                val base = offset + i * 4
                w[i] = ((padded[base].toInt() and 0xFF) shl 24) or
                    ((padded[base + 1].toInt() and 0xFF) shl 16) or
                    ((padded[base + 2].toInt() and 0xFF) shl 8) or
                    (padded[base + 3].toInt() and 0xFF)
            }
            for (i in 16 until 64) {
                val s0 = w[i - 15].rotateRight(7) xor w[i - 15].rotateRight(18) xor (w[i - 15] ushr 3)
                val s1 = w[i - 2].rotateRight(17) xor w[i - 2].rotateRight(19) xor (w[i - 2] ushr 10)
                w[i] = w[i - 16] + s0 + w[i - 7] + s1
            }
            var a = h0
            var b = h1
            var c = h2
            var d = h3
            var e = h4
            var f = h5
            var g = h6
            var h = h7
            for (i in 0 until 64) {
                val s1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
                val ch = (e and f) xor (e.inv() and g)
                val temp1 = h + s1 + ch + SHA256_K[i] + w[i]
                val s0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
                val maj = (a and b) xor (a and c) xor (b and c)
                val temp2 = s0 + maj
                h = g; g = f; f = e; e = d + temp1
                d = c; c = b; b = a; a = temp1 + temp2
            }
            h0 += a; h1 += b; h2 += c; h3 += d
            h4 += e; h5 += f; h6 += g; h7 += h
            offset += 64
        }
        val words = intArrayOf(h0, h1, h2, h3, h4, h5, h6, h7)
        val sb = StringBuilder(64)
        for (word in words) {
            for (shift in 28 downTo 0 step 4) {
                sb.append(HEX_LOWER[(word ushr shift) and 0x0F])
            }
        }
        return sb.toString()
    }

    private fun RuleComponent.stringParam(key: String): String =
        (params[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private const val HEX = "0123456789ABCDEF"
    private const val HEX_LOWER = "0123456789abcdef"
    private const val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val SHA256_K = intArrayOf(
        0x428a2f98, 0x71374491, 0xb5c0fbcf.toInt(), 0xe9b5dba5.toInt(),
        0x3956c25b, 0x59f111f1, 0x923f82a4.toInt(), 0xab1c5ed5.toInt(),
        0xd807aa98.toInt(), 0x12835b01, 0x243185be, 0x550c7dc3,
        0x72be5d74, 0x80deb1fe.toInt(), 0x9bdc06a7.toInt(), 0xc19bf174.toInt(),
        0xe49b69c1.toInt(), 0xefbe4786.toInt(), 0x0fc19dc6, 0x240ca1cc,
        0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152.toInt(), 0xa831c66d.toInt(), 0xb00327c8.toInt(), 0xbf597fc7.toInt(),
        0xc6e00bf3.toInt(), 0xd5a79147.toInt(), 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
        0x650a7354, 0x766a0abb, 0x81c2c92e.toInt(), 0x92722c85.toInt(),
        0xa2bfe8a1.toInt(), 0xa81a664b.toInt(), 0xc24b8b70.toInt(), 0xc76c51a3.toInt(),
        0xd192e819.toInt(), 0xd6990624.toInt(), 0xf40e3585.toInt(), 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5,
        0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814.toInt(), 0x8cc70208.toInt(),
        0x90befffa.toInt(), 0xa4506ceb.toInt(), 0xbef9a3f7.toInt(), 0xc67178f2.toInt(),
    )
}
