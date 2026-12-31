package apk.harness.bootstrap

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HomePayloadTest {

    @get:Rule
    val folder = TemporaryFolder()

    // One nested tree standing in for an APK's assets. A directory answers with
    // its children and a file answers with nothing, which is what AssetManager
    // does and what the walk reads as the difference between them.
    private val files = mapOf(
        "home/.claude/CLAUDE.md" to "the environment",
        "home/.claude/skills/harness-userland/SKILL.md" to "the userland",
        "seed/.claude/settings.local.json" to "{}",
        "agent.sh" to "the invocation",
    )

    private fun list(path: String): Array<String> {
        val prefix = if (path.isEmpty()) "" else "$path/"
        return files.keys
            .filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix).substringBefore('/') }
            .distinct()
            .toTypedArray()
    }

    private fun open(path: String): InputStream =
        ByteArrayInputStream(files.getValue(path).toByteArray())

    @Test
    fun `entries are found through a nested tree`() {
        assertEquals(
            listOf(".claude/CLAUDE.md", ".claude/skills/harness-userland/SKILL.md"),
            assetEntries(::list, "home").sorted(),
        )
    }

    @Test
    fun `copying makes the directories the entries name`() {
        val into = folder.newFolder()
        val written = copyAssets(assetEntries(::list, "home"), ::open, "home", into, overwrite = true)

        assertEquals(2, written)
        assertEquals("the environment", File(into, ".claude/CLAUDE.md").readText())
        assertTrue(File(into, ".claude/skills/harness-userland/SKILL.md").isFile)
    }

    @Test
    fun `overwrite replaces what is there and the other rule does not`() {
        val into = folder.newFolder()
        val target = File(into, ".claude/CLAUDE.md").apply {
            parentFile!!.mkdirs()
            writeText("edited on the device")
        }

        assertEquals(
            0,
            copyAssets(listOf(".claude/CLAUDE.md"), ::open, "home", into, overwrite = false),
        )
        assertEquals("edited on the device", target.readText())

        assertEquals(
            1,
            copyAssets(listOf(".claude/CLAUDE.md"), ::open, "home", into, overwrite = true),
        )
        assertEquals("the environment", target.readText())
    }

    @Test
    fun `a missing script is written and made executable`() {
        val into = folder.newFolder()

        stageOperatorScript("agent.sh", emptySet(), ::open, into)

        val script = File(into, "agent.sh")
        assertEquals("the invocation", script.readText())
        assertTrue(script.canExecute())
    }

    @Test
    fun `an edited script is left byte for byte and made executable`() {
        val into = folder.newFolder()
        val script = File(into, "agent.sh").apply { writeText("edited on the device") }
        val bytes = script.readBytes()
        script.setExecutable(false, false)

        stageOperatorScript("agent.sh", setOf(sha256OfText("an old shipped copy")), ::open, into)

        assertArrayEquals(bytes, script.readBytes())
        assertTrue(script.canExecute())
    }

    @Test
    fun `a copy the app shipped is replaced by the current one`() {
        val into = folder.newFolder()
        val script = File(into, "agent.sh").apply { writeText("an old shipped copy") }

        stageOperatorScript("agent.sh", setOf(sha256OfText("an old shipped copy")), ::open, into)

        assertEquals("the invocation", script.readText())
    }

    @Test
    fun `a script that is already the current copy is not written again`() {
        val into = folder.newFolder()
        val script = File(into, "agent.sh").apply { writeText("the invocation") }
        script.setLastModified(1_000_000_000_000)

        stageOperatorScript("agent.sh", setOf(sha256OfText("the invocation")), ::open, into)

        assertEquals(1_000_000_000_000, script.lastModified())
    }

    @Test
    fun `a missing line makes the file`() {
        val file = File(folder.newFolder(), ".bashrc")

        ensureLine(file, "the line")

        assertEquals("the line\n", file.readText())
    }

    @Test
    fun `a missing line goes ahead of what is there`() {
        val file = folder.newFile().apply { writeText("case \$- in *i*) ;; *) return;; esac\nalias ll='ls -l'") }

        ensureLine(file, "the line")

        assertEquals("the line\ncase \$- in *i*) ;; *) return;; esac\nalias ll='ls -l'", file.readText())
    }

    @Test
    fun `a line further down moves to the top`() {
        val file = folder.newFile().apply { writeText("first\nthe line\nlast\n") }

        ensureLine(file, "the line")

        assertEquals("the line\nfirst\nlast\n", file.readText())
    }

    @Test
    fun `a line already first leaves the file alone`() {
        val file = folder.newFile().apply { writeText("the line\nlast\n") }
        file.setLastModified(1_000_000_000_000)

        ensureLine(file, "the line")

        assertEquals("the line\nlast\n", file.readText())
        assertEquals(1_000_000_000_000, file.lastModified())
    }

    @Test
    fun `CRLF lines are matched and kept`() {
        val file = folder.newFile().apply { writeText("first\r\nthe line\r\n") }

        ensureLine(file, "the line")

        assertEquals("the line\nfirst\r\n", file.readText())
    }

    @Test
    fun `bytes that are not text survive and a byte-order mark goes`() {
        val file = folder.newFile().apply {
            writeBytes(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "PS1='".toByteArray() + byteArrayOf(0xFF.toByte(), 0xE9.toByte()) + "'\n".toByteArray())
        }

        ensureLine(file, "the line")

        assertArrayEquals(
            "the line\nPS1='".toByteArray() + byteArrayOf(0xFF.toByte(), 0xE9.toByte()) + "'\n".toByteArray(),
            file.readBytes(),
        )
    }

    @Test
    fun `a legacy launcher becomes a script that execs bin claude`() {
        val legacy = File(folder.newFolder(), "agents/claude.sh").apply { parentFile!!.mkdirs(); writeText("old") }

        retireLauncher(legacy)

        assertEquals("#!/system/bin/sh\nexec \"\$HOME/bin/claude\" \"\$@\"\n", legacy.readText())
        assertTrue(legacy.canExecute())
    }

    @Test
    fun `no legacy launcher is made where there was none`() {
        val legacy = File(folder.newFolder(), "agents/claude.sh")

        retireLauncher(legacy)

        assertFalse(legacy.exists())
    }

    @Test
    fun `the agent script in the assets is one the app knows it shipped`() {
        // A change to agent.sh adds its hash, so a device holding this copy
        // gets the next one rather than keeping it as an edit.
        assertTrue(sha256(File("src/main/assets/agent.sh")) in SHIPPED_AGENT_SCRIPTS)
    }

    private fun sha256OfText(text: String): String =
        sha256(folder.newFile().apply { writeText(text) })

    @Test
    fun `a matching stamp is the only thing that skips the copy`() {
        val stamp = File(folder.newFolder(), "PAYLOAD")

        assertTrue(payloadDue(stamp, "1700000000000"))

        stamp.writeText("1700000000000\n")
        assertFalse(payloadDue(stamp, "1700000000000"))
        assertTrue(payloadDue(stamp, "1800000000000"))
    }
}
