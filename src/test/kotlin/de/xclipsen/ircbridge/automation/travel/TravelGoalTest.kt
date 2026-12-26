package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [TravelGoal]: what counts as there, and the way to it from a survey or a search for several cells ([WalkSearch]). */
class TravelGoalTest {
	/** A wall at x 5 whose only gap is at z 15: (6, 0) is near by eye and far on foot, (0, 14) the other way round. */
	private val grid = WalkGrid.floor().box(5, 100, -20, 5, 102, 20).carve(5, 100, 15, 5, 101, 15)
	private val behindTheWall = cell(6, 100, 0)
	private val alongTheWall = cell(0, 100, 14)
	private val either = TravelGoal.AnyOf(LongOpenHashSet(longArrayOf(behindTheWall, alongTheWall)))

	@Test
	fun `near counts within its radius, any of only on its cells`() {
		val near = TravelGoal.Near(10.5, 100.0, 0.5, 2.0)
		assertTrue(near.contains(cell(10, 100, 0)))
		assertTrue(near.contains(cell(10, 98, 0)))
		assertFalse(near.contains(cell(10, 97, 0)))
		assertFalse(near.contains(cell(12, 100, 1)))
		assertTrue(either.contains(behindTheWall))
		assertFalse(either.contains(cell(6, 100, 1)))
		assertEquals(10.0, near.distance(0.5, 100.0, 0.5), 1e-9)
		assertEquals(6.0, either.distance(0.5, 100.0, 0.5), 1e-9)
		assertEquals(behindTheWall, either.nearest(0.5, 100.0, 0.5))
	}

	@Test
	fun `equal goals are the same trip`() {
		assertEquals(TravelGoal.Near(1.0, 2.0, 3.0, 1.5), TravelGoal.Near(1.0, 2.0, 3.0, 1.5))
		assertEquals<TravelGoal>(TravelGoal.AnyOf(behindTheWall), TravelGoal.AnyOf(LongOpenHashSet(longArrayOf(behindTheWall))))
	}

	@Test
	fun `a search for several cells ends at the one with the shortest way`() {
		val search = WalkSearch(grid, cell(0, 100, 0), goals = either.cells)
		assertEquals(WalkSearch.Status.FOUND, search.runAll())
		assertEquals(alongTheWall, assertNotNull(search.partialPath()).cells.last())
	}

	@Test
	fun `between goals nobody can reach the way still leads up to the nearest one`() {
		// Two closed rooms, the start between them: the box around both goals covers it.
		val rooms = WalkGrid.floor().box(-16, 100, -2, -12, 102, 2).carve(-15, 100, -1, -13, 101, 1).box(8, 100, -2, 12, 102, 2).carve(9, 100, -1, 11, 101, 1)
		val goals = LongOpenHashSet(longArrayOf(cell(-14, 100, 0), cell(10, 100, 0)))
		val search = WalkSearch(rooms, cell(0, 100, 0), goals = goals)
		assertEquals(WalkSearch.Status.EXHAUSTED, search.runAll())
		assertEquals(cell(7, 100, 0), assertNotNull(search.partialPath()).cells.last())
	}

	@Test
	fun `a survey gives the cheapest way to the goal, and none to what it did not reach`() {
		val survey = WalkSearch(grid, cell(0, 100, 0), maxBlocks = 40.0).also { it.runAll() }
		assertEquals(alongTheWall, assertNotNull(either.wayIn(survey)).cells.last())
		assertEquals(behindTheWall, assertNotNull(TravelGoal.AnyOf(behindTheWall).wayIn(survey)).cells.last())
		assertNull(TravelGoal.Near(39.5, 100.0, 0.5, 1.0).wayIn(survey))
	}
}
