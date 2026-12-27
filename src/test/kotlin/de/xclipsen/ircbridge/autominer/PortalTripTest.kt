package de.xclipsen.ircbridge.autominer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [PortalTrip]: there, wait, back. */
class PortalTripTest {
	private val trip = PortalTrip()

	@Test
	fun `walks there, waits and goes back once the portal is gone`() {
		assertNull(trip.tick(0L, visible = true, there = true))
		trip.found(1_000L)
		assertNull(trip.tick(1_050L, visible = false, there = false))
		assertEquals(PortalTrip.Step.SET_OUT, trip.tick(1_100L, visible = true, there = false))
		assertNull(trip.tick(2_000L, visible = true, there = false))
		assertEquals(PortalTrip.Step.ARRIVED, trip.tick(3_000L, visible = true, there = true))
		assertNull(trip.tick(60_000L, visible = true, there = true))
		assertNull(trip.tick(61_900L, visible = false, there = true), "one update without it is not the end")
		assertEquals(PortalTrip.Step.GONE, trip.tick(62_000L, visible = false, there = true))
		assertFalse(trip.isActive)
	}

	@Test
	fun `mines on when no portal shows up`() {
		trip.found(0L)
		assertNull(trip.tick(4_999L, visible = false, there = false))
		assertEquals(PortalTrip.Step.NOT_FOUND, trip.tick(5_000L, visible = false, there = false))
		assertFalse(trip.isActive)
	}

	@Test
	fun `the shaft is the player's`() {
		trip.found(0L)
		trip.tick(100L, visible = true, there = false)
		trip.entered()
		assertNull(trip.tick(500_000L, visible = false, there = false))
		assertTrue(trip.isActive)
	}
}
