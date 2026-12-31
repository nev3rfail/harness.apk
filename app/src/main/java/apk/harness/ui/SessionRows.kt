package apk.harness.ui

import apk.harness.chats.Chat
import apk.harness.chats.Project

/**
 * One row of the drawer's outer list: a project, or the box of chats an open
 * project holds.
 *
 * A project and each chat carry the four fields the file tree's rows carry, so
 * one guide drawing serves both drawers. [ancestorsContinue] is one entry per
 * level above the row, outermost first, saying whether that level has a sibling
 * below it; [isLastSibling] says the same of the row itself; [hasChildren] says
 * the row below this one is inside it, which is what the guide from a project
 * into its chats is drawn from.
 */
sealed interface SessionRow {
    val id: String

    data class ProjectRow(
        val project: Project,
        val isLastSibling: Boolean,
        val hasChildren: Boolean,
    ) : SessionRow {
        override val id: String get() = "p:" + project.key
        val depth: Int get() = 0
        val ancestorsContinue: List<Boolean> get() = emptyList()
    }

    /**
     * The chats of an open project, drawn in a box of their own: the drawer
     * scrolls projects, and a box holding more chats than it shows scrolls its
     * own.
     */
    data class ChatsRow(
        val project: Project,
        val chats: List<ChatRow>,
    ) : SessionRow {
        override val id: String get() = "b:" + project.key
    }

    /** One chat, a row inside its project's box. */
    data class ChatRow(
        val project: Project,
        val chat: Chat,
        val ancestorsContinue: List<Boolean>,
        val isLastSibling: Boolean,
    ) {
        val id: String get() = "c:" + chat.transcript.path
        val depth: Int get() = 1
        val hasChildren: Boolean get() = false
    }
}

/**
 * The rows on screen for a list of projects and the set of them the operator
 * has opened, flattened so the list can be drawn lazily. An open project holding
 * chats is followed by one [SessionRow.ChatsRow] carrying every chat it holds.
 *
 * A project's chats continue past a chat row exactly when a project follows the
 * one they belong to, so a chat's ancestor is settled by the project's place in
 * the list rather than by anything about the chat.
 */
fun sessionRows(
    projects: List<Project>,
    expanded: Set<String>,
): List<SessionRow> =
    buildList {
        projects.forEachIndexed { index, project ->
            val isLast = index == projects.lastIndex
            val open = project.key in expanded
            add(
                SessionRow.ProjectRow(
                    project = project,
                    isLastSibling = isLast,
                    hasChildren = open && project.chats.isNotEmpty(),
                ),
            )
            if (!open || project.chats.isEmpty()) return@forEachIndexed
            val chats = project.chats.mapIndexed { chatIndex, chat ->
                SessionRow.ChatRow(
                    project = project,
                    chat = chat,
                    ancestorsContinue = listOf(!isLast),
                    isLastSibling = chatIndex == project.chats.lastIndex,
                )
            }
            add(SessionRow.ChatsRow(project, chats))
        }
    }
