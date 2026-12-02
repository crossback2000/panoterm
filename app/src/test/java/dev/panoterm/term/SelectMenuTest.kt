package dev.panoterm.term

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Choice prompts on real Claude Code (2.1.334) screens, captured from tmux (resources/prompts). */
class SelectMenuTest {
    private fun screen(name: String): List<String> =
        javaClass.classLoader!!.getResource("prompts/$name.txt")!!.readText().trimEnd('\n').split('\n')

    private fun numbers(p: PanoText.Prompt?) = p!!.opts.map { it.first }

    @Test fun freeFormQuestion() {
        val p = PanoText.findPrompt(screen("ask"))
        assertEquals("Which color do you prefer?", p?.q)
        assertEquals(listOf("1", "2", "3", "4", "5"), numbers(p))
        assertEquals("Red", p!!.opts[0].second)
        assertEquals("Chat about this", p.opts[4].second)
        assertFalse(p.multi)
        // The question rules alone never saw this one.
        assertNull(PanoText.findQuestionPrompt(screen("ask")))
    }

    @Test fun multiSelect() {
        val p = PanoText.findPrompt(screen("multi"))
        assertEquals("Which fruits do you like?", p?.q)
        assertEquals(listOf("1", "2", "3", "4", "5"), numbers(p))
        assertEquals("[ ] Apple", p!!.opts[0].second)
        assertTrue(p.multi)
    }

    @Test fun multiSelectReview() {
        val p = PanoText.findPrompt(screen("review"))
        assertEquals("Which fruits do you like?", p?.q)
        assertEquals(listOf("1" to "Submit answers", "2" to "Cancel"), p!!.opts)
        assertFalse(p.multi)
    }

    @Test fun permissionWithWrappedOptions() {
        val p = PanoText.findPrompt(screen("bash"))
        assertEquals("Do you want to proceed?", p?.q)
        assertEquals(listOf("1", "2", "3", "4"), numbers(p))
        assertEquals("No", p!!.opts[3].second)
    }

    @Test fun tmuxPaneUsesTheSameDetection() {
        for (n in listOf("ask", "multi", "review", "bash")) assertTrue(n, TmuxStatus.findPrompt(screen(n)))
    }

    @Test fun numberedListTypedInClaudesInputBoxIsNotAMenu() {
        val v = listOf(
            "● Done.",
            "",
            "────────────────────────────────────────",
            "❯ 1. fix the login bug",
            "  2. add tests",
            "────────────────────────────────────────",
            "  ⏸ manual mode on · ? for shortcuts",
        )
        assertNull(PanoText.findPrompt(v))
    }

    @Test fun numberedListInOutputIsNotAMenu() {
        val v = listOf("● Steps:", "  1. build", "  2. test", "", "❯ ")
        assertNull(PanoText.findPrompt(v))
    }

    @Test fun numbersMustRunFromOne() {
        assertNull(PanoText.findPrompt(listOf("Pick one", "❯ 2. b", "  3. c")))
        assertNull(PanoText.findPrompt(listOf("Pick one", "❯ 1. a")))
        assertEquals(listOf("1", "2"), numbers(PanoText.findPrompt(listOf("Pick one", "  1. a", "❯ 2. b"))))
    }
}

/** Claude Code working or done, from lines of real 2.1.334 screens. */
class AgentBusyTest {
    private val input = listOf(
        "──────────────────────────────────────",
        "❯ ",
        "──────────────────────────────────────",
    )

    @Test fun spinnerMeansBusy() {
        for (s in listOf("* Slithering… ", "* Transmogrifying… (7s · ↓ 177 tokens)", "✻ Thinking… (12s · esc to interrupt)",
            "· Whatchamacalliting…", "✢ Shenaniganing… (1m 3s · ↑ 2.1k tokens)")) {
            assertTrue(s, PanoText.agentBusy(listOf("● Reading files", s) + input + "  ⏵⏵ auto mode on (shift+tab to cycle)"))
        }
    }

    @Test fun statusLineMeansBusy() {
        assertTrue(PanoText.agentBusy(input + "  ⏵⏵ auto mode on (shift+tab to cycle) · esc to interrupt"))
    }

    @Test fun finishedTurnIsNotBusy() {
        assertFalse(PanoText.agentBusy(listOf("● done", "✻ Sautéed for 16s · done 12:39 PM") + input + "  ⏵⏵ auto mode on (shift+tab to cycle)"))
        assertFalse(PanoText.agentBusy(listOf("✻ Cooked for 9s · done 12:38 PM · 1 shell still running") + input + "  ⏵⏵ auto mode on · 1 shell · ↓ to manage"))
    }

    @Test fun ordinaryOutputIsNotBusy() {
        assertFalse(PanoText.agentBusy(listOf("* Loading… done", "- item…", "Building… (step 2)", "$ ")))
    }
}
