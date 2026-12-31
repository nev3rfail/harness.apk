package apk.harness.agents

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PauseTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val id = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"

    private fun process(root: File, pid: Int, pgrp: Int, session: Int, ppid: Int = 1) {
        File(root, "$pid").mkdirs()
        val fields = listOf(
            "S", "$ppid", "$pgrp", "$session", "34816", "$pgrp", "0", "0", "0", "0", "0",
            "0", "0", "0", "0", "20", "0", "1", "0", "0", "0", "0",
        )
        File(root, "$pid/stat").writeText("$pid (p) ${fields.joinToString(" ")}\n")
    }

    private fun record(pid: Int, tag: String = "t") =
        RunningSession(pid = pid, sessionId = id, status = "busy", tag = tag)

    private val tab = TabIdentity(tag = "t", leader = 10)

    // Signals sent, as (group, stop).
    private val sent = mutableListOf<Pair<Int, Boolean>>()

    private fun pauses(): Pauses {
        val proc = folder.newFolder("proc")
        // The tab's launcher leads its session and group; the agent is in both.
        process(proc, 10, pgrp = 10, session = 10)
        process(proc, 20, pgrp = 10, session = 10, ppid = 10)
        // A tool the agent started, in a session of its own, and its child.
        process(proc, 21, pgrp = 21, session = 21, ppid = 20)
        process(proc, 22, pgrp = 21, session = 21, ppid = 21)
        // A child of the agent's tool in a group the tree does not lead.
        process(proc, 23, pgrp = 396, session = 396, ppid = 21)
        // A process with no terminal, in the app's own group.
        process(proc, 30, pgrp = 396, session = 396)
        // An agent the tab's shell started, as a job of its own.
        process(proc, 40, pgrp = 40, session = 10, ppid = 10)
        return Pauses(ProcTable(proc)) { group, stop -> sent += group to stop }
    }

    @Test
    fun `a force pause stops the agent's groups and resume continues them`() {
        val pauses = pauses()

        assertTrue(pauses.now(tab, listOf(record(20))))
        assertEquals(setOf(10 to true, 21 to true), sent.toSet())
        assertEquals(setOf("t"), pauses.stopped())

        sent.clear()
        pauses.resume("t")
        assertEquals(setOf(10 to false, 21 to false), sent.toSet())
        assertEquals(emptyMap<String, Pause>(), pauses.state.value)
    }

    @Test
    fun `a group outside the tab's session is never signalled`() {
        val pauses = pauses()

        assertFalse(pauses.now(tab, listOf(record(30))))
        assertFalse(pauses.now(tab, listOf(record(40))))
        assertEquals(emptyList<Pair<Int, Boolean>>(), sent)
        assertEquals(emptyMap<String, Pause>(), pauses.state.value)
    }

    @Test
    fun `a grace pause waits for the tab to stop working`() {
        val pauses = pauses()
        val roster = listOf(record(20))
        pauses.whenIdle(tab)

        pauses.settle(listOf(tab), working = setOf("t"), roster = roster)
        assertEquals(emptyList<Pair<Int, Boolean>>(), sent)
        assertEquals(Pause.WhenIdle, pauses.state.value["t"])

        pauses.settle(listOf(tab), working = emptySet(), roster = roster)
        assertEquals(setOf(10 to true, 21 to true), sent.toSet())
        assertEquals(Pause.Stopped(setOf(10, 21)), pauses.state.value["t"])
    }

    @Test
    fun `resume drops a pending pause without a signal`() {
        val pauses = pauses()
        pauses.whenIdle(tab)
        pauses.resume("t")

        pauses.settle(listOf(tab), working = emptySet(), roster = listOf(record(20)))
        assertEquals(emptyList<Pair<Int, Boolean>>(), sent)
    }

    @Test
    fun `a pending pause with no agent is forgotten`() {
        val pauses = pauses()
        pauses.whenIdle(tab)

        pauses.settle(listOf(tab), working = emptySet(), roster = emptyList())
        assertEquals(emptyMap<String, Pause>(), pauses.state.value)
    }

    @Test
    fun `a closed tab, or one whose agent no record names, is continued and forgotten`() {
        val pauses = pauses()
        pauses.now(tab, listOf(record(20)))

        sent.clear()
        pauses.settle(listOf(tab), working = emptySet(), roster = emptyList())
        assertEquals(setOf(10 to false, 21 to false), sent.toSet())
        assertEquals(emptyMap<String, Pause>(), pauses.state.value)

        pauses.now(tab, listOf(record(20)))
        sent.clear()
        pauses.settle(emptyList(), working = emptySet(), roster = listOf(record(20)))
        assertEquals(setOf(10 to false, 21 to false), sent.toSet())
        assertEquals(emptyMap<String, Pause>(), pauses.state.value)
    }

    @Test
    fun `a tab offers the buttons its pause allows`() {
        assertEquals(listOf(PauseAction.WhenIdle, PauseAction.Now), tabActions(null, stoppable = true))
        assertEquals(emptyList<PauseAction>(), tabActions(null, stoppable = false))
        assertEquals(listOf(PauseAction.Now, PauseAction.Resume), tabActions(Pause.WhenIdle, stoppable = true))
        assertEquals(listOf(PauseAction.Resume), tabActions(Pause.Stopped(setOf(10)), stoppable = false))
        // A tab with a pause offers by its pause alone.
        assertEquals(listOf(PauseAction.Now, PauseAction.Resume), tabActions(Pause.WhenIdle, stoppable = false))
        assertEquals(listOf(PauseAction.Resume), tabActions(Pause.Stopped(setOf(10)), stoppable = true))
    }

    @Test
    fun `the harness offers a button when any tab does`() {
        val working = tabActions(null, stoppable = true)
        val shellOnly = tabActions(null, stoppable = false)
        val pending = tabActions(Pause.WhenIdle, stoppable = true)
        val paused = tabActions(Pause.Stopped(setOf(10)), stoppable = true)

        assertEquals(emptyList<PauseAction>(), harnessActions(emptyList()))
        assertEquals(emptyList<PauseAction>(), harnessActions(listOf(shellOnly)))
        assertEquals(listOf(PauseAction.WhenIdle, PauseAction.Now), harnessActions(listOf(working, shellOnly)))
        assertEquals(listOf(PauseAction.Now, PauseAction.Resume), harnessActions(listOf(pending)))
        assertEquals(listOf(PauseAction.Resume), harnessActions(listOf(paused, paused)))
        assertEquals(
            listOf(PauseAction.WhenIdle, PauseAction.Now, PauseAction.Resume),
            harnessActions(listOf(working, paused)),
        )
    }
}
