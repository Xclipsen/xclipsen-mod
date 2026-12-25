package de.xclipsen.ircbridge.automation.travel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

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
			WarpChoice.Candidate(warp, fake.memory.warpTicks(warp), WarpChoice.estimateOnward(at.distance(to.x, to.y, to.z), ticksPerBlock))
		}
		return WarpChoice.choose(wayTicks ?: WarpChoice.estimateWay(from.distance(to.x, to.y, to.z), ticksPerBlock), candidates)
	}

	private fun choose(way: Int, warp: Int) = WarpChoice.choose(way.toDouble(), listOf(WarpChoice.Candidate(forge, 50.0, warp - 50.0))).chosen

	@Test
	fun `the test trips in the Dwarven Mines`() {
		val forgeStairs = WarpPlace(-3.0, 149.0, -69.0)
		val lissandra = WarpPlace(2.0, 121.0, 236.0)
		assertEquals("forge", decide(WarpPlace(0.0, 75.0, 110.0), forgeStairs, SPEED_400, wayTicks = 312.0).chosen?.warp?.id)
		assertEquals("camp", decide(WarpPlace(92.0, 121.0, 445.0), lissandra, SPEED_400, wayTicks = 214.0).chosen?.warp?.id)
		assertNull(decide(WarpPlace(-95.0, 188.0, -57.0), WarpPlace(-132.0, 174.0, -51.0), SPEED_400).chosen)
		assertNull(decide(WarpPlace(-95.0, 188.0, -57.0), WarpPlace(-38.0, 200.0, -131.0), SPEED_400).chosen)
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
	fun `ways without a map are guessed 1_25 and 1_6 times as long`() {
		assertEquals(250.0, WarpChoice.estimateWay(100.0, 2.0))
		assertEquals(320.0, WarpChoice.estimateOnward(100.0, 2.0))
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
