package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The walk with the player's live attributes ([WalkPhysics]): the Autostep and Gravity talismans. */
class WalkPhysicsTest {
	private val out = LongArray(1)
	private val autostep = WalkPhysics(stepHeight = 1.0)
	private val heavy = WalkPhysics(gravity = 0.12)

	private fun east(grid: WalkGrid, physics: WalkPhysics, y: Int = 100): Pair<Int, Long> {
		val kind = WalkCells.move(grid, 0, y, 0, 0, out, physics)
		return kind to out[0]
	}

	private fun plan(grid: WalkGrid, from: Long, to: Long, physics: WalkPhysics): WalkPath {
		val search = WalkSearch(grid, from, to, physics = physics)
		assertEquals(WalkSearch.Status.FOUND, search.runAll())
		return WalkPath.smooth(grid, assertNotNull(search.partialPath()))
	}

	@Test
	fun `vanilla values give the old limits`() {
		val vanilla = WalkPhysics.VANILLA
		assertEquals(1.2522, vanilla.jumpHeight, 1e-4)
		assertEquals(1.2, vanilla.jumpReach, 0.01)
		// Three blocks without damage; five cost one heart.
		assertEquals(3, WalkPhysics(weak = true).maxDrop)
		assertEquals(5, vanilla.maxDrop)
		assertEquals(0.0, vanilla.fallDamage(3.9), 1e-9)
		assertEquals(2.0, vanilla.fallDamage(5.0), 1e-9)
		assertEquals(9.0, vanilla.fallDamage(12.0), 1e-9)
		assertFalse(vanilla.movesDiffer(WalkPhysics()))
		// Less health: a new way only where the old one has a drop that is too deep now. More of it is no reason.
		assertTrue(WalkPhysics(weak = true).movesDiffer(vanilla))
		assertTrue(WalkPhysics(weak = true).movesDiffer(vanilla, deepest = 4))
		assertFalse(WalkPhysics(weak = true).movesDiffer(vanilla, deepest = 3))
		assertFalse(vanilla.movesDiffer(WalkPhysics(weak = true)))
	}

	@Test
	fun `the Gravity Talisman's gravity jumps lower, so a full block is no move`() {
		assertTrue(heavy.jumpHeight in 0.9..0.95, "apex ${heavy.jumpHeight}")
		val grid = WalkGrid.floor().set(1, 100, 0)
		assertEquals(WalkCells.JUMP, east(grid, WalkPhysics.VANILLA).first)
		assertEquals(WalkCells.NONE, east(grid, heavy).first)
		// A slab is still walked up.
		val slab = WalkGrid.floor().set(1, 100, 0, WalkGrid.SLAB)
		assertEquals(WalkCells.WALK, east(slab, heavy).first)
		assertTrue(heavy.movesDiffer(WalkPhysics.VANILLA))
	}

	@Test
	fun `the Autostep talisman walks up a full block, also with the Gravity Talisman`() {
		val grid = WalkGrid.floor().set(1, 100, 0)
		assertEquals(WalkCells.WALK to cell(1, 101, 0), east(grid, autostep))
		assertEquals(WalkCells.WALK, east(grid, WalkPhysics(stepHeight = 1.0, gravity = 0.12)).first)
		// Still no step without head room above the start, and never two blocks.
		grid.set(0, 102, 0)
		assertEquals(WalkCells.NONE, east(grid, autostep).first)
		grid.clear(0, 102, 0).set(1, 101, 0)
		assertEquals(WalkCells.NONE, east(grid, autostep).first)
	}

	@Test
	fun `drops follow the safe fall distance`() {
		fun drop(depth: Int, physics: WalkPhysics) = east(WalkGrid(20).box(-5, 99, -5, 0, 99, 5).box(1, 99 - depth, -5, 10, 99 - depth, 5), physics)
		assertEquals(WalkCells.DROP to cell(1, 95, 0), drop(5, WalkPhysics.VANILLA))
		assertEquals(WalkCells.NONE, drop(6, WalkPhysics.VANILLA).first)
		assertEquals(WalkCells.NONE, drop(4, WalkPhysics(weak = true)).first)
		assertEquals(WalkCells.NONE, drop(5, WalkPhysics(safeFallDistance = 2.0)).first)
		// Feather Falling X: about 53 blocks, one more is not taken, nor with an attribute that has the boots and Jump Boost in it.
		for (boots in listOf(WalkPhysics(featherFalling = 10), WalkPhysics(featherFalling = 10, weak = true), WalkPhysics(safeFallDistance = 57.0))) {
			assertEquals(WalkCells.DROP to cell(1, 47, 0), drop(53, boots))
			assertEquals(WalkCells.NONE, drop(54, boots).first)
			assertEquals(0.0, boots.fallDamage(53.0), 1e-9)
		}
		// No fall damage at all: the cap still holds.
		assertEquals(WalkPhysics.MAX_DROP_CAP, WalkPhysics(fallDamageMultiplier = 0.0, safeFallDistance = 0.0).maxDrop)
		// A plan may ask for short ones only, and never gets deeper ones than the body allows.
		assertEquals(2, WalkPhysics(featherFalling = 10).withDrops(2).maxDrop)
		assertEquals(5, WalkPhysics.VANILLA.withDrops(20).maxDrop)
	}

	@Test
	fun `a drop is priced by its flight`() {
		val vanilla = WalkPhysics.VANILLA
		// A body that runs on under it: the ticks the ground would have been faster, and the damage.
		assertTrue(vanilla.dropTicks(1.0) in 1.0..3.0, "${vanilla.dropTicks(1.0)}")
		assertTrue(vanilla.dropTicks(5.0) >= vanilla.dropTicks(3.0) + 30, "${vanilla.dropTicks(5.0)}")
		val fast = WalkPhysics(speed = 0.4, featherFalling = 10)
		assertTrue(fast.dropTicks(3.0) in 3.0..6.0, "${fast.dropTicks(3.0)}")
		assertTrue(fast.dropTicks(50.0) in 25.0..36.0, "${fast.dropTicks(50.0)}")
		var last = 0.0
		for (depth in 1..53) fast.dropTicks(depth.toDouble()).let { assertTrue(it >= last, "$depth: $it after $last"); last = it }
	}

	@Test
	fun `a body that hardly falls plans no deep drops and every price ends`() {
		// The server may send any gravity, also none or one that lifts.
		for (gravity in listOf(0.0, -0.08, 1.0E-5)) assertTimeoutPreemptively(Duration.ofSeconds(10)) {
			val floats = WalkPhysics(gravity = gravity, featherFalling = 10)
			assertEquals(WalkPhysics.MIN_DROP, floats.maxDrop)
			for (depth in 0..60) assertTrue(floats.dropTicks(depth.toDouble()).isFinite(), "$gravity, $depth")
			assertTrue(floats.jumpHeight.isFinite())
			assertTrue(WalkEdges.fallReach(100.0, 0.0, gravity, 90.0, grounded = true) in 0.0..20.0)
		}
		// So slow that a deep fall would outlast the look ahead: about 10 blocks.
		assertEquals(10, WalkPhysics(gravity = 0.01, featherFalling = 10).maxDrop)
	}

	@Test
	fun `Jump Boost adds to the safe fall distance only where the attribute has it not yet`() {
		assertEquals(2.0, WalkPhysics.safeFall(2.0, boost = 0.0, included = false), "a synced distance below vanilla's counts")
		assertEquals(7.0, WalkPhysics.safeFall(7.0, boost = 0.4, included = true))
		assertEquals(7.0, WalkPhysics.safeFall(3.0, boost = 0.4, included = false), 1e-9)
		assertEquals(5.0, WalkPhysics.safeFall(1.0, boost = 0.4, included = false), 1e-9)
	}

	@Test
	fun `a step the talisman takes is never jumped, one planned without it is`() {
		val grid = WalkGrid.floor().box(5, 100, -20, 40, 100, 20)
		val walked = plan(grid, cell(0, 100, 0), cell(10, 101, 0), autostep)
		assertEquals(0, walked.jumps)
		assertEquals(2, walked.waypoints.size, "one straight line over the step")
		assertFalse(WalkFollower(grid, walked, physics = autostep).update(4.3, 100.0, 0.5, 0.2, 0.0, true).jump)
		val jumped = plan(grid, cell(0, 100, 0), cell(10, 101, 0), WalkPhysics.VANILLA)
		assertEquals(1, jumped.jumps)
		assertTrue(WalkFollower(grid, jumped).update(4.3, 100.0, 0.5, 0.2, 0.0, true).jump)
	}

	@Test
	fun `Jump Boost jumps higher and further, but only what is no step`() {
		val boosted = WalkPhysics(jumpStrength = 0.82, safeFallDistance = 7.0)
		assertTrue(boosted.jumpHeight > 3.3, "${boosted.jumpHeight}")
		// From a slab onto the block a cell up behind it: a block and a half.
		val grid = WalkGrid.floor().set(0, 100, 0, WalkGrid.SLAB).set(1, 100, 0).set(1, 101, 0)
		val out = LongArray(1)
		assertEquals(WalkCells.NONE, WalkCells.move(grid, 0, 101, 0, 0, out, WalkPhysics.VANILLA))
		assertEquals(WalkCells.JUMP, WalkCells.move(grid, 0, 101, 0, 0, out, boosted))
		assertEquals(WalkCells.WALK, WalkCells.move(WalkGrid.floor().set(1, 100, 0, WalkGrid.SLAB), 0, 100, 0, 0, out, boosted))
	}
}
