package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HideonleafEdgeGuardTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, 0, DoubleArray(0))
	private val stone = WarpBlockInfo(WarpBlocks.SUPPORT, 0, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0))
	private val water = WarpBlockInfo(WarpBlocks.PASSABLE or WarpBlocks.WATER, 0, DoubleArray(0))

	/** Floor at y [FLOOR_Y] for x below [edgeX]; beyond it the floor lies [stepDepth] deeper (or nothing below at all). */
	private fun world(edgeX: Int = 3, stepDepth: Int? = null, overrides: Map<Triple<Int, Int, Int>, WarpBlockInfo> = emptyMap()) =
		WarpCells { x, y, z ->
			overrides[Triple(x, y, z)] ?: when {
				x < edgeX -> if (y <= FLOOR_Y) stone else air
				stepDepth != null && y <= FLOOR_Y - stepDepth -> stone
				else -> air
			}
		}

	@Test
	fun `a drop beside the feet is found within the guard radius only`() {
		val cells = world()
		// Feet at x 2.5: the drop column x 3 starts 0.5 away.
		assertTrue(HideonleafEdgeGuard.dropWithin(cells, 2.5, FEET, 0.5, 0.8))
		assertFalse(HideonleafEdgeGuard.dropWithin(cells, 2.5, FEET, 0.5, 0.2))
		assertFalse(HideonleafEdgeGuard.dropWithin(cells, 1.0, FEET, 0.5, 0.8))
	}

	@Test
	fun `a player hanging over the edge is exposed`() {
		// Centre 0.3 over the edge, the body box still touches the floor: where a sneaking walk stalls.
		assertTrue(HideonleafEdgeGuard.dropWithin(world(), 3.3, FEET, 0.5, 0.2))
		assertTrue(HideonleafEdgeGuard.dropWithin(world(), 2.9, FEET, 0.5, 0.2))
	}

	@Test
	fun `a one block step down is no drop, two blocks, water and the void are`() {
		assertFalse(HideonleafEdgeGuard.dropWithin(world(stepDepth = 1), 2.5, FEET, 0.5, 0.8))
		assertTrue(HideonleafEdgeGuard.dropWithin(world(stepDepth = 2), 2.5, FEET, 0.5, 0.8))
		assertTrue(HideonleafEdgeGuard.dropWithin(world(stepDepth = null), 2.5, FEET, 0.5, 0.8))
		val wet = world(stepDepth = 2, overrides = mapOf(Triple(3, FLOOR_Y, 0) to water, Triple(3, FLOOR_Y - 1, 0) to water))
		assertTrue(HideonleafEdgeGuard.dropWithin(wet, 2.5, FEET, 0.5, 0.8))
	}

	@Test
	fun `a wall at the feet level is no drop`() {
		val walled = world(overrides = (-1..1).associate { Triple(3, FLOOR_Y + 1, it) to stone })
		assertFalse(HideonleafEdgeGuard.dropWithin(walled, 2.5, FEET, 0.5, 0.8))
	}

	@Test
	fun `stepping in heads for the nearest column without a drop`() {
		val cells = world()
		val from = assertNotNull(HideonleafEdgeGuard.stepInTarget(cells, 3.3, FEET, 0.5))
		assertContentEquals(doubleArrayOf(2.5, 0.5), from)
		// Over the void with no floor around at all: nowhere to step.
		assertNull(HideonleafEdgeGuard.stepInTarget(world(edgeX = -10), 3.3, FEET, 0.5))
	}

	private companion object {
		const val FLOOR_Y = 63
		const val FEET = FLOOR_Y + 1.0
	}
}
