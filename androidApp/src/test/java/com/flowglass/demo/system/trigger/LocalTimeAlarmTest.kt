package com.flowglass.demo.system.trigger

import android.app.AlarmManager
import android.content.Intent
import android.os.Looper
import com.flowglass.demo.ui.AppState
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.Ic
import com.flowglass.engine.trigger.TriggerBinding
import com.flowglass.engine.trigger.TriggerComponent
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.TriggerSchedule
import com.flowglass.engine.trigger.TriggerSource
import com.flowglass.engine.trigger.TriggerTypes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicLong

/**
 * 本地定时必须以“目标日期的本地时间 + 时区规则”为准，而不是排程那一刻的固定偏移。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocalTimeAlarmTest {
    private fun app() = RuntimeEnvironment.getApplication()

    private fun binding(time: String = "08:00", days: String? = "1,2,3,4,5,6,7"): TriggerBinding {
        val params = mutableMapOf<String, kotlinx.serialization.json.JsonElement>(
            "time" to JsonPrimitive(time),
        )
        if (days != null) params["days"] = JsonPrimitive(days)
        val component = TriggerComponent(
            typeId = TriggerTypes.TIME,
            name = "定时",
            params = params,
        )
        val rule = TriggerRule(
            id = "rule-1",
            cmdId = 1L,
            name = "早上提醒",
            enabled = true,
            triggers = listOf(component),
        )
        return TriggerBinding(rule, 0, component, TriggerSource.TIME)
    }

    private fun alarmManager(context: android.content.Context): AlarmManager =
        context.getSystemService(AlarmManager::class.java)

    private fun nextAlarm(context: android.content.Context) =
        shadowOf(alarmManager(context)).peekNextScheduledAlarm()

    private fun await(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        // Robolectric 的 System.currentTimeMillis 不随真实时间前进，不能拿它做超时；
        // 固定轮数保证基线上“永不变更”的条件也能在有限时间内失败而不是挂住测试。
        val iterations = (timeoutMs / 10).toInt()
        repeat(iterations) {
            if (condition()) return
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Test
    fun aDstBoundaryUsesTheTargetDatesOffset() {
        val zone = ZoneId.of("America/New_York")
        // 2027-11-06 12:00 EDT；次日 02:00 回拨，08:00 已属 EST（UTC-5）。
        val now = ZonedDateTime.of(2027, 11, 6, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        val context = app()
        val scheduler = AlarmScheduler(context, clock = { now }, zone = { zone })

        assertTrue("合法的时间参数必须能排程", scheduler.scheduleNext(binding(), exact = true))

        val alarm = nextAlarm(context)
        assertNotNull("排程后必须出现一枚闹钟", alarm)
        val expected = ZonedDateTime.of(2027, 11, 7, 8, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(
            "跨夏令时的下一次提醒必须使用目标日期（EST）的偏移，而不是排程时的 EDT",
            expected,
            alarm!!.triggerAtTime,
        )
        val local = TriggerSchedule.localTime(alarm.triggerAtTime, -5 * 60)
        assertEquals("闹钟应对应目标日的本地 08:00", "08:00", local)
    }

    @Test
    fun fixedWindowSchedulesTheConfiguredInstantInsideTheWindow() {
        val zone = ZoneId.of("Asia/Shanghai")
        val now = ZonedDateTime.of(2027, 2, 1, 10, 0, 0, 0, zone).toInstant().toEpochMilli()
        val context = app()
        val scheduler = AlarmScheduler(context, clock = { now }, zone = { zone })
        val component = TriggerComponent(
            typeId = TriggerTypes.TIME_FIXED,
            name = "时段内定时",
            params = mapOf(
                "start" to JsonPrimitive("08:00"),
                "end" to JsonPrimitive("18:00"),
                "time" to JsonPrimitive("12:00"),
                "days" to JsonPrimitive("1,2,3,4,5,6,7"),
            ),
        )
        val rule = TriggerRule("fixed", 1L, "fixed", true, triggers = listOf(component))

        assertTrue(scheduler.scheduleNext(TriggerBinding(rule, 0, component, TriggerSource.TIME), exact = true))
        val alarm = nextAlarm(context)
        assertNotNull(alarm)
        assertEquals(
            ZonedDateTime.of(2027, 2, 1, 12, 0, 0, 0, zone).toInstant().toEpochMilli(),
            alarm!!.triggerAtTime,
        )
    }

    @Test
    fun randomWindowSchedulesInsideTheRemainingWindow() {
        val zone = ZoneId.of("Asia/Shanghai")
        val now = ZonedDateTime.of(2027, 2, 1, 10, 0, 0, 0, zone).toInstant().toEpochMilli()
        val context = app()
        val scheduler = AlarmScheduler(context, clock = { now }, zone = { zone }, random = { 0.5 })
        val component = TriggerComponent(
            typeId = TriggerTypes.TIME_RANDOM,
            name = "时段内随机",
            params = mapOf(
                "start" to JsonPrimitive("08:00"),
                "end" to JsonPrimitive("12:00"),
                "days" to JsonPrimitive("1,2,3,4,5,6,7"),
            ),
        )
        val rule = TriggerRule("random", 1L, "random", true, triggers = listOf(component))

        assertTrue(scheduler.scheduleNext(TriggerBinding(rule, 0, component, TriggerSource.TIME), exact = true))
        val alarm = nextAlarm(context)
        assertNotNull(alarm)
        val at = Instant.ofEpochMilli(alarm!!.triggerAtTime).atZone(zone)
        assertTrue("随机时刻必须晚于当前时间", at.isAfter(Instant.ofEpochMilli(now).atZone(zone)))
        assertTrue("随机时刻不能越过窗口结束", !at.isAfter(ZonedDateTime.of(2027, 2, 1, 12, 0, 0, 0, zone)))
    }

    @Test
    fun aSingleArmIsRememberedSoCancelAllCanFindIt() {
        val context = app()
        context.getSharedPreferences("trigger_alarms", 0).edit().clear().commit()
        val scheduler = AlarmScheduler(context, clock = { 1_700_000_000_000L })
        val binding = binding()
        assertTrue(scheduler.scheduleNext(binding, exact = true))
        val remembered = context.getSharedPreferences("trigger_alarms", 0)
            .getStringSet("scheduled", emptySet()).orEmpty()
        assertTrue("单次续排也必须记住 key；实际=$remembered", binding.key in remembered)
    }

    @Test
    fun aRejectedColdStartRearmsTheNextOccurrence() {
        val context = app()
        context.getSharedPreferences("trigger_alarms", 0).edit().clear().commit()
        val rule = binding().rule
        assertTrue(
            "冷启动被拒后必须能从持久化规则续排下一次",
            rescheduleTimeRule(context, rule, 0, exact = true),
        )
        assertNotNull("续排后必须存在下一次闹钟", nextAlarm(context))
    }

    @Test
    fun aTimezoneBroadcastRearmsAtTheNewLocalTime() = verifyClockBroadcast(
        Intent.ACTION_TIMEZONE_CHANGED,
        changeClock = { TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo")) },
    )

    @Test
    fun aManualTimeBroadcastRearmsEvenWhenTheZoneDoesNotChange() = verifyClockBroadcast(
        Intent.ACTION_TIME_CHANGED,
        changeClock = { it.addAndGet(172_800_000L) },
    )

    private fun verifyClockBroadcast(action: String, changeClock: (AtomicLong) -> Unit) {
        val context = app()
        val original = TimeZone.getDefault()
        val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
        val state = AppState().apply {
            setEngineRunning(true)
            autoCmds.add(
                Cmd(
                    id = 1L, auto = true, ic = Ic.Timer, title = "早上提醒", desc = "",
                    triggers = listOf(CommandItem(11L, "定时", "08:00|1,2,3,4,5,6,7", Ic.Timer, "trigger.time")),
                    actions = listOf(CommandItem(12L, "提示", "ok", Ic.Message, "action.toast")),
                    enabled = true,
                ),
            )
        }
        // Only a time rule is installed; a separate system-broadcast rule must not be required.
        val clock = AtomicLong(Instant.parse("2027-02-01T17:00:00Z").toEpochMilli())
        val host = TriggerHost(context, state, scope, onStatus = { _, _ -> }, onShouldStop = {}, alarmClock = clock::get)
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
            host.start()
            await { nextAlarm(context) != null }
            val firstAlarm = nextAlarm(context)
            assertNotNull("时间规则必须先成功排程", firstAlarm)
            val first = firstAlarm!!.triggerAtTime
            changeClock(clock)
            context.sendBroadcast(Intent(action))
            await { nextAlarm(context)?.triggerAtTime?.let { it != first } == true }

            val second = requireNotNull(nextAlarm(context)).triggerAtTime
            val expectedZone = ZoneId.systemDefault()
            val now = Instant.ofEpochMilli(clock.get()).atZone(expectedZone)
            val today = now.toLocalDate().atTime(8, 0).atZone(expectedZone)
            val expected = if (today.isAfter(now)) today else today.plusDays(1)
            assertEquals("$action 必须按新的本地时钟重设原闹钟", expected.toInstant().toEpochMilli(), second)
        } finally {
            host.stop(cancelAlarms = true)
            await { nextAlarm(context) == null }
            scope.cancel()
            TimeZone.setDefault(original)
            TriggerStatus.reset()
        }
    }
}
