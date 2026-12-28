package de.xclipsen.ircbridge.mobkill.crux

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.travel.WalkGrid
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WatchedBlocksTest {
	private fun block(name: String) = WarpBlockInfo(WalkGrid.STONE.flags, WalkGrid.STONE.aotv, WalkGrid.STONE.boxes, name)

	@Test
	fun `the cube is told from the ice of the cave`() {
		val cave = WalkGrid.floor().box(4, 99, -3, 8, 103, 3, block("ice"))
		val watched = WatchedBlocks(FrozilleTactic().watch, 0.5, 100.0, 0.5)
		watched.remember(cave)
		watched.look(cave, 0.5, 100.0, 0.5)
		assertTrue(watched.now.isEmpty())
		// It jumps three blocks towards the ice wall and closes the cube.
		cave.box(1, 100, -1, 3, 102, 1, block("ice"))
		watched.look(cave, 2.5, 101.0, 0.5)
		assertEquals(27, watched.now.size)
		cave.clear(1, 100, -1)
		watched.look(cave, 2.5, 101.0, 0.5)
		assertEquals(26, watched.now.size)
	}

	@Test
	fun `what lies beyond the part seen before the fight is not taken for new`() {
		val cave = WalkGrid.floor(-40, 40, -40, 40).box(16, 100, 0, 17, 101, 1, block("ice"))
		val watched = WatchedBlocks(FrozilleTactic().watch, 0.5, 100.0, 0.5)
		watched.remember(cave)
		watched.look(cave, 15.5, 100.0, 0.5)
		assertTrue(watched.now.isEmpty())
	}

	@Test
	fun `the coal under a Scribe that rose is found`() {
		val plaza = WalkGrid.floor()
		val watched = WatchedBlocks(ScribeTactic().watch, 0.5, 100.0, 0.5)
		watched.remember(plaza)
		plaza.set(3, 99, 2, block("coal_block")).set(-4, 99, 4, block("gold_block"))
		watched.look(plaza, 0.5, 105.0, 0.5)
		assertEquals(setOf(cell(3, 99, 2)), watched.now.toSet())
	}
}
