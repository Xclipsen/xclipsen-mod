package de.xclipsen.ircbridge.autominer.walk

import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [MinerWalk]'s pure parts: the Auto Miner's walk area around its start and the spots' distance from other players. */
class MinerWalkTest {
	@Test
	fun `a spot counts within the radius of the start feet`() {
		// Feet at the middle of block 10, 64, 10.
		assertTrue(MinerWalk.withinRadius(BlockPos.asLong(10, 64, 10), 10.5, 64.0, 10.5, 6.0))
		assertTrue(MinerWalk.withinRadius(BlockPos.asLong(16, 64, 10), 10.5, 64.0, 10.5, 6.0))
		assertFalse(MinerWalk.withinRadius(BlockPos.asLong(17, 64, 10), 10.5, 64.0, 10.5, 6.0))
		// Height counts too: 4 across and 5 down is further than 6.
		assertTrue(MinerWalk.withinRadius(BlockPos.asLong(14, 61, 10), 10.5, 64.0, 10.5, 6.0))
		assertFalse(MinerWalk.withinRadius(BlockPos.asLong(14, 59, 10), 10.5, 64.0, 10.5, 6.0))
	}

	@Test
	fun `spots keep a margin beyond the nearby-player radius`() {
		assertEquals(12.0, MinerWalk.spotPlayerRadius(8.0))
		// The failsafe off (radius 0): still a little distance.
		assertEquals(8.0, MinerWalk.spotPlayerRadius(0.0))
	}
}
