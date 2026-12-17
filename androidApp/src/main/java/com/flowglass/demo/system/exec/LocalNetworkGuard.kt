package com.flowglass.demo.system.exec

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.Manifest
import java.net.URI

/**
 * Pure host classifier + Android 17+ local-network permission diagnostics.
 * No DNS or network access is performed here.
 */
internal object LocalNetworkGuard {
    const val PERMISSION_HINT = "无法访问本地网络：请在「权限管理 → 本地网络」授权后重试"

    fun isPrivateOrLocalHost(rawHost: String): Boolean {
        var host = rawHost.trim().trim('[', ']').lowercase().trimEnd('.')
        if (host.isEmpty()) return false
        if (host == "localhost" || host.endsWith(".local") || host.endsWith(".localhost")) return true
        if (host == "::1" || host == "0:0:0:0:0:0:0:1") return true
        if (':' in host) {
            val mapped = Regex("^::ffff:(\\d{1,3}(?:\\.\\d{1,3}){3})$").matchEntire(host)
            if (mapped != null) return isPrivateOrLocalHost(mapped.groupValues[1])
            val first = host.substringBefore(':').substringBefore('%')
            val group = first.toIntOrNull(16) ?: return false
            return (group and 0xFFC0) == 0xFE80 || (group and 0xFE00) == 0xFC00
        }
        val parts = host.split('.')
        if (parts.size != 4 || parts.any { it.isEmpty() || it.any { ch -> !ch.isDigit() } }) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        val a = octets[0]
        val b = octets[1]
        return when {
            a == 0 || a == 10 || a == 127 -> true
            a == 192 && b == 168 -> true
            a == 172 && b in 16..31 -> true
            a == 169 && b == 254 -> true
            a == 100 && b in 64..127 -> true
            else -> false
        }
    }

    fun hostOf(url: String): String? = runCatching { URI(url).host }.getOrNull()

    @SuppressLint("InlinedApi")
    fun hasLocalNetworkPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 37 ||
            context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED

    fun needsLocalNetworkPermission(context: Context, host: String?, sdkInt: Int = Build.VERSION.SDK_INT): Boolean {
        if (sdkInt < 37 || host.isNullOrBlank() || !isPrivateOrLocalHost(host)) return false
        return !hasLocalNetworkPermission(context)
    }
}
