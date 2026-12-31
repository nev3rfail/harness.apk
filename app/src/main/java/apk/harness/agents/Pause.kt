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
 * The process groups of the agents [roster] names for [tab], those inside the
 * tab's terminal session only.
 *
 * A process started without a terminal is in the app's own process group, and
 * a signal to that group reaches the app and everything else in it, so a group
 * is taken only from an agent whose session is the tab's leader.
 */
fun agentGroups(tab: TabIdentity, roster: List<RunningSession>, proc: ProcTable): Set<Int> {
    val leader = tab.leader ?: return emptySet()
    return roster
        .filter { it.tag == tab.tag }
        .mapNotNull { proc.stat(it.pid) }
        .filter { it.session == leader && it.pgrp > 0 }
        .mapTo(HashSet()) { it.pgrp }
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
