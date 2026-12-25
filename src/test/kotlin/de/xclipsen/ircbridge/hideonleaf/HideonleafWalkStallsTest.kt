package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.TravelRays
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A walk that keeps stalling towards the same cell is banned on its second stall; lily pads cap the water under them. */
class HideonleafWalkStallsTest {
	private val start = BlockPos.asLong(-737, 118, 3)
	private val bank = BlockPos.asLong(-737, 119, 4)

	@Test
	fun `the first stall is forgiven, the repeat from the same cell bans the walk edge`() {
		val stalls = HideonleafWalkStalls()
		assertTrue(stalls.stalled(start, listOf(bank), 0, start).isEmpty)
		assertEquals(1, stalls.count(start, bank))
		val bans = stalls.stalled(start, listOf(bank), 0, start)
		assertEquals(listOf(HideonleafPathPlanner.edgeKey(start, bank)), bans.toList())
		// Banned once, the count starts over for when the ban runs out.
		assertEquals(0, stalls.count(start, bank))
	}

	@Test
	fun `a stall counts for the walk's cell before it and for the feet's cell now`() {
		val stalls = HideonleafWalkStalls()
		val a = BlockPos.asLong(0, 101, 0)
		val b = BlockPos.asLong(1, 101, 0)
		val c = BlockPos.asLong(2, 102, 0)
		val drifted = BlockPos.asLong(1, 101, 1)
		stalls.stalled(a, listOf(b, c), 1, drifted)
		assertEquals(1, stalls.count(b, c))
		assertEquals(1, stalls.count(drifted, c))
		assertEquals(0, stalls.count(a, c))
		val bans = stalls.stalled(a, listOf(b, c), 1, b)
		assertEquals(listOf(HideonleafPathPlanner.edgeKey(b, c)), bans.toList())
		// Another target from the same cell is counted on its own.
		assertTrue(stalls.stalled(a, listOf(b), 0, a).isEmpty)
		stalls.clear()
		assertEquals(0, stalls.count(drifted, c))
	}

	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0), "air")
	private val water = WarpBlockInfo(WarpBlocks.AIR or WarpBlocks.WATER, TransmissionFlags.PASSABLE, DoubleArray(0), "water")
	private val lilyPad = WarpBlockInfo(
		WarpBlocks.PASSABLE or WarpBlocks.CLEARANCE_BLOCK or WarpBlocks.SWIM_LID, 0, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.09375, 1.0), "lily_pad",
	)

	/** Water at y 118 and 119 in column (0, 0), a lily pad on it at [lidY]. */
	private fun pond(lidY: Int) = WarpCells { x, y, z ->
		when {
			x == 0 && z == 0 && y == lidY -> lilyPad
			x == 0 && z == 0 && y in 118..119 -> water
			else -> air
		}
	}

	@Test
	fun `a lily pad one or two cells above the feet caps the swim`() {
		assertTrue(TravelRays.swimCapped(pond(119), 0, 118, 0))
		assertTrue(TravelRays.swimCapped(pond(120), 0, 118, 0))
		assertFalse(TravelRays.swimCapped(pond(121), 0, 118, 0))
		assertFalse(TravelRays.swimCapped(pond(120), 1, 118, 0))
	}

	@Test
	fun `a landing beside a lily pad at its feet level or one lower is flagged`() {
		val world = pond(119)
		assertTrue(TravelRays.besideSwimLid(world, -1, 119, 0))
		assertTrue(TravelRays.besideSwimLid(world, 1, 120, 1))
		assertFalse(TravelRays.besideSwimLid(world, 2, 119, 0))
		assertFalse(TravelRays.besideSwimLid(world, 1, 121, 0))
		assertFalse(TravelRays.besideSwimLid(world, 0, 119, 0), "the lily pad's own column is not beside it")
	}
}
