package apk.harness.chats

import apk.harness.agents.RunningSession
import apk.harness.location.utc
import org.json.JSONArray
import org.json.JSONObject

/** The marker a chat row takes for the agent running in it. */
enum class AgentState(val word: String) {
    Paused("paused"),
    Idle("idle"),
    Waiting("waiting"),
    Working("working"),
}

/**
 * The marker for [agent], or null with no agent: the roster is the only source,
 * and a chat it does not name has nothing behind it. [paused] wins over what the
 * record reports, since a stopped process writes nothing. A status other than
 * idle or waiting, or none yet, is working: a record that has not spoken is
 * nearer to working than to waiting.
 */
fun agentState(agent: RunningSession?, paused: Boolean): AgentState? = when {
    agent == null -> null
    paused -> AgentState.Paused
    agent.status == "idle" -> AgentState.Idle
    agent.status == "waiting" -> AgentState.Waiting
    else -> AgentState.Working
}

/**
 * What the chats drawer draws, at one moment: [projects] in drawer order,
 * [states] by session id, the sessions with a tab ([open]), and the one on
 * screen ([current]).
 */
class ChatList(
    val projects: List<Project>,
    val states: Map<String, AgentState>,
    val open: Set<String>,
    val current: String?,
)

/**
 * One page of [list] as `list_projects_and_chats` answers it, or a sentence
 * saying which argument is wrong.
 *
 * Without `project`, `offset` and `limit` count projects, and each carries
 * [PREVIEW_CHATS] of its chats. With it, they count that project's chats, and
 * the page holds that one project. `next_offset` is there while more remain.
 */
fun listChats(list: ChatList, arguments: JSONObject): Result<JSONObject> {
    val offset = wholeOf(arguments, "offset", 0, 0, Int.MAX_VALUE).getOrElse { return Result.failure(it) }
    val wanted = arguments.opt("project").takeIf { it != null && it != JSONObject.NULL }
    val limit = wholeOf(
        arguments, "limit", if (wanted == null) PROJECTS_PAGE else CHATS_PAGE, 1, MAX_LIMIT,
    ).getOrElse { return Result.failure(it) }

    if (wanted == null) {
        val page = list.projects.drop(offset).take(limit)
        return Result.success(
            paged(list.projects.size, offset, page.size)
                .put("projects", JSONArray(page.map { project(list, it, it.chats.take(PREVIEW_CHATS)) })),
        )
    }

    // The key a project row answers to: its path, or "" for the one naming none.
    val project = list.projects.firstOrNull { it.key == wanted.toString() }
        ?: return Result.failure(IllegalArgumentException(
            (if (wanted == "") "No chat names no folder" else "No project has the path $wanted") +
                "; call without project for the list.",
        ))
    val page = project.chats.drop(offset).take(limit)
    return Result.success(
        paged(project.chats.size, offset, page.size)
            .put("projects", JSONArray().put(project(list, project, page))),
    )
}

private fun paged(total: Int, offset: Int, shown: Int) = JSONObject()
    .put("total", total)
    .put("offset", offset)
    .apply { if (offset + shown < total) put("next_offset", offset + shown) }

private fun project(list: ChatList, project: Project, chats: List<Chat>) = JSONObject()
    .put("path", project.path ?: JSONObject.NULL)
    .put("name", project.name)
    .put("reachable", project.reachable)
    .put("last_activity", utc(project.modified))
    .put("chat_count", project.chats.size)
    .put("chats", JSONArray(chats.map { chat(list, it) }))

private fun chat(list: ChatList, chat: Chat) = JSONObject()
    .put("session_id", chat.sessionId)
    .put("title", chat.label)
    .putOpt("last_prompt", chat.lastLine)
    .put("last_activity", utc(chat.modified))
    .put("open", chat.sessionId in list.open)
    .apply { if (chat.sessionId == list.current) put("current", true) }
    .putOpt("state", list.states[chat.sessionId]?.word)
    .putOpt("backend", chat.backendId.ifEmpty { null })

/** A whole number argument from [min] to [max], [default] when absent. */
private fun wholeOf(arguments: JSONObject, name: String, default: Int, min: Int, max: Int): Result<Int> =
    when (val given = arguments.opt(name)) {
        null, JSONObject.NULL -> Result.success(default)
        is Number -> given.toDouble().takeIf { it % 1.0 == 0.0 && it >= min && it <= max }
            ?.let { Result.success(it.toInt()) }
        else -> null
    } ?: Result.failure(IllegalArgumentException(
        "$name is a whole number from $min" + (if (max == Int.MAX_VALUE) "" else " to $max") +
            ": ${arguments.opt(name)}",
    ))

/** The chats each project carries in a page of projects. */
const val PREVIEW_CHATS = 5
private const val PROJECTS_PAGE = 10
private const val CHATS_PAGE = 20
private const val MAX_LIMIT = 50
