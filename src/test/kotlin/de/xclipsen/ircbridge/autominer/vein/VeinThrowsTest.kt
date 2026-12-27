package de.xclipsen.ircbridge.autominer.vein

import de.xclipsen.ircbridge.automation.travel.WalkGrid
import de.xclipsen.ircbridge.automation.travel.WalkSteering
import net.minecraft.core.BlockPos
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [VeinThrows] beside a wall of Mithril that is two blocks high, and four at its far end. */
class VeinThrowsTest {
	private val world = VeinWorld(WalkGrid.floor(-20, 60, -20, 20)).mithril(-4, 100, 5, 36, 101, 5).mithril(31, 102, 5, 36, 103, 5)
	private val plan = world.plan(BlockPos.asLong(16, 100, 0), BlockPos.asLong(16, 100, 5))
	private val walk = VeinWalk(world.cells, plan.map, plan.line, Random(1L))
	private val throws = VeinThrows(world.cells, plan.map, plan.line)

	private fun along(x: Double): Double = plan.line.along(x, 3.0)

	/** The feet at [x] on the line, on the way to the high end or away from it. */
	private fun stand(x: Double, towards: Boolean) {
		val s = along(x)
		if (plan.line.tangentAt(s).x * walk.pass.direction > 0 != towards) walk.pass.turn()
		walk.resume()
		walk.tick(WalkSteering.Body().apply { this.x = plan.line.x(s); y = 100.0; z = plan.line.z(s); sneaking = true }, null, hold = true)
		if (plan.line.tangentAt(s).x * walk.pass.direction > 0 != towards) walk.pass.turn()
	}

	@Test
	fun `a throw counts the live ore of its blast`() {
		assertEquals(12, throws.best(along(4.0)))
		assertEquals(24, throws.best(along(33.0)))
		for (x in 31..36) plan.map.onBlockChanged(BlockPos.asLong(x, 103, 5), VeinMap.NONE, world.cells)
		assertEquals(18, throws.best(along(33.0)))
	}

	@Test
	fun `a throw goes far, and the denser end is ahead unless the way there costs more`() {
		assertEquals(12, throws.best(along(16.0)))
		assertEquals(24, throws.best(along(22.0)))
		stand(18.0, towards = true)
		val here = throws.best(walk.s)
		assertTrue(here in 13..20, "$here from here")
		val spot = assertNotNull(throws.ahead(walk, here, 0.05))
		assertEquals(spot.ore - here, spot.gain)
		assertTrue(spot.gain >= 6, "${spot.gain} more")
		assertTrue(spot.ticks in 23.0..69.0, "in ${spot.ticks} ticks")
		assertTrue(assertNotNull(throws.ahead(walk, here, 5.0)).ore < spot.ore)
	}

	@Test
	fun `beyond the end of the line the feet come back`() {
		stand(walk.line.x(if (walk.pass.direction > 0) walk.line.length else 0.0), towards = true)
		assertEquals(24, assertNotNull(throws.ahead(walk, 12, 0.05)).ore)
	}

	@Test
	fun `nothing before the feet are on the line`() {
		assertNull(throws.ahead(VeinWalk(world.cells, plan.map, plan.line, Random(1L)), 12, 0.05))
	}
}
