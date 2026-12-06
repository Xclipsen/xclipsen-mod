package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HideonleafApproachLineTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, 0, DoubleArray(0))
	private val stone = WarpBlockInfo(WarpBlocks.SUPPORT, 0, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0))
	private val water = WarpBlockInfo(WarpBlocks.PASSABLE or WarpBlocks.WATER, 0, DoubleArray(0))
	/** Lava and other harmful blocks are neither passable nor support. */
	private val lava = WarpBlockInfo(0, 0, DoubleArray(0))
	private val unknown = WarpBlockInfo(WarpBlocks.UNKNOWN, 0, DoubleArray(0))

	/** Floor at y 63 for x below [floorEndX], air above it; [overrides] replace single cells. */
	private fun world(floorEndX: Int = Int.MAX_VALUE, overrides: Map<Triple<Int, Int, Int>, WarpBlockInfo> = emptyMap()) =
		WarpCells { x, y, z ->
			overrides[Triple(x, y, z)] ?: if (y <= FLOOR_Y && x < floorEndX) stone else air
		}

	private fun check(cells: WarpCells) =
		HideonleafApproachLine.check(cells, 0.5, 0.5, FEET_Y, 1.0, 0.0, LENGTH, STEP)

	@Test
	fun `a level dry line has no problem and no ledge`() {
		val line = check(world())
		assertNull(line.problem)
		assertEquals(Double.POSITIVE_INFINITY, line.ledgeAt)
	}

	@Test
	fun `a drop on the line is a ledge to sneak up to, not a problem`() {
		val line = check(world(floorEndX = 3))
		assertNull(line.problem)
		// Feet at x 0.5: the first sample over cell 3 lies 2.5 blocks ahead.
		assertEquals(2.5, line.ledgeAt, 1.0E-9)
	}

	@Test
	fun `nothing beyond the first ledge matters`() {
		val line = check(world(floorEndX = 2, overrides = mapOf(Triple(3, FEET_Y, 0) to water, Triple(4, FEET_Y, 0) to stone)))
		assertNull(line.problem)
		assertEquals(1.5, line.ledgeAt, 1.0E-9)
	}

	@Test
	fun `water or lava below the floor level is a ledge as well`() {
		val overWater = check(world(overrides = mapOf(Triple(2, FLOOR_Y, 0) to water)))
		assertNull(overWater.problem)
		assertEquals(1.5, overWater.ledgeAt, 1.0E-9)
		val overLava = check(world(overrides = mapOf(Triple(2, FLOOR_Y, 0) to lava)))
		assertNull(overLava.problem)
		assertEquals(1.5, overLava.ledgeAt, 1.0E-9)
	}

	@Test
	fun `water at the feet or head stays a problem`() {
		assertProblem(check(world(overrides = mapOf(Triple(2, FEET_Y, 0) to water))), "water")
		assertProblem(check(world(overrides = mapOf(Triple(2, FEET_Y + 1, 0) to water))), "water")
	}

	@Test
	fun `a wall or a harmful block at the feet level stays a problem`() {
		assertProblem(check(world(overrides = mapOf(Triple(2, FEET_Y, 0) to stone))), "blocked")
		assertProblem(check(world(overrides = mapOf(Triple(2, FEET_Y, 0) to lava))), "blocked")
	}

	@Test
	fun `unknown cells stay a problem`() {
		assertProblem(check(world(overrides = mapOf(Triple(2, FLOOR_Y, 0) to unknown))), "unknown")
	}

	private fun assertProblem(line: HideonleafApproachLine.Result, kind: String) {
		val problem = assertNotNull(line.problem)
		assertTrue(problem.startsWith(kind), "expected a '$kind' problem, got '$problem'")
	}

	private companion object {
		const val FLOOR_Y = 63
		const val FEET_Y = 64
		const val LENGTH = 4.0
		const val STEP = 0.25
	}
}
