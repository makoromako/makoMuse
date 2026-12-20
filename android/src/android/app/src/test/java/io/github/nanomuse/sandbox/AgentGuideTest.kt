package io.github.nanomuse.sandbox

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * makoMuse: the agent's guide in the sandbox (`/usr/local/share/makomuse/AGENT.md`) names every
 * command the app registers for it, so a new command cannot ship without a line there.
 */
class AgentGuideTest {

    private fun source(rel: String): String =
        listOf(rel, "app/$rel").map(::File).first { it.exists() }.readText()

    @Test fun `the guide names every registered command`() {
        val app = source("src/main/java/com/openminis/app/MinisApp.kt")
        val guide = source("src/main/assets/default_mount/usr/local/share/makomuse/AGENT.md")
        val names = Regex("""NativeOffloadServer\.register\(\s*"([a-z0-9-]+)"""").findAll(app).map { it.groupValues[1] }.toSet()
        assertTrue("found the registrations", names.size > 15)
        // the phone's own speech commands only exist with MakoMuse.SYSTEM_SPEECH; minis-debug in debug builds
        val notInGuide = setOf("android-speak", "android-speech", "minis-debug")
        val missing = names - notInGuide - names.filter { guide.contains(it) }.toSet()
        assertTrue("missing from AGENT.md: $missing", missing.isEmpty())
    }

    @Test fun `the guide is plain about what is gone`() {
        val guide = source("src/main/assets/default_mount/usr/local/share/makomuse/AGENT.md")
        assertTrue(guide.contains("`android-speak` and `android-speech` do not exist"))
        assertFalse(guide.contains("\u2014"))
        assertFalse(guide.contains("\u2013"))
    }
}
