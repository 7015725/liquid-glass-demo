package com.flowglass.demo.system

import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build

/** API 31+ WifiInfo access via ConnectivityManager, with legacy WifiManager fallback. */
internal object WifiCompat {
    @Suppress("DEPRECATION")
    fun currentInfo(context: Context, wifiManager: WifiManager? = null): WifiInfo? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val connectivity = runCatching {
                context.getSystemService(ConnectivityManager::class.java)
            }.getOrNull()
            val info = runCatching {
                val network = connectivity?.activeNetwork
                val capabilities = network?.let { connectivity?.getNetworkCapabilities(it) }
                capabilities?.transportInfo as? WifiInfo
            }.getOrNull()
            if (info != null) return info
        }
        val manager = wifiManager ?: runCatching { context.getSystemService(WifiManager::class.java) }.getOrNull()
        return runCatching { manager?.connectionInfo }.getOrNull()
    }

    fun cleanSsid(raw: String?): String? {
        val ssid = raw?.trim()?.removeSurrounding("\"")
        return ssid?.takeIf {
            it.isNotEmpty() && it != WifiManager.UNKNOWN_SSID && !it.contains("unknown", ignoreCase = true)
        }
    }

    fun ssid(context: Context, wifiManager: WifiManager? = null): String? =
        cleanSsid(currentInfo(context, wifiManager)?.ssid)
}
