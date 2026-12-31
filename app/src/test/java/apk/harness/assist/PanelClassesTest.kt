package apk.harness.assist

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class PanelClassesTest {
    /**
     * The app's own names in the warm-up's list still name classes; a rename
     * leaves them behind. D8's synthetic lambdas exist only in the dex, so they
     * are left to the warm-up's own count of names that are gone.
     */
    @Test
    fun `the app's classes in the panel's class list exist`() {
        val list = File("src/main/assets/panel-classes.txt").readLines()
        val gone = list.filter { it.startsWith("apk.harness.") && "\$\$ExternalSynthetic" !in it }
            .filter { runCatching { Class.forName(it, false, javaClass.classLoader) }.isFailure }
        assertEquals(emptyList<String>(), gone)
    }
}
