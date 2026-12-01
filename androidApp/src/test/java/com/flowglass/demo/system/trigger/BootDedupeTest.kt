package com.flowglass.demo.system.trigger

import android.content.Context
import android.provider.Settings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BootDedupeTest {
    private fun app(bootCount: Int) = RuntimeEnvironment.getApplication().also {
        TriggerService.resetProcessBootClaimForTest()
        setBootCount(it, bootCount)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
    }

    private fun setBootCount(app: Context, value: Int) {
        assertTrue(Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, value))
    }

    private fun advanceClock(ms: Long) = ShadowSystemClock.advanceBy(Duration.ofMillis(ms))

    @Test
    fun theSameBootExecutionClaimsOnlyOnceEvenAfterAMinute() {
        val app = app(7)
        assertTrue("本次开机的第一次投递必须放行", TriggerService.claimBootEvent(app))
        advanceClock(60_000)
        assertFalse("同一次开机的第二次投递即使晚于 60 秒也必须拒绝", TriggerService.claimBootEvent(app))
    }

    @Test
    fun aNewBootExecutionCanClaimWithinTheOldMinuteWindow() {
        val app = app(7)
        assertTrue(TriggerService.claimBootEvent(app))
        advanceClock(10_000)
        setBootCount(app, 8)
        assertTrue("新启动代次必须放行，即使距上次不足一分钟", TriggerService.claimBootEvent(app))
    }

    @Test
    fun recreatingProcessStateDoesNotReopenTheSameBoot() {
        val app = app(17)
        assertTrue(TriggerService.claimBootEvent(app))
        // Drop only process state, retaining app-private persistent storage.
        TriggerService.resetProcessBootClaimForTest()
        advanceClock(90_000)
        assertFalse("同一次开机的持久认领不能因应用进程重建而丢失", TriggerService.claimBootEvent(app))
        setBootCount(app, 18)
        assertTrue("真正重启后必须恢复正常开机触发", TriggerService.claimBootEvent(app))
    }

    @Test
    fun unavailableBootCountDoesNotSuppressTheFirstDelivery() {
        val app = app(-1)
        assertTrue("读不到启动代次也不应丢失首次投递", TriggerService.claimBootEvent(app))
        assertFalse("缺少启动代次时同一进程仍然防重复", TriggerService.claimBootEvent(app))
    }
}
