package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.SLAB
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.STONE
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Low ceilings: a body on a slab fits under a top slab two blocks above the floor, but not under a full block there. */
class WalkHeadRoomTest {
	private val topSlab = WarpBlockInfo(STONE.flags, SLAB.aotv, doubleArrayOf(0.0, 0.5, 0.0, 1.0, 1.0, 1.0), "slab")

	/** A corridor along x, two blocks and a half high, with slabs on its floor from x = 0 on and [ceiling] over the last block before them. */
	private fun corridor(ceiling: WarpBlockInfo): WalkGrid =
		WalkGrid.floor().box(-20, 100, -1, 40, 103, -1).box(-20, 100, 1, 40, 103, 1).box(0, 100, 0, 40, 100, 0, SLAB).box(-20, 102, 0, -1, 102, 0, ceiling)

	@Test
	fun `a step up onto a slab needs only the room the head takes`() {
		val out = LongArray(1)
		for ((ceiling, kind) in listOf(topSlab to WalkCells.WALK, STONE to WalkCells.NONE)) {
			val grid = corridor(ceiling)
			assertEquals(kind, WalkCells.move(grid, -1, 100, 0, 0, out), ceiling.name)
			if (kind == WalkCells.WALK) assertEquals(cell(0, 101, 0), out[0])
			assertEquals(kind, WalkCells.move(grid, 0, 101, 0, 1, out), "back, ${ceiling.name}")
			if (kind == WalkCells.WALK) assertEquals(cell(-1, 100, 0), out[0])
		}
	}

	@Test
	fun `there is no jump up under a low ceiling`() {
		val grid = WalkGrid.floor().box(0, 100, -1, 40, 100, 1).box(-20, 102, -1, -1, 102, 1, topSlab)
		assertEquals(WalkCells.NONE, WalkCells.move(grid, -1, 100, 0, 0, LongArray(1)))
	}

	@Test
	fun `the walker runs through both ways`() {
		for (speed in listOf(0.1, 0.2, 0.4, 0.5)) for (autostep in listOf(true, false)) for (up in listOf(true, false)) {
			val grid = corridor(topSlab)
			val walker = WalkBody(grid, if (up) -8.5 else 8.5, if (up) 100.0 else 100.5, 0.5, speed)
			walker.yaw = if (up) -90.0f else 90.0f
			val planned = WalkPhysics(stepHeight = if (autostep) 1.2 else 0.6, speed = speed)
			walker.stepHeight = planned.stepHeight
			val what = "speed $speed, autostep $autostep, up $up"
			val outcome = assertNotNull(walk(grid, walker, if (up) cell(8, 101, 0) else cell(-9, 100, 0), planned = planned), what)
			assertTrue(outcome.arrived, "stands at ${outcome.at}: $what")
			assertTrue(outcome.ticks < 17 / (speed * 2.16) * 1.5 + 20, "${outcome.ticks} ticks: $what")
		}
	}
}
