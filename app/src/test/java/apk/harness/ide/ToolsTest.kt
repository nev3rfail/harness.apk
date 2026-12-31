package apk.harness.ide

import apk.harness.chats.Chat
import apk.harness.chats.ChatList
import apk.harness.chats.Project
import apk.harness.intents.IntentOutcome
import apk.harness.intents.Mode
import apk.harness.intents.ReceivedIntent
import apk.harness.intents.IntentRequest
import apk.harness.location.Fix
import apk.harness.location.LocationOutcome
import apk.harness.ui.Rendered
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolsTest {

    private val surfaces = Surfaces()

    private val documents = mutableMapOf(
        CLEAN_PATH to CLEAN,
        BROKEN_PATH to BROKEN,
    )

    /** Every request that was sent, so a refused one can be shown not to. */
    private val sent = mutableListOf<IntentRequest>()

    /** Every timeout get_location reached the lambda with. */
    private val located = mutableListOf<Int>()

    /** What the device answers get_location with. */
    private var location: LocationOutcome = LocationOutcome.Off

    /** What the device answers a send with. */
    private var outcome: IntentOutcome = IntentOutcome.Started("Firefox (org.mozilla.firefox)")

    /** Every ask that reached the lambda: the chat it named, and the text it carried. */
    private val asks = mutableListOf<Pair<Long, String>>()

    /** The name an ask would go out under; null is a chat that has gone. */
    private var asked: String? = "the trip"

    private val tools = Tools(
        surfaces = surfaces,
        sendIntent = { request ->
            sent += request
            outcome
        },
        readFile = { path -> documents[path] ?: error("no such file: $path") },
        readDocument = { path ->
            Rendered(documents[path] ?: error("no such file: $path"), 0)
        },
        callOperator = { owner, message ->
            asks += owner to message
            asked
        },
        locate = { seconds ->
            located += seconds
            location
        },
        chatList = {
            ChatList(
                projects = listOf(
                    Project("/p", true, listOf(Chat(SESSION, "fix it", null, 0L, java.io.File("/t")))),
                ),
                states = emptyMap(),
                open = emptySet(),
                current = null,
            )
        },
    )

    private fun call(
        name: String,
        arguments: JSONObject = JSONObject(),
        owner: Long = NO_CHAT,
    ): JSONObject = runBlocking { tools.call(name, arguments, owner) }

    private fun JSONObject.text(): String =
        getJSONArray("content").getJSONObject(0).getString("text")

    private fun path(path: String) = JSONObject().put("filePath", path)

    @Test
    fun `showing a document puts its path on screen`() {
        val result = call("show_document_panel", path(CLEAN_PATH))

        val shown = surfaces.visible.value as Surface.Document
        assertEquals(CLEAN_PATH, shown.path)
        assertEquals(CLEAN, shown.markdown)
        assertEquals("Showing $CLEAN_PATH", result.text())
    }

    @Test
    fun `showing a document names what did not check`() {
        val result = call("show_document_panel", path(BROKEN_PATH))

        // The fence opens on the document's third line, and a checker problem
        // lands on the fence rather than inside it.
        assertEquals("Showing $BROKEN_PATH\nline 3: unknown id: plaecs", result.text())
        assertTrue(surfaces.visible.value is Surface.Document)
    }

    @Test
    fun `checking a document touches no surface`() {
        val result = call("check_document_cells", path(BROKEN_PATH))

        assertNull(surfaces.visible.value)
        assertEquals("$BROKEN_PATH\nline 3: unknown id: plaecs", result.text())
    }

    @Test
    fun `checking a clean document says so`() {
        assertEquals(
            "Every cell in $CLEAN_PATH checks",
            call("check_document_cells", path(CLEAN_PATH)).text(),
        )
    }

    @Test
    fun `a path that cannot be read is an error rather than a blank panel`() {
        val result = call("show_document_panel", path("/nowhere.md"))

        assertTrue(result.optBoolean("isError"))
        assertTrue(result.text().startsWith("cannot read /nowhere.md"))
        assertNull(surfaces.visible.value)
    }

    @Test
    fun `a document shown by a chat belongs to that chat`() {
        call("show_document_panel", path(CLEAN_PATH), owner = 3L)

        assertEquals(3L, surfaces.owner.value)
    }

    @Test
    fun `a document shown by no chat belongs to no chat`() {
        call("show_document_panel", path(CLEAN_PATH))

        assertEquals(NO_CHAT, surfaces.owner.value)
    }

    @Test
    fun `the markdown tool is gone from the list the agent is offered`() {
        val offered = names(tools.panelDefinitions())

        assertTrue("show_markdown_document_panel" !in offered)
        assertTrue("show_file_document_panel" !in offered)
        assertTrue("show_document_panel" in offered)
        assertTrue("check_document_cells" in offered)
    }

    @Test
    fun `every tool the panel list names is one call handles`() {
        // The definitions and the `when` in `call` are two lists kept in step by
        // hand, and hand-kept lists drift: `set_permission_mode` is handled and
        // named in neither list. This is the check that catches the other
        // direction, where a tool is offered and answers nothing.
        val unhandled = names(tools.panelDefinitions()).filter { name ->
            call(name).text().startsWith("unknown tool")
        }

        assertEquals(emptyList<String>(), unhandled)
    }

    @Test
    fun `notify_operator takes a message and nothing else`() {
        val definitions = tools.panelDefinitions()
        val declared = (0 until definitions.length())
            .map { definitions.getJSONObject(it) }
            .first { it.getString("name") == "notify_operator" }
        val schema = declared.getJSONObject("inputSchema")

        assertEquals(
            listOf("message"),
            schema.getJSONObject("properties").keys().asSequence().toList(),
        )
        assertEquals(1, schema.getJSONArray("required").length())
        assertEquals("message", schema.getJSONArray("required").getString(0))
    }

    @Test
    fun `an ask names the chat that made it and carries the message as written`() {
        val result = call("notify_operator", message("Which key for the staging deploy?"), owner = 4L)

        assertEquals(listOf(4L to "Which key for the staging deploy?"), asks)
        assertFalse(result.optBoolean("isError"))
        assertEquals("Asked the operator to come back to the trip", result.text())
    }

    @Test
    fun `a message that is absent, empty or only spaces is refused by name`() {
        for (arguments in listOf(JSONObject(), message(""), message("  \n\t  "))) {
            val result = call("notify_operator", arguments)

            assertTrue(result.optBoolean("isError"))
            assertEquals("notify_operator needs a message", result.text())
        }
        // A wordless buzz teaches the operator to ignore the channel, so nothing
        // is posted for any of the three.
        assertEquals(emptyList<Pair<Long, String>>(), asks)
    }

    @Test
    fun `a message longer than a lock screen line is cut rather than refused`() {
        val result = call("notify_operator", message("a".repeat(241)))

        assertFalse(result.optBoolean("isError"))
        assertEquals("a".repeat(240), asks.single().second)
    }

    @Test
    fun `a message that just fits is untouched`() {
        call("notify_operator", message("b".repeat(240)))

        assertEquals("b".repeat(240), asks.single().second)
    }

    @Test
    fun `a chat that has gone is told so rather than asked`() {
        asked = null

        val result = call("notify_operator", message("Ready when you are"), owner = 9L)

        assertTrue(result.optBoolean("isError"))
        assertEquals("this chat is no longer open", result.text())
    }

    @Test
    fun `a call with no chat behind it is passed on like any other`() {
        // Who has a chat is the activity's to decide -- it resolves NO_CHAT to
        // the app's own name -- so the tool hands it on unexamined.
        call("notify_operator", message("Ready when you are"))

        assertEquals(listOf(NO_CHAT to "Ready when you are"), asks)
    }

    @Test
    fun `send_intent sends what it read, with no surface in front of it`() {
        val result = call(
            "send_intent",
            JSONObject().put("action", "android.intent.action.VIEW").put("data", "https://example.test").put("package", PACKAGE),
        )

        assertEquals(
            listOf(IntentRequest(action = "android.intent.action.VIEW", data = "https://example.test", packageName = PACKAGE)),
            sent,
        )
        assertNull(surfaces.visible.value)
        assertFalse(result.optBoolean("isError"))
        assertEquals("Started Firefox (org.mozilla.firefox)", result.text())
    }

    @Test
    fun `a refused request is never sent`() {
        val result = call("send_intent", JSONObject().put("mode", "call"))

        assertTrue(result.optBoolean("isError"))
        assertTrue("activity_result" in result.text())
        assertEquals(emptyList<IntentRequest>(), sent)
    }

    @Test
    fun `a result comes back as JSON`() {
        outcome = IntentOutcome.Replied(apk.harness.intents.IntentReply(code = -1, data = "content://contacts/1"))

        val result = call("send_intent", JSONObject().put("mode", "activity_result").put("action", "android.intent.action.PICK"))

        val reply = JSONObject(result.text())
        assertEquals("ok", reply.getString("result"))
        assertEquals("content://contacts/1", reply.getString("data"))
    }

    @Test
    fun `a sticky broadcast comes back as JSON`() {
        outcome = IntentOutcome.Received(ReceivedIntent(action = battery, extras = mapOf("level" to 87)))

        val result = call("send_intent", JSONObject().put("mode", "sticky").put("action", battery))

        assertEquals(listOf(IntentRequest(mode = Mode.Sticky, action = battery)), sent)
        assertFalse(result.optBoolean("isError"))
        assertEquals(87, JSONObject(result.text()).getJSONObject("extras").getInt("level"))
    }

    @Test
    fun `send_intent's description finds it for reading the battery`() {
        val description = tools.panelDefinitions().let { all ->
            (0 until all.length()).map { all.getJSONObject(it) }.first { it.getString("name") == "send_intent" }
        }.getString("description")
        for (word in listOf("battery", "broadcast", "receive", "sticky")) assertTrue(word, word in description)
    }

    @Test
    fun `nothing to take it is an error`() {
        outcome = IntentOutcome.NoHandler

        assertTrue(call("send_intent", JSONObject().put("action", "nothing.handles.this")).optBoolean("isError"))
    }

    private val battery = "android.intent.action.BATTERY_CHANGED"

    private fun message(text: String) = JSONObject().put("message", text)


    private fun names(definitions: org.json.JSONArray): List<String> =
        (0 until definitions.length()).map { definitions.getJSONObject(it).getString("name") }

    private companion object {
        const val CLEAN_PATH = "/doc.md"
        const val BROKEN_PATH = "/broken.md"
        const val PACKAGE = "org.mozilla.firefox"
        const val SESSION = "0b6c8a3e-1f2d-4c5b-9a8e-7d6f5e4c3b2a"


        val CLEAN = """
            # Title

            ```harness-map
            id = "montmartre"
            title = "Famous residents of Montmartre"
            [[rows]]
            name = "Le Bateau-Lavoir"
            at = [48.886056, 2.337721]
            source = "reasoned"
            ```
        """.trimIndent()

        val BROKEN = """
            # Title

            ```harness-table
            from = "plaecs"
            columns = ["name"]
            ```
        """.trimIndent()
    }

    @Test
    fun `list_projects_and_chats answers a page of the drawer, and refuses a bad limit`() {
        val page = JSONObject(call("list_projects_and_chats").text())
        val chat = page.getJSONArray("projects").getJSONObject(0).getJSONArray("chats").getJSONObject(0)
        assertEquals(SESSION, chat.getString("session_id"))
        assertEquals("fix it", chat.getString("title"))

        val refused = call("list_projects_and_chats", JSONObject().put("limit", 0))
        assertTrue(refused.optBoolean("isError"))
        assertTrue(refused.text().startsWith("limit"))
    }

    @Test
    fun `get_location answers the fix as JSON with the timeout it was given`() {
        location = LocationOutcome.Found(Fix(1.5, 2.5, 4f, null, "gps", 0L, 0L), fresh = true)

        val result = call("get_location", JSONObject().put("timeout_seconds", 10))

        assertFalse(result.optBoolean("isError"))
        assertEquals(1.5, JSONObject(result.text()).getDouble("latitude"), 0.0)
        assertEquals(listOf(10), located)
    }

    @Test
    fun `get_location says what to do as an error, and refuses a bad timeout unasked`() {
        val errors = listOf(
            LocationOutcome.Off,
            LocationOutcome.Denied("dev.harness"),
            LocationOutcome.NotShown,
            LocationOutcome.Unanswered,
            LocationOutcome.NoFix(30),
        )
        for (error in errors) {
            location = error
            assertTrue(error.toString(), call("get_location").optBoolean("isError"))
        }
        location = LocationOutcome.Off
        assertTrue(call("get_location").text().startsWith("Location is off"))
        assertEquals(List(errors.size + 1) { 30 }, located)
        located.clear()

        val refused = call("get_location", JSONObject().put("timeout_seconds", 0))
        assertTrue(refused.optBoolean("isError"))
        assertEquals(emptyList<Int>(), located)
    }
}
