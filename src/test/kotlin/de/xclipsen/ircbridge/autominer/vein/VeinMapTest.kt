package de.xclipsen.ircbridge.autominer.vein

import de.xclipsen.ircbridge.automation.travel.WalkGrid
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [VeinMap]: which blocks belong to a vein, and what mining and regrowth do to them. */
class VeinMapTest {
	/** A 6×3 wall of Mithril at z 3 with stone behind it. */
	private fun wall(): VeinWorld = VeinWorld(WalkGrid.floor().box(-10, 100, 4, 10, 104, 5)).mithril(0, 100, 3, 5, 102, 3)

	private fun VeinWorld.map(start: Long): VeinMap {
		val map = VeinMap(start)
		while (!map.flood(cells, this, 5)) continue
		return map
	}

	@Test
	fun `the flood finds the exposed ore over corners and nothing else`() {
		val world = wall()
		// One more over a corner, one buried in the stone, one apart.
		world.mithril(6, 103, 3, 6, 103, 3).mithril(2, 101, 5, 2, 101, 5).mithril(9, 100, 3, 9, 100, 3)
		val map = world.map(cell(2, 101, 3))
		assertEquals(19, map.size)
		assertEquals(19, map.aliveCount)
		assertTrue(map.indexOf(cell(6, 103, 3)) >= 0)
		assertEquals(-1, map.indexOf(cell(2, 101, 5)))
		assertEquals(-1, map.indexOf(cell(9, 100, 3)))
	}

	@Test
	fun `the world's bedrock never joins two veins`() {
		val world = VeinWorld(WalkGrid.floor()).mithril(0, 100, 3, 2, 101, 3).mithril(8, 100, 3, 9, 101, 3)
		// Bedrock is solid without a kind, all the way between them.
		(world.cells as WalkGrid).box(3, 100, 3, 7, 101, 3)
		assertEquals(6, world.map(cell(0, 100, 3)).size)
	}

	@Test
	fun `the flood stops at the radius`() {
		val world = VeinWorld(WalkGrid.floor(-60, 60)).mithril(-50, 100, 3, 50, 100, 3)
		assertEquals(2 * VeinMap.RADIUS + 1, world.map(cell(0, 100, 3)).size)
	}

	@Test
	fun `no ore under the crosshair is an empty vein`() {
		assertEquals(0, wall().map(cell(0, 99, 0)).size)
	}

	@Test
	fun `mined ore stays on the map and comes back`() {
		val world = wall()
		val map = world.map(cell(0, 100, 3))
		val block = map.indexOf(cell(3, 101, 3))
		map.onBlockChanged(cell(3, 101, 3), VeinMap.NONE, world.cells)
		assertFalse(map.isAlive(block))
		assertEquals(18, map.size)
		assertEquals(17, map.aliveCount)
		// Mined Mithril can come back as Titanium.
		map.onBlockChanged(cell(3, 101, 3), VeinMap.TITANIUM, world.cells)
		assertTrue(map.isAlive(block))
		assertEquals(VeinMap.TITANIUM, map.kind(block))
	}

	@Test
	fun `ore mined before the flood joins when it grows back beside the vein`() {
		val world = wall()
		world.put(cell(5, 102, 3), VeinMap.NONE)
		val map = world.map(cell(0, 100, 3))
		assertEquals(17, map.size)
		map.onBlockChanged(cell(5, 102, 3), VeinMap.MITHRIL, world.cells)
		assertEquals(17, map.indexOf(cell(5, 102, 3)))
		// Not beside it, or without an open face: another vein's.
		map.onBlockChanged(cell(9, 100, 3), VeinMap.MITHRIL, world.cells)
		map.onBlockChanged(cell(3, 101, 4), VeinMap.MITHRIL, world.cells)
		assertEquals(18, map.size)
	}
}
