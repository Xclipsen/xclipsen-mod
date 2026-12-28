package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.travel.EtherwarpStep.LandingVerdict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [EtherwarpStep]: Hypixel's refusal lines, the landing verdict and dropped clicks. */
class EtherwarpStepTest {
	@Test
	fun `refusal lines are recognised, with or without colours`() {
		assertEquals("There are blocks in the way", EtherwarpStep.refusalOf("§cThere are blocks in the way!"))
		assertEquals("No valid etherwarp target", EtherwarpStep.refusalOf("No valid etherwarp target!"))
		assertEquals("not have enough mana", EtherwarpStep.refusalOf("§cYou do not have enough mana to do this!"))
		assertNull(EtherwarpStep.refusalOf("§c2,404/2,404❤     §a321❈ Defense     §b1,281/1,362✎ Mana"))
	}

	@Test
	fun `a mana refusal is told apart from a bad target`() {
		assertTrue(EtherwarpStep.isManaRefusal(EtherwarpStep.refusalOf("§cYou do not have enough mana to do this!")!!))
		assertFalse(EtherwarpStep.isManaRefusal(EtherwarpStep.refusalOf("There are blocks in the way!")!!))
	}

	@Test
	fun `a warp of three blocks or less lands once the teleport came`() {
		assertEquals(LandingVerdict.LANDED, EtherwarpStep.landingVerdict(moved = 2.4, teleported = true, onLanding = true, ticksSinceClick = 2))
		// Not before the server's position packet: the feet may only have slid onto the cell.
		assertEquals(LandingVerdict.WAIT, EtherwarpStep.landingVerdict(moved = 2.4, teleported = false, onLanding = true, ticksSinceClick = 2))
		// A position packet that left the feet where they were (no warp) keeps waiting for the refusal or the timeout.
		assertEquals(LandingVerdict.WAIT, EtherwarpStep.landingVerdict(moved = 0.2, teleported = true, onLanding = false, ticksSinceClick = 4))
	}

	@Test
	fun `a long jump is the warp, on the landing cell or elsewhere`() {
		assertEquals(LandingVerdict.LANDED, EtherwarpStep.landingVerdict(moved = 20.0, teleported = false, onLanding = true, ticksSinceClick = 2))
		assertEquals(LandingVerdict.ELSEWHERE, EtherwarpStep.landingVerdict(moved = 20.0, teleported = true, onLanding = false, ticksSinceClick = 1))
		assertEquals(LandingVerdict.WAIT, EtherwarpStep.landingVerdict(moved = 20.0, teleported = false, onLanding = false, ticksSinceClick = 1))
	}

	@Test
	fun `a transmission of four blocks that lands elsewhere is seen once the teleport came`() {
		assertEquals(LandingVerdict.ELSEWHERE, EtherwarpStep.landingVerdict(moved = 2.6, teleported = true, onLanding = false, ticksSinceClick = 4, least = 2.0))
		assertEquals(LandingVerdict.WAIT, EtherwarpStep.landingVerdict(moved = 2.6, teleported = false, onLanding = false, ticksSinceClick = 4, least = 2.0))
		assertEquals(LandingVerdict.WAIT, EtherwarpStep.landingVerdict(moved = 0.4, teleported = true, onLanding = false, ticksSinceClick = 4, least = 2.0))
	}

	@Test
	fun `a click the crosshair guard dropped is no refusal`() {
		assertTrue(EtherwarpStep.clickDropped(clickTick = 120L, droppedTick = 120L, pending = false))
		// Still queued: vanilla has not consumed it yet.
		assertFalse(EtherwarpStep.clickDropped(clickTick = 120L, droppedTick = 120L, pending = true))
		// An older click was dropped, not this one.
		assertFalse(EtherwarpStep.clickDropped(clickTick = 120L, droppedTick = 80L, pending = false))
		assertFalse(EtherwarpStep.clickDropped(clickTick = -1L, droppedTick = -1L, pending = false))
	}

	@Test
	fun `only a camera on the aim and feet at rest tell that a warp misses from there`() {
		var misses = 0
		repeat(4) { misses = EtherwarpStep.missed(misses, still = true, yawOff = 1.0f, pitchOff = -2.0f) }
		assertEquals(4, misses)
		// The yaw off counts around the circle.
		assertEquals(5, EtherwarpStep.missed(misses, still = true, yawOff = 359.0f, pitchOff = 0.0f))
		assertEquals(0, EtherwarpStep.missed(misses, still = false, yawOff = 0.0f, pitchOff = 0.0f))
		assertEquals(0, EtherwarpStep.missed(misses, still = true, yawOff = 20.0f, pitchOff = 0.0f))
		assertEquals(0, EtherwarpStep.missed(misses, still = true, yawOff = 0.0f, pitchOff = 12.0f))
	}

	@Test
	fun `the click follows the aim within a few varied ticks`() {
		assertEquals(0, EtherwarpStep.clickDelay(0.0))
		assertEquals(3, EtherwarpStep.clickDelay(0.999))
		val delays = (0 until 1000).map { EtherwarpStep.clickDelay(it / 1000.0) }
		assertEquals(setOf(0, 1, 2, 3), delays.toSet())
		assertTrue(delays.average() < 1.0)
		// Chained clicks: never closer than five ticks, however fast the server lands the player.
		val gaps = (0 until 1000).map { EtherwarpStep.clickGap(it / 1000.0) }
		assertEquals(setOf(5, 6, 7, 8), gaps.toSet())
		assertTrue(gaps.average() < 6.5)
	}

	@Test
	fun `running on after the click is no landing`() {
		// Six ticks of a run: a block per tick, no teleport yet.
		assertEquals(LandingVerdict.WAIT, EtherwarpStep.landingVerdict(moved = 1.0, teleported = false, onLanding = false, ticksSinceClick = 6))
	}
}
