package de.xclipsen.ircbridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MacroCardTest {
	private fun card(
		state: MacroRowState, on: Boolean = true, paused: Boolean = false, fits: Boolean = true, warp: Boolean = true,
		run: MacroRunLog.Open? = null, last: MacroRun? = null,
	) = MacroCard.of(state, on, paused, fits, "Galatea", warp, run, last)

	private fun openRun(seconds: Int, progress: MacroProgress?): MacroRunLog.Open {
		val log = MacroRunLog()
		var shown = progress?.copy(count = 0L, profit = progress.profit?.let { 0.0 })
		for (second in 0..seconds) {
			log.tick(second * 1_000L, "a", "HUB", false, { shown }, { "" })
			shown = progress
		}
		return log.open!!
	}

	@Test
	fun `what runs, gets ready or was interrupted stands on top`() {
		assertEquals(MacroGroup.ACTIVE to MacroAction.STOP, card(MacroRowState.Running).let { it.group to it.action })
		assertEquals(MacroGroup.ACTIVE to MacroAction.CANCEL, card(MacroRowState.Starting).let { it.group to it.action })
		assertEquals(MacroGroup.ACTIVE to MacroAction.CONTINUE, card(MacroRowState.Ready, paused = true).let { it.group to it.action })
		val stuck = card(MacroRowState.Blocked("Only works on Galatea"), paused = true)
		assertEquals("Only works on Galatea", stuck.line)
		assertNull(stuck.action)
	}

	@Test
	fun `a macro that can start works here wherever that is`() {
		assertEquals(MacroCard(MacroGroup.HERE, "Not run yet", MacroAction.START), card(MacroRowState.Ready, fits = false))
		assertEquals(MacroCard(MacroGroup.HERE, "Tick an ore first", null), card(MacroRowState.Blocked("Tick an ore first")))
	}

	@Test
	fun `elsewhere it names the place and the way there`() {
		val blocked = MacroRowState.Blocked("Only works on Galatea")
		assertEquals(MacroCard(MacroGroup.ELSEWHERE, "Galatea", MacroAction.WARP), card(blocked, fits = false))
		assertNull(card(blocked, fits = false, warp = false).action)
	}

	@Test
	fun `a switched-off module is turned on right there`() {
		val off = MacroRowState.Blocked("Enable the module first")
		assertEquals(MacroCard(MacroGroup.HERE, "Switched off", MacroAction.TURN_ON), card(off, on = false))
		assertEquals(MacroCard(MacroGroup.ELSEWHERE, "Galatea, switched off", MacroAction.TURN_ON), card(off, on = false, fits = false))
	}

	@Test
	fun `the last run in one line`() {
		val run = MacroRun().apply { activeMs = 4_320_000L; count = 9L; unit = "commission" }
		assertEquals("Last: 1h 12m, 9 commissions", MacroCard.lastText(run))
		run.profit = 2_100_000.0
		assertEquals("Last: 1h 12m, 9 commissions, 2.10M", MacroCard.lastText(run))
	}

	@Test
	fun `the numbers of a run, with a rate after the first minute`() {
		assertEquals(listOf("Ran for" to "30s", "Kills" to "20"), card(MacroRowState.Running, run = openRun(30, MacroProgress(20L, "kill"))).facts)
		assertEquals(
			listOf("Ran for" to "30m 00s", "Kills" to "900", "Profit" to "1.50M", "Per hour" to "3.00M"),
			card(MacroRowState.Running, run = openRun(1_800, MacroProgress(900L, "kill", 1_500_000.0))).facts,
		)
		assertEquals(listOf("Ran for" to "30s"), card(MacroRowState.Running, run = openRun(30, null)).facts)
	}
}
