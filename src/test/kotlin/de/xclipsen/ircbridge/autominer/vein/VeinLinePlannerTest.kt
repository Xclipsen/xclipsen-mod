package de.xclipsen.ircbridge.autominer.vein

import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkGrid
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [VeinLinePlanner] on small hand-made veins and on three real ones, compared with the research's `lines.csv`. */
class VeinLinePlannerTest {
	/** Every point of the line stands on ground of the grid within one block of its feet, and away from its steps the body is in no higher ground beside it. */
	private fun assertGrounded(line: VeinLine, world: VeinWorld) {
		var s = 0.0
		while (s <= line.length) {
			val x = floor(line.x(s)).toInt()
			val z = floor(line.z(s)).toInt()
			val feet = line.feetY(s)
			val held = (-2..2).any { dy ->
				val y = floor(feet).toInt() + dy
				WalkCells.standable(world.cells, x, y, z) &&
					abs(WalkCells.feetY(world.cells, x, y, z) - feet) <= 1.01
			}
			assertTrue(held, "no ground at s=$s ($x, $feet, $z)")
			for (corner in 0 until 4) {
				if (line.steps.any { abs(it.s - s) < 1.25 }) break
				val cx = floor(line.x(s) + if (corner and 1 == 0) -0.3 else 0.3).toInt()
				val cz = floor(line.z(s) + if (corner and 2 == 0) -0.3 else 0.3).toInt()
				val higher = (0..1).any { dy ->
					val y = floor(feet).toInt() + dy
					WalkCells.standable(world.cells, cx, y, cz) && WalkCells.feetY(world.cells, cx, y, cz) - feet in 0.7..1.1
				}
				assertTrue(!higher, "in the block beside it at s=$s (${line.x(s)}, $feet, ${line.z(s)})")
			}
			s += 0.25
		}
		// It leads through its steps from middle to middle, however much is smoothed around them.
		for (step in line.steps) for (place in listOf(step.before, step.after)) {
			val near = line.along(place.x, place.z, step.s)
			assertTrue(hypot(line.x(near) - place.x, line.z(near) - place.z) < 0.2, "step at ${step.s}")
		}
	}

	@Test
	fun `along a flat wall the line runs level, a few blocks away and past all of it`() {
		val world = VeinWorld(WalkGrid.floor(-20, 40, -20, 20)).mithril(0, 100, 5, 19, 103, 5)
		val plan = world.plan(cell(10, 100, 0), cell(10, 101, 5))
		val line = plan.line
		assertEquals(80, plan.map.size)
		assertTrue(plan.share >= 0.95, "share ${plan.share}")
		assertTrue(line.length in 11.0..19.0, "length ${line.length}")
		assertTrue(line.steps.isEmpty())
		for (i in 0..20) {
			val wall = 5.0 - line.z(line.length * i / 20)
			assertTrue(wall in 1.4..4.1, "wall $wall")
		}
	}

	@Test
	fun `the line keeps a block away from lava on the ground`() {
		val world = VeinWorld(WalkGrid.floor(-20, 40, -20, 20).box(8, 100, 1, 9, 100, 2, WalkGrid.LAVA)).mithril(0, 100, 5, 19, 103, 5)
		val line = world.plan(cell(4, 100, 0), cell(4, 101, 5)).line
		assertTrue(line.length > 3.0, "length ${line.length}")
		for (i in 0..100) {
			val s = line.length * i / 100
			val dx = maxOf(8.0 - line.x(s), line.x(s) - 10.0, 0.0)
			val dz = maxOf(1.0 - line.z(s), line.z(s) - 3.0, 0.0)
			assertTrue(hypot(dx, dz) >= 0.7, "${line.x(s)}, ${line.z(s)} is too close")
		}
	}

	@Test
	fun `a bend is not rounded through the higher ground beside it`() {
		// Ore along two walls; in the inner corner between them a shelf one block high.
		val world = VeinWorld(WalkGrid.floor(-20, 30, -20, 30).box(-20, 100, -1, 11, 100, 30))
			.mithril(0, 100, -5, 14, 102, -5).mithril(15, 100, -5, 15, 102, 10)
		val line = world.plan(cell(6, 100, -2), cell(6, 101, -5)).line
		assertTrue(line.length > 12.0, "length ${line.length}")
		assertGrounded(line, world)
	}

	@Test
	fun `a stepped shelf takes one-block steps, and without them stays on one level`() {
		// Three terraces up to the east, ore on the wall behind each.
		val grid = WalkGrid.floor(-20, 30, -3, 3).box(6, 100, -3, 30, 100, 3).box(12, 101, -3, 30, 101, 3)
		val world = VeinWorld(grid).mithril(0, 100, 4, 5, 102, 4).mithril(6, 101, 4, 11, 103, 4).mithril(12, 102, 4, 18, 104, 4)
		val stepped = world.plan(cell(2, 100, 0), cell(2, 101, 4))
		assertEquals(2, stepped.line.steps.size)
		assertEquals(2.0, abs(stepped.line.steps.sumOf { it.rise }), 1e-9)
		assertTrue(stepped.share >= 0.9, "share ${stepped.share}")
		assertGrounded(stepped.line, world)
		// The marks sit where the terraces begin.
		for (step in stepped.line.steps) assertTrue(listOf(6.0, 12.0).any { abs(stepped.line.x(step.s) - it) < 0.6 }, "step at ${stepped.line.x(step.s)}")
		val level = world.plan(cell(2, 100, 0), cell(2, 101, 4), steps = false)
		assertTrue(level.line.steps.isEmpty())
		assertEquals(100.0, level.line.feetY(level.line.length), 1e-9)
		assertTrue(level.share < stepped.share)
	}

	@Test
	fun `in a niche the line is nearly a stand`() {
		// Two blocks wide, ore on three sides, stone behind it.
		val grid = WalkGrid().box(-3, 99, -3, 4, 99, 4).box(-3, 100, -1, 4, 103, 4).carve(0, 100, -1, 1, 103, 1)
		val world = VeinWorld(grid).mithril(-1, 100, -1, -1, 102, 2).mithril(0, 100, 2, 1, 102, 2).mithril(2, 100, -1, 2, 102, 2)
		val plan = world.plan(cell(0, 100, 0), cell(-1, 101, 0))
		assertTrue(plan.share >= 0.9, "share ${plan.share}")
		assertTrue(plan.line.length <= 3.0, "length ${plan.line.length}")
	}

	@Test
	fun `a drop of two blocks is never on the way`() {
		// The wall goes on over a floor two blocks lower.
		val grid = WalkGrid(bottom = 80).box(-10, 99, -3, 5, 99, 3).box(6, 97, -3, 20, 97, 3)
		val world = VeinWorld(grid).mithril(0, 98, 4, 18, 101, 4)
		val plan = world.plan(cell(0, 100, 0), cell(0, 101, 4))
		assertTrue(plan.line.steps.isEmpty())
		for (i in 0..20) assertEquals(100.0, plan.line.feetY(plan.line.length * i / 20), 1e-9)
		assertGrounded(plan.line, world)
		assertTrue(plan.line.reached < plan.map.size)
	}

	@Test
	fun `the line stays on the player's own floor`() {
		// The same wall seen from the ground and from a balcony five blocks up.
		val grid = WalkGrid.floor(-20, 30, -5, 3).box(0, 104, 0, 15, 104, 2)
		val world = VeinWorld(grid).mithril(0, 100, 4, 15, 107, 4)
		val low = world.plan(cell(3, 100, 0), cell(3, 101, 4))
		val high = world.plan(cell(3, 105, 1), cell(3, 106, 4))
		assertEquals(100.0, low.line.feetY(0.0), 1e-9)
		assertEquals(105.0, high.line.feetY(0.0), 1e-9)
		assertEquals(low.map.size, high.map.size)
	}

	@Test
	fun `a long stretch without ore cuts the line and the richer half stays`() {
		val world = VeinWorld(WalkGrid.floor(-20, 60, -20, 20))
		// One vein: a wall beside the player, a thread high over the floor, a bigger wall.
		world.mithril(0, 100, 5, 11, 103, 5).mithril(12, 104, 5, 12, 104, 5).mithril(13, 105, 5, 13, 105, 5)
		world.mithril(14, 106, 5, 27, 106, 5).mithril(28, 105, 5, 28, 105, 5).mithril(29, 104, 5, 29, 104, 5).mithril(30, 100, 5, 49, 103, 5)
		val plan = world.plan(cell(8, 100, 0), cell(25, 106, 5))
		val line = plan.line
		assertTrue(plan.map.indexOf(cell(8, 101, 5)) >= 0 && plan.map.indexOf(cell(45, 101, 5)) >= 0)
		for (i in 0..20) {
			val s = line.length * i / 20
			assertTrue(line.x(s) > 26.0, "x ${line.x(s)}")
			assertTrue(line.inReach(s) >= 8, "in reach ${line.inReach(s)}")
		}
	}

	@Test
	fun `no ore, no ground and ore out of reach end the plan`() {
		val world = VeinWorld(WalkGrid.floor()).mithril(0, 100, 5, 3, 101, 5)
		assertEquals(VeinLinePlanner.Status.NO_ORE, world.plan(cell(0, 100, 0), cell(0, 99, 0)).planner.status)
		assertEquals(VeinLinePlanner.Status.NO_GROUND, world.plan(cell(0, 103, 0), cell(0, 100, 5)).planner.status)
		// Boxed in, the ore behind the wall.
		(world.cells as WalkGrid).box(-1, 100, -1, 1, 102, 1).carve(0, 100, 0, 0, 101, 0)
		val boxed = world.plan(cell(0, 100, 0), cell(0, 100, 5)).planner
		assertEquals(VeinLinePlanner.Status.OUT_OF_REACH, boxed.status)
		assertNull(boxed.line)
	}

	@Test
	fun `a slice never does much more than its budget`() {
		val world = VeinWorld.load("tunnels-80")
		val map = VeinMap(world.ore)
		val planner = VeinLinePlanner(map, world.cells, world, world.cell)
		var most = 0
		var before = 0
		while (planner.run(200) == VeinLinePlanner.Status.RUNNING) {
			most = maxOf(most, planner.sightChecks - before)
			before = planner.sightChecks
		}
		// One cell more than the budget at most.
		assertTrue(most in 1..200 + map.size, "checks in one slice $most")
	}

	// ── Real veins ──────────────────────────────────────────────────────

	private fun real(name: String, steps: Boolean = true): VeinWorld.Plan {
		val world = VeinWorld.load(name)
		return world.plan(world.cell, world.ore, steps).also { assertGrounded(it.line, world) }
	}

	@Test
	fun `vein 173 of the Tunnels`() {
		// lines.csv: 157 exposed, share 0.82, 129 blocks, length 7.0, 4 steps.
		val plan = real("tunnels-173")
		assertEquals(157, plan.map.size)
		assertEquals(0.82, plan.share, 0.08)
		assertEquals(7.0, plan.line.length, 3.0)
		assertTrue(plan.line.steps.size in 2..6, "steps ${plan.line.steps.size}")
	}

	@Test
	fun `vein 80 of the Tunnels`() {
		// lines.csv: 262 exposed, share 0.78, 204 blocks, length 15.0, 5 steps; led straight through its steps the line is longer.
		val plan = real("tunnels-80")
		assertEquals(262, plan.map.size)
		assertEquals(0.78, plan.share, 0.08)
		assertEquals(18.0, plan.line.length, 3.0)
		assertTrue(plan.line.steps.size in 3..8, "steps ${plan.line.steps.size}")
	}

	@Test
	fun `vein 122 of the Dwarven Mines loses its dead end`() {
		// lines.csv: 200 exposed, share 0.86, 173 blocks, length 20.0, 0 steps, but 5 cells in a row with almost no ore in
		// reach: that stretch cuts the line (the prototype with the rule: share 0.68 to 0.77, length 9 to 11).
		val plan = real("dwarven-122")
		assertEquals(200, plan.map.size)
		assertEquals(0.75, plan.share, 0.1)
		assertEquals(11.0, plan.line.length, 3.5)
		assertTrue(plan.line.steps.isEmpty())
		for (i in 0..40) assertTrue(plan.line.inReach(plan.line.length * i / 40) >= 8)
	}

	@Test
	fun `a real vein without steps keeps to one level`() {
		val level = real("tunnels-80", steps = false)
		assertTrue(level.line.steps.isEmpty())
		assertTrue(level.line.reached < real("tunnels-80").line.reached)
	}
}
