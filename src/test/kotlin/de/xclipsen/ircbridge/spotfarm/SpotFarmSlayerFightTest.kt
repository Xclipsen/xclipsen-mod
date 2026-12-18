package de.xclipsen.ircbridge.spotfarm

import kotlin.math.floor
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpotFarmSlayerFightTest {
	@Test
	fun `the weapon with more damage per hit wins after a window each`() {
		val weapons = SpotFarmBossWeapons(hitsPerWindow = 4)
		weapons.begin(intArrayOf(0, 3), regenPerSecond = 0.0)
		assertEquals(0, weapons.slot(0))
		var health = 1_500_000.0
		var now = 0L
		weapons.onHealth(health, now)
		repeat(4) {
			weapons.onHit()
			health -= 20_000.0
			now += 200
			weapons.onHealth(health, now)
		}
		assertEquals(3, weapons.slot(0))
		repeat(4) {
			weapons.onHit()
			health -= 50_000.0
			now += 200
			weapons.onHealth(health, now)
		}
		assertEquals(3, weapons.chosen)
		assertEquals(50_000.0, weapons.damagePerHit(3))
		assertEquals(20_000.0, weapons.damagePerHit(0))
	}

	@Test
	fun `a heal throws its segment away and regeneration is added back`() {
		val weapons = SpotFarmBossWeapons(hitsPerWindow = 2)
		weapons.begin(intArrayOf(0, 1), regenPerSecond = 10_000.0)
		weapons.onHealth(9_000_000.0, 0)
		weapons.onHit()
		// A TNT hit healed 500k: no damage counted for this segment.
		weapons.onHealth(9_400_000.0, 1_000)
		assertNull(weapons.damagePerHit(0))
		weapons.onHit()
		// 1 s later 40k lower: 40k damage + 10k regenerated.
		weapons.onHealth(9_360_000.0, 2_000)
		assertEquals(50_000.0, weapons.damagePerHit(0))
	}

	@Test
	fun `one candidate is chosen at once and a chosen slot stays for the next boss`() {
		val weapons = SpotFarmBossWeapons()
		weapons.begin(intArrayOf(2), 0.0)
		assertEquals(2, weapons.chosen)
		weapons.begin(intArrayOf(2, 5), 0.0)
		assertEquals(2, weapons.chosen)
		weapons.reset()
		assertEquals(-1, weapons.chosen)
	}

	private fun marks(vararg columns: Pair<Int, Int>): (Int, Int) -> Boolean {
		val set = columns.toSet()
		return { x, z -> (x to z) in set }
	}

	/** The direction of [keys] for the yaw 0 (forward = +z). */
	private fun dir(keys: Int): DoubleArray = DoubleArray(2).also { SpotFarmSpacing.direction(keys, 0f, it) }

	@Test
	fun `off the TNT circle the shortest safe way`() {
		// Standing in the middle of column (0, 0); marks on it and toward -x and +z.
		val marked = marks(0 to 0, -1 to 0, 0 to 1, -1 to 1, 1 to 1)
		val keys = assertNotNull(SpotFarmSlayerDodge.escape(0.5, 0.5, 0f, marked) { true })
		val direction = dir(keys)
		// The way out leads into an unmarked column within the escape distances.
		val clear = (1..4).any { step ->
			val d = step * 0.8
			!SpotFarmSlayerDodge.onMarks(0.5 + direction[0] * d, 0.5 + direction[1] * d, marked)
		}
		assertTrue(clear)
		assertNull(SpotFarmSlayerDodge.escape(3.5, 3.5, 0f, marked) { true })
	}

	@Test
	fun `from the centre of a circle under the feet the escape still finds its edge`() {
		// A disc of radius 3 around column (0, 0), where the player stands: the edge lies past 3 blocks in every direction.
		val disc = HashSet<Pair<Int, Int>>()
		for (x in -3..3) for (z in -3..3) if (x * x + z * z <= 9) disc += x to z
		val marked: (Int, Int) -> Boolean = { x, z -> (x to z) in disc }
		val keys = assertNotNull(SpotFarmSlayerDodge.escape(0.5, 0.5, 0f, marked) { true })
		val direction = dir(keys)
		assertTrue((1..8).any { step -> !SpotFarmSlayerDodge.onMarks(0.5 + direction[0] * step * 0.8, 0.5 + direction[1] * step * 0.8, marked) })
	}

	@Test
	fun `a walked flight heads for the nearest standable point past the radius`() {
		// Standable only on the floor y = 64 and only east of x = 5 (a wall of the crypt west of it).
		val standable: (Int, Int, Int) -> Boolean = { x, y, _ -> y == 64 && x >= 5 }
		val cell = assertNotNull(SpotFarmSlayerDodge.fleePoint(2.0, 64.0, 0.0, 0.0, 0.0, standable))
		assertEquals(64, cell[1])
		assertTrue(cell[0] >= 5)
		val distance = sqrt((cell[0] + 0.5) * (cell[0] + 0.5) + (cell[2] + 0.5) * (cell[2] + 0.5))
		assertTrue(distance > SpotFarmSlayerDodge.FLEE_RADIUS, "flight ends at $distance")
		// The nearest of the points for a player east of the centre: straight east.
		assertEquals(10, cell[0])
		assertNull(SpotFarmSlayerDodge.fleePoint(2.0, 64.0, 0.0, 0.0, 0.0) { _, _, _ -> false })
	}

	@Test
	fun `the escape never takes an unsafe step`() {
		val marked = marks(0 to 0)
		val keys = SpotFarmSlayerDodge.escape(0.5, 0.5, 0f, marked) { it != SpotFarmSpacing.FORWARD && it != SpotFarmSpacing.BACK }
		assertNotNull(keys)
		assertTrue(keys != SpotFarmSpacing.FORWARD && keys != SpotFarmSpacing.BACK)
		assertNull(SpotFarmSlayerDodge.escape(0.5, 0.5, 0f, marked) { false })
	}

	@Test
	fun `the escape never leads into a pending blast`() {
		// Marks on column (0, 0) only: every direction clears it, but nothing west of x = 0.5 may be reached.
		val marked = marks(0 to 0)
		val keys = assertNotNull(SpotFarmSlayerDodge.escape(0.5, 0.5, 0f, marked, { x, _ -> x < 0.5 }) { true })
		assertTrue(dir(keys)[0] >= 0.0)
		assertNull(SpotFarmSlayerDodge.escape(0.5, 0.5, 0f, marked, { _, _ -> true }) { true })
	}

	@Test
	fun `a step from clear ground onto the circle is seen, a step off it is not`() {
		// The circle covers x >= 2; the player stands clear at x = 0.5.
		val marked: (Int, Int) -> Boolean = { x, _ -> x >= 2 }
		assertTrue(SpotFarmSlayerDodge.stepsOnto(0.5, 0.5, 1.0, 0.0, 1.5, marked))
		assertFalse(SpotFarmSlayerDodge.stepsOnto(0.5, 0.5, 1.0, 0.0, 0.8, marked))
		assertFalse(SpotFarmSlayerDodge.stepsOnto(0.5, 0.5, -1.0, 0.0, 3.0, marked))
		// Already on it: the escape's business, never blocked here.
		assertFalse(SpotFarmSlayerDodge.stepsOnto(2.5, 0.5, 1.0, 0.0, 3.0, marked))
	}

	@Test
	fun `the approach waits at the circle's edge, not for a circle far down the way`() {
		val marked: (Int, Int) -> Boolean = { x, _ -> x in 2..4 }
		assertTrue(SpotFarmSlayerDodge.marksAhead(0.5, 0.5, 8.5, 0.5, marked))
		assertFalse(SpotFarmSlayerDodge.marksAhead(-3.5, 0.5, 8.5, 0.5, marked))
		assertFalse(SpotFarmSlayerDodge.marksAhead(0.5, 0.5, -8.5, 0.5, marked))
		assertFalse(SpotFarmSlayerDodge.marksAhead(0.5, 0.5, 0.5, 0.5, marked))
	}

	@Test
	fun `the box corners count, not only the feet column`() {
		assertTrue(SpotFarmSlayerDodge.onMarks(0.9, 0.5, marks(1 to 0)))
		assertFalse(SpotFarmSlayerDodge.onMarks(0.5, 0.5, marks(1 to 0)))
	}

	@Test
	fun `thermonuclear flight leads away from the boss until the radius`() {
		val keys = assertNotNull(SpotFarmSlayerDodge.flee(2.0, 0.0, 0f, 0.0, 0.0, SpotFarmSlayerDodge.FLEE_RADIUS) { true })
		val direction = dir(keys)
		// Away is +x: the flight's x component points that way.
		assertTrue(direction[0] > 0.3)
		assertNull(SpotFarmSlayerDodge.flee(9.5, 0.0, 0f, 0.0, 0.0, SpotFarmSlayerDodge.FLEE_RADIUS) { true })
		assertNull(SpotFarmSlayerDodge.flee(2.0, 0.0, 0f, 0.0, 0.0, SpotFarmSlayerDodge.FLEE_RADIUS) { false })
	}

	@Test
	fun `walking the flight keys leaves the blast radius`() {
		var x = 1.0
		var z = 1.0
		repeat(60) {
			val keys = SpotFarmSlayerDodge.flee(x, z, 30f, 0.0, 0.0, SpotFarmSlayerDodge.FLEE_RADIUS) { true } ?: return@repeat
			val direction = DoubleArray(2).also { SpotFarmSpacing.direction(keys, 30f, it) }
			x += direction[0] * 0.25
			z += direction[1] * 0.25
		}
		assertTrue(sqrt(x * x + z * z) >= SpotFarmSlayerDodge.FLEE_RADIUS)
		assertEquals(0, floor(0.0).toInt())
	}

	@Test
	fun `decision 35 - limits wait for the own boss and the restart, never without the slayer`() {
		assertTrue(SpotFarmSlayerGate.waits(slayerOn = true, ownBossAlive = true, restartBusy = false))
		assertTrue(SpotFarmSlayerGate.waits(slayerOn = true, ownBossAlive = false, restartBusy = true))
		assertFalse(SpotFarmSlayerGate.waits(slayerOn = true, ownBossAlive = false, restartBusy = false))
		assertFalse(SpotFarmSlayerGate.waits(slayerOn = false, ownBossAlive = true, restartBusy = true))
	}

	@Test
	fun `slayer rules are never one-hit`() {
		val oneHit = SpotFarmOneHit()
		assertFalse(oneHit.isOneHit(SpotFarmOneHit.MULTI_HIT_PREFIX + "boss"))
		repeat(10) { assertFalse(oneHit.record(SpotFarmOneHit.MULTI_HIT_PREFIX + "boss", true)) }
		assertFalse(oneHit.isOneHit(SpotFarmOneHit.MULTI_HIT_PREFIX + "boss"))
		assertTrue(oneHit.isOneHit("some-rule"))
	}

	@Test
	fun `the miniboss weapon joins the watched slots`() {
		assertEquals(listOf(0, 4), SpotFarmWeapon.slots(emptyList(), 1, minibossSlot = 5).toList())
		assertEquals(listOf(0), SpotFarmWeapon.slots(emptyList(), 1, minibossSlot = 1).toList())
		assertEquals(listOf(0), SpotFarmWeapon.slots(emptyList(), 1, minibossSlot = 0).toList())
	}
}
