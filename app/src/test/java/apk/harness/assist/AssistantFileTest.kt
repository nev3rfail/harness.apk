package apk.harness.assist

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AssistantFileTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `the settings are read back as they were written`() {
        val file = File(folder.root, "assistant.json")
        val settings = AssistantSettings(micAsked = true)
        writeAssistant(file, settings)
        assertEquals(settings, readAssistant(file))
    }

    @Test
    fun `an unreadable file reads as the defaults`() {
        assertEquals(AssistantSettings(), readAssistant(File(folder.root, "absent.json")))
        assertEquals(AssistantSettings(), decodeAssistant("half a fi"))
    }

    @Test
    fun `a file with the consent fields reads with the microphone record kept`() {
        assertEquals(
            AssistantSettings(micAsked = true),
            decodeAssistant("""{"consented":true,"screenContext":"always","micAsked":true}"""),
        )
        assertEquals(AssistantSettings(), decodeAssistant("""{"consented":true,"screenContext":"always"}"""))
    }

    @Test
    fun `outside a request the screenshot is disabled and the screen text is not`() {
        assertEquals(SHOW_WITH_SCREENSHOT, DISABLED_CONTEXT)
    }

    @Test
    fun `the microphone is blocked only when denied with no rationale after an earlier request`() {
        assertEquals(true, micBlocked(granted = false, rationale = false, askedBefore = true))
        assertEquals(false, micBlocked(granted = false, rationale = false, askedBefore = false))
        assertEquals(false, micBlocked(granted = false, rationale = true, askedBefore = true))
        assertEquals(false, micBlocked(granted = true, rationale = false, askedBefore = true))
    }
}
