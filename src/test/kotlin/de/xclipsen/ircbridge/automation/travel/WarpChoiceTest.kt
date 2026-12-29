package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.IslandType
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Whether a warp shortens a trip ([WarpChoice]), with the places and times of the measured test trips. */
class WarpChoiceTest {
	private val forge = assertNotNull(Warps.byName("forge"))
	private val camp = assertNotNull(Warps.byName("camp"))

	/** A trip in the Dwarven Mines with all its destinations; without [wayTicks] the way is guessed as well. */
	private fun decide(from: WarpPlace, to: WarpPlace, blocksPerTick: Double, wayTicks: Double? = null): WarpChoice.Decision {
		val fake = FakeWarpMemory()
		val ticksPerBlock = 1.0 / blocksPerTick
		val candidates = fake.memory.usable(forge.island, FakeWarpWorld.START_MS).map { warp ->
			val at = assertNotNull(fake.memory.landing(warp))
			WarpChoice.Candidate(warp, fake.memory.warpTicks(warp), WarpChoice.ONWARD_FACTOR * estimate(at, to, ticksPerBlock))
		}
		return WarpChoice.choose(wayTicks ?: estimate(from, to, ticksPerBlock), candidates)
	}

	private fun estimate(from: WarpPlace, to: WarpPlace, ticksPerBlock: Double): Double =
		WarpChoice.estimate(hypot(to.x - from.x, to.z - from.z), to.y - from.y, ticksPerBlock)

	private fun choose(way: Double, warp: Double) = WarpChoice.choose(way, listOf(WarpChoice.Candidate(forge, 50.0, warp - 50.0)))

	private fun choose(way: Int, warp: Int) = choose(way.toDouble(), warp.toDouble()).chosen

	@Test
	fun `the test trips in the Dwarven Mines`() {
		val forgeStairs = WarpPlace(-3.0, 149.0, -69.0)
		val lissandra = WarpPlace(2.0, 121.0, 236.0)
		assertEquals("forge", decide(WarpPlace(0.0, 75.0, 110.0), forgeStairs, SPEED_400, wayTicks = 312.0).chosen?.warp?.id)
		assertEquals("camp", decide(WarpPlace(92.0, 121.0, 445.0), lissandra, SPEED_400, wayTicks = 240.0).chosen?.warp?.id)
		assertNull(decide(WarpPlace(-95.0, 188.0, -57.0), WarpPlace(-132.0, 174.0, -51.0), SPEED_400).chosen)
		assertNull(decide(WarpPlace(-95.0, 188.0, -57.0), WarpPlace(-38.0, 200.0, -131.0), SPEED_400).chosen)
	}

	@Test
	fun `no way on foot leads out of a closed part, unless that is in doubt`() {
		val island = IslandType.DWARVEN_MINES
		val from = assertNotNull(camp.landing)
		val to = assertNotNull(forge.landing)
		assertTrue(WarpChoice.guess(island, from, to, 1.0).isInfinite())
		assertEquals(estimate(from, to, 2.0), WarpChoice.guess(island, from, to, 2.0, pockets = false))
		val village = assertNotNull(Warps.byName("dwarves")?.landing)
		val peak = WarpPlace(-100.0, 210.0, -50.0)
		assertEquals(estimate(village, peak, 1.0) + WarpChoice.AROUND_BLOCKS, WarpChoice.guess(island, village, peak, 1.0), 0.001)
	}

	@Test
	fun `a warp saves at least 100 ticks and a quarter of a way of at least 150`() {
		assertNull(choose(way = 149, warp = 10))
		assertNotNull(choose(way = 150, warp = 50))
		assertNull(choose(way = 200, warp = 101))
		assertNotNull(choose(way = 200, warp = 100))
		assertNotNull(choose(way = 400, warp = 300))
		assertNull(choose(way = 416, warp = 316))
	}

	@Test
	fun `the same trip is worth a warp for a slow player only`() {
		val from = WarpPlace(0.0, 128.0, 80.0)
		val to = WarpPlace(0.0, 128.0, 200.0)
		assertEquals("camp", decide(from, to, SPEED_100).chosen?.warp?.id)
		assertNull(decide(from, to, SPEED_500).chosen)
	}

	@Test
	fun `height counts more than distance in a way without a map`() {
		assertEquals(200.0, WarpChoice.estimate(100.0, 0.0, 2.0))
		for (height in listOf(-20.0, 20.0)) assertEquals(2.0 * (100 + 20 * WarpChoice.HEIGHT_BLOCKS), WarpChoice.estimate(100.0, height, 2.0))
	}

	@Test
	fun `where no way on foot leads any warp is worth it`() {
		val decision = choose(Double.POSITIVE_INFINITY, 5_000.0)
		assertNotNull(decision.chosen)
		assertTrue("no way on foot" in decision.toString(), "$decision")
		assertNull(WarpChoice.choose(Double.POSITIVE_INFINITY, emptyList()).chosen)
	}

	@Test
	fun `the quickest of several wins, the way out is the nearest to the goal`() {
		val slowNear = WarpChoice.Candidate(forge, 90.0, 10.0)
		val quickFar = WarpChoice.Candidate(camp, 40.0, 30.0)
		assertEquals(camp, WarpChoice.choose(400.0, listOf(slowNear, quickFar)).chosen?.warp)
		assertEquals(forge, WarpChoice.shortest(listOf(quickFar, slowNear))?.warp)
		assertNull(WarpChoice.shortest(emptyList()))
	}

	private companion object {
		/** Blocks a tick at a sprint. */
		const val SPEED_100 = 0.28
		const val SPEED_400 = 1.12
		const val SPEED_500 = 1.40
	}
}
