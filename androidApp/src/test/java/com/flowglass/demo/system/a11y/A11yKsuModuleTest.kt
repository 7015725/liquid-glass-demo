package com.flowglass.demo.system.a11y

import com.flowglass.demo.system.exec.ProcessResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

class A11yKsuModuleTest {

    private class FakeRunner(private val results: ArrayDeque<ProcessResult>) : A11yKsuModuleRunner {
        val scripts = mutableListOf<String>()
        override suspend fun run(script: String): ProcessResult {
            scripts += script
            return results.removeFirstOrNull() ?: ProcessResult(0, "", false)
        }
    }

    private fun ok() = ProcessResult(0, "", false)
    private fun fail() = ProcessResult(1, "", false)

    @Test
    fun `config is one component per line`() {
        assertEquals("a/a.A\nb/b.B\n", A11yKsuModule.configText(setOf("b/b.B", "a/a.A")))
        assertEquals("\n", A11yKsuModule.configText(emptySet()))
    }

    @Test
    fun `install writes module, script and config`() = runBlocking {
        val runner = FakeRunner(ArrayDeque(listOf(ok(), ok())))
        val result = A11yKsuModule.install(runner, "#!/system/bin/sh\necho hi\n", setOf("a/a.A"))
        assertEquals(0, result.exitCode)
        assertEquals(2, runner.scripts.size)
        assertTrue(runner.scripts[0].contains("id=flowglass_a11y_keepalive"))
        assertTrue(runner.scripts[0].contains("flowglass_a11y_keepalive/service.sh"))
        assertTrue(runner.scripts[1].contains("a/a.A"))
        assertTrue(runner.scripts[1].contains(A11yKsuModule.CONF))
    }

    @Test
    fun `install script keeps heredoc terminators at column zero`() {
        val script = A11yKsuModule.installScript("#!/system/bin/sh\necho hi\n")
        assertEquals("set -e", script.lines().first())
        assertTrue(script.lines().contains("FLOWGLASS_MODULE"))
        assertTrue(script.lines().contains("FLOWGLASS_SERVICE"))
    }

    @Test
    fun `install stops when the module write fails`() = runBlocking {
        val runner = FakeRunner(ArrayDeque(listOf(fail())))
        assertEquals(1, A11yKsuModule.install(runner, "x", setOf("a/a.A")).exitCode)
        assertEquals(1, runner.scripts.size)
    }

    @Test
    fun `uninstall removes module and state`() = runBlocking {
        val runner = FakeRunner(ArrayDeque(listOf(ok())))
        A11yKsuModule.uninstall(runner)
        val script = runner.scripts.single()
        assertTrue(script.contains("rm -rf"))
        assertTrue(script.contains(A11yKsuModule.DIR))
        assertTrue(script.contains(A11yKsuModule.STATE_DIR))
    }

    @Test
    fun `readLog keeps the tail`() = runBlocking {
        val runner = FakeRunner(ArrayDeque(listOf(ProcessResult(0, "0123456789", false))))
        assertEquals("456789", A11yKsuModule.readLog(runner, maxBytes = 6))
    }

    @Test
    fun `isInstalled uses the exit code`() = runBlocking {
        assertTrue(A11yKsuModule.isInstalled(FakeRunner(ArrayDeque(listOf(ok())))))
        assertFalse(A11yKsuModule.isInstalled(FakeRunner(ArrayDeque(listOf(fail())))))
    }

    private fun startFixtureService(dir: Path): Process {
        val script = dir.resolve("service.sh")
        val pidFile = dir.resolve("service.pid")
        Files.writeString(
            script,
            "#!/bin/sh\nprintf '%s\\n' \"\$\$\" > '$pidFile'\nwhile :; do sleep 1; done\n",
        )
        script.toFile().setExecutable(true)
        val process = ProcessBuilder("/bin/sh", script.toString()).start()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!Files.exists(pidFile) && System.nanoTime() < deadline) Thread.sleep(10)
        check(Files.exists(pidFile)) { "stub service did not publish its pid" }
        return process
    }

    private fun fixturePid(dir: Path): String =
        Files.readString(dir.resolve("service.pid")).trim()

    /** The pre-fix script starts a second instance; make sure a failed RED leaves none behind. */
    private fun killFixtureServices(dir: Path) {
        val script = dir.resolve("service.sh").toString()
        ProcessHandle.allProcesses().forEach { handle ->
            val arguments = handle.info().arguments().orElse(null) ?: return@forEach
            if (arguments.any { it == script }) handle.destroyForcibly()
        }
    }

    private fun runUninstall(module: Path, state: Path): Pair<Int, String> {
        val process = ProcessBuilder(
            "/bin/sh", "-c", A11yKsuModule.uninstallScript(module.toString(), state.toString()),
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        val finished = process.waitFor(15, TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly()
        assertTrue("uninstall script timed out: $output", finished)
        return process.exitValue() to output
    }

    @Test
    fun `uninstall stops the running module instance before deleting files`() {
        val module = Files.createTempDirectory("flowglass-module-")
        val state = Files.createTempDirectory("flowglass-state-")
        val running = startFixtureService(module)
        try {
            Files.writeString(state.resolve("a11y_keepalive.pid"), "${fixturePid(module)}\n")
            val (code, output) = runUninstall(module, state)
            assertEquals(output, 0, code)
            assertTrue("running instance survived uninstall", running.waitFor(5, TimeUnit.SECONDS))
            assertFalse("running instance is still alive", running.isAlive)
            assertFalse("module dir must be removed", Files.exists(module))
            assertFalse("state dir must be removed", Files.exists(state))
        } finally {
            running.destroyForcibly()
            running.waitFor(5, TimeUnit.SECONDS)
            killFixtureServices(module)
            module.toFile().deleteRecursively()
            state.toFile().deleteRecursively()
        }
    }

    @Test
    fun `uninstall also stops an instance whose pid file is already gone`() {
        val module = Files.createTempDirectory("flowglass-module-")
        val state = Files.createTempDirectory("flowglass-state-")
        val orphan = startFixtureService(module)
        try {
            val (code, output) = runUninstall(module, state)
            assertEquals(output, 0, code)
            assertTrue("orphan instance survived uninstall", orphan.waitFor(5, TimeUnit.SECONDS))
            assertFalse("orphan instance is still alive", orphan.isAlive)
        } finally {
            orphan.destroyForcibly()
            orphan.waitFor(5, TimeUnit.SECONDS)
            killFixtureServices(module)
            module.toFile().deleteRecursively()
            state.toFile().deleteRecursively()
        }
    }
}
