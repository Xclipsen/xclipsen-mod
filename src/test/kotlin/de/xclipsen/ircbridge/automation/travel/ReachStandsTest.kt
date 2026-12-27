package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [ReachStands]: from where a body in the cell (10, 100, 0) can be clicked, by reach and by sight. */
class ReachStandsTest {
	private fun find(grid: WalkGrid): LongOpenHashSet = ReachStands.find(grid, 10.5, 100.9, 0.5, REACH, apart = 1.2)

	@Test
	fun `every stand reaches the point from anywhere in its cell and none is in the body`() {
		val stands = find(WalkGrid.floor())
		listOf(cell(12, 100, 0), cell(8, 100, 0), cell(10, 100, 2), cell(11, 100, 1), cell(9, 100, -1)).forEach { assertTrue(stands.contains(it), BlockPos.of(it).toShortString()) }
		listOf(cell(10, 100, 0), cell(11, 100, 0), cell(13, 100, 0), cell(12, 100, 2)).forEach { assertFalse(stands.contains(it), BlockPos.of(it).toShortString()) }
		stands.forEach { stand ->
			val dx = BlockPos.getX(stand) + 0.5 - 10.5
			val dy = BlockPos.getY(stand) + 1.62 - 100.9
			val dz = BlockPos.getZ(stand) + 0.5 - 0.5
			assertTrue(sqrt(dx * dx + dy * dy + dz * dz) <= REACH - 0.5)
		}
	}

	@Test
	fun `a wall hides the point, a block it can be seen over does not`() {
		val wall = find(WalkGrid.floor().box(11, 100, -3, 11, 102, 3))
		assertFalse(wall.contains(cell(12, 100, 0)))
		assertTrue(wall.contains(cell(8, 100, 0)))
		assertTrue(find(WalkGrid.floor().box(11, 100, -3, 11, 100, 3)).contains(cell(12, 100, 0)))
	}

	@Test
	fun `a stand may be higher or lower as long as the eye is in reach`() {
		val stairs = find(WalkGrid.floor().box(12, 100, -3, 14, 100, 3).carve(8, 99, -3, 8, 99, 3).box(8, 98, -3, 8, 98, 3))
		assertTrue(stairs.contains(cell(8, 99, 0)))
		assertFalse(stairs.contains(cell(12, 100, 0)))
		// The eye 1.72 blocks above the point and 2 beside it is too far, 1.42 beside it is not.
		assertFalse(stairs.contains(cell(12, 101, 0)))
		assertTrue(find(WalkGrid.floor().set(11, 100, 1)).contains(cell(11, 101, 1)))
	}

	@Test
	fun `nowhere to stand leaves nothing`() {
		assertEquals(0, find(WalkGrid.floor().carve(6, 99, -4, 14, 99, 4)).size)
	}

	private companion object {
		const val REACH = 2.8
	}
}
