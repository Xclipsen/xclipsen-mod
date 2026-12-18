package de.xclipsen.ircbridge.automation.travel

import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

/**
 * The executor's follow steering ([FollowCursor], [FollowSteer]) and the moving-goal route splice
 * ([TravelTrip.spliceDue], [TravelExecutor.spliceVerdict], a spliced walk taken over from where the feet are), on
 * hand-made legs: no client needed.
 */
class FollowSteerTest {
	/** An L: east from (0.5, 0.5) to (10.5, 0.5), then south to (10.5, 10.5); the corridor two columns wide each way. */
	private fun lWalk(cut: Double = 0.0, corridor: LongOpenHashSet = lCorridor()): FollowWalk = FollowWalk(
		firstStep = 0, endStep = 20,
		xs = doubleArrayOf(0.5, 10.5, 10.5), zs = doubleArrayOf(0.5, 0.5, 10.5),
		cellIndex = intArrayOf(-1, 9, 19), cut = doubleArrayOf(0.0, cut, 0.0), brake = BooleanArray(3),
		corridor = corridor, coast = corridor,
	)

	private fun lCorridor(): LongOpenHashSet = LongOpenHashSet().also { set ->
		for (x in -2..12) for (z in -2..2) set.add(WalkModel.column(x, z))
		for (x in 8..12) for (z in -2..12) set.add(WalkModel.column(x, z))
	}

	private fun straight(fromX: Double, toX: Double): FollowWalk {
		val corridor = LongOpenHashSet().also { set -> for (x in -5..40) for (z in -3..3) set.add(WalkModel.column(x, z)) }
		return FollowWalk(
			0, 10, doubleArrayOf(fromX, toX), doubleArrayOf(0.5, 0.5), intArrayOf(-1, 9), DoubleArray(2), BooleanArray(2), corridor, corridor,
		)
	}

	// ── Progress along the legs ──────────────────────────────────────

	@Test
	fun progressProjectsTheFeetOntoTheLegAndMovesOnAtTheCorner() {
		val cursor = FollowCursor(lWalk())
		assertEquals(4.0, cursor.progress(4.5, 0.9), 1.0E-9, "the feet beside the first leg count by their projection")
		assertEquals(0, cursor.leg)
		assertEquals(13.0, cursor.progress(10.2, 3.5), 1.0E-9, "past the corner: the second leg")
		assertEquals(1, cursor.leg)
		// The cursor never goes back to an earlier leg: feet drifting back near the corner stay on the second leg.
		cursor.progress(9.0, 0.5)
		assertEquals(1, cursor.leg)
	}

	@Test
	fun walkCellsSitAtTheirCentresProjectionAlongTheLegs() {
		val cells = (1..10).map { BlockPos.asLong(it, 64, 0) } + (1..10).map { BlockPos.asLong(10, 64, it) }
		val arcs = FollowCursor(lWalk()).cellArcs(cells)
		assertEquals(1.0, arcs[0], 1.0E-9)
		assertEquals(10.0, arcs[9], 1.0E-9, "the corner cell")
		assertEquals(20.0, arcs[19], 1.0E-9)
		for (i in 1 until arcs.size) assertTrue(arcs[i] >= arcs[i - 1], "cell arcs only grow")
	}

	// ── The look-ahead point ─────────────────────────────────────────

	@Test
	fun lookAheadGrowsWithSpeedUpToItsCap() {
		assertEquals(FollowSteer.LOOKAHEAD_BASE, FollowSteer.lookAhead(0.0), 1.0E-9)
		assertTrue(FollowSteer.lookAhead(0.5) > FollowSteer.lookAhead(0.2))
		assertEquals(FollowSteer.LOOKAHEAD_MAX, FollowSteer.lookAhead(5.0), 1.0E-9)
		val walk = straight(0.5, 30.5)
		val point = DoubleArray(2)
		val cursor = FollowCursor(walk)
		val slow = cursor.lookAhead(5.5, 0.5, 5.0, 0.1, point)
		assertEquals(5.0 + FollowSteer.lookAhead(0.1), slow, 1.0E-9)
		assertEquals(5.5 + FollowSteer.lookAhead(0.1), point[0], 1.0E-9)
		val fast = cursor.lookAhead(5.5, 0.5, 5.0, 0.55, point)
		assertEquals(5.0 + FollowSteer.lookAhead(0.55), fast, 1.0E-9)
	}

	@Test
	fun lookAheadNeverPassesACornerByMoreThanItsCut() {
		val point = DoubleArray(2)
		val sharp = FollowCursor(lWalk(cut = 0.0))
		// 1.5 blocks before the corner with the longest look-ahead: the point stops at the corner itself.
		assertEquals(10.0, sharp.lookAhead(9.0, 0.5, sharp.progress(9.0, 0.5), 2.0, point), 1.0E-9)
		assertEquals(10.5, point[0], 1.0E-9)
		assertEquals(0.5, point[1], 1.0E-9)
		val cut = FollowCursor(lWalk(cut = 1.0))
		// Within the cut the point may round the corner by the cut.
		assertEquals(11.0, cut.lookAhead(9.5, 0.5, cut.progress(9.5, 0.5), 2.0, point), 1.0E-9)
		assertEquals(1.5, point[1], 1.0E-9)
		// Further back than the cut it aims at the corner, not into the turn.
		assertEquals(10.0, cut.lookAhead(8.0, 0.5, cut.progress(8.0, 0.5), 2.0, point), 1.0E-9)
	}

	@Test
	fun lookAheadComesCloserWhereTheStraightWayLeavesTheCorridor() {
		// The corner's inside (x 8..9, z 1..2) is a wall: the chord from before the corner to a point round it cuts it.
		val corridor = lCorridor().also { set -> for (x in 8..9) for (z in 1..2) set.remove(WalkModel.column(x, z)) }
		val cursor = FollowCursor(lWalk(cut = 3.0, corridor = corridor))
		val point = DoubleArray(2)
		val progress = cursor.progress(9.5, 0.5)
		val arc = cursor.lookAhead(9.5, 0.5, progress, 0.55, point)
		assertTrue(arc - progress >= FollowSteer.LOOKAHEAD_MIN - 1.0E-9, "at least the minimum ahead")
		assertTrue(arc - progress < FollowSteer.lookAhead(0.55), "pulled back from the full look-ahead")
		assertTrue(cursor.legs.corridorClear(9.5, 0.5, point[0], point[1]) || arc - progress <= FollowSteer.LOOKAHEAD_MIN + 1.0E-9)
	}

	// ── The careful end (part 1's leftover: no hand-over at full speed) ──

	@Test
	fun endRuleFollowsFarFromTheEndAndWithoutACarefulEnd() {
		assertEquals(FollowSteer.End.FOLLOW, FollowSteer.end(true, 10.0, 0.52, 0.1))
		assertEquals(FollowSteer.End.FOLLOW, FollowSteer.end(false, 0.5, 0.52, 0.1), "a mob trip runs into its last cell")
	}

	@Test
	fun aFastRunSlowsBeforeTheCarefulRulesTakeOver() {
		assertEquals(FollowSteer.End.SLOW, FollowSteer.end(true, 2.0, 0.52, 0.1))
		assertEquals(FollowSteer.End.CAREFUL, FollowSteer.end(true, 1.5, 0.25, 0.1))
		assertEquals(FollowSteer.End.SLOW, FollowSteer.end(true, 2.2, 0.32, 0.1, slowing = true), "a slowing run keeps slowing")
		assertEquals(FollowSteer.End.CAREFUL, FollowSteer.end(true, 0.6, 0.52, 0.1), "about to pass the end: hand over at any speed")
	}

	@Test
	fun theSlowedRunHandsOverAtACarefulSpeedAndCoastsNoFurtherThanTheEnd() {
		// The Galatea case of part 1: 0.52 b/t at Speed 400, the end within the coast. The run coasts on the ground
		// (no forward while SLOW) until the careful rules take over.
		for (start in listOf(2.3, 2.0, 1.6, 1.2)) {
			var remaining = start
			var velocity = 0.52
			var ticks = 0
			var end = FollowSteer.end(true, remaining, velocity, 0.1)
			assertEquals(FollowSteer.End.SLOW, end, "at $start the coast reaches the end")
			while (end == FollowSteer.End.SLOW) {
				velocity *= WalkModel.GROUND_DRAG
				remaining -= velocity
				end = FollowSteer.end(true, remaining, velocity, 0.1, slowing = true)
				ticks++
			}
			assertEquals(FollowSteer.End.CAREFUL, end)
			assertTrue(ticks <= 3, "slows within a few ticks from $start (took $ticks)")
			assertTrue(velocity <= FollowSteer.CAREFUL_END_SPEED || remaining <= FollowSteer.ARRIVE + velocity, "hands over slowly from $start: v=$velocity")
			// The coast left at the hand-over stays near the end (the careful rules brake into the last cell from there).
			val coast = velocity * WalkModel.GROUND_DRAG / (1.0 - WalkModel.GROUND_DRAG)
			assertTrue(coast <= remaining + FollowSteer.ARRIVE + 0.5, "coast $coast from $start with $remaining left")
		}
	}

	// ── The moving-goal route splice ─────────────────────────────────

	@Test
	fun aSpliceIsDueForAMovedGoalOrAShortWalkBehindAMob() {
		val due = { canSplice: Boolean, splicing: Boolean, since: Long, retarget: Boolean, followsMob: Boolean, remaining: Double ->
			TravelTrip.spliceDue(canSplice, splicing, since, 10, retarget, followsMob, remaining)
		}
		assertTrue(due(true, false, 10L, true, false, 20.0), "a moved goal")
		assertTrue(due(true, false, 10L, false, true, 2.0), "a mob walk about to end")
		assertFalse(due(true, false, 10L, false, true, TravelTrip.SPLICE_AHEAD_BLOCKS + 1.0), "enough walk left")
		assertFalse(due(true, false, 10L, false, false, 2.0), "a goal that is no mob plans when the walk ends")
		assertFalse(due(true, false, 9L, true, true, 2.0), "the replan throttle")
		assertFalse(due(true, true, 50L, true, true, 2.0), "one splice in flight at a time")
		assertFalse(due(false, false, 50L, true, true, 2.0), "no follow walk to splice into")
	}

	@Test
	fun onlyTheSpliceInFlightIsTakenAndOnlyIntoARunningWalk() {
		assertEquals(TravelExecutor.Splice.STALE, TravelExecutor.spliceVerdict(null, 7L, walking = true, empty = false))
		assertEquals(TravelExecutor.Splice.STALE, TravelExecutor.spliceVerdict(8L, 7L, walking = true, empty = false))
		assertEquals(TravelExecutor.Splice.WALK_ENDED, TravelExecutor.spliceVerdict(7L, 7L, walking = false, empty = false))
		assertEquals(TravelExecutor.Splice.EMPTY, TravelExecutor.spliceVerdict(7L, 7L, walking = true, empty = true))
		assertEquals(TravelExecutor.Splice.TAKE, TravelExecutor.spliceVerdict(7L, 7L, walking = true, empty = false))
	}

	@Test
	fun aSplicedWalkStartsWhereTheFeetAreNowNotAtItsRequestCell() {
		// Planned from x 2.5, arrived while the feet ran on to x 5.3 at 0.5 b/t: the walk picks up at the feet.
		val spliced = straight(2.5, 20.5)
		val cursor = FollowCursor(spliced)
		val progress = cursor.progress(5.3, 0.7)
		assertEquals(2.8, progress, 1.0E-9)
		val point = DoubleArray(2)
		cursor.lookAhead(5.3, 0.7, progress, 0.5, point)
		assertTrue(point[0] > 5.3 + FollowSteer.LOOKAHEAD_MIN - 1.0E-9, "the pursuit point lies ahead of the feet, not back at the request cell")
		assertTrue(abs(point[1] - 0.5) < 1.0E-9)
	}
}
