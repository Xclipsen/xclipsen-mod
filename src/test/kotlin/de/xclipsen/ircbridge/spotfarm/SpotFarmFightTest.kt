package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.PathTimes
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The fight's pure pieces: guard exclusions, the look-ahead chain, path times, spacing ground checks, patrol memory. */
class SpotFarmFightTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0), "air")
	private val stone = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), "stone",
	)

	/** Stone floor with its top at y 69 (feet at 70); [hole] columns have no floor, [wall] columns a 2-high wall, [step] a 1-high block. */
	private fun terrain(
		hole: (Int, Int) -> Boolean = { _, _ -> false },
		wall: (Int, Int) -> Boolean = { _, _ -> false },
		step: (Int, Int) -> Boolean = { _, _ -> false },
	) = WarpCells { x, y, z ->
		when {
			y in 60..69 && !hole(x, z) -> stone
			y in 70..71 && wall(x, z) -> stone
			y == 70 && step(x, z) -> stone
			else -> air
		}
	}

	// ── Guard ───────────────────────────────────────────────────

	@Test
	fun `the guard lets the target through and holds other mobs to the target choice's exclusions`() {
		assertNull(SpotFarmGuard.exclusion(isTarget = true, matched = true, inArea = false, contested = true, blacklisted = true, skipContested = true))
		assertNull(SpotFarmGuard.exclusion(isTarget = false, matched = true, inArea = true, contested = false, blacklisted = false, skipContested = true))
		assertNotNull(SpotFarmGuard.exclusion(isTarget = false, matched = false, inArea = true, contested = false, blacklisted = false, skipContested = true))
		assertNotNull(SpotFarmGuard.exclusion(isTarget = false, matched = true, inArea = true, contested = false, blacklisted = true, skipContested = true))
		assertNotNull(SpotFarmGuard.exclusion(isTarget = false, matched = true, inArea = true, contested = true, blacklisted = false, skipContested = true))
		assertNull(SpotFarmGuard.exclusion(isTarget = false, matched = true, inArea = true, contested = true, blacklisted = false, skipContested = false))
		assertNotNull(SpotFarmGuard.exclusion(isTarget = false, matched = true, inArea = false, contested = false, blacklisted = false, skipContested = true))
	}

	// ── Chain ───────────────────────────────────────────────────

	private fun node(id: Int, x: Double, z: Double, priority: Int = 5, bonus: Double = 0.0) =
		SpotFarmChain.Node(id, priority, x, z, walkTicks = kotlin.math.hypot(x, z), bonusTicks = bonus)

	private fun straightPairs(nodes: List<SpotFarmChain.Node>): (Int, Int) -> Double =
		{ from, to -> kotlin.math.hypot(nodes[to].x - nodes[from].x, nodes[to].z - nodes[from].z) }

	@Test
	fun `the chain takes the nearest of a row first instead of zigzagging`() {
		// Three mobs in a row ahead (+Z, yaw 0), and one a little nearer behind the player.
		val nodes = listOf(node(1, 0.0, 6.0), node(2, 0.0, 10.0), node(3, 0.0, 14.0), node(4, 0.0, -5.0))
		val chain = SpotFarmChain.order(nodes, 0.0, 0.0, 0f, straightPairs(nodes))
		assertEquals(listOf(1, 2, 3), chain.ids.toList(), "the row ahead beats turning round to the one behind first")
	}

	@Test
	fun `priority comes first in the chain`() {
		val nodes = listOf(node(1, 0.0, 3.0, priority = 5), node(2, 0.0, 20.0, priority = 9), node(3, 0.0, 4.0, priority = 5))
		val chain = SpotFarmChain.order(nodes, 0.0, 0.0, 0f, straightPairs(nodes))
		assertEquals(2, chain.first)
		assertEquals(3, chain.ids.size)
	}

	@Test
	fun `bonuses pull a candidate forward`() {
		val nodes = listOf(node(1, 0.0, 5.0), node(2, 5.0, 0.0, bonus = 12.0))
		val chain = SpotFarmChain.order(nodes, 0.0, 0.0, 0f, straightPairs(nodes), length = 1)
		assertEquals(2, chain.first, "a Cleave group to the side beats the lone mob ahead")
	}

	@Test
	fun `path times route the chain around a wall`() {
		// A wall at z = 3 from x = -6 to 6 between the player and mob 1 (+Z); mob 2 farther off along +X, which the player faces, is open.
		val cells = terrain(wall = { x, z -> z == 3 && x in -6..6 })
		val request = SpotFarmPathTimes.Request(
			scanTick = 1, playerX = 0.5, playerY = 70.0, playerZ = 0.5, playerYaw = -90f,
			mobs = listOf(SpotFarmPathTimes.Mob(1, 5, 0.5, 70.0, 6.5, 0.0), SpotFarmPathTimes.Mob(2, 5, 9.5, 70.0, 0.5, 0.0)),
			bounds = PathTimes.Bounds(-20, 65, -20, 20, 75, 20), ticksPerBlock = 1.0, reach = 3.0, autostep = false,
		)
		val result = SpotFarmPathTimes.compute(request, cells, budgetNanos = UNLIMITED)
		val behind = assertNotNull(result.ticksTo(1))
		val open = assertNotNull(result.ticksTo(2))
		assertTrue(behind > open, "around the wall ($behind) is longer than the open side ($open)")
		assertEquals(0, result.fallbacks)
		assertEquals(2, result.chain.first)
	}

	@Test
	fun `a mob the flood cannot reach falls back to the straight line`() {
		val cells = terrain(hole = { x, z -> x in 4..30 })
		val request = SpotFarmPathTimes.Request(
			1, 0.5, 70.0, 0.5, 0f, listOf(SpotFarmPathTimes.Mob(7, 5, 10.5, 70.0, 0.5, 0.0)),
			PathTimes.Bounds(-20, 65, -20, 20, 75, 20), 1.0, 3.0, false,
		)
		val result = SpotFarmPathTimes.compute(request, cells, budgetNanos = UNLIMITED)
		assertEquals(1, result.fallbacks)
		assertEquals(7.0, assertNotNull(result.ticksTo(7)), 1.0E-9)
	}

	// ── Spacing ─────────────────────────────────────────────────

	private val UNLIMITED = Long.MAX_VALUE / 4

	private val inside = { _: Double, _: Double, _: Double -> true }

	@Test
	fun `spacing walks in out of reach, backs off sneaking when the mob closes in, strafes in between`() {
		val all = { _: Int -> true }
		val sneak = SpotFarmSpacing.SNEAK
		// The mob straight ahead (+Z) at yaw 0: in and back straight, a sneaking strafe in the band.
		assertEquals(SpotFarmSpacing.FORWARD, SpotFarmSpacing.keys(2.8, 3.0, 0f, 0.0, 3.5, strafeRight = true, safe = all))
		assertEquals(SpotFarmSpacing.BACK or sneak, SpotFarmSpacing.keys(1.6, 3.0, 0f, 0.0, 2.0, false, all))
		assertEquals(SpotFarmSpacing.LEFT or sneak, SpotFarmSpacing.keys(2.3, 3.0, 0f, 0.0, 3.0, false, all))
		// A blocked strafe side: the other one; nothing safe: stand.
		assertEquals(SpotFarmSpacing.RIGHT or sneak, SpotFarmSpacing.keys(2.3, 3.0, 0f, 0.0, 3.0, false) { it == SpotFarmSpacing.RIGHT or sneak })
		assertEquals(0, SpotFarmSpacing.keys(2.3, 3.0, 0f, 0.0, 3.0, false) { false })
		// Straight back blocked: back off with the strafe, else the strafe alone.
		assertEquals(SpotFarmSpacing.BACK or sneak or SpotFarmSpacing.RIGHT, SpotFarmSpacing.keys(1.6, 3.0, 0f, 0.0, 2.0, true) { it != (SpotFarmSpacing.BACK or sneak) })
		assertEquals(SpotFarmSpacing.LEFT or sneak, SpotFarmSpacing.keys(1.6, 3.0, 0f, 0.0, 2.0, false) { it and SpotFarmSpacing.BACK == 0 })
	}

	@Test
	fun `spacing directions match the keys`() {
		val out = DoubleArray(2)
		assertTrue(SpotFarmSpacing.direction(SpotFarmSpacing.BACK or SpotFarmSpacing.SNEAK, 0f, out))
		assertEquals(0.0, out[0], 1.0E-9)
		assertEquals(-1.0, out[1], 1.0E-9, "back from a view along +Z goes to -Z")
		assertTrue(SpotFarmSpacing.direction(SpotFarmSpacing.LEFT, 0f, out))
		assertEquals(1.0, out[0], 1.0E-9, "left from a view along +Z goes to +X")
		assertFalse(SpotFarmSpacing.direction(SpotFarmSpacing.SNEAK, 0f, out))
	}

	@Test
	fun `a step off an edge, into a wall or out of the area is not safe`() {
		val flat = terrain()
		assertTrue(SpotFarmSpacing.safeStep(flat, 0.5, 70.0, 0.5, 0.0, -1.0, 0.7, mayRise = false, inArea = inside))
		val edge = terrain(hole = { _, z -> z < 0 })
		assertFalse(SpotFarmSpacing.safeStep(edge, 0.5, 70.0, 0.5, 0.0, -1.0, 0.7, false, inside), "a deep drop behind")
		val oneLower = WarpCells { x, y, z -> if (y in 60..(if (z < 0) 68 else 69)) stone else air }
		assertTrue(SpotFarmSpacing.safeStep(oneLower, 0.5, 70.0, 0.5, 0.0, -1.0, 0.7, false, inside), "one block down is harmless")
		val wall = terrain(wall = { _, z -> z == -1 })
		assertFalse(SpotFarmSpacing.safeStep(wall, 0.5, 70.0, 0.5, 0.0, -1.0, 0.7, false, inside))
		assertFalse(SpotFarmSpacing.safeStep(flat, 0.5, 70.0, 0.5, 0.0, -1.0, 0.7, false, inArea = { _, _, z -> z > 0.0 }), "outside the area")
	}

	@Test
	fun `a rise is a safe step only while the step height walks it up after a sneak`() {
		val step = terrain(step = { _, z -> z == 1 })
		assertFalse(SpotFarmSpacing.safeStep(step, 0.5, 70.0, 0.5, 0.0, 1.0, 0.7, mayRise = false, inArea = inside), "sneaked just now: no step-up")
		assertTrue(SpotFarmSpacing.safeStep(step, 0.5, 70.0, 0.5, 0.0, 1.0, 0.7, mayRise = true, inArea = inside))
	}

	@Test
	fun `the spacing band sits at the edge of the reach`() {
		assertEquals(2.1, SpotFarmSpacing.near(3.0), 1.0E-9)
		assertEquals(2.55, SpotFarmSpacing.far(3.0), 1.0E-9)
		assertEquals(SpotFarmSpacing.MIN_NEAR, SpotFarmSpacing.near(1.5), 1.0E-9)
		assertTrue(SpotFarmSpacing.far(1.5) > SpotFarmSpacing.near(1.5))
	}

	@Test
	fun `a crosshair that keeps missing the aimed-at target walks the spacing in`() {
		val inBand = 2.3
		assertEquals(inBand, SpotFarmSpacing.spacingDistance(inBand, 3.0, shortTicks = 1), 1.0E-9)
		val short = SpotFarmSpacing.spacingDistance(inBand, 3.0, shortTicks = SpotFarmSpacing.SHORT_TICKS)
		assertTrue(short > SpotFarmSpacing.far(3.0))
		val keys = SpotFarmSpacing.keys(short, 3.0, 0f, 0.0, 2.0, strafeRight = true) { true }
		assertTrue(keys and SpotFarmSpacing.FORWARD != 0, "walks in")
		// Out of reach anyway: the distance stays.
		assertEquals(2.9, SpotFarmSpacing.spacingDistance(2.9, 3.0, shortTicks = 10), 1.0E-9)
	}

	@Test
	fun `a held-back click counts as dropped on a block or another mob, on nothing only after a while`() {
		assertTrue(SpotFarmSpacing.heldBackCounts(missed = false, shortTicks = 0))
		assertFalse(SpotFarmSpacing.heldBackCounts(missed = true, shortTicks = 5))
		assertTrue(SpotFarmSpacing.heldBackCounts(missed = true, shortTicks = SpotFarmSpacing.SHORT_COUNT_TICKS))
	}

	// ── Patrol ──────────────────────────────────────────────────

	@Test
	fun `patrol memory merges close points, stays bounded and picks a point away from the player`() {
		val patrol = SpotFarmPatrol()
		patrol.record("crypt", SpotFarmPatrol.Kind.SPAWN, 0.0, 70.0, 0.0, 1_000)
		patrol.record("crypt", SpotFarmPatrol.Kind.DEATH, 1.0, 70.0, 1.0, 2_000)
		assertEquals(1, patrol.points("crypt").size, "merged")
		assertEquals(2, patrol.points("crypt").single().count)
		repeat(SpotFarmPatrol.MAX_POINTS + 5) { patrol.record("crypt", SpotFarmPatrol.Kind.SPAWN, 10.0 * (it + 1), 70.0, 0.0, 3_000L + it) }
		assertEquals(SpotFarmPatrol.MAX_POINTS, patrol.points("crypt").size)
		assertTrue(patrol.points("crypt").none { it.lastMs < 3_000 }, "the stalest went first")
		val random = Random(1)
		repeat(20) {
			val next = assertNotNull(patrol.next("crypt", 50.0, 0.0, 10_000, random))
			assertTrue(kotlin.math.abs(next.x - 50.0) >= SpotFarmPatrol.MIN_TRAVEL)
		}
		assertNull(patrol.next("other", 0.0, 0.0, 10_000, random))
	}

	@Test
	fun `patrol avoids the last point and a single point under the player`() {
		val patrol = SpotFarmPatrol()
		patrol.record("s", SpotFarmPatrol.Kind.SPAWN, 0.0, 70.0, 0.0, 0)
		assertNull(patrol.next("s", 1.0, 1.0, 0, Random(2)), "the only point is where the player stands")
		patrol.record("s", SpotFarmPatrol.Kind.DEATH, 20.0, 70.0, 0.0, 0)
		val first = assertNotNull(patrol.next("s", 10.0, 0.0, 0, Random(3)))
		repeat(10) { assertTrue(patrol.next("s", 10.0, 0.0, 0, Random(it.toLong()), avoid = first) !== first) }
	}

	@Test
	fun `patrol memory keeps a bounded number of spots`() {
		val patrol = SpotFarmPatrol()
		repeat(SpotFarmPatrol.MAX_SPOTS + 2) { patrol.record("spot$it", SpotFarmPatrol.Kind.SPAWN, 0.0, 70.0, 0.0, it.toLong()) }
		assertTrue(patrol.points("spot0").isEmpty())
		assertEquals(1, patrol.points("spot${SpotFarmPatrol.MAX_SPOTS + 1}").size)
	}
}
