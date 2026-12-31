package apk.harness.tabs

import apk.harness.agents.isSessionId

/**
 * What a start does with the tabs that were open: the ones it can start, best
 * first, the ones it brings back dormant, and the ones it drops.
 *
 * The first of [startable] that starts is the one that runs; the rest stay
 * dormant. [awaitingGrant] is the tab used last when it waits for nothing but
 * the storage permission, which is asked for so it can open after the start.
 */
data class RestorePlan(
    val startable: List<SavedTab>,
    val dormant: List<SavedTab>,
    val dropped: List<SavedTab>,
    val awaitingGrant: SavedTab? = null,
) {
    /** The tab the plan starts first. */
    val start: SavedTab? get() = startable.firstOrNull()
}

/**
 * The plan for [saved], decided before anything starts.
 *
 * - A directory outside the app is kept dormant when it cannot be started:
 *   without the storage permission it is not looked at, since it may read as
 *   absent, and one that is missing may be storage that is not mounted yet.
 * - A directory inside the app that is gone is dropped. Its conversation is still
 *   in the history.
 * - A conversation [live] names -- an agent from an earlier screen may still be
 *   running or still writing -- is kept dormant, so it never gets a second writer.
 * - The tabs that can start are ranked by when the operator last used them, then
 *   by when their transcript moved, by [recency]. The first is the one to start;
 *   the start falls to the next when one is refused.
 * - Everything else is dormant. With [allDormant] -- a request from outside that
 *   names the tab it wants started -- nothing starts.
 */
fun restorePlan(
    saved: SavedTabs,
    live: Set<String>,
    allFiles: Boolean,
    insideApp: (String) -> Boolean,
    exists: (String) -> Boolean,
    recency: (String) -> Long,
    allDormant: Boolean,
): RestorePlan {
    val dropped = mutableListOf<SavedTab>()
    val startable = mutableListOf<SavedTab>()
    val dormant = mutableListOf<SavedTab>()
    val ungranted = mutableListOf<SavedTab>()

    for (tab in saved.tabs.distinctBy { it.sessionId }) {
        val inside = insideApp(tab.directory)
        when {
            !isSessionId(tab.sessionId) -> dropped += tab
            !inside && !allFiles -> ungranted += tab
            !exists(tab.directory) -> if (inside) dropped += tab else dormant += tab
            tab.sessionId in live -> dormant += tab
            else -> startable += tab
        }
    }

    if (allDormant) {
        return RestorePlan(startable = emptyList(), dormant = dormant + ungranted + startable, dropped = dropped)
    }

    val moved = (startable + ungranted + dormant).associate { it.sessionId to recency(it.sessionId) }
    val ranked = compareByDescending<SavedTab> { it.usedAt }.thenByDescending { moved[it.sessionId] }
    val order = startable.sortedWith(ranked)
    // Asked for only when the tab used last of all waits on the grant alone.
    val waiting = (startable + ungranted + dormant).minWithOrNull(ranked)?.takeIf { it in ungranted }
    return RestorePlan(startable = order, dormant = dormant + ungranted, dropped = dropped, awaitingGrant = waiting)
}

/** A request to open an agent from outside the app. */
sealed interface OpenRequest {
    /** Open [directory], on [session] when one is named. */
    data class Open(val directory: String, val session: String?) : OpenRequest

    /** Refused, and [reason] says why. */
    data class Refused(val reason: String) : OpenRequest
}

/** The action another app sends to open an agent in a directory. */
const val ACTION_OPEN = "apk.harness.action.OPEN"
const val EXTRA_DIRECTORY = "apk.harness.extra.DIRECTORY"
const val EXTRA_SESSION = "apk.harness.extra.SESSION"

/**
 * The request [action] and its extras make, before any check that needs the
 * filesystem.
 *
 * The directory must be an absolute path with no `..` segment, and a session
 * must be a session id. Whether the directory exists is asked afterwards, with
 * the storage permission in hand, since without it a path in shared storage may
 * not resolve.
 */
fun openRequest(action: String?, directory: String?, session: String?): OpenRequest? {
    if (action != ACTION_OPEN) return null
    if (directory.isNullOrEmpty()) return OpenRequest.Refused("No directory to open was named.")
    if (!directory.startsWith("/") || directory.split('/').any { it == ".." }) {
        return OpenRequest.Refused("$directory is not an absolute path.")
    }
    if (session != null && !isSessionId(session)) {
        return OpenRequest.Refused("$session is not a conversation id.")
    }
    return OpenRequest.Open(directory, session)
}
