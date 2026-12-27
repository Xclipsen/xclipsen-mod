package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.core.BlockPos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Stairs and slopes are ground like any other: walked up without the jump key wherever the body steps up by itself and run
 * down at full speed, over several steps at once, but never off their side. Speed 400 with the Autostep and Jump Boost is the
 * player's normal body, 100 to 500 without them must do as well.
 */
class WalkStairsTest {
	private val speeds = listOf(0.4, 0.1, 0.2, 0.3, 0.5)

	/** A slope between two standing cells. */
	private class Slope(val name: String, val grid: WalkGrid, val low: Long, val high: Long) {
		override fun toString() = name
	}

	/** Up along x from x 0: [height] steps of [info] (stone: full blocks) every [run] blocks, [half] blocks wide to each side, nothing beside them. */
	private fun straight(name: String, height: Int, run: Int = 1, half: Int = 0, info: (Int) -> WarpBlockInfo): Slope {
		val grid = WalkGrid(0).box(-20, 99, -half, -1, 99, half)
		var x = 0
		for (step in 0 until height) repeat(run) { along ->
			grid.box(x, 100 + step, -half, x, 100 + step, half, if (along == 0) info(step) else WalkGrid.STONE)
			x++
		}
		grid.box(x, 99 + height, -half, x + 20, 99 + height, half)
		return Slope(name, grid, cell(-9, 100, 0), cell(x + 8, 100 + height, 0))
	}

	private fun stairs(height: Int, run: Int = 1) = straight("stairs 1:$run", height, run) { WalkGrid.STAIRS[0] }

	private fun blocks(height: Int, run: Int = 1) = straight("blocks 1:$run", height, run) { WalkGrid.STONE }

	/** [flights] flights of [steps] stairs, [width] wide, around a square with a landing at every corner and nothing beside them. */
	private fun spiral(flights: Int, steps: Int, width: Int): Slope {
		val grid = WalkGrid(0).box(-8, 99, -8, -1, 99, width + 3)
		val dirs = arrayOf(1 to 0, 0 to 1, -1 to 0, 0 to -1)
		var x = 0
		var y = 99
		var z = 0
		var last = 0L
		for (flight in 0 until flights) {
			val (dx, dz) = dirs[flight % 4]
			val (sx, sz) = dirs[(flight + 3) % 4]
			val up = WalkGrid.STAIRS[(0 until 4).first { WalkCells.DIRECTIONS_X[it] == dx && WalkCells.DIRECTIONS_Z[it] == dz }]
			repeat(steps) {
				for (w in 0 until width) grid.set(x + sx * w, y + 1, z + sz * w, up)
				y++
				x += dx
				z += dz
			}
			for (a in 0 until width) for (w in 0 until width) grid.set(x + dx * a + sx * w, y, z + dz * a + sz * w)
			last = cell(x + (dx + sx) * (width / 2), y + 1, z + (dz + sz) * (width / 2))
			x += dirs[(flight + 1) % 4].first
			z += dirs[(flight + 1) % 4].second
		}
		return Slope("spiral of $steps, $width wide", grid, cell(-3, 100, width / 2), last)
	}

	/** Ground of full blocks, [height] blocks high at (x, z), walked from ([from], [from]) to ([to], [to]). */
	private fun ground(name: String, from: Int, to: Int, height: (Int, Int) -> Int): Slope {
		val grid = WalkGrid(0)
		for (x in from - 3..to + 3) for (z in from - 3..to + 3) grid.box(x, 96 + height(x, z), z, x, 99 + height(x, z), z)
		return Slope(name, grid, cell(from, 100 + height(from, from), from), cell(to, 100 + height(to, to), to))
	}

	/** A body that a flight down a few steps does not hurt. */
	private fun boots(stepHeight: Double, speed: Double) = WalkPhysics(stepHeight = stepHeight, speed = speed, featherFalling = 10)

	private fun body(slope: Slope, from: Long, to: Long, speed: Double, stepHeight: Double): WalkBody {
		val body = WalkBody(slope.grid, BlockPos.getX(from) + 0.5, BlockPos.getY(from).toDouble(), BlockPos.getZ(from) + 0.5, speed)
		body.stepHeight = stepHeight
		body.yaw = EtherwarpRays.yawOf((BlockPos.getX(to) - BlockPos.getX(from)).toDouble(), (BlockPos.getZ(to) - BlockPos.getZ(from)).toDouble())
		return body
	}

	/** Walks [slope]: there is nothing beside it, so feet that leave it at the side never arrive. */
	private fun run(slope: Slope, up: Boolean, speed: Double, stepHeight: Double): WalkOutcome {
		val from = if (up) slope.low else slope.high
		val to = if (up) slope.high else slope.low
		val body = body(slope, from, to, speed, stepHeight)
		val name = "$slope ${if (up) "up" else "down"} speed $speed step $stepHeight"
		val outcome = assertNotNull(walk(slope.grid, body, to, 900, boots(stepHeight, speed)), name)
		assertTrue(outcome.arrived, "$name: stuck at ${outcome.at}")
		assertEquals(BlockPos.getY(to).toDouble(), body.y, 0.01, name)
		return outcome
	}

	/** Ticks of the body along x with sprint and forward held all the way: nothing gets over the slope quicker. */
	private fun held(slope: Slope, up: Boolean, speed: Double, stepHeight: Double): Int {
		val from = if (up) slope.low else slope.high
		val to = if (up) slope.high else slope.low
		val body = body(slope, from, to, speed, stepHeight)
		val end = BlockPos.getX(to) + 0.5
		var ticks = 0
		while (if (up) body.x < end else body.x > end) {
			body.tick(1, 0, jump = false, sprint = true, sneak = false)
			check(++ticks < 900) { "$slope is no slope the body walks" }
		}
		return ticks
	}

	@Test
	fun `straight stairs and slopes take no jump and hardly longer than holding the keys`() {
		val mixed = listOf(WalkGrid.STAIRS[0], WalkGrid.STONE, WalkGrid.STAIRS[0], WalkGrid.STAIRS[0], WalkGrid.STONE)
		val slopes = listOf(stairs(6), stairs(14), stairs(8, run = 2), blocks(6), blocks(14), blocks(8, run = 2), straight("mixed", 10) { mixed[it % 5] })
		for (slope in slopes) for (speed in speeds) for (stepHeight in listOf(1.2, 0.6)) for (up in listOf(true, false)) {
			// Full blocks are no step for a body without the talisman.
			if (up && stepHeight < 1.0 && !slope.name.startsWith("stairs")) continue
			val outcome = run(slope, up, speed, stepHeight)
			val held = held(slope, up, speed, stepHeight)
			val name = "$slope up=$up speed $speed step $stepHeight: ${outcome.ticks} ticks, $held with the keys held"
			assertEquals(0, outcome.jumps, name)
			assertEquals(0, outcome.sneaked, name)
			assertTrue(held >= outcome.ticks * 0.85 - 1, name)
		}
	}

	@Test
	fun `slabs and snow are walked up and down like level ground`() {
		// Half a block per block: slab, then the full block at its height.
		val grid = WalkGrid(0).box(-20, 99, 0, -1, 99, 0)
		for (x in 0 until 12) grid.set(x, 100 + x / 2, 0, if (x % 2 == 0) WalkGrid.SLAB else WalkGrid.STONE)
		grid.box(12, 105, 0, 32, 105, 0).box(14, 106, 0, 16, 106, 0, WalkGrid.SNOW_4)
		val slope = Slope("slabs", grid, cell(-9, 100, 0), cell(24, 106, 0))
		for (speed in speeds) for (up in listOf(true, false)) {
			val outcome = run(slope, up, speed, 0.6)
			assertEquals(0, outcome.jumps)
			assertTrue(held(slope, up, speed, 0.6) >= outcome.ticks * 0.85 - 1, "up=$up speed $speed: ${outcome.ticks} ticks, ${held(slope, up, speed, 0.6)} with the keys held")
		}
	}

	@Test
	fun `winding stairs are walked without a jump and never left at the side`() {
		for (steps in listOf(3, 6)) for (width in 1..3) for (speed in speeds) for (stepHeight in listOf(1.2, 0.6)) {
			val slope = spiral(5, steps, width)
			val up = run(slope, up = true, speed, stepHeight)
			assertEquals(0, up.jumps)
			val down = run(slope, up = false, speed, stepHeight)
			assertEquals(0, down.jumps)
			// The run has to turn on every landing (a single block between two holes aside); 1.8 is the slowest of 100 starts.
			if (width > 1) {
				val straight = held(stairs(5 * steps), up = false, speed, stepHeight)
				assertTrue(down.ticks < straight * 1.85, "$slope speed $speed: ${down.ticks} ticks down, $straight on straight stairs")
			}
		}
	}

	@Test
	fun `slopes are walked across too, down over their steps and up without a jump with the talisman`() {
		val slopes = listOf(
			ground("diagonal 1:2", -3, 15) { x, z -> ((x + z) / 2).coerceIn(0, 12) },
			ground("diagonal 1:4", -3, 15) { x, z -> ((x + z) / 4).coerceIn(0, 6) },
			ground("across 1:1", -3, 15) { x, _ -> x.coerceIn(0, 12) },
			ground("hill", -3, 6) { x, z -> max(0, 6 - hypot(x - 6.0, z - 6.0).toInt()) },
		)
		for (slope in slopes) for (speed in speeds) {
			val flat = hypot(BlockPos.getX(slope.high) - BlockPos.getX(slope.low) + 0.0, BlockPos.getZ(slope.high) - BlockPos.getZ(slope.low) + 0.0) / WalkPhysics(speed = speed).runSpeed + 6
			val up = run(slope, up = true, speed, 1.2)
			assertEquals(0, up.jumps, "$slope")
			assertTrue(up.ticks <= flat * 1.3, "$slope up speed $speed: ${up.ticks} ticks, $flat flat")
			for (stepHeight in listOf(1.2, 0.6)) {
				val down = run(slope, up = false, speed, stepHeight)
				assertEquals(0, down.jumps, "$slope")
				// A fall takes its time: two ticks a block.
				val fall = BlockPos.getY(slope.high) - BlockPos.getY(slope.low)
				assertTrue(down.ticks <= flat * 1.2 + fall * 2, "$slope down speed $speed: ${down.ticks} ticks, $flat flat")
			}
		}
	}

	@Test
	fun `a run down stairs ends before the lava or the hole behind a tight turn`() {
		for (lava in listOf(true, false)) for (speed in speeds) for (landing in 1..2) {
			// Down along -x onto a landing of one or two blocks, then left along z; behind the landing it goes down.
			val grid = WalkGrid(0).box(9, 108, -1, 30, 108, 1)
			for (step in 0 until 9) grid.box(step, 100 + step, -1, step, 100 + step, 1, WalkGrid.STAIRS[0])
			grid.box(-landing, 99, -1, -1, 99, 20)
			if (lava) grid.box(-20, 98, -10, -landing - 1, 98, 30).box(-20, 99, -10, -landing - 1, 99, 30, WalkGrid.LAVA)
			val body = WalkBody(grid, 20.5, 109.0, 0.5, speed)
			body.yaw = 90.0f
			val outcome = assertNotNull(
				walk(grid, body, cell(-1, 100, 18), 400) { tick, _ ->
					assertTrue(body.y > 99.9, "speed $speed landing $landing lava $lava: off the landing at tick $tick (${body.x}, ${body.y}, ${body.z})")
				},
			)
			assertTrue(outcome.arrived, "speed $speed landing $landing lava $lava: stuck at ${outcome.at}")
		}
	}

	@Test
	fun `right after a sneak the feet wait at the step for the talisman instead of jumping`() {
		val grid = WalkGrid.floor().box(3, 100, -20, 40, 100, 20)
		val autostep = WalkPhysics(stepHeight = 1.2, speed = 0.4)
		fun ticks(without: Int): Int {
			val body = WalkBody(grid, 0.5, 100.0, 0.5, 0.4)
			body.yaw = -90.0f
			body.stepHeight = if (without > 0) 0.6 else 1.2
			val outcome = assertNotNull(walk(grid, body, cell(12, 101, 0), planned = autostep) { tick, _ -> if (tick > without) body.stepHeight = 1.2 })
			assertTrue(outcome.arrived)
			assertEquals(0, outcome.jumps)
			return outcome.ticks
		}
		// The height is back a few ticks after the sneak; the run up to the step takes about as long.
		val usual = ticks(0)
		for (without in 3..12) assertTrue(ticks(without) <= usual + without, "$without ticks without the height: ${ticks(without)} against $usual")
	}

	@Test
	fun `with the talisman switched off on the way one new plan jumps`() {
		val grid = WalkGrid.floor().box(3, 100, -20, 40, 100, 20)
		val tracker = Autostep.Tracker()
		tracker.sample(1.2, shiftSent = false)
		tracker.sample(0.6, shiftSent = true)
		var planned = WalkPhysics(stepHeight = tracker.planned(0.6), speed = 0.4)
		var plans = 1
		for (tick in 1..40) {
			tracker.sample(0.6, shiftSent = false)
			val now = WalkPhysics(stepHeight = tracker.planned(0.6), speed = 0.4)
			if (now.movesDiffer(planned)) {
				plans++
				assertTrue(tick >= Autostep.SETTLE_TICKS, "tick $tick")
			}
			planned = now
		}
		assertEquals(2, plans)
		val body = WalkBody(grid, 0.5, 100.0, 0.5, 0.4)
		body.yaw = -90.0f
		val outcome = assertNotNull(walk(grid, body, cell(12, 101, 0), planned = planned))
		assertTrue(outcome.arrived)
		assertEquals(1, outcome.jumps)
	}

	@Test
	fun `with a high Jump Boost a jump still lands on its block`() {
		for (width in 0..2) for (speed in speeds) {
			val grid = WalkGrid(0).box(-20, 99, -width, 2, 99, width).box(3, 100, -width, 20, 100, width)
			val body = WalkBody(grid, -6.5, 100.0, 0.5, speed)
			body.yaw = -90.0f
			body.jumpStrength = 0.82
			val outcome = assertNotNull(walk(grid, body, cell(12, 101, 0), planned = WalkPhysics(jumpStrength = 0.82, safeFallDistance = 7.0, speed = speed)))
			assertTrue(outcome.arrived, "width $width speed $speed: ${outcome.at}")
			assertEquals(1, outcome.jumps, "width $width speed $speed")
			assertEquals(101.0, body.y, 0.01, "width $width speed $speed")
		}
	}

	@Test
	fun `the search takes the quicker way, stairs or a detour`() {
		// Up five blocks by stairs straight ahead; a level way around leads to a ramp of full blocks beside them.
		val grid = WalkGrid.floor(-20, 0).box(0, 100, -20, 30, 104, 20).carve(0, 100, -20, 5, 104, 20)
		for (step in 0 until 5) grid.set(1 + step, 100 + step, 0, WalkGrid.STAIRS[0]).box(1 + step, 100 + step, 8, 1 + step, 100 + step, 8)
		grid.box(1, 99, -20, 5, 99, 20)
		fun way(speed: Double, stepHeight: Double): Int {
			val search = WalkSearch(grid, cell(-6, 100, 4), cell(12, 105, 4), physics = boots(stepHeight, speed))
			assertEquals(WalkSearch.Status.FOUND, search.runAll())
			return assertNotNull(search.partialPath()).cells.map(BlockPos::getZ).let { z -> if (z.min() <= 0) 0 else z.max() }
		}
		// Jumps cost a run far more than stairs; with the talisman its blocks cost half of what stairs do.
		assertEquals(0, way(speed = 0.4, stepHeight = 0.6))
		assertEquals(8, way(speed = 0.4, stepHeight = 1.2))
		assertEquals(0, way(speed = 0.1, stepHeight = 0.6))
	}

	@Test
	fun `a run from stairs onto ice stops before the hole behind it`() {
		for (speed in speeds) for (length in 4..12) {
			val grid = WalkGrid(80).box(-20, 104, -3, 0, 104, 3)
			for (step in 1..4) grid.box(step, 105 - step, -3, step, 105 - step, 3, WalkGrid.STAIRS[1])
			grid.box(5, 100, -3, 4 + length, 100, 3, WalkGrid.ICE)
			val body = WalkBody(grid, -7.5, 105.0, 0.5, speed)
			body.yaw = -90.0f
			val goal = 3 + length
			val outcome = assertNotNull(walk(grid, body, cell(goal, 101, 0)), "speed $speed, ice $length")
			assertTrue(outcome.arrived, "speed $speed, ice $length: ${outcome.at}")
			assertEquals(101.0, body.y, 0.01, "speed $speed, ice $length: slid off at ${body.x}")
		}
	}

	@Test
	fun `the look-ahead slides on over the ground it meets`() {
		fun rest(floor: WarpBlockInfo): WalkEdges.Rest {
			val grid = WalkGrid(80).box(-5, 99, -2, 1, 99, 2).box(2, 99, -2, 3, 99, 2, floor)
			val body = WalkBody(grid, 0.5, 100.0, 0.5, 0.4)
			body.vx = 1.0
			return WalkEdges.slide(grid, body, 100.0, null)
		}
		assertEquals(WalkEdges.Rest.STAYS, rest(WalkGrid.STONE))
		assertEquals(WalkEdges.Rest.FALLS, rest(WalkGrid.ICE))
	}

	@Test
	fun `an end on level ground behind the stairs is reached exactly, one at their foot or right after the landing from near it`() {
		val grid = WalkGrid(80).box(-20, 104, -1, 0, 104, 1)
		for (step in 1..4) grid.box(step, 105 - step, -1, step, 105 - step, 1, WalkGrid.STAIRS[1])
		grid.box(5, 100, -1, 30, 100, 1)
		fun arrives(goal: Int, before: Double, from: Double): Boolean {
			val search = WalkSearch(grid, cell(-7, 105, 0), cell(goal, 101, 0)).also { it.runAll() }
			val follower = WalkFollower(grid, WalkPath.smooth(grid, assertNotNull(search.partialPath())))
			follower.update(0.5, 105.0, 0.5, 0.3, 0.0, true)
			val x = goal + 0.5 - before
			follower.update(x - 0.3, from, 0.5, 0.3, 0.0, true)
			return follower.update(x, 101.0, 0.5, 0.3, 0.0, true).arrived
		}
		assertEquals(false, arrives(goal = 8, before = 1.2, from = 101.0), "short of it on the level")
		assertEquals(true, arrives(goal = 8, before = 0.2, from = 101.0))
		assertEquals(true, arrives(goal = 8, before = 1.2, from = 102.0), "just landed")
		assertEquals(true, arrives(goal = 5, before = 1.2, from = 101.5), "the stairs end there")
	}

	@Test
	fun `high over a turn of the stairs a run has not passed it yet`() {
		// Eight stairs down along x, a landing, and back down under them.
		val grid = WalkGrid(80).box(-8, 108, 0, -1, 108, 1).box(8, 100, 0, 9, 100, 3)
		for (step in 0..7) grid.box(step, 108 - step, 0, step, 108 - step, 1, WalkGrid.STAIRS[1]).box(7 - step, 100 - step, 2, 7 - step, 100 - step, 3, WalkGrid.STAIRS[0])
		grid.box(-6, 92, 2, -1, 92, 3)
		val search = WalkSearch(grid, cell(-6, 109, 0), cell(-5, 93, 2)).also { it.runAll() }
		val path = WalkPath.smooth(grid, assertNotNull(search.partialPath()))
		val turn = (1 until path.waypoints.lastIndex).first { WalkFollower(grid, path).turnAngle(it) > WalkFollower.SHARP_TURN }
		fun segmentOver(high: Double): Int {
			val follower = WalkFollower(grid, path)
			follower.update(-5.5, 109.0, 0.5, 0.5, 0.0, true)
			for (x in 0..80) follower.update(x / 10.0, 110.0, 0.5, 0.5, 0.0, false)
			return follower.update(path.pointX(turn), path.pointFeet(turn) + high, path.pointZ(turn), 0.5, 0.0, false).segment
		}
		assertEquals(turn, segmentOver(5.0))
		assertTrue(segmentOver(2.0) > turn)
	}

	@Test
	fun `at the foot of the stairs the way down never turns up the stair beside it`() {
		// The stairs of the Crimson Isle: at their foot a pillar stands in the middle, with a stair one higher in front of it.
		val grid = WalkGrid(0).box(-12, 100, -4, -1, 100, 4)
		for (x in 0..17) grid.box(x, 100 + x, -4, x, 100 + x, 4, WalkGrid.STAIRS[0])
		grid.box(1, 100, 0, 1, 103, 0).set(0, 101, 0, WalkGrid.STAIRS[0])
		for (speed in speeds) for (z in listOf(-1.5, -0.5, 0.5, 1.5)) for (goal in listOf(cell(0, 101, 2), cell(-3, 101, 0), cell(-6, 101, -2))) {
			val body = WalkBody(grid, 17.5, 118.0, z, speed)
			body.stepHeight = 1.2
			body.yaw = 90.0f
			var y = body.y
			val name = "speed $speed from $z to ${BlockPos.of(goal)}"
			val outcome = assertNotNull(walk(grid, body, goal, planned = boots(1.2, speed)) { tick, keys ->
				assertTrue(body.y <= y + 1.0E-6, "$name: up from $y to ${body.y} at ${body.x} ${body.z} in tick $tick")
				assertTrue(keys.forward >= 0 || body.y < 101.5, "$name: back at ${body.x} ${body.y} ${body.z} in tick $tick")
				y = body.y
			})
			assertTrue(outcome.arrived, "$name: stuck at ${outcome.at}")
			assertEquals(0, outcome.sneaked, name)
		}
	}

	@Test
	fun `a step beside the way is neither in its line nor stepped onto`() {
		// A passage three wide around a corner; a block or a stair lies at its inner side, the way goes around it.
		for (info in listOf(WalkGrid.STONE, WalkGrid.STAIRS[0])) for (after in 0..2) {
			val grid = WalkGrid(0).box(-24, 99, -3, 2, 99, -1).box(0, 99, -1, 2, 99, 24)
			grid.box(-24, 100, 0, -1, 102, 24).set(0, 100, after, info)
			// Speed 500 is across the passage in two ticks: it would have to slow down before the bend.
			for (speed in speeds - 0.5) for (z in listOf(-2.5, -1.5, -0.5)) for (goal in listOf(cell(0, 100, 16), cell(1, 100, 20))) {
				val body = WalkBody(grid, -18.5, 100.0, z, speed)
				body.stepHeight = 1.2
				body.yaw = -90.0f
				val name = "${if (info.stepped) "stair" else "block"} at $after, speed $speed from $z to ${BlockPos.of(goal)}"
				val outcome = assertNotNull(walk(grid, body, goal, planned = WalkPhysics(stepHeight = 1.2, speed = speed)) { tick, _ ->
					assertTrue(body.y < 100.1, "$name: up on ${body.y} at ${body.x} ${body.z} in tick $tick")
				}, name)
				assertTrue(outcome.arrived, "$name: stuck at ${outcome.at}")
				assertEquals(0.0, outcome.path.climb(0.0, outcome.path.length), name)
			}
		}
	}

	@Test
	fun `beside a doorway the feet slide in front of it instead of pushing on`() {
		// The way goes on down between a wall and a block the talisman steps up (Crystal Hollows at 396,70,549), the view is on what lies
		// behind it: W leads up onto that block, and with A held as well the feet only go away from the doorway again, to and fro.
		val grid = WalkGrid(0).box(-6, 99, -1, 6, 99, 6).box(-6, 98, -12, 6, 98, -1).box(-3, 100, -1, -1, 102, -1).set(1, 100, 0).box(2, 99, -1, 2, 101, -1).clear(0, 99, -1).clear(1, 99, -1)
		val physics = WalkPhysics(stepHeight = 1.2, speed = 0.4)
		val search = WalkSearch(grid, cell(-1, 100, 1), cell(4, 99, -9), physics = physics)
		assertEquals(WalkSearch.Status.FOUND, search.runAll())
		val path = WalkPath.smooth(grid, assertNotNull(search.partialPath()))
		for (yaw in -165..-150) for (step in 0..24) {
			val x = -0.2 + step * 0.02
			val body = WalkBody(grid, x, 100.0, 0.3, physics.speed)
			body.stepHeight = physics.stepHeight
			body.yaw = yaw.toFloat()
			val follower = WalkFollower(grid, path, physics = physics)
			val steering = WalkSteering(grid)
			val input = WalkSteering.Body()
			var ticks = 0
			while (body.z > -0.3 && ++ticks < 60) {
				val steer = follower.update(body.x, body.y, body.z, body.vx, body.vz, body.onGround, body.friction)
				body.read(input, body.yaw, physics)
				steering.update(steer, input)
				body.tick(steering.forward, steering.left, steering.jump, steering.sprint, steering.sneak)
			}
			assertTrue(ticks <= 15, "view $yaw from $x: $ticks ticks, at ${body.x} ${body.z}")
		}
	}

	@Test
	fun `a line climbs no more than it may and the way knows what it climbs`() {
		// Two steps up, two down.
		val grid = WalkGrid.floor(-20, 20).box(2, 100, -1, 6, 100, 1).box(4, 101, -1, 5, 101, 1)
		fun line(climb: Double) = WalkCells.lineWalkable(grid, 0.5, 0.5, 9.5, 0.5, 100, 100.0, stepUp = 1.2, stepDown = WalkCells.SLOPE_STEP, climb = climb)
		assertEquals(listOf(false, false, true), listOf(0.2, 1.2, 2.2).map(::line))
		val search = WalkSearch(WalkGrid(0).box(-9, 99, 0, 20, 99, 0).box(2, 100, 0, 6, 100, 0).box(4, 101, 0, 5, 101, 0), cell(0, 100, 0), cell(9, 100, 0), physics = WalkPhysics(stepHeight = 1.2))
		search.runAll()
		val path = WalkPath.smooth(grid, assertNotNull(search.partialPath()))
		assertEquals(2.0, path.climb(0.0, path.length), 0.01)
		assertEquals(1.0, path.climb(0.0, 2.5), 0.01)
		assertEquals(0.0, path.climb(5.0, path.length), 0.01)
	}

	@Test
	fun `a slow body gets off a ledge beside its way too`() {
		// Up on a pillar that the way passes a block beside, two and three blocks further down.
		for (height in 2..3) for (speed in speeds) {
			val grid = WalkGrid.floor().box(3, 100, 2, 3, 99 + height, 2)
			val outcome = assertNotNull(walk(grid, WalkBody(grid, 3.5, 100.0 + height, 2.5, speed), cell(10, 100, 0), from = cell(0, 100, 0)))
			assertTrue(outcome.arrived, "speed $speed, $height up: stuck at ${outcome.at}")
			assertTrue(outcome.ticks < 60, "speed $speed, $height up: ${outcome.ticks} ticks")
		}
	}

	@Test
	fun `harm beside the way is never crept into`() {
		// A ledge one wide between lava, entered crosswise.
		val grid = WalkGrid().box(-6, 99, -6, 0, 99, 6).box(1, 99, -6, 12, 99, 6, WalkGrid.LAVA).box(1, 99, 0, 12, 99, 0).box(13, 99, -6, 18, 99, 6)
		for (speed in speeds) for (z in listOf(-4.5, 0.5, 4.5)) for (yaw in listOf(-90.0f, 0.0f, 90.0f, 180.0f)) {
			val body = WalkBody(grid, -0.5, 100.0, z, speed)
			body.yaw = yaw
			val name = "speed $speed from $z yaw $yaw"
			val outcome = assertNotNull(walk(grid, body, cell(15, 100, 0)) { tick, _ ->
				val on = grid.flags(floor(body.x).toInt(), floor(body.y - 0.01).toInt(), floor(body.z).toInt())
				assertEquals(0, on and WarpBlocks.HARMFUL, "$name: in the lava at ${body.x} ${body.y} ${body.z} in tick $tick")
			})
			assertTrue(outcome.arrived, "$name: stuck at ${outcome.at}")
		}
		// Feet that hang over it already walk on.
		for (speed in speeds) {
			val outcome = assertNotNull(walk(grid, WalkBody(grid, 4.5, 100.0, 0.1, speed), cell(15, 100, 0)))
			assertTrue(outcome.arrived, "speed $speed over the lava: stuck at ${outcome.at}")
		}
	}
}
