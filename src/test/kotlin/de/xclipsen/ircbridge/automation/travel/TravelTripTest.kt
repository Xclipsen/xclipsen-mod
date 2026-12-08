package de.xclipsen.ircbridge.automation.travel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The trip's goal geometry: arrival by the feet and by the planner's cell test, and when a moved goal keeps the route. */
class TravelTripTest {
	private val near = TravelGoal.Kind.NEAR
	private val column = TravelGoal.Kind.NEAR_COLUMN

	@Test
	fun `a goal is reached within its radius, a column goal at any height`() {
		assertTrue(TravelTrip.within(near, 10.0, 101.0, 0.0, 2.0, 8.5, 101.0, 0.5))
		assertFalse(TravelTrip.within(near, 10.0, 101.0, 0.0, 2.0, 7.5, 101.0, 0.0))
		// Two blocks below the goal is out of a 1.5 radius, but not for a column goal.
		assertFalse(TravelTrip.within(near, 10.0, 101.0, 0.0, 1.5, 10.0, 99.0, 0.0))
		assertTrue(TravelTrip.within(column, 10.0, 101.0, 0.0, 1.5, 10.0, 99.0, 0.0))
		assertEquals(5.0, TravelTrip.distance(near, 0.0, 0.0, 0.0, 3.0, 0.0, 4.0))
		assertEquals(5.0, TravelTrip.distance(column, 0.0, 50.0, 0.0, 3.0, 0.0, 4.0))
	}

	@Test
	fun `the cell test is the planner's own, on block coordinates`() {
		// Feet at x 8.9 are 1.1 from x 10, but the planner measures cell 8 against block 10: 2.0.
		assertTrue(TravelTrip.cellWithin(near, 10, 101, 0, 2.0, 8, 101, 0))
		assertFalse(TravelTrip.cellWithin(near, 10, 101, 0, 1.9, 8, 101, 0))
		assertTrue(TravelTrip.cellWithin(near, 0, 101, 0, 0.0, 0, 101, 0))
		assertFalse(TravelTrip.cellWithin(near, 0, 101, 0, 1.0, 0, 103, 0))
		assertTrue(TravelTrip.cellWithin(column, 0, 101, 0, 1.0, 0, 140, 1))
	}

	@Test
	fun `a goal that moved less than the retarget distance or its radius keeps the route`() {
		val retarget = TravelTrip.DEFAULT_RETARGET_DISTANCE
		assertTrue(TravelTrip.keepsRoute(near, 0.0, 101.0, 0.0, 1.0, 101.0, 1.0, 0.5, retarget))
		assertFalse(TravelTrip.keepsRoute(near, 0.0, 101.0, 0.0, 2.0, 101.0, 0.0, 0.5, retarget))
		// A wide goal follows its radius.
		assertTrue(TravelTrip.keepsRoute(near, 0.0, 101.0, 0.0, 2.9, 101.0, 0.0, 3.0, retarget))
		assertFalse(TravelTrip.keepsRoute(near, 0.0, 101.0, 0.0, 3.1, 101.0, 0.0, 3.0, retarget))
		// A mob jumping up and down keeps a column route, not a point route.
		assertTrue(TravelTrip.keepsRoute(column, 0.0, 101.0, 0.0, 0.0, 104.0, 0.0, 0.5, retarget))
		assertFalse(TravelTrip.keepsRoute(near, 0.0, 101.0, 0.0, 0.0, 104.0, 0.0, 0.5, retarget))
	}
}
