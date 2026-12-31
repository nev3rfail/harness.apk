package apk.harness.assist

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PanelStateTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun shot(name: String) = Attachment.Screenshot(folder.newFile(name).apply { writeBytes(ByteArray(10)) }, 10)

    private var asked = 0
    private val host = object : PanelHost {
        override val inSession = true
        override fun dismiss() {}
        override fun start(intent: Intent) = false
        override fun askContext(text: Boolean, shot: Boolean) { asked++ }
        override fun requestMic() {}
        override fun keepScreenOn(on: Boolean) {}
    }

    @Test
    fun `a new screenshot replaces the pending one and deletes its file, and screen text replaces only screen text`() {
        val state = PanelState()
        val first = shot("1.jpg")
        state.screenshotCame(first)
        state.screenTextCame(Attachment.ScreenText("Chrome", "old"))
        val second = shot("2.jpg")
        state.screenshotCame(second)
        state.screenTextCame(Attachment.ScreenText("Maps", "new"))
        assertFalse(first.file.exists())
        assertEquals(listOf(second, Attachment.ScreenText("Maps", "new")), state.attachments)
        assertTrue(state.screenText && state.screenshot)
    }

    @Test
    fun `a removed attachment goes with its file, and a removed screen attachment turns its chip off`() {
        val state = PanelState()
        val image = Attachment.Image(folder.newFile("a.jpg"), "image/jpeg", 10, "a.jpg")
        val document = Attachment.Document(folder.newFile("b.pdf"))
        val screenshot = shot("1.jpg")
        state.screenshotCame(screenshot)
        state.screenTextCame(Attachment.ScreenText("Chrome", "text"))
        state.attachments = state.attachments + image + document
        state.remove(image)
        state.remove(document)
        state.remove(screenshot)
        state.remove(Attachment.ScreenText("Chrome", "text"))
        assertFalse(image.file.exists() || document.file.exists() || screenshot.file.exists())
        assertEquals(emptyList<Attachment>(), state.attachments)
        assertFalse(state.screenText || state.screenshot)
    }

    @Test
    fun `a send with no run deletes the image files it would have written`() {
        val state = PanelState()
        val image = Attachment.Image(folder.newFile("a.jpg"), "image/jpeg", 10, "a.jpg")
        val screenshot = shot("1.jpg")
        state.screenshotCame(screenshot)
        state.attachments = state.attachments + image
        state.field = "look"
        state.send()
        assertFalse(image.file.exists() || screenshot.file.exists())
    }

    @Test
    fun `a delivery to a panel that is not open is dropped with its file`() {
        val state = PanelState.locked()
        val screenshot = shot("1.jpg")
        state.screenshotCame(screenshot)
        state.screenTextCame(Attachment.ScreenText("Chrome", "text"))
        assertFalse(screenshot.file.exists())
        assertEquals(emptyList<Attachment>(), state.attachments)
        assertFalse(state.screenText || state.screenshot)
    }

    @Test
    fun `a null screenshot drops the pending one with its file and says nothing came`() {
        val state = PanelState()
        val screenshot = shot("1.jpg")
        state.screenshotCame(screenshot)
        state.screenshotCame(null)
        assertFalse(screenshot.file.exists())
        assertEquals(emptyList<Attachment>(), state.attachments)
        assertTrue(state.nothingCame)
    }

    @Test
    fun `a tap on a selected chip turns it off and drops its attachment, asking nothing`() {
        val state = PanelState()
        val screenshot = shot("1.jpg")
        state.screenshotCame(screenshot)
        state.screenTextCame(Attachment.ScreenText("Chrome", "text"))
        state.chip(host, text = false, shot = true)
        assertFalse(state.screenshot)
        assertFalse(screenshot.file.exists())
        assertEquals(listOf<Attachment>(Attachment.ScreenText("Chrome", "text")), state.attachments)
        state.chip(host, text = true, shot = false)
        assertFalse(state.screenText)
        assertEquals(emptyList<Attachment>(), state.attachments)
        assertEquals(0, asked)
    }

    @Test
    fun `a request that ends with a chip unanswered turns that chip off and says nothing came`() {
        val state = PanelState()
        state.screenText = true
        state.screenshot = true
        val screenshot = shot("1.jpg")
        state.screenshotCame(screenshot)
        state.requestEnded()
        assertFalse(state.screenText)
        assertTrue(state.screenshot)
        assertTrue(state.nothingCame)
    }

    @Test
    fun `a request that ends with every chip answered says nothing more`() {
        val state = PanelState()
        state.screenTextCame(Attachment.ScreenText("Chrome", "text"))
        state.requestEnded()
        assertTrue(state.screenText)
        assertFalse(state.nothingCame)
    }

    @Test
    fun `an open request alone decides, so a chip turned off takes nothing`() {
        val state = PanelState()
        // Screen text turned off, Screenshot turned off and on: the request is for the screenshot only.
        state.request = ContextRequest(text = false, shot = true)
        assertFalse(state.takeDelivery(Delivery.Structure).take)
        assertTrue(state.takeDelivery(Delivery.Screenshot).take)
    }

    @Test
    fun `with no open request nothing is taken`() {
        assertFalse(PanelState().takeDelivery(Delivery.Structure).take)
        assertFalse(PanelState().takeDelivery(Delivery.Screenshot).take)
    }

    @Test
    fun `screen text turned off during the summon's request is not taken when it comes`() {
        val state = PanelState()
        state.screenText = true
        state.request = ContextRequest(text = true, shot = false)
        state.chip(host, text = true, shot = false)
        assertFalse(state.screenText)
        assertFalse(state.takeDelivery(Delivery.Structure).take)
        assertEquals(0, asked)
    }

    @Test
    fun `a delivery that comes clears what said nothing came`() {
        val state = PanelState()
        state.screenshotCame(null)
        state.screenTextCame(Attachment.ScreenText("Chrome", "text"))
        assertFalse(state.nothingCame)
        state.screenTextCame(null)
        state.screenshotCame(shot("1.jpg"))
        assertFalse(state.nothingCame)
    }

    @Test
    fun `what is heard goes after what was typed before the listen`() {
        assertEquals("hello", afterTyped("", "hello"))
        assertEquals("hello", afterTyped("  ", "hello"))
        assertEquals("look at this: hello there", afterTyped("look at this: ", "hello there"))
        assertEquals("draft hello", afterTyped("draft", "hello"))
        assertEquals("draft", afterTyped("draft", ""))
    }
}
