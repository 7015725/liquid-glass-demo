package com.flowglass.demo.system

import android.content.Context
import com.flowglass.demo.system.a11y.A11yKeepAliveSettings
import com.flowglass.demo.system.a11y.A11yWatchdog
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * FG-EV-06：应用内无障碍巡查的寿命只由“仍有勾选目标”决定。普通前台保活服务只是
 * 触发/承载巡查的入口之一；关闭它不能取消仍在为勾选目标工作的巡查，最后一个目标
 * 取消后才允许巡查结束。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class A11yWatchdogLifetimeTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun reset() {
        A11yWatchdog.stop()
        prefs().edit().clear().commit()
    }

    @After
    fun cleanup() {
        A11yWatchdog.stop()
        prefs().edit().clear().commit()
    }

    private fun prefs() = app.getSharedPreferences("a11y_keepalive", Context.MODE_PRIVATE)

    private fun checkSelfTarget() {
        A11yKeepAliveSettings.setTargets(app, setOf(A11yKeepAliveSettings.selfComponent(app)))
    }

    private fun ordinaryKeepAlive() = Robolectric.buildService(KeepAliveService::class.java)
        .create()
        .startCommand(0, 0)

    @Test
    fun closingTheOrdinaryKeepAliveKeepsThePatrolForStillCheckedTargets() {
        checkSelfTarget()
        assertTrue("前提：无障碍保活仍有勾选目标", A11yKeepAliveSettings.targets(app).isNotEmpty())

        val keepAlive = ordinaryKeepAlive()
        assertTrue("有勾选目标时巡查应在运行", A11yWatchdog.isRunning)

        keepAlive.destroy()

        assertTrue(
            "只关闭普通前台保活时，仍有勾选目标的无障碍巡查不得停止",
            A11yWatchdog.isRunning,
        )
    }

    @Test
    fun removingTheLastCheckedTargetStopsThePatrol() {
        checkSelfTarget()
        val keepAlive = ordinaryKeepAlive()
        assertTrue("有勾选目标时巡查应在运行", A11yWatchdog.isRunning)

        A11yKeepAliveSettings.setTargets(app, emptySet())

        assertFalse("所有目标都取消后巡查必须停止", A11yWatchdog.isRunning)
        // The ordinary service is still alive; its later teardown must not resurrect anything.
        keepAlive.destroy()
        assertFalse("没有目标时巡查不得随服务销毁重新出现", A11yWatchdog.isRunning)
    }

    @Test
    fun anOrdinaryKeepAliveWithoutTargetsNeverStartsThePatrol() {
        A11yKeepAliveSettings.setTargets(app, emptySet())
        assertFalse("没有目标时不应有巡查", A11yWatchdog.isRunning)

        ordinaryKeepAlive()

        assertFalse("没有勾选目标时，普通保活服务不应启动无障碍巡查", A11yWatchdog.isRunning)
    }
}
