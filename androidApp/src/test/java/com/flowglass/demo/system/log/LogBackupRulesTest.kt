package com.flowglass.demo.system.log

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LogBackupRulesTest {
    private fun locateRepoFile(relativePath: String): File {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(4) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile ?: return@repeat
        }
        error("Could not locate $relativePath from ${System.getProperty("user.dir")}")
    }

    @Test
    fun backupAndDataExtractionRulesKeepAllLogsLocalOnly() {
        val backupRules = locateRepoFile("androidApp/src/main/res/xml/backup_rules.xml").readText()
        val extractionRules = locateRepoFile("androidApp/src/main/res/xml/data_extraction_rules.xml").readText()

        val requiredEntries = listOf(
            """<exclude domain="file" path="logs" />""",
            """<exclude domain="database" path="flowglass-logs.db" />""",
            """<exclude domain="database" path="flowglass-logs.db-wal" />""",
            """<exclude domain="database" path="flowglass-logs.db-shm" />""",
        )
        for (entry in requiredEntries) {
            assertTrue("backup_rules.xml 必须排除 $entry", backupRules.contains(entry))
            assertTrue(
                "data_extraction_rules.xml 的 cloud-backup 与 device-transfer 必须各排除一次 $entry",
                extractionRules.split(entry).size - 1 >= 2,
            )
        }
    }
}
