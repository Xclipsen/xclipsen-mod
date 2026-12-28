package de.xclipsen.ircbridge.mobkill.crux

import de.xclipsen.ircbridge.automation.travel.WalkGrid
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import de.xclipsen.ircbridge.automation.travel.WalkSearch
import net.minecraft.core.BlockPos
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RunLoopTest {
	private fun survey(grid: WalkGrid, from: Long) = WalkSearch(grid, from, maxNodes = 5_000, maxBlocks = 40.0).also { it.runAll() }

	private fun x(cell: Long) = BlockPos.getX(cell) + 0.5
	private fun z(cell: Long) = BlockPos.getZ(cell) + 0.5

	/** A square lane, 5 blocks wide, round a house of 14 by 14, with a dead end of 25 blocks off its south east corner. */
	private fun town(): WalkGrid = WalkGrid.floor(-30, 60, -30, 30).also { grid ->
		grid.box(-30, 100, -30, 60, 103, 30)
		grid.carve(-12, 100, -12, 12, 103, 12)
		grid.box(-7, 100, -7, 7, 103, 7)
		grid.carve(13, 100, 8, 38, 103, 12)
	}

	/** Follows the choices like the bot does; the cells it ran over. */
	private fun run(grid: WalkGrid, start: Long, legs: Int, home: Long = start): List<Long> {
		var at = start
		val ran = ArrayList<Long>()
		val track = ArrayList<Pair<Double, Double>>()
		repeat(legs) {
			val search = survey(grid, at)
			val next = assertNotNull(RunLoop.onward(search, RunLoop.Course(track.takeLast(16).toList(), x(home), z(home))))
			val path = search.pathTo(next)!!.cells
			assertTrue(search.costOf(next) >= RunLoop.NEAREST)
			path.forEachIndexed { index, cell -> if (index % 2 == 0) track += x(cell) to z(cell) }
			ran += path.toList()
			at = next
		}
		return ran
	}

	@Test
	fun `runs round the house and never into the dead end`() {
		val ran = run(town(), cell(10, 100, 0), legs = 16)
		assertTrue(ran.none { BlockPos.getX(it) > 14 }, "ran to x ${ran.maxOf { BlockPos.getX(it) }}")
		// All four sides of it.
		assertTrue(ran.any { BlockPos.getX(it) < -7 } && ran.any { BlockPos.getX(it) > 7 } && ran.any { BlockPos.getZ(it) < -7 } && ran.any { BlockPos.getZ(it) > 7 })
	}

	@Test
	fun `does not turn back over its own track`() {
		val ran = run(town(), cell(10, 100, 0), legs = 3)
		val turns = ran.windowed(3).count { (a, b, c) -> (BlockPos.getX(b) - BlockPos.getX(a)) * (BlockPos.getX(c) - BlockPos.getX(b)) + (BlockPos.getZ(b) - BlockPos.getZ(a)) * (BlockPos.getZ(c) - BlockPos.getZ(b)) < 0 }
		assertEquals(0, turns)
	}

	@Test
	fun `stays around the place on open ground`() {
		val ran = run(WalkGrid.floor(-60, 60, -60, 60), cell(0, 100, 0), legs = 20)
		val farthest = ran.maxOf { hypot(x(it) - 0.5, z(it) - 0.5) }
		assertTrue(farthest < 46.0, "$farthest blocks from home")
	}

	@Test
	fun `never turns back into a chaser on its heels`() {
		// Open ground, the Shadow four blocks behind and as fast as the feet, for as long as it digs at most: about 65 blocks.
		val grid = WalkGrid.floor(-70, 70, -70, 70)
		var at = cell(0, 100, 4)
		var chaserX = 0.5
		var chaserZ = 0.5
		val track = arrayListOf(chaserX to chaserZ)
		var nearest = 100.0
		repeat(5) {
			val search = survey(grid, at)
			val next = assertNotNull(RunLoop.onward(search, RunLoop.Course(track.takeLast(16).toList(), 0.5, 0.5, chaser = chaserX to chaserZ)))
			search.pathTo(next)!!.cells.toList().zipWithNext { from, to ->
				val step = hypot(x(to) - x(from), z(to) - z(from))
				val off = hypot(x(to) - chaserX, z(to) - chaserZ)
				chaserX += (x(to) - chaserX) / off * step
				chaserZ += (z(to) - chaserZ) / off * step
				nearest = minOf(nearest, hypot(x(to) - chaserX, z(to) - chaserZ))
				track += x(to) to z(to)
			}
			at = next
		}
		assertTrue(nearest >= 2.5, "$nearest blocks")
	}

	@Test
	fun `no way leads past the chaser`() {
		// In the west lane, the chaser two blocks north: on to the south, though the feet came from there.
		val grid = town()
		val start = cell(-10, 100, 0)
		val search = survey(grid, start)
		val track = (1..10).map { x(start) to z(start) + it }
		val next = assertNotNull(RunLoop.onward(search, RunLoop.Course(track, x(start), z(start), chaser = x(start) to z(start) - 2.0)))
		assertTrue(BlockPos.getZ(next) > 0, "to z ${BlockPos.getZ(next)}")
		assertTrue(search.pathTo(next)!!.cells.all { hypot(x(it) - x(start), z(it) - z(start) + 2.0) >= 1.2 })
		// Without one it goes on north.
		assertTrue(BlockPos.getZ(assertNotNull(RunLoop.onward(search, RunLoop.Course(track, x(start), z(start))))) < 0)
	}

	@Test
	fun `with no other way it goes past the chaser rather than nowhere`() {
		val lane = WalkGrid.floor(-30, 30, -5, 5).also { it.box(-30, 100, -5, 30, 103, 5).carve(0, 100, -1, 25, 103, 1) }
		val search = survey(lane, cell(1, 100, 0))
		assertNotNull(RunLoop.onward(search, RunLoop.Course(emptyList(), 1.5, 0.5, chaser = 4.5 to 0.5)))
	}

	@Test
	fun `rather past the chaser than through a gate`() {
		// A lane with the gate on one side and the chaser on the other.
		val lane = WalkGrid.floor(-30, 30, -5, 5).also { it.box(-30, 100, -5, 30, 103, 5).carve(-25, 100, -1, 25, 103, 1) }
		val search = survey(lane, cell(0, 100, 0))
		val gate = DangerZones(listOf(DangerZone("a gate", -5.5, 100.0, 0.5, 3.5)))
		val next = assertNotNull(RunLoop.onward(search, RunLoop.Course(emptyList(), 0.5, 0.5, gate, chaser = 4.5 to 0.5)))
		assertTrue(BlockPos.getX(next) > 0, "to x ${BlockPos.getX(next)}")
	}

	@Test
	fun `the first steps lead away and into no other circle`() {
		val volt = DangerZone("Volt", 0.0, 100.0, 0.0, 10.0)
		fun away(vararg zones: DangerZone) = DangerZones(zones.toList()).away(5.0, 100.0, 0.0, 0.0, 0.0)
		val straight = assertNotNull(away(volt))
		assertEquals(1.0, straight.first, 1.0E-9)
		val aside = assertNotNull(away(volt, DangerZone("a gate", 10.0, 100.0, 0.0, 3.5)))
		assertTrue(aside.first in 0.0..0.9, "past the gate: $aside")
		val shut = assertNotNull(away(volt, DangerZone("a gate", 10.0, 100.0, 3.0, 5.0)))
		assertTrue(shut.second < 0.0, "to the open side: $shut")
		assertNull(away(volt, DangerZone("a gate", 8.0, 100.0, 0.0, 2.9), DangerZone("a gate", 5.0, 100.0, 5.0, 4.5), DangerZone("a gate", 5.0, 100.0, -5.0, 4.5)))
		assertNotNull(DangerZones(listOf(volt)).away(0.0, 100.0, 0.0, 0.0, 0.0), "from its very middle")
	}

	@Test
	fun `keeps out of a circle, and out of one by the shortest way`() {
		val grid = WalkGrid.floor(-30, 30, -30, 30)
		val zones = DangerZones(listOf(DangerZone("Volt", 0.5, 100.0, 0.5, 10.0)))
		val search = survey(grid, cell(2, 100, 0))
		val out = assertNotNull(RunLoop.out(search, zones))
		assertTrue(zones.depth(out) <= -0.5)
		assertTrue(search.costOf(out) < 11.0, "${search.costOf(out)}")
		assertTrue(BlockPos.getX(out) > 8, "to the side it is on")
		val next = assertNotNull(RunLoop.onward(survey(grid, cell(12, 100, 0)), RunLoop.Course(listOf(12.5 to 0.5), 12.5, 0.5, zones)))
		assertTrue(zones.depth(next) <= 0.0)
	}

	@Test
	fun `shut in it goes as far from the middle as it can`() {
		val grid = WalkGrid.floor(-6, 6, -6, 6)
		val zones = DangerZones(listOf(DangerZone("Volt", 0.5, 100.0, 0.5, 10.0)))
		val out = assertNotNull(RunLoop.out(survey(grid, cell(1, 100, 1)), zones))
		assertTrue(hypot(x(out) - 0.5, z(out) - 0.5) > 7.5)
	}

	@Test
	fun `a way through a circle is told from one past it`() {
		val zones = DangerZones(listOf(DangerZone("Volt", 0.5, 100.0, 0.5, 7.0)))
		assertTrue(zones.cross(LongArray(20) { cell(it - 10, 100, 0) }))
		assertTrue(!zones.cross(LongArray(20) { cell(it - 10, 100, 9) }))
		assertTrue(!zones.cross(LongArray(20) { cell(it - 10, 80, 0) }), "far below it")
		assertTrue(!zones.cross(LongArray(20) { cell(it - 10, 100, 0) }, from = 18))
		assertTrue(DangerZones.NONE.isEmpty)
	}
}
