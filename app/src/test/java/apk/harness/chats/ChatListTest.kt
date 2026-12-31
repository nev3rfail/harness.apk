package apk.harness.chats

import apk.harness.agents.RunningSession
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatListTest {

    /** A chat named [id], [minutesAgo] before a fixed hour. */
    private fun chat(id: String, minutesAgo: Long, title: String? = null, prompt: String? = "p$id") =
        Chat(
            sessionId = id,
            title = title,
            lastPrompt = prompt,
            modified = HOUR - minutesAgo * 60_000,
            transcript = File("/t/$id.jsonl"),
            backendId = "claude",
        )

    private fun project(path: String?, chats: Int, prefix: String = path ?: "u") = Project(
        path = path,
        reachable = path != null,
        chats = (0 until chats).map { chat("$prefix-$it", it.toLong()) },
    )

    private val many = project("/data/data/dev.harness/files/many", 23)
    private val dev = project("/data/data/dev.harness/files/dev", 3)
    private val loose = project(null, 2)

    private val list = ChatList(
        projects = listOf(many, dev, loose),
        states = mapOf(
            "${many.path}-0" to AgentState.Working,
            "${dev.path}-1" to AgentState.Paused,
        ),
        open = setOf("${many.path}-0", "${dev.path}-1"),
        current = "${many.path}-0",
    )

    private fun answer(arguments: String = "{}") = listChats(list, JSONObject(arguments)).getOrThrow()

    private fun error(arguments: String) = listChats(list, JSONObject(arguments)).exceptionOrNull()!!.message!!

    @Test
    fun `without a project it pages over projects with a preview of each`() {
        val page = answer()
        assertEquals(3, page.getInt("total"))
        assertEquals(0, page.getInt("offset"))
        assertFalse(page.has("next_offset"))
        val projects = page.getJSONArray("projects")
        assertEquals(3, projects.length())
        val first = projects.getJSONObject(0)
        assertEquals(many.path, first.getString("path"))
        assertEquals("files/many", first.getString("name"))
        assertTrue(first.getBoolean("reachable"))
        assertEquals(23, first.getInt("chat_count"))
        assertEquals(PREVIEW_CHATS, first.getJSONArray("chats").length())
        assertEquals("${many.path}-0", first.getJSONArray("chats").getJSONObject(0).getString("session_id"))
        assertEquals("2026-12-31T12:00:00Z", first.getString("last_activity"))
    }

    @Test
    fun `projects page by offset and limit`() {
        val first = answer("""{"limit":2}""")
        assertEquals(2, first.getJSONArray("projects").length())
        assertEquals(2, first.getInt("next_offset"))
        val last = answer("""{"offset":2,"limit":2}""")
        assertEquals(1, last.getJSONArray("projects").length())
        assertTrue(last.getJSONArray("projects").getJSONObject(0).isNull("path"))
        assertEquals("unattributed", last.getJSONArray("projects").getJSONObject(0).getString("name"))
        assertFalse(last.has("next_offset"))
        assertEquals(0, answer("""{"offset":5}""").getJSONArray("projects").length())
    }

    @Test
    fun `a project pages over its own chats`() {
        val first = answer("""{"project":"${many.path}"}""")
        assertEquals(23, first.getInt("total"))
        assertEquals(20, first.getInt("next_offset"))
        val project = first.getJSONArray("projects").getJSONObject(0)
        assertEquals(1, first.getJSONArray("projects").length())
        assertEquals(23, project.getInt("chat_count"))
        assertEquals(20, project.getJSONArray("chats").length())

        val middle = answer("""{"project":"${many.path}","offset":10,"limit":5}""")
        val chats = middle.getJSONArray("projects").getJSONObject(0).getJSONArray("chats")
        assertEquals("${many.path}-10", chats.getJSONObject(0).getString("session_id"))
        assertEquals(15, middle.getInt("next_offset"))

        val last = answer("""{"project":"${many.path}","offset":20}""")
        assertEquals(3, last.getJSONArray("projects").getJSONObject(0).getJSONArray("chats").length())
        assertFalse(last.has("next_offset"))
    }

    @Test
    fun `an empty project argument selects the project naming no directory`() {
        val page = answer("""{"project":""}""")
        assertEquals(2, page.getInt("total"))
        assertTrue(page.getJSONArray("projects").getJSONObject(0).isNull("path"))
    }

    @Test
    fun `a chat says what its drawer row says`() {
        val chats = answer("""{"project":"${many.path}","limit":2}""")
            .getJSONArray("projects").getJSONObject(0).getJSONArray("chats")
        val working = chats.getJSONObject(0)
        assertEquals("p${many.path}-0", working.getString("title"))
        assertFalse(working.has("last_prompt"))
        assertTrue(working.getBoolean("open"))
        assertTrue(working.getBoolean("current"))
        assertEquals("working", working.getString("state"))
        assertEquals("claude", working.getString("backend"))
        assertEquals("2026-12-31T12:00:00Z", working.getString("last_activity"))

        val quiet = chats.getJSONObject(1)
        assertFalse(quiet.getBoolean("open"))
        assertFalse(quiet.has("current"))
        assertFalse(quiet.has("state"))
        assertEquals("2026-12-31T11:59:00Z", quiet.getString("last_activity"))

        val paused = answer("""{"project":"${dev.path}"}""")
            .getJSONArray("projects").getJSONObject(0).getJSONArray("chats").getJSONObject(1)
        assertEquals("paused", paused.getString("state"))
    }

    @Test
    fun `a named chat carries its last prompt under the title`() {
        val named = ChatList(
            projects = listOf(Project("/p", true, listOf(chat("a", 0, title = "fix it", prompt = "again")))),
            states = emptyMap(),
            open = emptySet(),
            current = null,
        )
        val chat = listChats(named, JSONObject()).getOrThrow()
            .getJSONArray("projects").getJSONObject(0).getJSONArray("chats").getJSONObject(0)
        assertEquals("fix it", chat.getString("title"))
        assertEquals("again", chat.getString("last_prompt"))
    }

    @Test
    fun `bad arguments are refused in a sentence`() {
        assertTrue(error("""{"limit":0}""").startsWith("limit is a whole number from 1 to 50"))
        assertTrue(error("""{"limit":51}""").startsWith("limit"))
        assertTrue(error("""{"limit":2.5}""").startsWith("limit"))
        assertTrue(error("""{"offset":-1}""").startsWith("offset is a whole number from 0"))
        assertTrue(error("""{"offset":"x"}""").startsWith("offset"))
        assertEquals(
            "No project has the path /nowhere; call without project for the list.",
            error("""{"project":"/nowhere"}"""),
        )
        val named = ChatList(listOf(dev), emptyMap(), emptySet(), null)
        assertTrue(
            listChats(named, JSONObject("""{"project":""}""")).exceptionOrNull()!!.message!!
                .startsWith("No chat names no folder;"),
        )
    }

    @Test
    fun `the state is the drawer's marker`() {
        fun agent(status: String?) = RunningSession(pid = 1, sessionId = "s", status = status)
        assertNull(agentState(null, paused = true))
        assertEquals(AgentState.Paused, agentState(agent("busy"), paused = true))
        assertEquals(AgentState.Idle, agentState(agent("idle"), paused = false))
        assertEquals(AgentState.Waiting, agentState(agent("waiting"), paused = false))
        assertEquals(AgentState.Working, agentState(agent("busy"), paused = false))
        assertEquals(AgentState.Working, agentState(agent(null), paused = false))
    }

    private companion object {
        /** 2026-12-31T12:00:00Z. */
        const val HOUR = 1_798_718_400_000L
    }
}
