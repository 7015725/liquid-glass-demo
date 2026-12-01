package com.flowglass.demo.ui

import android.Manifest
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * FG-EDIT-10: “填入当前位置” may only fill a cached fix while it is provably fresh. Age is
 * measured on the monotonic clock (`elapsedRealtimeNanos`), a stale cache must trigger exactly
 * one fresh request, and a failed request must reach the UI instead of silently filling the old
 * coordinates. A stale cache may only be adopted after a separate confirmation, so the core
 * result exposes its sample time instead of returning it as a current fix.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocationFreshnessTest {
    private lateinit var context: Context
    private lateinit var manager: LocationManager
    private val now = 10_000_000_000_000L

    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        context = app
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        manager = requireNotNull(context.getSystemService(LocationManager::class.java))
        shadowOf(manager).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
    }

    private fun fix(latitude: Double, longitude: Double, sampledAtNanos: Long) =
        Location(LocationManager.GPS_PROVIDER).apply {
            this.latitude = latitude
            this.longitude = longitude
            time = 1_700_000_000_000L + sampledAtNanos / 1_000_000L
            elapsedRealtimeNanos = sampledAtNanos
        }

    private fun cache(location: Location) {
        shadowOf(manager).setLastKnownLocation(LocationManager.GPS_PROVIDER, location)
    }

    @Test
    fun freshCachedFixIsFilledWithoutRequestingANewOne() {
        cache(fix(31.20, 121.50, now - 10_000_000_000L))
        var result: LocationFillResult? = null
        var requests = 0

        currentLocation(
            context,
            nowNanos = { now },
            requestCurrent = { _, callback -> requests += 1; callback(null) },
            onResult = { result = it },
        )

        val filled = result as? LocationFillResult.Current
        assertEquals("10 秒前的缓存仍可直接填入", 31.20, requireNotNull(filled).location.latitude, 1e-6)
        assertTrue("必须标记为缓存来源", filled.fromCache)
        assertEquals("新鲜缓存不应再发定位请求", 0, requests)
    }

    @Test
    fun staleCachedFixRequestsExactlyOneFreshLocation() {
        cache(fix(1.0, 2.0, now - 10 * 60 * 1_000_000_000L))
        val fresh = fix(31.20, 121.50, now)
        var result: LocationFillResult? = null
        var requests = 0

        currentLocation(
            context,
            nowNanos = { now },
            requestCurrent = { _, callback -> requests += 1; callback(fresh) },
            onResult = { result = it },
        )

        assertEquals("10 分钟前的缓存必须先请求一次新定位", 1, requests)
        val filled = result as? LocationFillResult.Current
        assertEquals("应填入新定位而不是旧缓存", 31.20, requireNotNull(filled).location.latitude, 1e-6)
        assertFalse("新定位不是缓存", filled.fromCache)
    }

    @Test
    fun staleCachedFixWithFailedRequestIsOfferedOnlyWithItsSampleTime() {
        val cached = fix(1.0, 2.0, now - 10 * 60 * 1_000_000_000L)
        cache(cached)
        var result: LocationFillResult? = null
        var requests = 0

        currentLocation(
            context,
            nowNanos = { now },
            requestCurrent = { _, callback -> requests += 1; callback(null) },
            onResult = { result = it },
        )

        assertEquals("请求失败也必须请求过一次", 1, requests)
        val stale = result as? LocationFillResult.StaleCache
        assertEquals("旧缓存不能在新定位失败后冒充当前位置", 1.0, requireNotNull(stale).location.latitude, 1e-6)
        assertEquals("过期缓存必须带上采样时间", cached.time, stale.sampledAtMillis)
        assertTrue("过期缓存必须带上单调时钟年龄", stale.ageMillis >= 10 * 60 * 1000L)
    }

    @Test
    fun androidCallbackNullFromTheRealRequestPathReachesTheUi() {
        var called = false
        var result: LocationFillResult? = null

        currentLocation(
            context,
            nowNanos = { now },
            onResult = { called = true; result = it },
        )
        assertFalse("定位超时前不应假装已有结果", called)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))

        assertTrue("Android 30+ 真实回调 null 也必须通知界面", called)
        assertSame("真实 null 回调必须明确回传不可用", LocationFillResult.Unavailable, result)
    }

    @Test
    fun noCacheAndNullCallbackStillReportsFailureToTheUi() {
        var called = false
        var result: LocationFillResult? = null
        var requests = 0

        currentLocation(
            context,
            nowNanos = { now },
            requestCurrent = { _, callback -> requests += 1; callback(null) },
            onResult = { called = true; result = it },
        )

        assertEquals("无缓存时必须请求一次定位", 1, requests)
        assertTrue("Android 30+ 回调 null 也必须通知界面", called)
        assertSame("无缓存且新定位失败时必须明确回传不可用", LocationFillResult.Unavailable, result)
    }
}
