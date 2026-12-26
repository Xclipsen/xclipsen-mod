package de.xclipsen.ircbridge.automation

import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Open fence gates (and buttons, levers): no collision, so the etherwarp ray passes them, but within use reach the
 * crosshair is on them and the click interacts with them instead of using the AOTV.
 */
class EtherwarpRaysUseReachTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0), "air")
	private val openGate = WarpBlockInfo(
		WarpBlocks.PASSABLE or WarpBlocks.ETHER_PASS or WarpBlocks.NO_TARGET, TransmissionFlags.PASSABLE, DoubleArray(0), "oak_fence_gate",
	)
	private val solid = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), "stone",
	)

	private fun pos(x: Int, y: Int, z: Int): Long = BlockPos.asLong(x, y, z)

	/** A gate at x = [gateX] in the eye's row, a wall of stone at x = 10 with free cells above it. */
	private fun world(gateX: Int): WarpCells {
		val map = mapOf(pos(gateX, 64, 0) to openGate, pos(10, 64, 0) to solid)
		return WarpCells { x, y, z -> map[pos(x, y, z)] ?: air }
	}

	private fun status(cells: WarpCells): Int =
		EtherwarpRays.traceEtherwarp(cells, 0.5, 64.5, 0.5, 1.0, 0.0, 0.0, 57.0) { status, _, _, _ -> status }

	@Test
	fun `an open gate within use reach takes the click`() {
		assertEquals(EtherwarpRays.RAY_INTERACTABLE, status(world(gateX = 3)))
		assertEquals(EtherwarpRays.NONE, EtherwarpRays.etherwarpTarget(world(gateX = 3), 0.5, 64.5, 0.5, 1.0, 0.0, 0.0, 57.0))
	}

	@Test
	fun `an open gate beyond use reach is passed like air`() {
		assertEquals(EtherwarpRays.RAY_TARGET, status(world(gateX = 6)))
		assertEquals(pos(10, 64, 0), EtherwarpRays.etherwarpTarget(world(gateX = 6), 0.5, 64.5, 0.5, 1.0, 0.0, 0.0, 57.0))
	}

	@Test
	fun `aimAt finds no aim through a near gate`() {
		// The gate fills the only gap of a wall right in front of the eye; the target lies behind it.
		val map = HashMap<Long, WarpBlockInfo>()
		for (y in 60..70) for (z in -5..5) map[pos(2, y, z)] = solid
		map[pos(2, 64, 0)] = openGate
		map[pos(8, 63, 0)] = solid
		val cells = WarpCells { x, y, z -> map[pos(x, y, z)] ?: air }
		assertNull(EtherwarpRays.aimAt(cells, 0.5, 64.5, 0.5, pos(8, 63, 0), 57.0))
		// The same gap without the gate: the target is reachable.
		map[pos(2, 64, 0)] = air
		assertTrue(EtherwarpRays.aimAt(cells, 0.5, 64.5, 0.5, pos(8, 63, 0), 57.0) != null)
	}

	@Test
	fun `a line along the edge of a near gate is no clear line`() {
		// Past the far corner of the gate's cell, at x + 1 and z 1: the gate takes the click or not, like a block's edge.
		fun line(gateX: Int, gate: WarpBlockInfo): Double {
			val slope = 0.5 / (gateX + 0.5)
			val target = pos(10, 64, kotlin.math.floor(0.5 + 9.5 * slope).toInt())
			val map = mapOf(pos(gateX, 64, 1) to gate, target to solid)
			val cells = WarpCells { x, y, z -> map[pos(x, y, z)] ?: air }
			val length = kotlin.math.sqrt(1.0 + slope * slope)
			return EtherwarpRays.clearance(cells, 0.5, 64.5, 0.5, 1.0 / length, 0.0, slope / length, 57.0, target)
		}
		assertTrue(line(gateX = 2, air) > 0.2)
		assertEquals(0.0, line(gateX = 2, openGate), 1.0E-9)
		assertEquals(0.0, line(gateX = 6, solid), 1.0E-9)
		// Out of use reach the click does not get to it: as good as air.
		assertEquals(line(gateX = 6, air), line(gateX = 6, openGate), 1.0E-9)
	}

	@Test
	fun `a look at a near gate is taken by the gate, a far one or one behind stone is not`() {
		assertTrue(EtherwarpRays.interactableInUseReach(world(gateX = 3), 0.5, 64.5, 0.5, 1.0, 0.0, 0.0))
		assertFalse(EtherwarpRays.interactableInUseReach(world(gateX = 6), 0.5, 64.5, 0.5, 1.0, 0.0, 0.0))
		val behindStone = mapOf(pos(2, 64, 0) to solid, pos(3, 64, 0) to openGate)
		val cells = WarpCells { x, y, z -> behindStone[pos(x, y, z)] ?: air }
		assertFalse(EtherwarpRays.interactableInUseReach(cells, 0.5, 64.5, 0.5, 1.0, 0.0, 0.0))
	}

	@Test
	fun `use reach is measured to the nearest point of the cell`() {
		assertTrue(EtherwarpRays.withinUseReach(0.5, 64.5, 0.5, 5, 64, 0))
		assertFalse(EtherwarpRays.withinUseReach(0.5, 64.5, 0.5, 6, 64, 0))
		assertTrue(EtherwarpRays.withinUseReach(0.5, 64.5, 0.5, 0, 60, 0))
		assertFalse(EtherwarpRays.withinUseReach(0.5, 64.5, 0.5, 3, 60, 3))
	}
}
