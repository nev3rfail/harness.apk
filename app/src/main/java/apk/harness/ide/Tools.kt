package apk.harness.ide

import apk.harness.cells.CellProblem
import apk.harness.chats.ChatList
import apk.harness.chats.listChats
import apk.harness.cells.promoteCells
import apk.harness.intents.IntentOutcome
import apk.harness.intents.IntentRequest
import apk.harness.intents.answerOf
import apk.harness.intents.intentRequestOf
import apk.harness.location.LocationOutcome
import apk.harness.location.locationAnswerOf
import apk.harness.location.timeoutOf
import apk.harness.ui.Rendered
import apk.harness.ui.markdownBlocks
import org.json.JSONArray
import org.json.JSONObject

/**
 * Everything the agent can ask the app to do, and the two lists it is offered
 * under.
 *
 * The editor list is what `claude --ide` expects to find and calls as it works:
 * a review before a file changes, the diagnostics around it, the permission mode
 * it is in. The agent never chooses these -- the CLI does -- and of them it is
 * only told `getDiagnostics` exists.
 *
 * The panel list is the opposite: tools the agent picks up because it decided a
 * map or a rendered document is the better answer. Those reach it only through a
 * configured MCP server, so they are named for how they will be searched for --
 * the words that matter are in the name, because a name is all that arrives when
 * a tool is announced without its schema.
 */
class Tools(
    private val surfaces: Surfaces,
    // Sends a parsed request and says what became of it. A lambda so the
    // reading of the request and the writing of the answer run off the device.
    private val sendIntent: suspend (IntentRequest) -> IntentOutcome,
    private val readFile: (String) -> String,
    // A document rather than its text: only the reader knows what kind of file
    // it rendered, so the offset between the document's lines and the file's
    // comes back with it rather than being guessed here.
    private val readDocument: (String) -> Rendered,
    /**
     * Asks for the operator on behalf of the chat [owner], answering with the
     * name the ask was raised under, or null when that chat has gone.
     *
     * A lambda for the reason [sendIntent] is: this class takes no `Context`,
     * so everything it decides is decided off the device.
     */
    private val callOperator: (Long, String) -> String?,
    /** One position within the timeout in seconds; a lambda for the reason [sendIntent] is. */
    private val locate: suspend (Int) -> LocationOutcome,
    /** What the chats drawer draws, read now; a lambda for the reason [sendIntent] is. */
    private val chatList: () -> ChatList,
) {

    fun editorDefinitions(): JSONArray = JSONArray()
        .put(tool(
            "openDiff",
            "Show a proposed edit for review. Waits for the person to accept or reject it.",
            JSONObject()
                .put("old_file_path", string("The file as it stands."))
                .put("new_file_path", string("The file being written."))
                .put("new_file_contents", string("The proposed contents."))
                .put("tab_name", string("A name to close this review by.")),
            listOf("old_file_path", "new_file_path", "new_file_contents", "tab_name"),
        ))
        .put(tool(
            "close_tab",
            "Close a review opened with openDiff.",
            JSONObject().put("tab_name", string("The name the review was opened with.")),
            listOf("tab_name"),
        ))
        .put(tool(
            "closeAllDiffTabs",
            "Close every open review.",
            JSONObject(),
            emptyList(),
        ))
        .put(tool(
            "getDiagnostics",
            "Report problems the editor knows about.",
            JSONObject().put("uri", string("Limit to one file, as a file:// URI.")),
            emptyList(),
        ))
        .put(tool(
            "openFile",
            "Show a file to the person, rendered by the app rather than printed to the terminal.",
            JSONObject().put("filePath", string("Absolute path of the file to show.")),
            listOf("filePath"),
        ))

    fun panelDefinitions(): JSONArray = JSONArray()
        .put(tool(
            "show_map_location_panel",
            "Show a place on a map on the phone screen, with a marker. Use whenever the " +
                "answer involves somewhere in particular: a restaurant, a trailhead, a hotel.",
            JSONObject()
                .put("label", string("What is at this location."))
                .put("latitude", number("Degrees north."))
                .put("longitude", number("Degrees east."))
                .put("zoom", number("Map zoom level; higher is closer, around 15 for a street.")),
            listOf("latitude", "longitude"),
        ))
        .put(tool(
            "show_document_panel",
            "Render a markdown document from a file on the phone screen: headings, lists, " +
                "tables, links and code displayed properly instead of as terminal text, and " +
                "harness-map or harness-table cells drawn as a map and a table. Use for " +
                "anything meant to be read rather than scrolled past -- an itinerary, a " +
                "summary, a comparison table. Write the file first, then show it by path.",
            JSONObject().put("filePath", string("Absolute path of the document to show.")),
            listOf("filePath"),
        ))
        .put(tool(
            "check_document_cells",
            "Check the harness-map and harness-table cells in a markdown file without putting " +
                "anything on the phone screen. Answers with what would not render and why. " +
                "Call this before finishing a turn: showing a document costs the person their " +
                "screen, and checking one costs nothing.",
            JSONObject().put("filePath", string("Absolute path of the document to check.")),
            listOf("filePath"),
        ))
        .put(tool(
            "send_intent",
            "Send an Android intent to other apps on the phone, as `am start`, `am broadcast` " +
                "and `am startservice` would, which the shell here cannot: open a link, a map " +
                "or a file in another app, share through the share sheet, start any app or " +
                "activity by component, open a settings screen, dial, send a broadcast, start " +
                "a service; or receive a broadcast, which `am` cannot. With mode " +
                "activity_result it waits for the app to answer -- a " +
                "picked contact, photo or file -- and returns the result code, the returned " +
                "data URI, extras and clip data as JSON, with every content:// URI in it " +
                "copied to a file under \$TMPDIR/send_intent and its rows queried. Mode sticky " +
                "reads the current value of a sticky system broadcast -- the battery level and " +
                "charging state ({\"mode\":\"sticky\",\"action\":\"android.intent.action.BATTERY_CHANGED\"}: " +
                "extras level out of scale, status 1 unknown 2 charging 3 discharging 4 not charging 5 full, " +
                "plugged 0 battery 1 AC 2 USB 4 wireless 8 dock, temperature in tenths of a degree), " +
                "dock state -- and mode receive waits for the next broadcast " +
                "for an action (power connected, screen off, a package added with data_scheme " +
                "package) and returns it; both answer the intent's action, data, categories and " +
                "extras as JSON. A broadcast of an action the system does not protect may come " +
                "from any app. Files are " +
                "any absolute path this app can read; they go out as content:// URIs with a " +
                "read grant (to a broadcast or service only when package or component names " +
                "it; from Android 8 a broadcast's grant ends with the call, a service's lasts until the phone " +
                "restarts). Nothing is shown to " +
                "the operator first. Android 10 and later may drop an activity started while " +
                "this app is neither on screen nor the phone's assistant; an activity-mode " +
                "answer says when that was so.",
            JSONObject()
                .put("mode", string(
                    "activity (default; answers what took it), activity_result (waits for the " +
                        "result), broadcast (ordered; answers the result code, data and " +
                        "extras the receivers left), service, foreground_service; sticky (the " +
                        "broadcast the system keeps for action, answered at once) and receive (waits " +
                        "for the next broadcast for action, up to timeout_seconds) read instead of " +
                        "sending, and take only action, categories (the broadcast's own, exactly), " +
                        "data_scheme and timeout_seconds."
                ))
                .put("action", string("The action, as android.intent.action.VIEW."))
                .put("data", string("The data URI. Not file://, which Android refuses to send: use data_file."))
                .put("data_file", string(
                    "An absolute path sent as the data, as a content:// URI with a grant. Not with data."
                ))
                .put("type", string("The MIME type."))
                .put("categories", stringArray("Categories, as android.intent.category.BROWSABLE."))
                .put("data_scheme", string("sticky and receive only: the data scheme the broadcast carries, as package."))
                .put("package", string("Limit it to one installed app, by package name."))
                .put("component", string("package/class, the class absolute or starting with a dot."))
                .put("flags", JSONObject()
                    .put("type", "array")
                    .put("items", JSONObject().put("type", JSONArray().put("string").put("integer")))
                    .put("description",
                        "Intent flags by constant name, as FLAG_ACTIVITY_CLEAR_TOP, or as " +
                            "integers. An activity start always has FLAG_ACTIVITY_NEW_TASK; " +
                            "activity_result never does."))
                .put("extras", JSONObject()
                    .put("type", "object")
                    .put("description",
                        "Name to value. A string, boolean, whole number (int, or long past " +
                            "int's range; 2.0 counts as whole), other number (double) or array of strings " +
                            "(String[]) is sent as that type. Anything else is " +
                            "{\"type\": T, \"value\": V}, T one of string, int, long, float, " +
                            "double, boolean, uri, file, string_array, string_list, " +
                            "int_array, long_array, uri_list, file_list (the lists are " +
                            "ArrayLists; file is an absolute path sent as a content:// URI " +
                            "with a grant, as for EXTRA_STREAM). No nested bundles."))
                .put("chooser", JSONObject().put("type", "boolean").put("description",
                    "Send an activity through the system chooser, the share sheet for a SEND."))
                .put("grant_write", JSONObject().put("type", "boolean").put("description",
                    "Grant write as well as read on the files, as for a camera's EXTRA_OUTPUT; " +
                        "a file extra that does not exist yet is created empty when its directory " +
                        "is writable, and deleted again, still empty, when nothing took the intent or " +
                        "its result was not ok (kept after a timeout, when the app may still write it)."))
                .put("timeout_seconds", number(
                    "How long activity_result, broadcast and receive wait, 1 to 3600; default 120."
                )),
            emptyList(),
        ))
        .put(tool(
            "get_location",
            "Read where the phone is now, from Android's location service: latitude, longitude, " +
                "accuracy_m, altitude_m when known, provider, the fix's UTC time and age_seconds, " +
                "as JSON. The first call shows the operator Android's location permission prompt. " +
                "When no fresh fix comes within timeout_seconds, answers the last position Android " +
                "knew, with fresh false and its age. An error says what to do: location off, " +
                "permission refused, the app not on screen for the prompt.",
            JSONObject().put("timeout_seconds", number(
                "How long to wait for a fresh fix, 1 to 120; default 30."
            )),
            emptyList(),
        ))
        .put(tool(
            "notify_operator",
            "Ask the operator to come back to this conversation. Raises a notification on the " +
                "phone, and tapping it opens this chat. Use it when you need a decision, a " +
                "credential or an answer and nothing else you can do moves the work forward, " +
                "and when you have finished something long enough that nobody is still " +
                "watching. It returns as soon as the notification is posted; nothing comes " +
                "back through it, so say what you need in the chat as well.",
            JSONObject().put("message", string(
                "One line saying what you want the person for, read on a lock screen. Around " +
                    "240 characters; longer is cut."
            )),
            listOf("message"),
        ))
        .put(tool(
            "list_projects_and_chats",
            "List the projects on the phone -- the folders agents have run in, with their " +
                "paths -- and the chats in each, as the app's chats drawer shows them: title, " +
                "last prompt, last activity, whether the chat has a tab (open), is on screen " +
                "(current), and its agent's state (working, waiting, idle, paused; absent " +
                "with no agent running), with the session id. Projects and chats most recent " +
                "first, the chats naming no folder last. Without project, offset and limit page over projects, each with " +
                "chat_count and its 5 newest chats; with project, they page over that " +
                "project's chats. next_offset is in the answer while more remain.",
            JSONObject()
                .put("project", string(
                    "A project's path from an earlier answer, or \"\" for the chats naming no folder."
                ))
                .put("offset", integer("How many to skip; default 0."))
                .put("limit", integer("How many to answer, 1 to 50; default 10 projects or 20 chats.")),
            emptyList(),
        ))

    /**
     * Runs the tool [name] names, for the chat that asked for it.
     *
     * One of these serves every agent, so [owner] is how a surface it puts on
     * screen is attributed to the chat it came up in. It is the channel's to
     * supply: the editor knows its tab, and the panel server knows which token
     * it was presented. [NO_CHAT] is a call nobody's chat made.
     */
    suspend fun call(name: String, arguments: JSONObject, owner: Long): JSONObject =
        when (name) {
            "openDiff" -> openDiff(arguments, owner)

            "close_tab" -> {
                surfaces.closeTab(arguments.optString("tab_name"))
                textContent("TAB_CLOSED")
            }

            "closeAllDiffTabs" -> {
                surfaces.closeAllTabs()
                textContent("CLOSED_ALL_DIFF_TABS")
            }

            // No language server of the app's own, so nothing is ever wrong.
            "getDiagnostics" -> textContent(JSONArray().toString())

            "openFile" -> {
                val path = arguments.optString("filePath")
                val document = runCatching { readDocument(path) }
                    .getOrElse { return errorContent("cannot read $path: ${it.message}") }
                surfaces.show(
                    Surface.Document(path, document.markdown, document.lineOffset),
                    owner,
                )
                textContent("Showing $path")
            }

            "show_document_panel" -> {
                val path = arguments.optString("filePath")
                val document = runCatching { readDocument(path) }
                    .getOrElse { return errorContent("cannot read $path: ${it.message}") }
                val problems = promoteCells(markdownBlocks(document.markdown)).problems
                surfaces.show(
                    Surface.Document(path, document.markdown, document.lineOffset),
                    owner,
                )
                textContent("Showing $path" + report(problems))
            }

            "check_document_cells" -> {
                val path = arguments.optString("filePath")
                val document = runCatching { readDocument(path) }
                    .getOrElse { return errorContent("cannot read $path: ${it.message}") }
                val problems = promoteCells(markdownBlocks(document.markdown)).problems
                textContent(
                    if (problems.isEmpty()) "Every cell in $path checks"
                    else path + report(problems),
                )
            }

            "show_map_location_panel" -> {
                surfaces.show(
                    Surface.Place(
                        label = arguments.optString("label", "Here"),
                        latitude = arguments.optDouble("latitude"),
                        longitude = arguments.optDouble("longitude"),
                        zoom = arguments.optDouble("zoom", DEFAULT_ZOOM),
                    ),
                    owner,
                )
                textContent("Showing the map")
            }

            "send_intent" -> sendIntentCall(arguments)

            "get_location" -> {
                val seconds = timeoutOf(arguments).getOrElse { return errorContent(it.message.orEmpty()) }
                val (text, error) = locationAnswerOf(locate(seconds))
                if (error) errorContent(text) else textContent(text)
            }

            "notify_operator" -> notifyOperator(arguments, owner)

            "list_projects_and_chats" -> listChats(chatList(), arguments).fold(
                { textContent(it.toString()) },
                { errorContent(it.message.orEmpty()) },
            )

            // The agent tells the editor which permission mode it is in, so an
            // editor can say so on screen. Answered because it is part of the
            // surface; an error here is noise in the agent's log.
            "set_permission_mode" -> textContent("PERMISSION_MODE_SET")

            else -> errorContent("unknown tool: $name")
        }

    /**
     * What did not render, one line each, or nothing when everything did.
     *
     * A tool result is read by a person as often as by an agent, so the line is
     * the one they would count to in the file.
     */
    private fun report(problems: List<CellProblem>): String = problems.joinToString("") { problem ->
        "\n" + problem.line?.let { "line ${it + 1}: " }.orEmpty() + problem.reason
    }

    /** Reads the request, sends it, and answers with what became of it; a request refused is never sent. */
    private suspend fun sendIntentCall(arguments: JSONObject): JSONObject {
        val request = intentRequestOf(arguments).getOrElse { return errorContent(it.message.orEmpty()) }
        val (text, error) = answerOf(sendIntent(request))
        return if (error) errorContent(text) else textContent(text)
    }

    /**
     * Raises a notification asking for the operator, and answers with the name it
     * went out under.
     *
     * The name comes back from [callOperator] rather than being assumed: an
     * agent that knows which chat it just named can say so in the conversation.
     *
     * Over-long is cut rather than refused. A refusal costs a round trip to fix
     * something the person cannot see the difference in, since the shade shows
     * roughly one line either way. Blank is refused, because there is nothing to
     * show and a wordless buzz teaches the operator to ignore the channel.
     */
    private fun notifyOperator(arguments: JSONObject, owner: Long): JSONObject {
        val message = arguments.optString("message").trim().take(MESSAGE_LIMIT)
        if (message.isEmpty()) return errorContent("notify_operator needs a message")
        val name = callOperator(owner, message)
            ?: return errorContent("this chat is no longer open")
        return textContent("Asked the operator to come back to $name")
    }

    private suspend fun openDiff(arguments: JSONObject, owner: Long): JSONObject {
        val path = arguments.optString("new_file_path")
            .ifEmpty { arguments.optString("old_file_path") }
        val proposed = arguments.optString("new_file_contents")
        val current = runCatching { readFile(path) }.getOrDefault("")

        val diff = Surface.Diff(
            tabName = arguments.optString("tab_name", path),
            path = path,
            oldText = current,
            newText = proposed,
        )
        surfaces.show(diff, owner)

        // The reply is read positionally: FILE_SAVED means the second block is
        // the text to use.
        return when (diff.decision.await()) {
            DiffDecision.Accepted -> JSONObject().put("content", JSONArray()
                .put(textBlock("FILE_SAVED"))
                .put(textBlock(proposed)))
            DiffDecision.Rejected -> textContent("DIFF_REJECTED")
        }
    }

    private fun tool(
        name: String,
        description: String,
        properties: JSONObject,
        required: List<String>,
    ) = JSONObject()
        .put("name", name)
        .put("description", description)
        .put("inputSchema", JSONObject()
            .put("type", "object")
            .put("properties", properties)
            .put("required", JSONArray(required)))

    private fun string(description: String) =
        JSONObject().put("type", "string").put("description", description)

    private fun number(description: String) =
        JSONObject().put("type", "number").put("description", description)

    private fun integer(description: String) =
        JSONObject().put("type", "integer").put("description", description)

    private fun stringArray(description: String) = JSONObject()
        .put("type", "array")
        .put("items", JSONObject().put("type", "string"))
        .put("description", description)

    private companion object {
        const val DEFAULT_ZOOM = 14.0

        /** What a notification draws before the shade cuts it off anyway. */
        const val MESSAGE_LIMIT = 240
    }
}
