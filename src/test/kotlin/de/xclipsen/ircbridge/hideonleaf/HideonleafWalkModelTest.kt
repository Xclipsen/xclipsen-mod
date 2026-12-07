package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.hideonleaf.bench.BenchWalkReplay
import de.xclipsen.ircbridge.hideonleaf.bench.BenchWalkReplay.Rules
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [HideonleafWalkModel] through the benchmark's coast replay ([BenchWalkReplay]): walk runs at Speed 350 to 500 with
 * turns of 45, 90 and 135° and starts facing away keep the feet on the columns the planner checked, on a bridge that
 * has ground nowhere else, without stalling. The rules before the walk fixes fail the same runs, so the replay sees
 * the difference.
 */
class HideonleafWalkModelTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0), "air")
	private val stone = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), "stone",
	)
	private val start = BlockPos.asLong(0, 101, 0)

	private fun path(vararg cells: Int): List<Long> = cells.toList().chunked(2).map { BlockPos.asLong(it[0], 101, it[1]) }

	private val shapes = mapOf(
		"90" to path(1, 0, 2, 0, 3, 0, 4, 0, 5, 0, 6, 0, 6, 1, 6, 2, 6, 3, 6, 4, 6, 5),
		// A turn on the last blocks, where the sprint key is up: braking for it and pressing again is a double tap.
		"late turn" to path(1, 0, 2, 0, 3, 0, 4, 0, 5, 0, 5, 1),
		"45" to path(1, 0, 2, 0, 3, 0, 4, 0, 5, 0, 6, 1, 7, 2, 8, 3, 9, 4),
		"135" to path(1, 0, 2, 0, 3, 0, 4, 0, 5, 0, 4, 1, 3, 2, 2, 3, 1, 4),
		"u-turn" to path(1, 0, 2, 0, 3, 0, 4, 0, 5, 0, 5, 1, 4, 1, 3, 1, 2, 1, 1, 1, 0, 1),
		"stairs" to path(1, 0, 2, 0, 3, 0, 3, 1, 4, 1, 5, 1, 5, 2, 6, 2, 7, 2, 7, 3, 8, 3, 9, 3),
		"diagonal" to path(1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 5, 7, 5, 8, 5),
		"straight" to path(*IntArray(24) { if (it % 2 == 0) it / 2 + 1 else 0 }),
	)

	/** Ground (top at y 100) only under the columns the planner checks for [path]: walk cells, corners, overshoot and coast cells. */
	private fun bridge(path: List<Long>): WarpCells {
		val columns = BenchWalkReplay.checkedColumns(path, start)
		return WarpCells { x, y, z -> if (y in 90..100 && columns.contains(BlockPos.asLong(x, 0, z))) stone else air }
	}

	/**
	 * Every shape, speed, start facing (along the first leg, across it, against it) and camera seed under [rules], with
	 * the feet starting at the centre of the start cell or at each of [feet] (x and z within it); with [etherAfter] an
	 * etherwarp follows each walk (its end sneaks).
	 */
	private fun replayAll(
		speeds: DoubleArray, rules: Rules, feet: List<DoubleArray> = listOf(doubleArrayOf(0.5, 0.5)), seeds: Long = 4L, etherAfter: Boolean = false,
		check: (String, Double, BenchWalkReplay.Run) -> Unit,
	) {
		for ((name, shape) in shapes) {
			val cells = bridge(shape)
			for (speed in speeds) {
				for (yaw in floatArrayOf(-90.0f, 0.0f, 180.0f)) {
					for (at in feet) {
						for (seed in 0L until seeds) {
							val run = BenchWalkReplay(cells, speed).replay(shape, start, at[0], at[1], yaw, 0.0f, 10.0f, seed, rules, etherAfter)
							check("$name from ${at[0]},${at[1]} facing $yaw", speed, run)
						}
					}
				}
			}
		}
	}

	@Test
	fun `walk runs keep to the checked columns from Speed 350 to 500`() {
		replayAll(doubleArrayOf(0.35, 0.4, 0.45, 0.5), Rules.CURRENT) { name, speed, run ->
			val label = "$name at speed $speed"
			assertFalse(run.stalled, "$label stalled")
			assertEquals(0, run.unchecked, "$label entered columns the planner never checked")
			assertEquals(0, run.unsupportedTicks, "$label left the bridge")
			assertTrue(run.drift <= HideonleafWalkModel.TURN_OVERSHOOT + 0.05, "$label drifted ${run.drift} off a turn's next leg")
			// The planner checks the cell beyond the last one; the run comes to rest well inside it.
			assertTrue(run.endCoast < 1.0, "$label coasted ${run.endCoast} past its last cell")
			assertEquals(0, run.unforeseenSprints, "$label sprinted where the model took the press for a walk")
		}
	}

	@Test
	fun `a fresh press within the sprint window sprints and the walk model sees it`() {
		// Vanilla's double tap: the trigger a fresh press armed still runs at the next tick (counted down once first).
		assertTrue(HideonleafWalkModel.doubleTap(2, forwardDown = false, shiftDown = false, sprinting = false))
		assertFalse(HideonleafWalkModel.doubleTap(1, forwardDown = false, shiftDown = false, sprinting = false))
		assertFalse(HideonleafWalkModel.doubleTap(7, forwardDown = true, shiftDown = false, sprinting = false))
		assertFalse(HideonleafWalkModel.doubleTap(7, forwardDown = false, shiftDown = true, sprinting = false))
		assertFalse(HideonleafWalkModel.doubleTap(7, forwardDown = false, shiftDown = false, sprinting = true))
		// Speed 400, five cells east and then a turn: 0.8 before the turn cell's centre line at 0.1 blocks per tick, a
		// walking press coasts 0.28 past it, a sprinting one 0.54 (past the 0.4 the planner allows).
		val turn = shapes.getValue("late turn")
		val scratch = DoubleArray(2)
		assertEquals(HideonleafWalkModel.FREE, HideonleafWalkModel.forward(turn, 4, start, 4.7, 0.5, 0.1, 0.0, -90.0f, 0.4, false, false, false, 1.0, scratch))
		assertEquals(HideonleafWalkModel.HOLD, HideonleafWalkModel.forward(turn, 4, start, 4.7, 0.5, 0.1, 0.0, -90.0f, 0.4, false, false, true, 1.0, scratch))
		// The whole run: four sprinting ticks, one braking, then a fresh press within the window. The model without the
		// double tap takes it for a walk and the coast ends about 0.5 past the turn cell's centre line.
		val cells = bridge(turn)
		for (speed in doubleArrayOf(0.4, 0.5)) {
			val model = BenchWalkReplay(cells, speed).replay(turn, start, 0.5, 0.5, -90.0f, 0.0f, 10.0f, 0L, Rules.MODEL)
			assertTrue(model.unforeseenSprints > 0, "speed $speed: no unforeseen sprint without the double tap")
			assertTrue(model.drift > HideonleafWalkModel.TURN_OVERSHOOT + 0.05, "speed $speed: drift ${model.drift} without the double tap")
			val current = BenchWalkReplay(cells, speed).replay(turn, start, 0.5, 0.5, -90.0f, 0.0f, 10.0f, 0L, Rules.CURRENT)
			assertEquals(0, current.unforeseenSprints, "speed $speed: unforeseen sprint")
			assertTrue(current.drift <= HideonleafWalkModel.TURN_OVERSHOOT, "speed $speed: drift ${current.drift}")
		}
	}

	@Test
	fun `walk runs from off-centre starts keep to the checked columns and never stall`() {
		val feet = listOf(0.2, 0.5, 0.8).flatMap { x -> listOf(0.2, 0.5, 0.8).map { z -> doubleArrayOf(x, z) } }
		replayAll(doubleArrayOf(0.35, 0.4, 0.45, 0.5), Rules.CURRENT, feet, seeds = 2L) { name, speed, run ->
			val label = "$name at speed $speed"
			assertFalse(run.stalled, "$label stalled")
			assertEquals(0, run.unchecked, "$label entered columns the planner never checked")
			assertEquals(0, run.unsupportedTicks, "$label left the bridge")
			assertEquals(0, run.unforeseenSprints, "$label sprinted where the model took the press for a walk")
			assertTrue(run.drift <= HideonleafWalkModel.TURN_OVERSHOOT + 0.05, "$label drifted ${run.drift} off a turn's next leg")
			assertTrue(run.endCoast < 1.0, "$label coasted ${run.endCoast} past its last cell")
		}
	}

	@Test
	fun `a run at rest beside its last cell's centre has arrived`() {
		// Speed 500, at rest 0.30 before the last cell's centre and 0.40 beside it, facing the centre: outside the
		// standing arrival radius (0.4), and a walking step from there would coast 0.46 across the leg's centre line (past
		// the 0.4 allowance), so it is held. The feet are in the last cell's column: that counts as arrived.
		val last = path(1, 0)
		val scratch = DoubleArray(2)
		val x = 1.2
		val z = 0.9
		val yaw = Math.toDegrees(kotlin.math.atan2(-(1.5 - x), 0.5 - z)).toFloat()
		assertEquals(HideonleafWalkModel.HOLD, HideonleafWalkModel.forward(last, 0, start, x, z, 0.0, 0.0, yaw, 0.5, false, false, false, 1.0, scratch))
		assertTrue(HideonleafWalkModel.standingIn(last[0], x, z, 0.0))
		assertFalse(HideonleafWalkModel.standingIn(last[0], x, z, 0.1), "moving")
		assertFalse(HideonleafWalkModel.standingIn(last[0], 0.9, z, 0.0), "in the column before")
		// The replay of that rest: the walk model as first written holds the step until the walk stalls, the current
		// rules take the last cell as reached at once.
		val cells = bridge(last)
		val model = BenchWalkReplay(cells, 0.5).replay(last, start, x, z, yaw, 0.0f, 10.0f, 0L, Rules.MODEL)
		assertTrue(model.stalled, "the walk model as first written did not stall")
		val current = BenchWalkReplay(cells, 0.5).replay(last, start, x, z, yaw, 0.0f, 10.0f, 0L, Rules.CURRENT)
		assertFalse(current.stalled, "stalled")
		assertEquals(0, current.ticks)
	}

	@Test
	fun `the end sneak before an etherwarp stays down once pressed and its presses move crouched`() {
		// Speed 500 on the last cell of a straight walk (centre at x 12.5), facing it. Standing 0.6 before the centre, a
		// walking press would coast 0.48 past it (held for the end, 0.45) and a walking step is allowed; crouched (the
		// sneak was down last tick) the press coasts 0.32 and stays short.
		val straight = shapes.getValue("straight")
		val end = straight.size - 1
		val scratch = DoubleArray(2)
		assertEquals(HideonleafWalkModel.STEP_ON, HideonleafWalkModel.forward(straight, end, start, 11.9, 0.5, 0.0, 0.0, -90.0f, 0.5, false, false, false, 1.0, scratch))
		assertEquals(HideonleafWalkModel.FREE, HideonleafWalkModel.forward(straight, end, start, 11.9, 0.5, 0.0, 0.0, -90.0f, 0.5, false, false, false, 0.3, scratch))
		// 1.0 before it at 0.2 blocks per tick: a walking press would coast 0.52 past it, a crouched one stays short.
		assertEquals(HideonleafWalkModel.HOLD_END, HideonleafWalkModel.forward(straight, end, start, 11.5, 0.5, 0.2, 0.0, -90.0f, 0.5, false, false, false, 1.0, scratch))
		assertEquals(HideonleafWalkModel.FREE, HideonleafWalkModel.forward(straight, end, start, 11.5, 0.5, 0.2, 0.0, -90.0f, 0.5, false, false, false, 0.3, scratch))
		// Standing 0.2 past the centre: a walking step would coast 1.28 past it (held), a crouched one 0.52 (a step).
		assertEquals(HideonleafWalkModel.HOLD_END, HideonleafWalkModel.forward(straight, end, start, 12.7, 0.5, 0.0, 0.0, -90.0f, 0.5, false, false, false, 1.0, scratch))
		assertEquals(HideonleafWalkModel.STEP_ON, HideonleafWalkModel.forward(straight, end, start, 12.7, 0.5, 0.0, 0.0, -90.0f, 0.5, false, false, false, 0.3, scratch))
		// Every walk before an etherwarp: the walk model as first written sneaks only on the ticks it holds for the end
		// and releases the sneak for every press in between; the current rules keep it down once pressed, and the
		// crouched presses after it stay on the checked columns without stalling.
		var flips = 0
		var dropped = 0
		replayAll(doubleArrayOf(0.35, 0.4, 0.45, 0.5), Rules.MODEL, etherAfter = true) { _, _, run ->
			flips += run.sneakFlips
			if (run.sneakDropped) dropped++
		}
		assertTrue(flips > 0, "the walk model as first written never released the end sneak")
		assertTrue(dropped > 0, "the walk model as first written never ended a walk with the sneak released")
		val feet = listOf(0.2, 0.5, 0.8).flatMap { x -> listOf(0.2, 0.5, 0.8).map { z -> doubleArrayOf(x, z) } }
		replayAll(doubleArrayOf(0.35, 0.4, 0.45, 0.5), Rules.CURRENT, feet, seeds = 2L, etherAfter = true) { name, speed, run ->
			val label = "$name at speed $speed before an etherwarp"
			assertEquals(0, run.sneakFlips, "$label released the end sneak")
			assertFalse(run.sneakDropped, "$label ended with the sneak up")
			assertFalse(run.stalled, "$label stalled")
			assertEquals(0, run.unchecked, "$label entered columns the planner never checked")
			assertEquals(0, run.unsupportedTicks, "$label left the bridge")
			assertEquals(0, run.unforeseenSprints, "$label sprinted where the model took the press for a walk")
			assertTrue(run.drift <= HideonleafWalkModel.TURN_OVERSHOOT + 0.05, "$label drifted ${run.drift} off a turn's next leg")
			assertTrue(run.endCoast < 1.0, "$label coasted ${run.endCoast} past its last cell")
		}
	}

	@Test
	fun `the walk rules before the fixes cut corners and coast off the leg`() {
		var before = 0
		replayAll(doubleArrayOf(0.35), Rules.BEFORE) { _, _, run -> before += run.unchecked }
		var firstFix = 0
		replayAll(doubleArrayOf(0.4), Rules.FIX3) { _, _, run -> firstFix += run.unchecked }
		assertTrue(before > 0, "the old rules at Speed 350 stayed on the checked columns")
		assertTrue(firstFix > 0, "the first walk fix at Speed 400 stayed on the checked columns")
	}

	@Test
	fun `a standing run short of a turn steps on or turns instead of stalling`() {
		val shape = shapes.getValue("90")
		val scratch = DoubleArray(2)
		// Standing 0.6 before the turn cell's centre line at Speed 500: one walking step would coast 1.08 on, past the
		// turn cell; the straight way to the next cell stays inside the turn cell, so the turn counts as reached.
		assertTrue(HideonleafWalkModel.turnReached(shape, 5, start, 5.9, 0.5, 0.0, scratch))
		// Moving, it does not: the run carries on along the old direction.
		assertFalse(HideonleafWalkModel.turnReached(shape, 5, start, 5.9, 0.5, 0.2, scratch))
		// Standing 0.5 before it at Speed 350, facing it: a sprinting step would coast 0.98 on (past 0.4), a walking one
		// 0.76 stays inside the turn cell.
		assertEquals(HideonleafWalkModel.STEP_ON, HideonleafWalkModel.forward(shape, 5, start, 6.0, 0.5, 0.0, 0.0, -90.0f, 0.35, true, false, false, 1.0, scratch))
		// Within the double-tap window the step sprints too: held.
		assertEquals(HideonleafWalkModel.HOLD, HideonleafWalkModel.forward(shape, 5, start, 6.0, 0.5, 0.0, 0.0, -90.0f, 0.35, true, false, true, 1.0, scratch))
		// Moving there: held.
		assertEquals(HideonleafWalkModel.HOLD, HideonleafWalkModel.forward(shape, 5, start, 6.0, 0.5, 0.2, 0.0, -90.0f, 0.35, true, false, false, 1.0, scratch))
		// Sprinting into the last cell of a straight walk: held for the end.
		val straight = shapes.getValue("straight")
		assertEquals(
			HideonleafWalkModel.HOLD_END,
			HideonleafWalkModel.forward(straight, straight.size - 1, start, 11.0, 0.5, 0.53, 0.0, -90.0f, 0.35, false, true, false, 1.0, scratch),
		)
	}
}
