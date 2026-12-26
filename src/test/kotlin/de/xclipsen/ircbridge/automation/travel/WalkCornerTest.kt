package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Steps over the corner at which two floors touch ([WalkCells.corner]): fallen trees, rock and leaves people walk without a thought. */
class WalkCornerTest {
	private val out = LongArray(1)

	/** Autostep and Jump Boost IV, as most players walk, and the talisman switched off. */
	private fun body(speed: Double, steps: Boolean) = WalkPhysics(stepHeight = if (steps) 1.2 else 0.6, jumpStrength = 0.82, safeFallDistance = 57.0, speed = speed)

	private fun corner(grid: WalkGrid, physics: WalkPhysics = body(0.4, steps = true)): Pair<Int, Long> {
		val kind = WalkCells.corner(grid, 0, 100, 0, 4, out, physics)
		return kind to (if (kind == WalkCells.NONE) 0L else out[0])
	}

	/** The block at (0, 99, 0) and the one across its corner at height [y], over a floor [deep] below. */
	private fun pair(y: Int, deep: Int = 7): WalkGrid = WalkGrid(60).box(-30, 99 - deep, -30, 30, 99 - deep, 30).set(0, 99, 0).set(1, y, 1)

	@Test
	fun `two floors that touch at a corner lead on, level, up and down`() {
		assertEquals(WalkCells.CORNER to cell(1, 100, 1), corner(pair(99)))
		assertEquals(WalkCells.CORNER to cell(1, 101, 1), corner(pair(100)))
		assertEquals(WalkCells.CORNER to cell(1, 99, 1), corner(pair(98)))
		assertEquals(WalkCells.NONE, corner(pair(97)).first)
		assertEquals(WalkCells.NONE, corner(pair(101)).first)
		// A full block up is a jump without the talisman, and nothing at all for a body that jumps too low.
		assertEquals(WalkCells.JUMP to cell(1, 101, 1), corner(pair(100), body(0.4, steps = false)))
		assertEquals(WalkCells.NONE, corner(pair(100), WalkPhysics(gravity = 0.12)).first)
	}

	@Test
	fun `the body has to fit past the corner`() {
		assertEquals(WalkCells.NONE, corner(pair(99).set(1, 100, 0)).first)
		assertEquals(WalkCells.NONE, corner(pair(99).set(0, 101, 1)).first)
		// Up: room above the head here; down: above the head there.
		assertEquals(WalkCells.NONE, corner(pair(100).set(0, 102, 0)).first)
		assertEquals(WalkCells.NONE, corner(pair(98).set(1, 101, 1)).first)
	}

	@Test
	fun `a slip beside the corner must do no harm`() {
		assertEquals(WalkCells.NONE, corner(pair(99).set(1, 95, 0, WalkGrid.LAVA)).first)
		assertEquals(WalkCells.NONE, corner(pair(99).set(0, 94, 1, WalkGrid.WATER)).first)
		// Too deep for a body without Jump Boost, and nothing known at all.
		assertEquals(WalkCells.NONE, corner(pair(99), WalkPhysics.VANILLA).first)
		assertEquals(WalkCells.CORNER, corner(pair(99, deep = 3), WalkPhysics.VANILLA).first)
		assertEquals(WalkCells.NONE, corner(WalkGrid(90).set(0, 99, 0).set(1, 99, 1)).first)
	}

	@Test
	fun `no step goes over a corner that two steps lead around`() {
		for (y in 98..100) for (beside in listOf(99, y)) {
			val grid = pair(y).set(1, beside, 0)
			assertEquals(WalkCells.NONE, corner(grid).first, "from 99 to $y, $beside beside")
			val search = WalkSearch(grid, cell(0, 100, 0), cell(1, y + 1, 1), physics = body(0.4, steps = true))
			assertEquals(WalkSearch.Status.FOUND, search.runAll())
			assertEquals(3, assertNotNull(search.partialPath()).cells.size)
		}
	}

	@Test
	fun `a row of blocks that only touch at their corners is walked to its end`() {
		val rows = mapOf(
			"level" to listOf(0, 0, 0, 0, 0, 0, 0, 0), "up" to listOf(1, 1, 1, 1, 1, 1, 1, 1), "down" to listOf(-1, -1, -1, -1, -1, -1, -1, -1),
			"up and down" to listOf(1, -1, 0, 1, 1, -1, -1, 0),
		)
		for ((name, steps) in rows) for (turns in listOf(false, true)) for (speed in listOf(0.1, 0.2, 0.3, 0.4, 0.5)) for (autostep in listOf(true, false)) for (off in listOf(-0.25, 0.0, 0.25)) {
			val jumps = !autostep && steps.any { it > 0 }
			// Four blocks up in the air a jump lands beyond a block that lies across the way.
			if (jumps && turns) continue
			val grid = WalkGrid(60).box(-30, 80, -30, 40, 80, 40).box(-6, 99, -1, 0, 99, 1)
			var x = 1
			var y = 99
			var z = 2
			grid.set(x, y, z)
			for ((index, step) in steps.withIndex()) {
				// Straight on, or back and forth across the way.
				x += if (turns && index % 2 == 1) -1 else 1
				y += step
				z++
				grid.set(x, y, z)
			}
			grid.box(x - 1, y, z + 1, x + 1, y, z + 6)
			val planned = body(speed, autostep)
			val walker = WalkBody(grid, -4.5, 100.0, 0.5 + off, speed)
			walker.yaw = -90.0f
			walker.stepHeight = planned.stepHeight
			walker.jumpStrength = planned.jumpStrength
			val what = "$name, turns $turns, speed $speed, autostep $autostep, $off off the middle"
			val outcome = assertNotNull(walk(grid, walker, cell(x, y + 1, z + 4), planned = planned), what)
			assertTrue(outcome.arrived, "stands at ${outcome.at}: $what")
			// Down a row it runs over a few steps at once, as down stairs, and a jump goes 4.15 blocks up; beside it the ground is far below.
			assertTrue(outcome.deepest < if (jumps) 5.5 else 5.0, "fell ${outcome.deepest}: $what")
			// A fall of a block takes five ticks, however fast the run.
			if (!jumps) assertTrue(outcome.ticks < 26 / (speed * 2.16) * 2.0 + 40 + 10 * steps.count { it < 0 }, "${outcome.ticks} ticks: $what")
		}
	}

	@Test
	fun `off a drop onto a block that touches the next one only at its corner`() {
		for (deep in listOf(2, 4, 12)) for (speed in listOf(0.1, 0.2, 0.3, 0.4, 0.5)) for (off in listOf(-0.25, 0.0, 0.25)) {
			val foot = 99 - deep
			val grid = WalkGrid(60).box(-30, 70, -30, 40, 70, 40).box(-10, 99, -1, 0, 99, 1)
			// The landing with a step over a corner right behind it, twice.
			grid.set(1, foot, 0).set(2, foot, 1).set(3, foot, 2).box(4, foot, 1, 10, foot, 3)
			val planned = body(speed, steps = true)
			val walker = WalkBody(grid, -8.5, 100.0, 0.5 + off, speed)
			walker.yaw = -90.0f
			walker.stepHeight = planned.stepHeight
			walker.jumpStrength = planned.jumpStrength
			val what = "$deep deep, speed $speed, $off off the middle"
			val outcome = assertNotNull(walk(grid, walker, cell(8, foot + 1, 2), planned = planned), what)
			assertTrue(outcome.arrived, "stands at ${outcome.at}: $what")
			assertTrue(outcome.deepest < deep + 0.5, "fell ${outcome.deepest}: $what")
		}
	}
}
