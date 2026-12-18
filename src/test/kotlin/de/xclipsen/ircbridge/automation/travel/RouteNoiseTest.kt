package de.xclipsen.ircbridge.automation.travel

import it.unimi.dsi.fastutil.HashCommon
import net.minecraft.core.BlockPos
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RouteNoiseTest {
	@Test
	fun `route noise is deterministic, in its bounds and only ever raises a cost`() {
		val random = Random(5)
		for (variation in doubleArrayOf(0.0, 0.5, 1.0)) {
			val share = RouteNoise.routeNoiseShare(variation)
			repeat(5_000) {
				val key = BlockPos.asLong(random.nextInt(600) - 800, 60 + random.nextInt(80), random.nextInt(200) - 100)
				val seed = random.nextLong()
				val unit = RouteNoise.unit(key, seed)
				assertTrue(unit >= 0.0 && unit < 1.0, "unit $unit")
				assertEquals(unit, RouteNoise.unit(key, seed))
				val base = 15.0 + random.nextDouble() * 5.0
				val noise = RouteNoise.routeNoise(key, seed, base, share)
				val factor = (base + noise) / base
				assertTrue(factor >= 1.0 && factor < 1.0 + share + 1.0E-12, "factor $factor at share $share")
			}
		}
		assertEquals(0.08, RouteNoise.routeNoiseShare(0.0))
		assertEquals(0.20, RouteNoise.routeNoiseShare(0.5), 1.0E-12)
		assertEquals(0.32, RouteNoise.routeNoiseShare(1.0), 1.0E-12)
		assertEquals(0.0, RouteNoise.variationNoiseShare(0.0))
		assertEquals(RouteNoise.routeNoiseShare(1.0), RouteNoise.routeNoiseShare(3.0))
	}

	@Test
	fun `variation 0 keeps the planner's previous route noise bit for bit`() {
		val random = Random(9)
		repeat(5_000) {
			val cell = random.nextLong()
			val seed = random.nextLong()
			val base = 13.0 + random.nextDouble() * 10.0
			// The planner's formula before the variation existed.
			val previous = base * 0.08 * ((HashCommon.mix(cell xor seed) ushr 11) * (1.0 / (1L shl 53)))
			assertEquals(previous, RouteNoise.routeNoise(cell, seed, base, RouteNoise.routeNoiseShare(0.0)))
		}
	}

	@Test
	fun `different seeds vary the noise of the same landing`() {
		val cell = BlockPos.asLong(-600, 110, 20)
		val values = HashSet<Double>()
		for (seed in 0L until 50L) values += RouteNoise.unit(cell, seed * 1_000_003L + 17L)
		assertTrue(values.size > 45, "${values.size} distinct values")
	}
}
