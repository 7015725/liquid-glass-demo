package com.flowglass.engine

import java.io.File
import java.nio.file.Files
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LegacyCommandMigrationTest {
    @Test
    fun legacySwitchAndPercentageBecomeCanonicalValues() {
        val source = """{"version":1,"oneTaps":[{"id":1,"auto":false,"ic":"Bolt","title":"测试","desc":"","actions":[{"id":2,"ic":"Wifi","name":"开关 WiFi","parameter":"开启"},{"id":3,"ic":"Gauge","name":"调节亮度","parameter":"50%"}]}]}"""
        val migrated = LegacyCommandMigration.migrate(source)
        assertEquals(JsonPrimitive("on"), migrated.rules.single().actions[0].params["mode"])
        assertEquals(JsonPrimitive(50), migrated.rules.single().actions[1].params["value"])
        val presentation = RuleJson.format.parseToJsonElement(RuleJson.encode(migrated)).jsonObject
            .getValue("ui").jsonObject.getValue("presentation").jsonObject.values.single().jsonObject
            .getValue("actions").jsonArray.first().jsonObject
        assertEquals(setOf("id", "icon"), presentation.keys)
    }

    @Test
    fun migratesKnownAndUnknownLegacyActionsIntoTypedRuleComponents() {
        val legacy = """
            {
              "version": 2,
              "autoCmds": [{
                "id": 1,
                "auto": true,
                "title": "夜间自动静音",
                "desc": "保留描述",
                "ic": "Moon",
                "triggers": [{"id": 11, "name": "时间", "parameter": "23:00", "ic": "Clock"}],
                "conditions": [],
                "actions": [
                  {"id": 21, "name": "调节亮度", "parameter": "10%", "ic": "Gauge"},
                  {"id": 22, "name": "未知动作", "parameter": "原样参数", "ic": "Bolt"}
                ],
                "category": 2,
                "enabled": true,
                "pinned": true,
                "lastRun": "昨天",
                "descriptionEdited": true
              }],
              "oneTaps": [], "logs": [], "running": true, "mode": 1
            }
        """.trimIndent()

        val document = LegacyCommandMigration.migrate(legacy)
        val rule = document.rules.single()

        assertEquals(CURRENT_FORMAT_VERSION, document.formatVersion)
        assertEquals(RuleType.AUTO, rule.type)
        assertEquals("夜间自动静音", rule.name)
        assertEquals("保留描述", rule.description)
        assertEquals("action.set_brightness", rule.actions[0].type)
        assertEquals(JsonPrimitive(10), rule.actions[0].params["value"])
        assertEquals("legacy.unknown", rule.actions[1].type)
        assertTrue(rule.actions[1].params["raw"].toString().contains("未知动作"))
        assertTrue(rule.enabled)
        assertEquals(RunMode.DROP, rule.runMode)
        assertTrue(Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$").matches(rule.id))
        assertTrue(rule.id != LegacyCommandMigration.uuidForLegacyId(2L))
    }

    @Test
    fun notificationTitleAndBodyMigrateIntoSeparateParameters() {
        val legacy = """{"version":2,"autoCmds":[],"oneTaps":[{"id":101,"auto":false,"ic":"Bell","title":"测试","desc":"","actions":[{"id":102,"name":"发送通知","parameter":"标题|正文|保留","ic":"Bell"}]}],"logs":[],"running":true,"mode":1}"""
        val rule = LegacyCommandMigration.migrate(legacy).rules.single()
        assertEquals("标题", (rule.actions.single().params["title"] as JsonPrimitive).content)
        assertEquals("正文|保留", (rule.actions.single().params["content"] as JsonPrimitive).content)
    }

    @Test
    fun rejectsMalformedLegacyFilesWithoutProducingPartialRules() {
        assertFailsWith<IllegalArgumentException> {
            LegacyCommandMigration.migrate("{\"version\":2,\"autoCmds\":[{\"id\":\"bad\"}]}")
        }
        assertFailsWith<IllegalArgumentException> {
            LegacyCommandMigration.migrate("{\"version\":8,\"autoCmds\":[],\"oneTaps\":[]}")
        }
    }

    @Test
    fun writesBackupBeforeMigratedPayloadAndDoesNotOverwriteSameBackup() {
        val directory = Files.createTempDirectory("engine-migration").toFile()
        val source = File(directory, "commands.json").apply { writeText("legacy bytes") }
        val backup = File(directory, "commands.v1.bak.json")
        val original = source.readBytes()
        var writeCount = 0

        LegacyFileMigration.backupBeforeWrite(original, backup) {
            assertContentEquals("legacy bytes".toByteArray(), backup.readBytes())
            writeCount++
        }
        val originalBackup = backup.readBytes()
        LegacyFileMigration.backupBeforeWrite(original, backup) {
            writeCount++
            source.writeText("v2 bytes")
        }

        assertTrue(writeCount == 2)
        assertContentEquals(originalBackup, backup.readBytes())
        assertFalse(source.readText() == "legacy bytes")
        directory.deleteRecursively()
    }

    @Test
    fun keepsAConflictingBackupAndWritesANumberedSibling() {
        val directory = Files.createTempDirectory("engine-migration-conflict").toFile()
        val source = File(directory, "commands.json").apply { writeText("current") }
        val backup = File(directory, "commands.v1.bak.json").apply { writeText("different") }
        val original = source.readBytes()
        var writeCalled = false

        val used = LegacyFileMigration.backupBeforeWrite(original, backup) { writeCalled = true }

        assertTrue(writeCalled)
        assertEquals("different", backup.readText())
        assertEquals("commands.v1.bak-2.json", used.name)
        assertContentEquals(original, used.readBytes())
        assertEquals("current", source.readText())
        directory.deleteRecursively()
    }

    @Test
    fun nonPositiveLogsGetSequentialIdsAboveAllDeclarationsAndReferences() {
        val document = LegacyCommandMigration.migrate(source(logs = listOf(
            log(-1), log(0), log(Long.MIN_VALUE), log(-1), log(50, 90),
        )))
        assertEquals(listOf(91L, 92L, 93L, 94L, 50L), document.ui.logs.map { it.id })
        assertEquals(listOf(90L), document.ui.logs.last().steps.map { it.itemId })
        assertEquals("原文 | 保留\n第二行", document.ui.logs.first().detail)
    }

    @Test
    fun commandIdsRemainPositiveUniqueAndReportTheirCategory() {
        for (id in listOf(-1L, 0L, Long.MAX_VALUE)) {
            rejects(source(commands = listOf(command(id))), "指令 id")
        }
        rejects(source(commands = listOf(command(1), command(1, 3))), "指令 id")
    }

    @Test
    fun itemIdsRemainPositiveUniqueAndCannotCollideWithCommands() {
        for (id in listOf(-1L, 0L, Long.MAX_VALUE)) {
            rejects(source(commands = listOf(command(1, id))), "条目 id")
        }
        rejects(source(commands = listOf(command(1, 2), command(3, 2))), "条目 id")
        rejects(source(commands = listOf(command(1, 1))), "条目 id")
    }

    @Test
    fun positiveLogIdsRemainUniqueAndCannotCollideWithCommandsOrItems() {
        rejects(source(logs = listOf(log(3), log(3))), "执行记录 id")
        for (id in listOf(1L, 2L, Long.MAX_VALUE)) {
            rejects(source(logs = listOf(log(id))), "执行记录 id")
        }
    }

    @Test
    fun allocationExhaustionIsRejectedBeforeOverflow() {
        rejects(source(logs = listOf(log(Long.MAX_VALUE - 1), log(0))), "执行记录 id")
        rejects(source(logs = listOf(log(0, Long.MAX_VALUE - 1))), "执行记录 id")
        val document = LegacyCommandMigration.migrate(source(logs = listOf(log(Long.MAX_VALUE - 2), log(0))))
        assertEquals(Long.MAX_VALUE - 1, document.ui.logs.last().id)
    }

    @Test
    fun invalidHistoricalStepReferencesAreNotUsedForAllocation() {
        for (id in listOf(-1L, 0L, Long.MAX_VALUE)) {
            rejects(source(logs = listOf(log(-1, id))), "执行记录步骤")
        }
    }

    @Test
    fun v8RequestParamMigratesToStructuredFields() {
        val legacy = """
            {"formatVersion":8,"rules":[{"id":"r1","name":"旧 HTTP","type":"auto","actions":[
              {"type":"action.http_request","params":{"request":"POST https://api.example.test/hook {\"ok\":true}"}}
            ]}]}
        """
        val decoded = RuleJson.decodeWithMigration(legacy)
        assertEquals(8, decoded.migratedFrom)
        assertEquals(CURRENT_FORMAT_VERSION, decoded.document.formatVersion)
        val action = decoded.document.rules.single().actions.single()
        assertFalse(action.params.containsKey("request"))
        assertEquals(JsonPrimitive("post"), action.params["method"])
        assertEquals(JsonPrimitive("https://api.example.test/hook"), action.params["url"])
        assertEquals(JsonPrimitive("{\"ok\":true}"), action.params["body"])
        assertEquals(JsonPrimitive(""), action.params["headers"])
        assertEquals(JsonPrimitive(30), action.params["timeout"])
        val roundTrip = RuleJson.decode(RuleJson.encode(decoded.document))
        assertEquals(action.params, roundTrip.rules.single().actions.single().params)
    }

    @Test
    fun v8LegacyHttpInsideBlocksQuitAndHooksMigrates() {
        val legacy = """
            {"formatVersion":8,"rules":[{"id":"r2","name":"嵌套","type":"auto",
              "actions":[{"type":"block.if","params":{},"conditions":[],
                "children":[{"type":"action.http_request","params":{"request":"POST https://api.example.test/a body"}}]}],
              "quit":{"enabled":true,"triggers":[],"conditions":[],"actions":[
                {"type":"action.http_request","params":{"request":"GET https://api.example.test/q"}}]},
              "hooks":{"onEnabled":{"actions":[
                {"type":"action.http_request","params":{"request":"GET https://api.example.test/h"}}]}}}
            ]}
        """
        val rule = RuleJson.decodeWithMigration(legacy).document.rules.single()
        val nested = rule.actions.single().children.single()
        assertEquals(JsonPrimitive("post"), nested.params["method"])
        assertEquals(JsonPrimitive("body"), nested.params["body"])
        assertEquals(JsonPrimitive("https://api.example.test/q"), rule.quit!!.actions.single().params["url"])
        assertEquals(JsonPrimitive("https://api.example.test/h"), rule.hooks!!.onEnabled.actions.single().params["url"])
    }

    @Test
    fun unparseableLegacyRequestFallsBackToEmptyUrlWithoutFailingLoad() {
        val legacy = """
            {"formatVersion":8,"rules":[{"id":"r3","name":"坏文本","type":"auto","actions":[
              {"type":"action.http_request","params":{"request":"not a request"}}
            ]}]}
        """
        val action = RuleJson.decodeWithMigration(legacy).document.rules.single().actions.single()
        assertFalse(action.params.containsKey("request"))
        assertEquals(JsonPrimitive("get"), action.params["method"])
        assertEquals(JsonPrimitive(""), action.params["url"])
        assertEquals(JsonPrimitive(30), action.params["timeout"])
    }

    private fun rejects(source: String, category: String) {
        val failure = assertFailsWith<IllegalArgumentException> { LegacyCommandMigration.migrate(source) }
        assertTrue(failure.message.orEmpty().contains(category), failure.message)
    }

    private fun source(commands: List<String> = listOf(command(1)), logs: List<String> = emptyList()) =
        """{"version":1,"oneTaps":[${commands.joinToString()}],"logs":[${logs.joinToString()}]}"""

    private fun command(id: Long, itemId: Long = 2) =
        """{"id":$id,"auto":false,"ic":"Bolt","title":"保留指令","desc":"原说明","actions":[{"id":$itemId,"name":"复制到剪贴板","parameter":"原文","ic":"Copy"}]}"""

    private fun log(id: Long, reference: Long? = null): String {
        val steps = reference?.let {
            """{"itemId":$it,"name":"历史任务","status":"SUCCESS","detail":"保持","durationMs":12}"""
        }.orEmpty()
        return """{"id":$id,"title":"日志","reason":"手动","time":"12:00","ok":true,"ic":"Bell","detail":"原文 | 保留\n第二行","steps":[$steps]}"""
    }
}
