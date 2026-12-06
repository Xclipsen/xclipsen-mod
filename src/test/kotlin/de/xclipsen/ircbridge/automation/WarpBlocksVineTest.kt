package de.xclipsen.ircbridge.automation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Vines: no collision, yet the etherwarp ray stops on them and they never block the landing above a target. */
class WarpBlocksVineTest {
	private val vineFlags = WarpBlocks.PASSABLE or WarpBlocks.etherFlags(
		thinTarget = false, etherPassable = false, rayHitNoCollision = true, alwaysBlocksClearance = false, emptyCollision = true,
	)
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0), "air")
	private val vine = WarpBlockInfo(vineFlags, TransmissionFlags.PASSABLE, DoubleArray(0), "vine")
	private val solid = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), "stone",
	)

	/** Air everywhere, [blocks] at the given packed positions. */
	private fun cells(vararg blocks: Pair<Long, WarpBlockInfo>): WarpCells {
		val map = blocks.toMap()
		return WarpCells { x, y, z -> map[pos(x, y, z)] ?: air }
	}

	private fun pos(x: Int, y: Int, z: Int): Long = net.minecraft.core.BlockPos.asLong(x, y, z)

	@Test
	fun `a vine is a ray target but no clearance blocker`() {
		assertEquals(0, vineFlags and WarpBlocks.ETHER_PASS, "the ray stops on a vine")
		assertEquals(0, vineFlags and WarpBlocks.CLEARANCE_BLOCK, "a vine does not block the cells above a target")
		assertTrue(vineFlags and WarpBlocks.PASSABLE != 0, "the body still moves through a vine")
	}

	@Test
	fun `other shapeless blocks keep the empty-collision rule`() {
		val plain = WarpBlocks.etherFlags(
			thinTarget = false, etherPassable = false, rayHitNoCollision = false, alwaysBlocksClearance = false, emptyCollision = true,
		)
		assertEquals(WarpBlocks.ETHER_PASS, plain)
		val sign = WarpBlocks.etherFlags(
			thinTarget = true, etherPassable = false, rayHitNoCollision = false, alwaysBlocksClearance = false, emptyCollision = true,
		)
		assertEquals(0, sign)
		val ladder = WarpBlocks.etherFlags(
			thinTarget = false, etherPassable = true, rayHitNoCollision = false, alwaysBlocksClearance = true, emptyCollision = false,
		)
		assertEquals(WarpBlocks.ETHER_PASS or WarpBlocks.CLEARANCE_BLOCK, ladder)
	}

	@Test
	fun `a ray straight down hits the vine and lands on top of it`() {
		val world = cells(pos(0, 64, 0) to vine, pos(0, 63, 0) to solid)
		val target = EtherwarpRays.etherwarpTarget(world, 0.5, 70.0, 0.5, 0.0, -1.0, 0.0, 57.0)
		assertEquals(pos(0, 64, 0), target)
		assertEquals(pos(0, 65, 0), EtherwarpRays.etherwarpLanding(world, target))
	}

	@Test
	fun `a hanging vine in front of a wall is hit instead of the wall`() {
		val world = cells(pos(3, 64, 0) to vine, pos(3, 65, 0) to vine, pos(5, 64, 0) to solid)
		val target = EtherwarpRays.etherwarpTarget(world, 0.5, 64.5, 0.5, 1.0, 0.0, 0.0, 57.0)
		assertEquals(pos(3, 64, 0), target)
	}

	@Test
	fun `vines hanging over a block do not block its landing`() {
		// Eye in the feet cell, vine in the head cell above the stone: the stone is still a valid target.
		val world = cells(pos(0, 64, 0) to solid, pos(0, 66, 0) to vine)
		assertEquals(pos(0, 64, 0), EtherwarpRays.etherwarpTarget(world, 0.5, 65.5, 0.5, 0.0, -1.0, 0.0, 57.0))
		// A vine in the feet cell is hit first, and the vine above it does not block that landing either.
		val hanging = cells(pos(0, 64, 0) to solid, pos(0, 65, 0) to vine, pos(0, 66, 0) to vine)
		assertEquals(pos(0, 66, 0), EtherwarpRays.etherwarpTarget(hanging, 0.5, 70.0, 0.5, 0.0, -1.0, 0.0, 57.0))
	}
}
