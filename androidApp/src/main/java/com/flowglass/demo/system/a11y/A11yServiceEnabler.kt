package com.flowglass.demo.system.a11y

/**
 * Turns one declared accessibility service on through root.
 *
 * Android 13+ blocks the Settings toggle for sideloaded apps ("restricted settings"), and an app
 * installed from a chat client is reinstalled as sideloaded on every update, so the block returns
 * each time. The block is the `ACCESS_RESTRICTED_SETTINGS` appop; while it is not allow the
 * framework (or the vendor's security component) drops the component even after a root write,
 * which is why the script clears the appop for the component's own package first and re-reads it.
 *
 * Used both for this app's own service and for the other services in 无障碍管理: the root layer
 * writes exactly what the system Settings toggle writes.
 *
 * The script never trusts itself: it uses absolute paths (the privileged shell may not inherit a
 * PATH that resolves `settings`/`appops`) and re-reads both values afterwards, so a silent failure
 * cannot be reported as success.
 */
internal object A11yServiceEnabler {

    /** What happened to the "restricted settings" appop; older ROMs do not have it at all. */
    enum class Restricted { ALREADY, UNLOCKED, FAILED, UNAVAILABLE }

    sealed interface Result {
        val restricted: Restricted
        data class Enabled(override val restricted: Restricted) : Result
        data class Already(override val restricted: Restricted) : Result
        data class Failed(
            val verdict: String,
            val detail: String,
            override val restricted: Restricted,
        ) : Result
    }

    fun enableScript(
        component: String,
        packageName: String = component.substringBefore('/'),
    ): String = """
        S=/system/bin/settings
        A=/system/bin/appops
        C='$component'
        P='$packageName'
        [ -x "${'$'}S" ] || { echo 'no_settings_binary'; exit 3; }
        [ -x "${'$'}A" ] || A=${'$'}(command -v appops 2>/dev/null)

        # 1) 放行「受限设置」：Android 13+ 会把侧载包的 ACCESS_RESTRICTED_SETTINGS 置成
        #    deny/ignore/default，此时即使 root 写进 enabled_accessibility_services，系统
        #    （或厂商安全组件）也会把它丢掉。
        r=unavailable
        if [ -n "${'$'}A" ]; then
          op=${'$'}("${'$'}A" get "${'$'}P" ACCESS_RESTRICTED_SETTINGS 2>&1)
          # 只有读到「显式 allow」才算已放行：`appops get` 对没有记录的 op 只打印
          # “No operations. / Default mode: allow”，那不能证明侧载包没被拦，仍按需写一次。
          case "${'$'}op" in
            *ACCESS_RESTRICTED_SETTINGS*allow*|*access_restricted_settings*allow*) r=already ;;
            *nknown*|*not*found*) r=unavailable ;;
            *)
              "${'$'}A" set "${'$'}P" ACCESS_RESTRICTED_SETTINGS allow >/dev/null 2>&1
              opnow=${'$'}("${'$'}A" get "${'$'}P" ACCESS_RESTRICTED_SETTINGS 2>&1)
              case "${'$'}opnow" in *allow*) r=unlocked ;; *) r=failed ;; esac
              ;;
          esac
        fi

        # 2) 幂等写入启用列表：保留已有条目，只追加目标组件。
        cur=${'$'}("${'$'}S" get secure enabled_accessibility_services 2>/dev/null) || { echo "get_failed|${'$'}r|get_error"; exit 4; }
        [ "${'$'}cur" = "null" ] && cur=""
        case ":${'$'}cur:" in
          *":${'$'}C:"*) echo "already|${'$'}r"; exit 0 ;;
        esac
        out=${'$'}("${'$'}S" put secure enabled_accessibility_services "${'$'}{cur:+${'$'}cur:}${'$'}C" 2>&1) || { echo "put_failed|${'$'}r|${'$'}{out:-no_output}"; exit 4; }
        mout=${'$'}("${'$'}S" put secure accessibility_enabled 1 2>&1) || { echo "master_failed|${'$'}r|${'$'}{mout:-no_output}"; exit 5; }

        # 3) 回读验证：值没留住就不算成功。
        after=${'$'}("${'$'}S" get secure enabled_accessibility_services 2>&1)
        case ":${'$'}after:" in
          *":${'$'}C:"*) echo "enabled|${'$'}r" ;;
          *) echo "verify_failed|${'$'}r|${'$'}after" ;;
        esac
    """.trimIndent()

    suspend fun enable(runner: A11yKsuModuleRunner, component: String): Result {
        val result = runner.run(enableScript(component))
        val line = result.output.lineSequence().lastOrNull { it.isNotBlank() }.orEmpty()
        val parsed = parse(line)
        if (result.exitCode == 0) return parsed
        val stderr = result.stderr.trim().takeIf { it.isNotEmpty() }?.let { " / $it" }.orEmpty()
        if (line.isBlank()) {
            return Result.Failed(
                verdict = "exit=${result.exitCode}",
                detail = stderr.trimStart(' ', '/').ifBlank { "no_output" },
                restricted = parsed.restricted,
            )
        }
        return when (parsed) {
            is Result.Failed -> parsed.copy(
                detail = (parsed.detail + stderr).ifBlank { "no_output" },
            )
            else -> Result.Failed(
                verdict = "exit=${result.exitCode}",
                detail = stderr.trimStart(' ', '/').ifBlank { "no_output" },
                restricted = parsed.restricted,
            )
        }
    }

    /** Verdict line is `verdict|restricted[|detail]`; the detail may itself contain colons. */
    internal fun parse(line: String): Result {
        val parts = line.split('|', limit = 3)
        val restricted = when (parts.getOrNull(1)?.trim()) {
            "already" -> Restricted.ALREADY
            "unlocked" -> Restricted.UNLOCKED
            "failed" -> Restricted.FAILED
            else -> Restricted.UNAVAILABLE
        }
        val verdict = parts.first().trim()
        val detail = parts.getOrNull(2)?.trim().orEmpty()
        return when (verdict) {
            "enabled" -> Result.Enabled(restricted)
            "already" -> Result.Already(restricted)
            "" -> Result.Failed("empty_output", detail, restricted)
            else -> Result.Failed(verdict, detail, restricted)
        }
    }

    fun describe(result: Result): String = when (result) {
        is Result.Enabled -> "已启用，回列表可勾选保活" + result.restricted.note()
        is Result.Already -> "系统里已经是启用状态" + result.restricted.note()
        is Result.Failed -> when (result.verdict) {
            "verify_failed" -> when (result.restricted) {
                Restricted.FAILED ->
                    "写入被系统丢弃：「受限设置」没能放行，请到该应用的 应用信息 → 右上角 ⋮ → 允许受限制的设置 手动放行后再试"
                Restricted.UNAVAILABLE ->
                    "写入被系统丢弃：本机没有可用的「受限设置」开关，可能是厂商组件拦截，请到系统无障碍设置里手动确认一次"
                else ->
                    "写入被系统丢弃：受限设置已放行，但系统仍拒绝了这个组件（厂商安全组件拦截，请到系统无障碍设置里手动确认一次）"
            }
            else -> "失败：${result.verdict}" +
                result.detail.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
        }
    }

    private fun Restricted.note(): String = when (this) {
        Restricted.UNLOCKED -> "；已放行「受限设置」"
        Restricted.ALREADY -> "；「受限设置」原本已放行"
        Restricted.FAILED -> "；但「受限设置」没能放行"
        Restricted.UNAVAILABLE -> ""
    }
}
