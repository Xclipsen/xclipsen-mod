package de.xclipsen.ircbridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MacroRunLogTest {
	private val log = MacroRunLog(limit = 3) { "id" }
	private var now = 1_000L
	private var shown: MacroProgress? = null
	private val others = HashMap<String, MacroProgress>()

	/** Ticks for [seconds], one every half second. */
	private fun run(macro: String?, seconds: Int, hold: Boolean = false, reason: String = "stopped"): List<MacroRun> = (1..seconds * 2).mapNotNull {
		now += 500L
		log.tick(now, macro, "HUB", hold, { others[it] ?: shown }, { reason })
	}

	@Test
	fun `a run counts its time and what the counters gained`() {
		shown = MacroProgress(100L, "kill", 5_000.0)
		run("a", 1)
		shown = MacroProgress(130L, "kill", 9_000.0)
		run("a", 30)
		val ended = run(null, 1, reason = "no mobs left").single()
		assertEquals("a", ended.macro)
		assertEquals(30_500L, ended.activeMs)
		assertEquals(MacroProgress(30L, "kill", 4_000.0), ended.progress())
		assertEquals("no mobs left", ended.stopReason)
		assertEquals(listOf(ended), log.runs)
		assertNull(log.open)
	}

	@Test
	fun `an interrupted run goes on and adds up, without the time in between`() {
		shown = MacroProgress(0L, "commission")
		run("a", 1)
		shown = MacroProgress(4L, "commission")
		run("a", 20)
		assertTrue(run(null, 60, hold = true).isEmpty())
		val waiting = assertNotNull(log.open)
		assertEquals(20_500L, waiting.activeMs)
		assertEquals(4L, waiting.progress?.count)
		// The macro counts from zero again.
		shown = MacroProgress(0L, "commission")
		run("a", 1)
		shown = MacroProgress(2L, "commission")
		run("a", 10)
		assertEquals(6L, run(null, 1).single().count)
	}

	@Test
	fun `a start that fails right away is no run and another macro ends the open one`() {
		shown = null
		run("a", 5)
		assertTrue(run(null, 1).isEmpty())
		assertNull(log.last("a"))
		run("a", 20)
		assertEquals("a", run("b", 1).single().macro)
		assertEquals("b", log.open?.macro)
		assertNull(log.last("a")?.progress())
	}

	@Test
	fun `only the newest runs are kept`() {
		repeat(5) { index ->
			run("m$index", 11)
			run(null, 1)
		}
		assertEquals(listOf("m2", "m3", "m4"), log.runs.map { it.macro })
	}

	@Test
	fun `counters that were set back meanwhile go on from zero`() {
		shown = MacroProgress(50L, "kill", 900.0)
		run("a", 1)
		shown = MacroProgress(60L, "kill", 1_000.0)
		run("a", 10)
		shown = MacroProgress(0L, "kill", 0.0)
		run("a", 2)
		shown = MacroProgress(70L, "kill", 800.0)
		run("a", 2)
		assertEquals(MacroProgress(80L, "kill", 900.0), run(null, 1).single().progress())
	}

	@Test
	fun `the next macro's counters do not count for the one before`() {
		shown = MacroProgress(0L, "kill", 0.0)
		others["b"] = MacroProgress(7L, "block")
		run("a", 1)
		shown = MacroProgress(5L, "kill", 100.0)
		run("a", 20)
		assertEquals(MacroProgress(5L, "kill", 100.0), run("b", 1).single().progress())
		assertEquals(0L, log.open?.progress?.count ?: 0L)
	}

	@Test
	fun `the numbers as text`() {
		assertEquals("1 kill", MacroProgress(1L, "kill").countText())
		assertEquals("1,200 kills", MacroProgress(1_200L, "kill").countText())
	}
}
