package apk.harness

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InFrontTest {

    @Test
    fun `a screen that never left the front and is not in it counts nothing`() {
        assertFalse(inFrontAt(time = 1_000L, inFront = false, leftFrontAt = null))
        assertFalse(inFrontAt(time = Long.MIN_VALUE + 1, inFront = false, leftFrontAt = null))
    }

    @Test
    fun `a screen in front counts`() {
        assertTrue(inFrontAt(time = 1_000L, inFront = true, leftFrontAt = null))
    }

    @Test
    fun `a turn within the slack after leaving counts and one past it does not`() {
        assertTrue(inFrontAt(time = 10_000L, inFront = false, leftFrontAt = 10_000L - AgentTabs.SENT_SLACK_MS + 1))
        assertFalse(inFrontAt(time = 10_000L, inFront = false, leftFrontAt = 10_000L - AgentTabs.SENT_SLACK_MS))
    }
}
