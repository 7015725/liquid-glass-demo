package com.flowglass.demo.system.trigger

import android.app.Application
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RootForegroundWatcherTest {
    @Test
    fun parsesTheTopResumedActivityWithCloneUser() {
        val output = """
            ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)
              Stack #0:
                topResumedActivity=ActivityRecord{1a2b3c u999 com.example.clone/.MainActivity t42}
                mResumedActivity: ActivityRecord{1a2b3c u999 com.example.clone/.MainActivity t42}
        """.trimIndent()

        assertEquals(
            ForegroundApp("com.example.clone", 999),
            RootForegroundWatcher.parseForeground(output),
        )
    }

    @Test
    fun fallsBackToResumedActivityAndMainUser() {
        val output = """
            mResumedActivity: ActivityRecord{abc u0 com.example.main/.Home t1}
        """.trimIndent()

        assertEquals(
            ForegroundApp("com.example.main", 0),
            RootForegroundWatcher.parseForeground(output),
        )
    }

    @Test
    fun ignoresOutputWithoutAnActivityRecord() {
        assertNull(RootForegroundWatcher.parseForeground("No activities"))
    }

    @Test
    fun aWatcherStartedBeforeTheRootGrantKeepsRetrying() = runTest {
        val app = RuntimeEnvironment.getApplication()
        var granted = false
        val emitted = mutableListOf<String>()
        val watcher = RootForegroundWatcher(
            context = app,
            scope = this,
            emit = { _, source, data ->
                if (source == TriggerSource.APP) emitted += data["app"].orEmpty()
            },
            screenOn = { true },
            dump = {
                if (granted) "topResumedActivity=ActivityRecord{123 u10 com.clone.app/.MainActivity t42}"
                else null
            },
        )

        watcher.start { true }
        advanceTimeBy(65_000)
        assertTrue("无授权时不应产生事件", emitted.isEmpty())

        granted = true
        advanceTimeBy(65_000)
        assertEquals(listOf("com.clone.app@10"), emitted)
        watcher.stop()
    }

    @Test
    fun aReturnToTheSameCloneAfterAMainUserAppEmitsAgain() = runTest {
        val app = RuntimeEnvironment.getApplication()
        val dumps = listOf(
            "topResumedActivity=ActivityRecord{1 u10 com.example.clone/.MainActivity t1}",
            "topResumedActivity=ActivityRecord{2 u0 com.example.main/.Home t2}",
            "topResumedActivity=ActivityRecord{3 u10 com.example.clone/.MainActivity t3}",
        )
        var index = 0
        val emitted = mutableListOf<String>()
        val watcher = RootForegroundWatcher(
            context = app,
            scope = this,
            emit = { _, source, data ->
                if (source == TriggerSource.APP) emitted += data["app"].orEmpty()
            },
            screenOn = { true },
            dump = { dumps.getOrNull(index++) },
        )

        watcher.start { true }
        try {
            advanceTimeBy(10_000)
            assertEquals(
                "分身 A → 主用户应用 B → 同一分身 A，第二次进入必须再次上报",
                listOf("com.example.clone@10", "com.example.clone@10"),
                emitted,
            )
        } finally {
            watcher.stop()
        }
    }

    @Test
    fun aCloneThatStaysInFrontIsReportedOnlyOnce() = runTest {
        val app = RuntimeEnvironment.getApplication()
        val dumps = listOf(
            "topResumedActivity=ActivityRecord{1 u10 com.example.clone/.MainActivity t1}",
            "topResumedActivity=ActivityRecord{2 u10 com.example.clone/.MainActivity t2}",
            "topResumedActivity=ActivityRecord{3 u10 com.example.clone/.MainActivity t3}",
        )
        var index = 0
        val emitted = mutableListOf<String>()
        val watcher = RootForegroundWatcher(
            context = app,
            scope = this,
            emit = { _, _, data -> emitted += data["app"].orEmpty() },
            screenOn = { true },
            dump = { dumps.getOrNull(index++) },
        )

        watcher.start { true }
        advanceTimeBy(10_000)

        assertEquals(
            "同一分身连续停留不能重复上报",
            listOf("com.example.clone@10"),
            emitted,
        )
        watcher.stop()
    }

    @Test
    fun onlyKnownCloneTransitionsEmitEvenForTheSamePackage() = runTest {
        val dumps = listOf(
            "topResumedActivity=ActivityRecord{1 u0 com.example.app/.MainActivity t1}",
            "topResumedActivity=ActivityRecord{2 u10 com.example.app/.MainActivity t2}",
            "No activities",
            "topResumedActivity=ActivityRecord{2 u10 com.example.app/.MainActivity t2}",
            "topResumedActivity=ActivityRecord{3 u11 com.example.app/.MainActivity t3}",
            "topResumedActivity=ActivityRecord{1 u0 com.example.app/.MainActivity t1}",
        ).iterator()
        val emitted = mutableListOf<Triple<String, TriggerSource, Map<String, String>>>()
        val watcher = RootForegroundWatcher(
            context = RuntimeEnvironment.getApplication(),
            scope = this,
            emit = { kind, source, data -> emitted += Triple(kind, source, data) },
            screenOn = { true },
            dump = { if (dumps.hasNext()) dumps.next() else null },
        )

        watcher.start { true }
        try {
            advanceTimeBy(12_000)
            assertEquals(
                "主用户和无法解析的采样不应上报；同包名的不同分身必须分别上报",
                listOf("10", "11").map { user ->
                    Triple(TriggerKinds.APP, TriggerSource.APP, mapOf("app" to "com.example.app@$user", "app.user" to user))
                },
                emitted,
            )
        } finally {
            watcher.stop()
        }
    }
}
