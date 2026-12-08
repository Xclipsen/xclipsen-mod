package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.hideonleaf.HideonleafRespawnWait.Due
import kotlin.test.Test
import kotlin.test.assertEquals

/** The respawn wait instead of a hop: one deadline per idle spell, and after a scout only for a close spot due soon. */
class HideonleafRespawnWaitTest {
	@Test
	fun `nothing known or nothing due soon hops at once`() {
		assertEquals(0L, HideonleafRespawnWait.waitMs(emptyList(), scouted = false))
		assertEquals(0L, HideonleafRespawnWait.waitMs(listOf(Due(20_000L, 10.0)), scouted = false))
		// Long overdue says nothing about the next respawn.
		assertEquals(0L, HideonleafRespawnWait.waitMs(listOf(Due(-5_000L, 10.0)), scouted = false))
	}

	@Test
	fun `without a scout a spot due within 6 s is waited for, an overdue one briefly`() {
		assertEquals(4_000L + HideonleafRespawnWait.SLACK_MS, HideonleafRespawnWait.waitMs(listOf(Due(4_000L, 80.0), Due(9_000L, 5.0)), scouted = false))
		assertEquals(HideonleafRespawnWait.SLACK_MS, HideonleafRespawnWait.waitMs(listOf(Due(-1_000L, 80.0)), scouted = false))
	}

	@Test
	fun `after a scout only a close spot due within a few seconds keeps the bot`() {
		// Live 18:43:32: spots killed about 9 s apart came due one after the other; the first was just due (0.0 s).
		val streak = listOf(Due(-200L, 30.0), Due(7_800L, 25.0), Due(16_800L, 60.0), Due(67_000L, 5.0))
		assertEquals(0L, HideonleafRespawnWait.waitMs(streak, scouted = true))
		// A close one due in 2 s is worth the wait; the same one far away (out of sight when it comes) is not.
		assertEquals(2_000L + HideonleafRespawnWait.SLACK_MS, HideonleafRespawnWait.waitMs(listOf(Due(2_000L, 20.0)), scouted = true))
		assertEquals(0L, HideonleafRespawnWait.waitMs(listOf(Due(2_000L, 70.0)), scouted = true))
		assertEquals(0L, HideonleafRespawnWait.waitMs(listOf(Due(5_000L, 20.0)), scouted = true))
	}
}
