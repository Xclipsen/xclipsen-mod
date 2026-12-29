package de.xclipsen.testmod

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the report of a fairysouls run counts. */
class SimSoulStatsTest {
	private val ids = listOf("a", "b", "c", "d")
	private val end = SimSoulStats.End()

	private fun SimSoulStats.report(now: Int, before: Int = 0, missing: List<String> = emptyList()) = report(now, ids, before, missing)

	@Test
	fun `finds, their times and what is left`() {
		val stats = SimSoulStats()
		stats.reset(1000, setOf("d"))
		stats.onClick("a", 1190)
		stats.onAnswer("a", true, 1200)
		stats.onClick("b", 1595)
		stats.onAnswer("b", true, 1600)
		stats.onNear("c", 12.34)
		stats.onNear("c", 20.0)
		val report = stats.report(1700, before = 1, missing = listOf("c"))
		assertEquals("souls: 3 of 4 found (1 before the start, 2 now), 1 left", report[0])
		assertEquals("time: 35.0 s, 15.0 s per soul, fastest 10.0 s, slowest 20.0 s", report[1])
		assertEquals("left c: no click, 12.3 blocks at the nearest", report.last())
		assertTrue(stats.failures(end).isEmpty())
	}

	@Test
	fun `a click on a soul the mod knows is a failure`() {
		val stats = SimSoulStats()
		stats.reset(0, setOf("d"))
		stats.onClick("d", 40)
		stats.onAnswer("d", false, 45)
		assertEquals(1, stats.doubleVisits)
		assertEquals(listOf("1 known souls visited again"), stats.failures(end))
		assertTrue("double: 1 known to be found and clicked again: d after 2.0 s" in stats.report(50))
	}

	@Test
	fun `a found soul the mod does not know may be visited, once`() {
		val stats = SimSoulStats()
		stats.reset(0)
		stats.onClick("a", 10)
		stats.onAnswer("a", false, 20)
		// On its way before the answer was read.
		stats.onClick("a", 30)
		assertEquals(0, stats.doubleVisits)
		assertTrue(stats.report(50).any { it == "unsure: 1 visited that were found and not known to the mod: a" })
		stats.onClick("a", 200)
		assertEquals(1, stats.doubleVisits)
	}

	@Test
	fun `clicks before the answer are no second visit`() {
		val stats = SimSoulStats()
		stats.reset(0)
		stats.onClick("a", 10)
		stats.onClick("a", 35)
		stats.onAnswer("a", true, 40)
		assertEquals(0, stats.doubleVisits)
		assertEquals(1, stats.finds)
	}

	@Test
	fun `why a soul was left`() {
		val stats = SimSoulStats()
		stats.reset(0)
		stats.onClick("a", 10)
		stats.onTooFar("b")
		val report = stats.report(20, missing = ids)
		assertEquals(listOf("left a: 1 clicks, not enough", "left b: 1 clicks from too far away", "left c: never near", "left d: never near"), report.takeLast(4))
	}

	@Test
	fun `standing is a stall after three seconds, but not in a menu`() {
		val stats = SimSoulStats()
		stats.reset(0)
		for (tick in 1..100) stats.onTick(tick, 0.0, 60.0, 0.0, busy = false)
		for (tick in 101..200) stats.onTick(tick, tick.toDouble(), 60.0, 0.0, busy = false)
		for (tick in 201..400) stats.onTick(tick, 200.0, 60.0, 0.0, busy = true)
		for (tick in 401..440) stats.onTick(tick, 200.0, 60.0, 0.0, busy = false)
		assertEquals("stalls: 1, 5.0 s in all: 5.0 s at 0.0,60.0,0.0", stats.report(441).single { it.startsWith("stalls") })
	}

	@Test
	fun `ways, deaths and menus`() {
		val stats = SimSoulStats()
		stats.reset(0)
		repeat(3) { stats.onWarp(command = false, now = 10) }
		stats.onWarp(command = true, now = 20)
		stats.onDeath("b", 100)
		stats.onDeath(null, 200)
		stats.onMenu(SoulPage.QUEST_LOG)
		stats.onMenu(SoulPage.GUIDE)
		stats.onMenu(SoulPage.QUEST_LOG)
		val report = stats.report(300)
		assertTrue("ways: 3 warps, 1 /warp, 2 deaths: b after 5.0 s, on the way after 10.0 s" in report, report.toString())
		assertTrue("menus: Quest Log 2, Fairy Souls Guide 1" in report, report.toString())
		assertEquals(listOf("no bot ran"), stats.failures(SimSoulStats.End(botRan = false), ids))
	}

	@Test
	fun `with a guide that counts too few a known soul may be clicked once`() {
		val stats = SimSoulStats()
		stats.reset(0, setOf("c", "d"), mayDoubt = true)
		stats.onClick("d", 40)
		stats.onAnswer("d", false, 45)
		assertEquals(0, stats.doubleVisits)
		assertTrue("doubted: 1 known ones clicked once, as the guide counts fewer: d" in stats.report(50))
		stats.onClick("d", 100)
		assertEquals(1, stats.doubleVisits)
	}

	@Test
	fun `after a move of the server the bot has to stop`() {
		val stats = SimSoulStats()
		stats.reset(0)
		stats.onStray("a", 100)
		stats.onWarp(command = false, now = 100 + SimSoulStats.STOP_TICKS)
		assertTrue(stats.failures(SimSoulStats.End(problem = "unexpected teleport"), ids).isEmpty(), "it has to stop there, with nothing found")
		assertTrue("stray: moved away from a after 5.0 s, then nothing more" in stats.report(400))
		stats.onClick("b", 101 + SimSoulStats.STOP_TICKS)
		assertEquals(listOf("went on after the server moved the player away"), stats.failures(end))
	}

	@Test
	fun `a death in a menu needs the guide once more`() {
		val stats = SimSoulStats()
		stats.reset(0)
		stats.onMenu(SoulPage.GUIDE)
		stats.onDeath(null, 20, inMenu = true)
		stats.onMenu(SoulPage.QUEST_LOG)
		assertEquals(listOf("the guide was not opened again after a death in a menu"), stats.failures(end))
		stats.onMenu(SoulPage.GUIDE)
		assertTrue(stats.failures(end).isEmpty())
	}

	@Test
	fun `open souls and no find is a failure, some finds before the cut are not`() {
		val stats = SimSoulStats()
		stats.reset(0)
		val cut = SimSoulStats.End(cut = "the time is up")
		assertEquals(listOf("4 souls were open and none was found"), stats.failures(cut, ids))
		assertTrue(stats.failures(cut).isEmpty(), "nothing was open")
		assertTrue(stats.failures(SimSoulStats.End(cut = "stopped in the step", isOrdered = true), ids).isEmpty())
		stats.onAnswer("a", true, 20)
		assertTrue(stats.failures(cut, listOf("b", "c", "d")).isEmpty())
	}

	@Test
	fun `a stop command that does not end the bot at once is a failure`() {
		assertEquals(null, SimSoulStats.wentOn(0, isRunning = false))
		assertEquals("the bot went on for 5 ticks after the stop command", SimSoulStats.wentOn(5, isRunning = false), "its own end does not count")
		assertEquals("the bot went on for 0 ticks after the stop command", SimSoulStats.wentOn(0, isRunning = true))
		val stats = SimSoulStats()
		stats.reset(0)
		stats.onAnswer("a", true, 20)
		assertEquals(listOf("soulStopIn never happened"), stats.failures(SimSoulStats.End(badStop = "soulStopIn never happened")))
	}

	@Test
	fun `a stop with a problem and a wrong list are failures`() {
		val stats = SimSoulStats()
		stats.reset(0)
		stats.onAnswer("a", true, 20)
		val open = listOf("b", "c", "d")
		assertEquals(listOf("the bot stopped: no way out"), stats.failures(SimSoulStats.End(problem = "no way out"), open))
		assertTrue(stats.failures(SimSoulStats.End(believed = listOf("a")), open).isEmpty())
		assertEquals(listOf("the mod has 2 open souls as found: b, d"), stats.failures(SimSoulStats.End(believed = listOf("a", "b", "d")), open))
	}

	@Test
	fun `a disturbance that never came is a failure`() {
		val stats = SimSoulStats()
		stats.reset(0)
		stats.onAnswer("a", true, 20)
		assertEquals(listOf("soulDeathAt never happened"), stats.failures(end, never = listOf("soulDeathAt")))
	}

	@Test
	fun `several islands have a line each`() {
		val stats = SimSoulStats()
		stats.reset(0, setOf("a"))
		stats.onIsland("HUB", 0)
		stats.onAnswer("b", true, 20)
		stats.onIsland("THE_PARK", 100)
		stats.onPortal()
		stats.onIsland("HUB", 160)
		val report = stats.report(200, ids, 1, listOf("c", "d"), mapOf("HUB" to listOf("a", "b"), "THE_PARK" to listOf("c", "d")))
		assertTrue("ways: 0 warps, 0 /warp, 1 portals, 0 deaths" in report, report.toString())
		assertEquals(
			listOf("island HUB: 1 of 1 found now, 1 before, 7.0 s there", "island THE_PARK: 0 of 2 found now, 0 before, 3.0 s there"),
			report.filter { it.startsWith("island") },
		)
	}

	@Test
	fun `a key that stays down after the end is a failure`() {
		val stats = SimSoulStats()
		stats.reset(0)
		assertEquals(listOf("still pressed after the end: key.sneak"), stats.failures(end, held = listOf("key.sneak")))
	}

	@Test
	fun `Tia takes five a click and never fewer`() {
		assertEquals(2, SimTiaTrade.left(287))
		val trade = SimTiaTrade(2)
		repeat(9) { trade.onFound() }
		assertEquals(listOf("11 souls still wait for Tia"), trade.failures(isDone = true))
		assertTrue(trade.failures(isDone = false).isEmpty())
		assertTrue(trade.click())
		assertTrue(trade.click())
		assertEquals("tia: 10 souls exchanged with 2 clicks, 0 of them with fewer than 5 left, 1 left", trade.report())
		assertTrue(trade.failures(isDone = true).isEmpty())
		assertEquals(false, trade.click())
		assertEquals(1, trade.waiting)
		assertEquals(listOf("1 clicks at Tia with fewer than 5 souls left"), trade.failures(isDone = true))
	}
}
