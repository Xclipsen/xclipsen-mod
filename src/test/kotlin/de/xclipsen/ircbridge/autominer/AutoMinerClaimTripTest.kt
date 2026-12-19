package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.CommissionTracker
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoMinerClaimTripTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private fun commission(name: String, percent: Double, done: Boolean = false) =
		CommissionTracker.Commission(name, percent, done, null, null, null, CommissionTracker.miningFamily(name))

	private val never = Long.MIN_VALUE / 2

	@Test
	fun `every finished commission counts, also the ones that are not mined`() {
		val list = listOf(
			commission("Mithril Miner", 100.0), commission("Goblin Slayer", 40.0, done = true), commission("Titanium Everywhere", 60.0),
		)
		assertEquals(setOf("mithril miner", "goblin slayer"), AutoMinerClaimTrip.doneNames(list))
	}

	@Test
	fun `a trip is due for finished commissions once the pigeon's cooldown has passed`() {
		val done = setOf("mithril miner")
		assertTrue(AutoMinerClaimTrip.due(done, 1000L, emptySet(), 0, never))
		assertFalse(AutoMinerClaimTrip.due(emptySet(), 1000L, emptySet(), 0, never))
		// Other commissions finished shortly after a trip: wait for the cooldown first.
		assertFalse(AutoMinerClaimTrip.due(setOf("titanium everywhere"), 1000L, done, 1, 1000L - AutoMinerClaimTrip.MIN_GAP_TICKS + 1))
		assertTrue(AutoMinerClaimTrip.due(setOf("titanium everywhere"), 1000L, done, 1, 1000L - AutoMinerClaimTrip.MIN_GAP_TICKS))
	}

	@Test
	fun `the same finished commissions again only after a trip that claimed some, and much later`() {
		val done = setOf("mithril miner")
		val end = 1000L
		// The tab list still lags behind the last claim.
		assertFalse(AutoMinerClaimTrip.due(done, end + AutoMinerClaimTrip.MIN_GAP_TICKS, done, 1, end))
		assertTrue(AutoMinerClaimTrip.due(done, end + AutoMinerClaimTrip.SAME_DONE_GAP_TICKS, done, 1, end))
		// The last trip found nothing to claim for them: never again for the same ones (no loop of pigeon clicks).
		assertFalse(AutoMinerClaimTrip.due(done, end + 100 * AutoMinerClaimTrip.SAME_DONE_GAP_TICKS, done, 0, end))
	}
}
