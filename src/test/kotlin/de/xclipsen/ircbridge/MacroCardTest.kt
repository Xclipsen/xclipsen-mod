package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.automation.travel.Warps
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MacroCardTest {
	private fun card(
		state: MacroRowState, on: Boolean = true, paused: Boolean = false, fits: Boolean = true, warps: Boolean = false,
		run: MacroRunLog.Open? = null, last: MacroRun? = null,
	) = MacroCard.of(state, on, paused, fits, "Galatea", warps, run, last)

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
	fun `elsewhere it names the place`() {
		assertEquals(MacroCard(MacroGroup.ELSEWHERE, "Galatea", null), card(MacroRowState.Blocked("Only works on Galatea"), fits = false))
	}

	@Test
	fun `elsewhere its button warps to the place, when a warp leads there`() {
		val elsewhere = MacroRowState.Blocked("Only works on Galatea")
		assertEquals(MacroCard(MacroGroup.ELSEWHERE, "Galatea", MacroAction.WARP), card(elsewhere, fits = false, warps = true))
		assertEquals(MacroAction.TURN_ON, card(elsewhere, on = false, fits = false, warps = true).action)
		assertEquals(MacroAction.START, card(MacroRowState.Ready, fits = false, warps = true).action)
		assertNull(card(MacroRowState.Blocked("Tick an ore first"), warps = true).action)
	}

	@Test
	fun `every warp of a place leads to an island it works on`() {
		for (place in listOf(MacroPlace.PRIVATE_ISLAND, MacroPlace.GALATEA, MacroPlace.GLACITE_TUNNELS, MacroPlace.CRYSTAL_HOLLOWS)) {
			val warp = assertNotNull(Warps.byName(assertNotNull(place.warp)), place.name)
			assertTrue(place.fits(warp.island), place.name)
		}
	}

	@Test
	fun `a switched-off module is turned on right there`() {
		val off = MacroRowState.Blocked("Enable the module first")
		assertEquals(MacroCard(MacroGroup.HERE, "Switched off", MacroAction.TURN_ON), card(off, on = false))
		assertEquals(MacroCard(MacroGroup.ELSEWHERE, "Galatea", MacroAction.TURN_ON), card(off, on = false, fits = false))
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
