package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.HashCommon
import net.minecraft.core.BlockPos
import java.util.Random
import kotlin.math.exp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class HideonleafVariationTest {
	/** Fails the test on any draw: variation 0 must not consume random numbers. */
	private val noDraws = object : Random() {
		override fun next(bits: Int): Int = throw AssertionError("variation 0 drew a random number")
	}

	// ── Weighted pick ─────────────────────────────────────────────────

	@Test
	fun `variation 0 takes the lowest score, the first one on ties, without drawing`() {
		val scores = doubleArrayOf(5.0, 3.0, Double.NaN, 3.0, 9.0)
		assertEquals(1, HideonleafVariation.pickNearBest(scores, 0.0, noDraws))
		assertEquals(1, HideonleafVariation.pickNearBest(scores, Double.NaN, noDraws))
		assertEquals(1, HideonleafVariation.pickNearBest(scores, -0.5, noDraws))
		assertEquals(1, HideonleafVariation.bestIndex(scores))
	}

	@Test
	fun `no finite score gives no pick`() {
		assertEquals(-1, HideonleafVariation.pickNearBest(doubleArrayOf(), 0.5, Random(1)))
		assertEquals(-1, HideonleafVariation.pickNearBest(doubleArrayOf(Double.NaN, Double.POSITIVE_INFINITY), 0.5, Random(1)))
	}

	@Test
	fun `a varied pick never leaves the margin and never takes a NaN entry`() {
		val random = Random(7)
		for (variation in doubleArrayOf(0.1, 0.5, 1.0)) {
			repeat(2_000) {
				val scores = DoubleArray(2 + random.nextInt(6)) { if (random.nextInt(5) == 0) Double.NaN else 20.0 + random.nextDouble() * 200.0 }
				val best = HideonleafVariation.bestIndex(scores)
				val pick = HideonleafVariation.pickNearBest(scores, variation, random)
				if (best < 0) {
					assertEquals(-1, pick)
					return@repeat
				}
				assertTrue(pick >= 0 && !scores[pick].isNaN(), "picked $pick of ${scores.contentToString()}")
				val gap = scores[pick] - scores[best]
				assertTrue(
					gap <= HideonleafVariation.maxGap(variation, scores[best]) + 1.0E-9,
					"gap $gap above the margin at variation $variation: ${scores.contentToString()}",
				)
			}
		}
	}

	@Test
	fun `the medium amount takes a 10 percent worse option about one time in five`() {
		val scores = doubleArrayOf(100.0, 110.0)
		val expected = exp(-10.0 / (0.5 * HideonleafVariation.TEMPERATURE_SHARE * 100.0)).let { it / (1.0 + it) }
		val share = secondShare(scores, 0.5, 20_000, Random(42))
		assertEquals(expected, share, 0.02, "share of the worse option")
		assertTrue(share in 0.15..0.30, "medium varies now and then, not mostly: $share")
		// More variation strays more often; little variation rarely.
		assertTrue(secondShare(scores, 1.0, 20_000, Random(43)) > share)
		assertTrue(secondShare(scores, 0.1, 20_000, Random(44)) < 0.01)
	}

	@Test
	fun `equal options are drawn about evenly and options beyond the margin never`() {
		assertEquals(0.5, secondShare(doubleArrayOf(100.0, 100.0), 0.5, 20_000, Random(3)), 0.02)
		// 30 % worse lies outside the 25 % margin of the medium amount.
		assertEquals(0.0, secondShare(doubleArrayOf(100.0, 130.0), 0.5, 5_000, Random(4)))
	}

	@Test
	fun `the hysteresis guard keeps every drawn target from being switched away at once`() {
		// Near the best it is kept, far above it (here inside the 50 % margin of variation 1) it would be dropped again.
		assertTrue(HideonleafTargetScore.keptAgainst(200.0, 200.0))
		assertTrue(HideonleafTargetScore.keptAgainst(240.0, 200.0))
		assertTrue(!HideonleafTargetScore.keptAgainst(290.0, 200.0))
		// Small scores: the floor of one estimated hop (about 11 ticks) keeps them, a full hop more does not.
		assertTrue(HideonleafTargetScore.keptAgainst(30.0, 20.0))
		assertTrue(!HideonleafTargetScore.keptAgainst(32.0, 20.0))
		val random = Random(11)
		repeat(5_000) {
			val raw = DoubleArray(4) { 15.0 + random.nextDouble() * 300.0 }
			val bestScore = raw.min()
			val scores = DoubleArray(raw.size) { if (HideonleafTargetScore.keptAgainst(raw[it], bestScore)) raw[it] else Double.NaN }
			val pick = HideonleafVariation.pickNearBest(scores, 1.0, random)
			assertTrue(HideonleafTargetScore.keptAgainst(raw[pick], bestScore), "picked ${raw[pick]} against best $bestScore")
		}
	}

	private fun secondShare(scores: DoubleArray, variation: Double, draws: Int, random: Random): Double {
		var second = 0
		repeat(draws) { if (HideonleafVariation.pickNearBest(scores, variation, random) == 1) second++ }
		return second.toDouble() / draws
	}

	// ── Route noise ───────────────────────────────────────────────────

	@Test
	fun `route noise is deterministic, in its bounds and only ever raises a cost`() {
		val random = Random(5)
		for (variation in doubleArrayOf(0.0, 0.5, 1.0)) {
			val share = HideonleafVariation.routeNoiseShare(variation)
			repeat(5_000) {
				val key = BlockPos.asLong(random.nextInt(600) - 800, 60 + random.nextInt(80), random.nextInt(200) - 100)
				val seed = random.nextLong()
				val unit = HideonleafVariation.unit(key, seed)
				assertTrue(unit >= 0.0 && unit < 1.0, "unit $unit")
				assertEquals(unit, HideonleafVariation.unit(key, seed))
				val base = 15.0 + random.nextDouble() * 5.0
				val noise = HideonleafVariation.routeNoise(key, seed, base, share)
				val factor = (base + noise) / base
				assertTrue(factor >= 1.0 && factor < 1.0 + share + 1.0E-12, "factor $factor at share $share")
			}
		}
		assertEquals(0.08, HideonleafVariation.routeNoiseShare(0.0))
		assertEquals(0.20, HideonleafVariation.routeNoiseShare(0.5), 1.0E-12)
		assertEquals(0.32, HideonleafVariation.routeNoiseShare(1.0), 1.0E-12)
		assertEquals(0.0, HideonleafVariation.variationNoiseShare(0.0))
		assertEquals(HideonleafVariation.routeNoiseShare(1.0), HideonleafVariation.routeNoiseShare(3.0))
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
			assertEquals(previous, HideonleafVariation.routeNoise(cell, seed, base, HideonleafVariation.routeNoiseShare(0.0)))
		}
	}

	@Test
	fun `different seeds vary the noise of the same landing`() {
		val cell = BlockPos.asLong(-600, 110, 20)
		val values = HashSet<Double>()
		for (seed in 0L until 50L) values += HideonleafVariation.unit(cell, seed * 1_000_003L + 17L)
		assertTrue(values.size > 45, "${values.size} distinct values")
	}

	// ── Decision pause ────────────────────────────────────────────────

	@Test
	fun `variation 0 never pauses and draws nothing`() {
		assertEquals(0L, HideonleafVariation.decisionPauseMs(0.0, 0L, noDraws))
		assertEquals(0L, HideonleafVariation.decisionPauseMs(Double.NaN, 0L, noDraws))
	}

	@Test
	fun `the medium amount pauses up to 400 ms in about 30 percent of the decisions`() {
		val random = Random(21)
		val draws = 20_000
		var paused = 0
		var longest = 0L
		repeat(draws) {
			val pause = HideonleafVariation.decisionPauseMs(0.5, 0L, random)
			assertTrue(pause in 0L until 400L, "pause $pause")
			if (pause > 0L) paused++
			longest = maxOf(longest, pause)
		}
		assertEquals(0.3, paused.toDouble() / draws, 0.02)
		assertTrue(longest > 350L, "the range is used: longest $longest")
		repeat(2_000) { assertTrue(HideonleafVariation.decisionPauseMs(1.0, 0L, random) < 800L) }
	}

	@Test
	fun `a wait since the event counts towards the pause`() {
		val random = Random(23)
		repeat(5_000) {
			// The warmup after a hop (400-700 ms) already covers every pause of the medium amount.
			assertEquals(0L, HideonleafVariation.decisionPauseMs(0.5, 400L, random))
			assertTrue(HideonleafVariation.decisionPauseMs(0.5, 250L, random) < 150L)
			assertTrue(HideonleafVariation.decisionPauseMs(1.0, -5L, random) < 800L)
		}
	}

	// ── Scouting vantage ──────────────────────────────────────────────

	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0))
	private val stone = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0),
	)

	/** Stone ground with its top at y 100 and a few pillars around the centre column with tops at 101 to 103. */
	private val hills = WarpCells { x, y, z ->
		val top = when {
			x == 5 && z == 0 -> 103
			x == -4 && z == 3 -> 102
			x == 0 && z == -6 -> 102
			x == 2 && z == 2 -> 101
			else -> 100
		}
		if (y <= top && y >= 90) stone else air
	}

	@Test
	fun `without jitter the scouting vantage is the highest open spot, with jitter a near one`() {
		val center = doubleArrayOf(0.5, 100.0, 0.5)
		assertEquals(BlockPos.asLong(5, 104, 0), HideonleafTargets.scoutVantage(hills, center))
		assertEquals(BlockPos.asLong(5, 104, 0), HideonleafTargets.scoutVantage(hills, center, 0.0, 99L))
		val chosen = HashSet<Long>()
		for (seed in 0L until 200L) {
			val vantage = assertNotNull(HideonleafTargets.scoutVantage(hills, center, HideonleafVariation.scoutVantageJitter(1.0), seed))
			// Every pick is still a standing cell on top of the stone with open sky.
			val x = BlockPos.getX(vantage)
			val y = BlockPos.getY(vantage)
			val z = BlockPos.getZ(vantage)
			assertTrue(HideonleafStands.isStandable(hills, x, y, z), "standable ${BlockPos.of(vantage)}")
			// Score = height - 0.5 per block: never more than the jitter below the best (104 - 2.5 = 101.5).
			assertTrue(y - kotlin.math.sqrt((x * x + z * z).toDouble()) * 0.5 >= 101.5 - 4.0 - 1.0E-9, "${BlockPos.of(vantage)}")
			chosen += vantage
		}
		assertTrue(chosen.size > 1, "the jitter varies the vantage")
		assertNotEquals(0.0, HideonleafVariation.scoutVantageJitter(0.5))
		assertEquals(0.0, HideonleafVariation.scoutVantageJitter(0.0))
	}
}
