package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.BridgeConfig
import net.minecraft.core.BlockPos
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class HideonleafTargetsTest {
	@BeforeTest
	fun setUp() = reset()

	@AfterTest
	fun tearDown() = reset()

	/** No learned points (the measured defaults stay) and a fresh lobby. */
	private fun reset() {
		HideonleafTargets.load(BridgeConfig(), persistent = false)
		HideonleafTargets.resetLobby()
	}

	@Test
	fun `a re-scout releases every skipped or abandoned Hideonleaf, wherever it is`() {
		val skipped = UUID.randomUUID()
		val abandoned = UUID.randomUUID()
		val won = UUID.randomUUID()
		HideonleafTargets.markDone(skipped, releasable = true)
		HideonleafTargets.markDone(abandoned, releasable = true)
		HideonleafTargets.markDone(won, releasable = false)
		assertEquals(setOf(skipped, abandoned), HideonleafTargets.releaseSkipped())
		assertEquals(setOf(won), HideonleafTargets.doneShulkers)
		assertTrue(HideonleafTargets.releaseSkipped().isEmpty(), "each skip is released once")
	}

	@Test
	fun `a Hideonleaf an in-lobby recovery skipped stays done`() {
		val trapped = UUID.randomUUID()
		// Skipped by the watchdog and released by the re-scout, then skipped by a recovery: not retried again.
		HideonleafTargets.markDone(trapped, releasable = true)
		HideonleafTargets.releaseSkipped()
		assertFalse(trapped in HideonleafTargets.doneShulkers)
		HideonleafTargets.markDone(trapped, releasable = false)
		assertTrue(HideonleafTargets.releaseSkipped().isEmpty())
		assertTrue(trapped in HideonleafTargets.doneShulkers)
	}

	@Test
	fun `a new lobby forgets the done and skipped Hideonleafs`() {
		HideonleafTargets.markDone(UUID.randomUUID(), releasable = true)
		HideonleafTargets.markDone(UUID.randomUUID(), releasable = false)
		HideonleafTargets.resetLobby()
		assertTrue(HideonleafTargets.doneShulkers.isEmpty())
		assertTrue(HideonleafTargets.releaseSkipped().isEmpty())
	}

	@Test
	fun `scout centres are computed once per lobby and spawn knowledge`() {
		val first = HideonleafTargets.scoutCenters()
		assertTrue(first.isNotEmpty(), "the measured defaults alone give centres")
		assertSame(first, HideonleafTargets.scoutCenters(), "the lobby wait asks on every look-around")
		HideonleafTargets.resetLobby()
		val newLobby = HideonleafTargets.scoutCenters()
		assertNotSame(first, newLobby)
		assertEquals(first.map { it.toList() }, newLobby.map { it.toList() })
		// A point learned far east of the known area widens it: the centres move.
		assertTrue(HideonleafTargets.learn(BlockPos(-300, 120, 0), null))
		val learned = HideonleafTargets.scoutCenters()
		assertNotEquals(newLobby.map { it.toList() }, learned.map { it.toList() })
		assertSame(learned, HideonleafTargets.scoutCenters())
	}

	@Test
	fun `spawn points on the Taurus island are dropped`() {
		assertEquals(listOf("-592,95,83"), HideonleafTargets.normalize(listOf("-650,120,140", "-592,95,83")))
	}
}
