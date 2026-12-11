package de.xclipsen.ircbridge.automation.travel

import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The trip's goal geometry: arrival by the feet and by the planner's cell test, when a moved goal keeps the route, and
 * the legs along a walking guide.
 */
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

	@Test
	fun `a guide is kept while its goal stays, however far its end lies from it`() {
		// The spot's goal (radius 25): the guide ends 24 blocks from it, and the goal has not moved.
		assertTrue(TravelTrip.keepsGuide(-93.5, 47.0, -110.0, -93.5, 47.0, -110.0))
		assertTrue(TravelTrip.keepsGuide(-93.5, 47.0, -110.0, -91.0, 47.0, -108.0))
		assertFalse(TravelTrip.keepsGuide(-93.5, 47.0, -110.0, -80.0, 47.0, -110.0))
	}

	@Test
	fun `a guide knows the walked blocks left from every cell`() {
		val cells = line(5)
		val remaining = TravelTrip.remainingLengths(cells)
		assertEquals(listOf(4.0, 3.0, 2.0, 1.0, 0.0), remaining.toList())
		// A step up and over counts its diagonal.
		val step = longArrayOf(BlockPos.asLong(0, 70, 0), BlockPos.asLong(1, 71, 0))
		assertEquals(Math.sqrt(2.0), TravelTrip.remainingLengths(step)[0], 1e-9)
	}

	@Test
	fun `the player is on the guide near one of its cells`() {
		val cells = line(10)
		assertEquals(3, TravelTrip.attachIndex(cells, 3.5, 70.0, 0.5, 6.0))
		// Between two cells the later one wins.
		assertEquals(4, TravelTrip.attachIndex(cells, 4.0, 70.0, 0.5, 6.0))
		// Ten blocks above the route is off it.
		assertEquals(-1, TravelTrip.attachIndex(cells, 3.5, 80.0, 0.5, 6.0))
	}

	@Test
	fun `a straight guide makes legs as long as the range`() {
		val cells = line(80)
		assertEquals(48, TravelTrip.legEnd(cells, TravelTrip.remainingLengths(cells), 0, 0.5, 70.0, 0.5, TravelTrip.LEG_RANGE))
		// Near the end the leg is the rest; at least one cell ahead.
		assertEquals(79, TravelTrip.legEnd(cells, TravelTrip.remainingLengths(cells), 70, 70.5, 70.0, 0.5, TravelTrip.LEG_RANGE))
		assertEquals(79, TravelTrip.legEnd(cells, TravelTrip.remainingLengths(cells), 79, 79.5, 70.0, 0.5, TravelTrip.LEG_RANGE))
	}

	@Test
	fun `a leg ends before the guide turns back towards the player`() {
		// 20 blocks east, 10 south, then back west below the start: like the way into a crypt under the player.
		val cells = ArrayList<Long>()
		for (x in 0..20) cells += BlockPos.asLong(x, 70, 0)
		for (z in 1..10) cells += BlockPos.asLong(20, 70, z)
		for (x in 19 downTo 0) cells += BlockPos.asLong(x, 70, 10)
		val guide = cells.toLongArray()
		val end = TravelTrip.legEnd(guide, TravelTrip.remainingLengths(guide), 0, 0.5, 70.0, 0.5, TravelTrip.LEG_RANGE)
		// The end lies in the turn (index 20 is the first corner, 30 the second), not on the way back below the start,
		// which is 10 blocks away in a straight line but 50 on foot.
		assertTrue(end in 20..32, "leg end $end")
		assertTrue(TravelTrip.feetDistance(guide[end], 0.5, 70.0, 0.5) > 15.0)
	}

	@Test
	fun `plans aim at cells whose whole column lies within the radius`() {
		// The east dock leg of the Hub sim: radius 2 around a cell centre. The cell two blocks off passes the
		// planner's test with the full radius, but the feet at its far edge are 2.1 blocks away.
		val r = TravelTrip.planRadius(near, 161.5, 69.0, -66.5, 2.0)
		assertEquals(1.29, r, 1e-9)
		assertTrue(TravelTrip.cellWithin(near, 161, 69, -67, r, 160, 69, -67))
		assertFalse(TravelTrip.cellWithin(near, 161, 69, -67, r, 159, 69, -67))
		assertFalse(TravelTrip.cellWithin(near, 161, 69, -67, r, 160, 69, -68))
		// Too small a radius for any neighbour: the goal's own cell.
		assertEquals(0.0, TravelTrip.planRadius(near, 0.9, 70.5, 0.1, 0.8))
		// A column goal ignores the height.
		assertEquals(
			TravelTrip.planRadius(column, 3.5, 70.0, 3.5, 3.0),
			TravelTrip.planRadius(column, 3.5, 75.9, 3.5, 3.0),
		)
	}

	@Test
	fun `feet anywhere in a goal cell of the plans are within the radius`() {
		val offsets = doubleArrayOf(0.0, 0.2, 0.5, 0.8, 0.99)
		for (radius in doubleArrayOf(1.0, 1.5, 2.0, 3.0, 4.5)) for (ox in offsets) for (oz in offsets) for (oy in doubleArrayOf(0.0, 0.5)) {
			val gx = 10 + ox
			val gy = 70 + oy
			val gz = -20 + oz
			val r = TravelTrip.planRadius(near, gx, gy, gz, radius)
			if (r <= 0.0) continue
			for (cx in 4..16) for (cy in 66..74) for (cz in -26..-14) {
				if (!TravelTrip.cellWithin(near, 10, 70, -20, r, cx, cy, cz)) continue
				for (fx in doubleArrayOf(0.0, 0.999)) for (fz in doubleArrayOf(0.0, 0.999)) {
					val distance = TravelTrip.distance(near, gx, gy, gz, cx + fx, cy.toDouble(), cz + fz)
					assertTrue(distance <= radius, "radius $radius goal ($gx, $gy, $gz) cell ($cx, $cy, $cz) corner +$fx/+$fz: $distance")
				}
			}
		}
	}

	/** [count] cells eastwards from (0, 70, 0). */
	private fun line(count: Int): LongArray = LongArray(count) { BlockPos.asLong(it, 70, 0) }
}
