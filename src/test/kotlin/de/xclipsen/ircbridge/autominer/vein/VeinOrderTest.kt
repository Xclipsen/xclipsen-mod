package de.xclipsen.ircbridge.autominer.vein

import de.xclipsen.ircbridge.automation.travel.WalkGrid
import de.xclipsen.ircbridge.automation.travel.WalkSteering
import net.minecraft.core.BlockPos
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [VeinOrder] beside a straight wall of Mithril. */
class VeinOrderTest {
	private val titanium = BlockPos(10, 101, 5)
	private val world = VeinWorld(WalkGrid.floor(-20, 40, -20, 20)).mithril(0, 100, 5, 19, 103, 5).also { it.put(titanium.asLong(), VeinMap.TITANIUM) }
	private val plan = world.plan(BlockPos.asLong(10, 100, 0), titanium.asLong())
	private val walk = VeinWalk(world.cells, plan.map, plan.line, Random(1L))
	private val order = VeinOrder(plan.map, walk)

	init {
		// The feet stand before the Titanium.
		val middle = plan.line.along(plan.map.indexOf(titanium.asLong()))
		walk.tick(WalkSteering.Body().apply { x = plan.line.x(middle); y = 100.0; z = plan.line.z(middle); sneaking = true }, null, hold = true)
	}

	/** The wall's block [blocks] ahead of the feet. */
	private fun at(blocks: Int): BlockPos {
		val east = plan.line.tangentAt(walk.s).x * walk.pass.direction > 0
		return BlockPos(10 + if (east) blocks else -blocks, 102, 5)
	}

	@Test
	fun `what falls behind next comes first`() {
		assertTrue(order.extraTicks(at(-1)) < order.extraTicks(at(1)))
		assertTrue(order.extraTicks(at(1)) < order.extraTicks(at(3)))
		assertTrue(order.extraTicks(at(-4)) > order.extraTicks(at(3)), "what is behind already stays there")
	}

	@Test
	fun `Titanium always, single blocks last`() {
		assertTrue(order.extraTicks(titanium) < -3.0)
		val before = order.extraTicks(at(1))
		for (x in 0..19) for (y in 100..103) BlockPos(x, y, 5).let { if (it != at(1)) plan.map.onBlockChanged(it.asLong(), VeinMap.NONE, world.cells) }
		assertEquals(before + 3.0, order.extraTicks(at(1)), 1.0e-6)
	}

	@Test
	fun `a throw behind the feet counts half`() {
		assertEquals(1.0, order.throwShare(at(3)))
		assertEquals(1.0, order.throwShare(at(0)))
		assertEquals(0.5, order.throwShare(at(-3)))
	}

	@Test
	fun `knows its vein also where it is mined`() {
		plan.map.onBlockChanged(at(1).asLong(), VeinMap.NONE, world.cells)
		assertTrue(order.contains(at(1)))
		assertFalse(order.contains(BlockPos(10, 110, 5)))
	}
}
