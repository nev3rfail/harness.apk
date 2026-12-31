package apk.harness.agents

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the operator asked of a tab's agents. */
sealed interface Pause {
    /** Stop them once the tab is not working. */
    data object WhenIdle : Pause

    /** Stopped: the process groups that were sent `SIGSTOP`. */
    data class Stopped(val groups: Set<Int>) : Pause
}

/**
 * The process groups that make up [tab]'s agents, by [roster] and the process
 * table [proc]: each agent's own group, and every group led by a process the
 * agent started.
 *
 * An agent's own group is taken only when the agent is inside the tab's
 * terminal session. A process started without a terminal is in the app's own
 * group, and a signal to that group reaches the app and everything else in it.
 * The agent's tools are not in its group -- Claude Code starts each Bash
 * command in a session of its own -- so a group is also taken when its leader
 * descends from the agent, and never otherwise.
 */
fun agentGroups(tab: TabIdentity, roster: List<RunningSession>, proc: ProcTable): Set<Int> {
    val leader = tab.leader ?: return emptySet()
    val agents = roster
        .filter { it.tag == tab.tag }
        .mapNotNull { record -> proc.stat(record.pid)?.takeIf { it.session == leader }?.let { record.pid to it } }
    if (agents.isEmpty()) return emptySet()

    val table = proc.pids().mapNotNull { pid -> proc.stat(pid)?.let { pid to it } }
    val children = table.groupBy({ it.second.ppid }, { it.first })
    val tree = HashSet<Int>()
    val pending = ArrayDeque(agents.map { it.first })
    while (pending.isNotEmpty()) {
        val pid = pending.removeFirst()
        if (tree.add(pid)) children[pid]?.let(pending::addAll)
    }
    val descendantGroups = table.filter { (pid, stat) -> pid in tree && stat.pgrp in tree }.map { it.second.pgrp }
    return (agents.map { it.second.pgrp } + descendantGroups).filterTo(HashSet()) { it > 0 }
}

/**
 * The tabs the operator paused or asked to pause, by tag, and the signals that
 * do it.
 *
 * [signal] sends `SIGSTOP` to a process group when its flag is true and
 * `SIGCONT` when it is false.
 */
class Pauses(private val proc: ProcTable, private val signal: (group: Int, stop: Boolean) -> Unit) {
    private val _state = MutableStateFlow<Map<String, Pause>>(emptyMap())
    val state: StateFlow<Map<String, Pause>> = _state.asStateFlow()

    /** Stops [tab]'s agents now. Answers whether there was an agent to stop. */
    @Synchronized
    fun now(tab: TabIdentity, roster: List<RunningSession>): Boolean {
        val groups = agentGroups(tab, roster, proc)
        if (groups.isEmpty()) return false
        val held = (_state.value[tab.tag] as? Pause.Stopped)?.groups.orEmpty()
        for (group in groups - held) signal(group, true)
        _state.value = _state.value + (tab.tag to Pause.Stopped(groups + held))
        return true
    }

    /** Marks [tab] to stop once it is not working. A tab already stopped stays so. */
    @Synchronized
    fun whenIdle(tab: TabIdentity) {
        if (_state.value[tab.tag] is Pause.Stopped) return
        _state.value = _state.value + (tab.tag to Pause.WhenIdle)
    }

    /** Continues [tag]'s stopped groups, or drops its pending pause. */
    @Synchronized
    fun resume(tag: String) {
        val pause = _state.value[tag] ?: return
        if (pause is Pause.Stopped) for (group in pause.groups) signal(group, false)
        _state.value = _state.value - tag
    }

    /**
     * Acts on a count: [tabs] are the tabs there are, [working] their tags that
     * work. A pending tab that is not working is stopped, or forgotten when it
     * has no agent. A tab that is gone is continued and forgotten, so the
     * hang-up its close sends is acted on; a stopped tab with no live agent is
     * forgotten.
     */
    @Synchronized
    fun settle(tabs: List<TabIdentity>, working: Set<String>, roster: List<RunningSession>) {
        val byTag = tabs.associateBy { it.tag }
        for ((tag, pause) in _state.value) {
            val tab = byTag[tag]
            when {
                tab == null -> resume(tag)
                pause is Pause.WhenIdle && tag !in working ->
                    if (!now(tab, roster)) _state.value = _state.value - tag
                pause is Pause.Stopped && roster.none { it.tag == tag } ->
                    _state.value = _state.value - tag
            }
        }
    }

    /** The tags whose agents are stopped. */
    fun stopped(): Set<String> = _state.value.filterValues { it is Pause.Stopped }.keys
}
