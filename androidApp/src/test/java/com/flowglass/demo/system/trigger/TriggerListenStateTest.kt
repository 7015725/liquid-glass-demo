package com.flowglass.demo.system.trigger

import android.app.Application
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.Ic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TriggerListenStateTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val cmd = Cmd(
        id = 88_101,
        auto = true,
        ic = Ic.Bolt,
        title = "亮屏测试",
        desc = "",
        enabled = true,
        triggers = listOf(CommandItem(88_102, "亮屏", "", Ic.Bolt, "trigger.screen_on")),
        actions = listOf(CommandItem(88_103, "延时", "100 毫秒", Ic.Bolt, "action.delay")),
    )

    @Before
    fun reset() = TriggerStatus.reset()

    @After
    fun cleanup() = TriggerStatus.reset()

    @Test
    fun onlyTheEngineSwitchOffIsReportedAsPaused() {
        TriggerStatus.serviceActive = true
        TriggerStatus.listeningRuleIds = setOf(cmd.id)
        assertEquals(RuleListenState.PAUSED, cmd.listenState(false, app))
    }

    @Test
    fun anEnabledEngineWithoutItsServiceReportsTheMissingService() {
        assertEquals("监听服务未启动", cmd.listenState(true, app).label)
    }

    @Test
    fun anInFlightServiceStartDoesNotReportTheServiceAsMissing() {
        TriggerStatus.markServiceStarting()
        assertEquals(RuleListenState.STARTING, cmd.listenState(true, app))
    }

    @Test
    fun anActiveServiceWithoutTheRuleDoesNotReportTheEngineAsPaused() {
        TriggerStatus.serviceActive = true
        assertEquals("尚未监听", cmd.listenState(true, app).label)
    }

    @Test
    fun anAppOwnedRegisteredRuleStillReportsListening() {
        TriggerStatus.serviceActive = true
        TriggerStatus.listeningRuleIds = setOf(cmd.id)
        assertEquals(RuleListenState.LISTENING, cmd.listenState(true, app))
    }
}
