package de.xclipsen.ircbridge.autominer.vein

import de.xclipsen.ircbridge.automation.travel.WalkGrid
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [VeinLine]'s places and [VeinPass]'s turns, on the line of a straight wall. */
class VeinLineTest {
	private val world = VeinWorld(WalkGrid.floor(-20, 40, -20, 20)).mithril(0, 100, 5, 19, 103, 5)
	private val plan = world.plan(cell(10, 100, 0), cell(10, 101, 5))
	private val map = plan.map
	private val line = plan.line

	/** The end with the smaller x is where s starts, or the other one. */
	private val east = if (line.x(line.length) > line.x(0.0)) 1.0 else -1.0

	private fun mine(keep: (x: Int) -> Boolean) {
		for (block in 0 until map.size) {
			val x = BlockPos.getX(map.position(block))
			map.onBlockChanged(map.position(block), if (keep(x)) VeinMap.MITHRIL else VeinMap.NONE, world.cells)
		}
	}

	@Test
	fun `a place on the line is found again from its coordinates`() {
		for (i in 0..10) {
			val s = line.length * i / 10
			assertEquals(s, line.along(line.x(s), line.z(s)), 1e-6)
			// Half a block to the side is the same place.
			assertEquals(s, line.along(line.x(s), line.z(s) - 0.4), 0.3)
		}
		assertEquals(0.0, line.along(line.x(0.0) - 5 * east, line.z(0.0)), 1e-9)
	}

	@Test
	fun `a block lies along the line where it is nearest`() {
		val block = map.indexOf(cell(10, 101, 5))
		assertEquals(10.5, line.x(line.along(block)), 0.5)
		assertTrue(line.canReach(line.along(block), block))
		// Out of reach from the far end, and a block the line never knew.
		assertFalse(line.canReach(0.0, map.indexOf(cell(if (east > 0) 19 else 0, 101, 5))))
		assertFalse(line.canReach(0.0, map.size))
		assertTrue(line.along(map.size).isNaN())
	}

	@Test
	fun `the tangent points along the wall`() {
		for (i in 0..10) {
			val direction = line.tangentAt(line.length * i / 10)
			assertTrue(direction.x * east > 0.9, "x ${direction.x}")
			assertTrue(abs(direction.z) < 0.4, "z ${direction.z}")
		}
	}

	@Test
	fun `ahead and behind swap with the direction`() {
		val pass = VeinPass(map, line)
		assertEquals(line.reached, pass.ahead(0.0))
		assertEquals(0, pass.behind(0.0))
		val middle = line.length / 2
		assertEquals(line.reached, pass.ahead(middle) + pass.behind(middle))
		val behind = pass.behind(middle)
		pass.turn()
		assertEquals(-1, pass.direction)
		assertTrue(pass.ahead(middle) >= behind)
		// Mined ore counts on neither side.
		mine { false }
		assertEquals(0, pass.ahead(middle) + pass.behind(middle))
	}

	@Test
	fun `the pass turns at the end of its direction only`() {
		val pass = VeinPass(map, line)
		assertFalse(pass.shouldTurn(0.0))
		assertFalse(pass.shouldTurn(line.length / 2))
		assertFalse(pass.shouldTurn(line.length - 0.8))
		assertTrue(pass.shouldTurn(line.length - 0.8, standing = true), "a step at the very end is not worth it")
		assertTrue(pass.shouldTurn(line.length))
		pass.turn()
		assertFalse(pass.shouldTurn(line.length))
		assertTrue(pass.shouldTurn(0.0))
	}

	@Test
	fun `the pass turns early when next to nothing is left ahead and much stands behind`() {
		val pass = VeinPass(map, line)
		val middle = line.length / 2
		val here = line.x(middle)
		// Only the ore well behind stands.
		mine { (it + 0.5 - here) * east < -4.0 }
		assertTrue(pass.behind(middle) >= 12)
		assertTrue(pass.shouldTurn(middle))
		// A few blocks do only when there is nothing ahead at all.
		mine { it == if (east > 0) 0 else 19 }
		assertEquals(0, pass.ahead(middle))
		assertTrue(pass.behind(middle) in 1..11 && pass.shouldTurn(middle))
		// Nothing stands anywhere: no reason to turn.
		mine { false }
		assertFalse(pass.shouldTurn(middle))
	}
}
