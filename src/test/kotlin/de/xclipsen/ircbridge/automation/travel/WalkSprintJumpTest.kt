package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A slow run goes on in sprint jumps where that is faster, in rows and only where they land well ([WalkPace.jumps]). */
class WalkSprintJumpTest {
	/** A walk of [body] east to [goal]: its ticks and how many jumps follow each other without a step between them, row by row. */
	private class Run(val ticks: Int, val rows: List<Int>, val deepest: Double)

	private fun run(grid: WalkGrid, goal: Long, speed: Double = RIFT, jumps: Boolean = true, physics: WalkPhysics = WalkPhysics(speed = speed)): Run {
		val body = WalkBody(grid, 0.5, 100.0, 0.5, speed).also {
			it.yaw = -90.0f
			it.stepHeight = physics.stepHeight
			it.jumpStrength = physics.jumpStrength
		}
		val rows = ArrayList<Int>()
		var stood = 2
		val walk = assertNotNull(walk(grid, body, goal, planned = physics, sprintJumps = { jumps }) { _, keys ->
			if (body.onGround && keys.jump) {
				if (stood > 0) rows += 1 else rows[rows.lastIndex]++
				stood = 0
			} else if (body.onGround) {
				stood++
			}
		})
		assertTrue(walk.arrived, "at ${walk.at}")
		return Run(walk.ticks, rows, walk.deepest)
	}

	/** A floor from x 0 to 60, [half] blocks wide to both sides of z 0, over nothing. */
	private fun bridge(half: Int) = WalkGrid(80).box(-2, 99, -half, 60, 99, half)

	@Test
	fun `only a slow run gets on faster in sprint jumps`() {
		fun row(speed: Double, boost: Int = 0) = WalkPhysics(speed = speed, jumpStrength = 0.42 + 0.1 * boost).sprintJumps
		assertEquals(2, assertNotNull(row(0.1)).count)
		assertEquals(2, assertNotNull(row(RIFT)).count)
		assertEquals(4.0, assertNotNull(row(RIFT)).length, 0.1)
		assertTrue(assertNotNull(row(0.12)).count > 2, "faster feet gain less, so it takes a longer row")
		for (speed in listOf(0.13, 0.14, 0.2, 0.4, 0.5)) assertNull(row(speed), "$speed")
		// With Jump Boost they fly longer and lose more of their speed.
		assertNotNull(row(0.1, boost = 4))
		assertNull(row(0.12, boost = 4))
	}

	@Test
	fun `a long straight way takes less time, in one row of jumps, and a fast run stays as it was`() {
		val grid = WalkGrid.floor(x1 = 70).box(-2, 99, -5, 70, 99, 5, FLOOR)
		val goal = cell(60, 100, 0)
		val sprint = run(grid, goal, jumps = false)
		val jumps = run(grid, goal)
		assertEquals(emptyList(), sprint.rows)
		assertEquals(1, jumps.rows.size, "rows ${jumps.rows}")
		assertTrue(jumps.rows.single() >= 10, "rows ${jumps.rows}")
		assertTrue(jumps.ticks < sprint.ticks * 0.88, "${jumps.ticks} ticks instead of ${sprint.ticks}")
		for (speed in listOf(0.14, 0.2, 0.4)) {
			val fast = run(grid, goal, speed)
			assertEquals(emptyList(), fast.rows, "$speed")
			assertEquals(run(grid, goal, speed, jumps = false).ticks, fast.ticks, "$speed")
		}
	}

	@Test
	fun `none on a short way, between bends or where there is no room`() {
		assertEquals(emptyList(), run(WalkGrid.floor(), cell(9, 100, 0)).rows, "nine blocks")
		// Every six blocks around the end of a wall.
		val bends = WalkGrid.floor(x1 = 60)
		for (x in 6..54 step 6) if (x % 12 == 0) bends.box(x, 100, -20, x, 102, 1) else bends.box(x, 100, -1, x, 102, 20)
		assertEquals(emptyList(), run(bends, cell(58, 100, 0)).rows, "bends")
		assertEquals(emptyList(), run(bridge(0), cell(56, 100, 0)).rows, "one block wide")
		assertEquals(emptyList(), run(WalkGrid(80).box(-2, 99, 0, 60, 99, 1), cell(56, 100, 0)).rows, "two blocks wide")
		assertEquals(emptyList(), run(WalkGrid.floor(x1 = 70).box(-2, 99, 2, 70, 99, 2, WalkGrid.LAVA), cell(56, 100, 0)).rows, "beside lava")
		assertEquals(emptyList(), run(WalkGrid.floor(x1 = 70).box(-2, 102, -20, 70, 102, 20), cell(56, 100, 0)).rows, "under a low ceiling")
	}

	@Test
	fun `three blocks of head room and a tunnel one block wide are enough, and a jump comes down before a step of the way`() {
		assertEquals(1, run(WalkGrid.floor(x1 = 70).box(-2, 103, -20, 70, 103, 20), cell(56, 100, 0)).rows.size)
		assertEquals(1, run(WalkGrid.floor(x1 = 70).box(-2, 100, 1, 70, 102, 1).box(-2, 100, -1, 70, 102, -1), cell(56, 100, 0)).rows.size)
		// A drop of three blocks and a block up that has to be jumped: the row ends before both.
		for (grid in listOf(WalkGrid(80).box(-2, 99, -5, 30, 99, 5).box(31, 96, -5, 70, 96, 5), WalkGrid.floor(x1 = 70).box(30, 100, -20, 70, 100, 20))) {
			val end = WalkCells.standingCell(grid, 60.5, if (grid.info(60, 100, 0) === WalkGrid.AIR) 97.0 else 101.0, 0.5)
			val run = run(grid, assertNotNull(end))
			assertTrue(run.rows.size >= 2 && run.rows.all { it >= 2 }, "rows ${run.rows}")
		}
	}

	@Test
	fun `when no more may begin the row ends with the jump it is in, and the run goes on`() {
		val grid = WalkGrid.floor(x1 = 70)
		val goal = cell(60, 100, 0)
		for (stop in 30..60) {
			val body = WalkBody(grid, 0.5, 100.0, 0.5, RIFT).also { it.yaw = -90.0f }
			var late = 0
			var flights = 0
			var slowest = 1.0
			val walk = assertNotNull(walk(grid, body, goal, sprintJumps = { it <= stop }) { tick, keys ->
				if (body.onGround && keys.jump) if (tick > stop) late++ else flights++
				if (tick in stop..stop + 40) slowest = minOf(slowest, hypot(body.vx, body.vz))
			})
			assertTrue(walk.arrived && flights > 0 && late == 0, "after $stop ticks: $flights jumps, $late late, at ${walk.at}")
			assertTrue(slowest > 0.1, "after $stop ticks it slows down to $slowest")
		}
	}

	@Test
	fun `keys that go up at any tick of a jump leave the feet on the way`() {
		val grid = bridge(1)
		val physics = WalkPhysics(speed = RIFT)
		val path = WalkPath.smooth(grid, assertNotNull(WalkSearch(grid, cell(0, 100, 0), cell(56, 100, 0), physics = physics).also { it.runAll() }.partialPath()))
		for (stop in 20..80) {
			val body = WalkBody(grid, 0.5, 100.0, 0.5, RIFT).also { it.yaw = -90.0f }
			val follower = WalkFollower(grid, path, physics = physics)
			val steering = WalkSteering(grid)
			val input = WalkSteering.Body()
			var aim = Float.NaN
			var flights = 0
			for (tick in 1..stop + 40) {
				val steer = follower.update(body.x, body.y, body.z, body.vx, body.vz, body.onGround, body.friction)
				aim = body.aim(steer, aim)
				body.read(input, aim, physics)
				steering.update(steer, input, release = tick > stop, sprintJumps = true)
				if (steering.jump && body.onGround) flights++
				body.turn(aim, 12.0)
				body.tick(steering.forward, steering.left, steering.jump, steering.sprint, steering.sneak)
			}
			assertTrue(flights > 0, "it never jumped")
			assertTrue(body.onGround && body.y == 100.0 && hypot(body.vx, body.vz) < 0.01, "let go after $stop ticks it is at ${body.x}, ${body.y}, ${body.z}")
		}
	}

	private companion object {
		/** Speed 105, as in the Rift. */
		const val RIFT = 0.105
		/** The game's friction is a float: a hair more than 0.6. */
		val FLOOR = WarpBlockInfo(WalkGrid.STONE.flags, WalkGrid.STONE.aotv, WalkGrid.STONE.boxes, "stone", friction = 0.6f.toDouble())
	}
}
