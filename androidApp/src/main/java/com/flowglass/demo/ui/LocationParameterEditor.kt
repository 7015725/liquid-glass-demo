package com.flowglass.demo.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.flowglass.engine.ComponentMeta
import com.flowglass.engine.ParameterCodec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A cached fix older than this is not treated as the current position. */
internal const val LOCATION_CACHE_FRESH_NANOS = 2 * 60 * 1_000_000_000L

/**
 * Location trigger editor. Coordinates stay in the canonical `纬度,经度` text parameter so old
 * rules and manual editing remain readable; the radius is an integer in metres.
 */
@Composable
internal fun LocationParameterEditor(
    meta: ComponentMeta,
    item: CommandItem,
    onParameter: (String) -> Unit,
    onDone: () -> Unit,
    showDone: Boolean = true,
) {
    var fields by remember(item.id) { mutableStateOf(ParameterForm.fields(meta, item.parameter)) }
    var error by remember(item.id) { mutableStateOf<String?>(null) }
    var locationMessage by remember(item.id) { mutableStateOf<String?>(null) }
    var staleLocation by remember(item.id) { mutableStateOf<Location?>(null) }
    val context = LocalContext.current

    fun update(key: String, value: String) {
        val next = fields + (key to value)
        fields = next
        ParameterForm.compose(meta, next)
            .onSuccess { onParameter(it); error = null }
            .onFailure { error = it.message?.replace('\n', ' ')?.take(120) }
    }

    meta.params.forEach { spec ->
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            T(ParameterForm.fieldLabel(spec), Type.BodySm, FontWeight.SemiBold)
            ParameterTextField(fields[spec.key].orEmpty(), "param-${spec.key}") { update(spec.key, it) }
            if (spec.hint.isNotBlank()) T(spec.hint, Type.Caption, color = C.OnSurfaceVar, lineHeight = LineHeight.Label)
        }
    }

    CurrentLocationButton { result ->
        when (result) {
            is LocationFillResult.Current -> {
                staleLocation = null
                val text = "${result.location.latitude},${result.location.longitude}"
                locationMessage = if (result.fromCache) "已填入缓存中的当前位置：$text"
                else "已填入当前位置：$text"
                update("location", text)
            }
            is LocationFillResult.StaleCache -> {
                staleLocation = result.location
                locationMessage = "未能获取新定位。上次位置采样于 ${locationSampleLabel(result.sampledAtMillis)}" +
                    "（${result.ageMillis / 60_000} 分钟前）；如仍要使用，请单独确认。"
            }
            LocationFillResult.Unavailable -> {
                staleLocation = null
                locationMessage = "无法读取当前位置，请检查定位权限和定位开关"
            }
        }
    }
    locationMessage?.let { T(it, Type.Caption, color = C.OnSurfaceVar, lineHeight = LineHeight.Label) }
    staleLocation?.let { cached ->
        EditorPill("使用上次位置（${locationSampleLabel(cached.time)}）", "使用上次位置") {
            val text = "${cached.latitude},${cached.longitude}"
            locationMessage = "已填入上次位置：$text（采样于 ${locationSampleLabel(cached.time)}）"
            staleLocation = null
            update("location", text)
        }
    }
    error?.let { T("参数无效：$it", Type.Caption, color = C.Bad) }
    if (showDone) EditorPill("完成", "完成", action = onDone)
}

@Composable
private fun CurrentLocationButton(onResult: (LocationFillResult) -> Unit) {
    val context = LocalContext.current
    EditorPill("填入当前位置", "填入当前位置") {
        currentLocation(context, onResult = onResult)
    }
}

/**
 * Result of “填入当前位置”. A stale cache is not a current fix: the UI must show its sample
 * time and ask for a separate confirmation before writing it into the parameter.
 */
internal sealed class LocationFillResult {
    data class Current(val location: Location, val fromCache: Boolean) : LocationFillResult()
    data class StaleCache(
        val location: Location,
        val sampledAtMillis: Long,
        val ageMillis: Long,
    ) : LocationFillResult()
    data object Unavailable : LocationFillResult()
}

/**
 * Fill the location parameter with a fresh fix. A cached fix is used directly only while its
 * age on the monotonic clock is within [LOCATION_CACHE_FRESH_NANOS]; otherwise exactly one new
 * fix is requested. If that request fails, any expired cache is returned as [LocationFillResult.StaleCache]
 * so the UI can show its sample time and require a separate confirmation. A null callback is
 * always surfaced as [LocationFillResult.Unavailable], never silently ignored.
 */
internal fun currentLocation(
    context: Context,
    nowNanos: () -> Long = { SystemClock.elapsedRealtimeNanos() },
    requestCurrent: ((String, (Location?) -> Unit) -> Unit)? = null,
    onResult: (LocationFillResult) -> Unit,
) {
    if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
        context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
        onResult(LocationFillResult.Unavailable)
        return
    }
    val manager = context.getSystemService(LocationManager::class.java)
    if (manager == null) {
        onResult(LocationFillResult.Unavailable)
        return
    }
    val providers = listOf(
        LocationManager.NETWORK_PROVIDER,
        LocationManager.GPS_PROVIDER,
        LocationManager.PASSIVE_PROVIDER,
    ).filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
    val provider = providers.firstOrNull()
    if (provider == null) {
        onResult(LocationFillResult.Unavailable)
        return
    }
    val last = providers.mapNotNull { candidate ->
        runCatching { manager.getLastKnownLocation(candidate) }.getOrNull()
    }.maxByOrNull { it.elapsedRealtimeNanos }
    val now = nowNanos()
    if (last != null && cachedAgeNanos(last, now) in 0..LOCATION_CACHE_FRESH_NANOS) {
        onResult(LocationFillResult.Current(last, fromCache = true))
        return
    }
    val request = requestCurrent ?: { selected, callback ->
        requestCurrentLocation(context, manager, selected, callback)
    }
    request(provider) { fresh ->
        if (fresh != null) {
            onResult(LocationFillResult.Current(fresh, fromCache = false))
        } else if (last != null) {
            val ageMillis = cachedAgeNanos(last, nowNanos()).coerceAtLeast(0L) / 1_000_000L
            onResult(LocationFillResult.StaleCache(last, last.time, ageMillis))
        } else {
            onResult(LocationFillResult.Unavailable)
        }
    }
}

private fun cachedAgeNanos(location: Location, nowNanos: Long): Long {
    val sampledAt = location.elapsedRealtimeNanos
    // A location without a monotonic timestamp cannot be proven fresh.
    if (sampledAt <= 0L) return Long.MAX_VALUE
    return nowNanos - sampledAt
}

private fun requestCurrentLocation(
    context: Context,
    manager: LocationManager,
    provider: String,
    onResult: (Location?) -> Unit,
) {
    var delivered = false
    fun deliver(location: Location?) {
        if (delivered) return
        delivered = true
        onResult(location)
    }
    val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) = deliver(location)
        @Deprecated("Deprecated in API 29")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) = deliver(null)
    }
    try {
        if (Build.VERSION.SDK_INT >= 30) {
            manager.getCurrentLocation(
                provider, null, context.mainExecutor,
            ) { location -> deliver(location) }
        } else {
            @Suppress("DEPRECATION")
            manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
        }
    } catch (_: SecurityException) {
        deliver(null)
    } catch (_: IllegalArgumentException) {
        deliver(null)
    }
}

/** Wall-clock label for a cached sample; freshness itself is judged on the monotonic clock. */
internal fun locationSampleLabel(sampledAtMillis: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(sampledAtMillis))
