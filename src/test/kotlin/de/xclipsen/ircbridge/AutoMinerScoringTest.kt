package de.xclipsen.ircbridge

import net.minecraft.SharedConstants
import net.minecraft.core.BlockPos
import net.minecraft.server.Bootstrap
import java.util.Random
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutoMinerScoringTest {
	/** Fails the test on any draw: variation 0 must not consume random numbers. */
	private val noDraws = object : Random() {
		override fun next(bits: Int): Int = throw AssertionError("variation 0 drew a random number")
	}

	/**
	 * A synthetic block in reach: its family and powder, the ring its spread takes [extra] blocks from ([ringSize] blocks
	 * of [memberPowder]) and the ticks its break takes. Scored like [MiningScene.outcome] does.
	 */
	private class Option(
		val name: String,
		val family: String,
		val powder: Double,
		val ticks: Double,
		val extra: Double = 0.0,
		val ringSize: Int = 0,
		val memberPowder: Double = powder,
	)

	private fun score(model: MiningValueModel, option: Option): Double {
		val rings = if (option.ringSize > 0) listOf((0 until option.ringSize).map { BlockPos(it, 0, 0) }) else emptyList()
		val outcome = MiningSearchCore.spreadOutcome(model.blockValue(option.family, option.powder, direct = true), option.extra, rings) {
			model.blockValue(option.family, option.memberPowder, direct = false)
		}
		return model.score(outcome.value + model.extraValue(option.family, outcome.blocks), option.ticks)
	}

	private fun order(model: MiningValueModel, vararg options: Option): List<String> =
		options.sortedByDescending { score(model, it) }.map { it.name }

	// Light blue Mithril (5 powder) with two of four gray neighbours expected, a gray one taking three of four, a lone
	// Titanium, Aquamarine, a lone gray Mithril and Umber.
	private val lightBlue = Option("lightBlue", "mithril", 5.0, ticks = 30.0, extra = 2.0, ringSize = 4, memberPowder = 1.0)
	private val grayVein = Option("grayVein", "mithril", 1.0, ticks = 12.0, extra = 3.0, ringSize = 4)
	private val titanium = Option("titanium", "titanium", 1.0, ticks = 40.0)
	private val aquamarine = Option("aquamarine", "gemstone:blue", 1.0, ticks = 50.0)
	private val loneGray = Option("loneGray", "mithril", 1.0, ticks = 15.0)
	private val umber = Option("umber", "umber", 1.0, ticks = 20.0)

	private val powderGoal = NextBlockValue(emptyMap(), titaniumPowder = 0.0, minedOre = null, titaniumTicks = null)

	@Test
	fun `BEST is the advisor's gain and turns to Titanium with a Titanium commission`() {
		// Powder: 4 blocks of gray in 12 ticks gain 4 - 0.3 * 12; light blue's 7 powder cost 30 ticks; Titanium is worth nothing.
		assertEquals(0.30, powderGoal.runningRate, 1e-12)
		assertEquals(4.0 - 0.30 * 12.0, score(powderGoal, grayVein), 1e-12)
		assertEquals(listOf("grayVein", "lightBlue", "titanium"), order(powderGoal, lightBlue, grayVein, titanium))
		// A 10-Titanium commission with 3 left: each Titanium completes a tenth of it, powder only breaks ties.
		val commission = NextBlockValue(mapOf("titanium" to listOf(NextBlockValue.COMMISSION_UNITS / 10 to 3)), 0.0, null, null)
		assertTrue(commission.commissionMode)
		assertEquals(listOf("titanium", "grayVein", "lightBlue"), order(commission, lightBlue, grayVein, titanium))
	}

	@Test
	fun `FASTEST counts expected blocks per minute`() {
		assertEquals(4.0 / 12.0 * 1200.0, score(AutoMinerScoring.Fastest, grayVein), 1e-9)
		assertEquals(listOf("grayVein", "lightBlue", "loneGray", "titanium", "aquamarine"), order(AutoMinerScoring.Fastest, lightBlue, grayVein, titanium, aquamarine, loneGray))
	}

	@Test
	fun `the Gourmand mines Titanium only while no Mithril can be mined`() {
		// la (2026-12-20): left standing, Titanium takes over the Mithril spots, so it is mined instead of waiting for the
		// regrowth, but any Mithril in reach comes first, however slow, in both Gourmand modes and whatever the BEST goal
		// thinks of Titanium (armor powder, a Titanium commission).
		val slowGray = Option("slowGray", "mithril", 1.0, ticks = 10_000.0)
		val titaniumVein = Option("titaniumVein", "titanium", 1.0, ticks = 4.0, extra = 3.0, ringSize = 4)
		val goals = listOf(
			AutoMinerScoring.Fastest,
			powderGoal,
			NextBlockValue(emptyMap(), titaniumPowder = 8.0, minedOre = null, titaniumTicks = 20),
			NextBlockValue(mapOf("titanium" to listOf(NextBlockValue.COMMISSION_UNITS / 10 to 3)), 0.0, null, null),
		)
		val random = Random(7)
		for (goal in goals) {
			val gourmand = AutoMinerScoring.Fallback(goal, setOf("titanium"))
			assertEquals(
				listOf("grayVein", "loneGray", "slowGray", "titaniumVein", "titanium"),
				order(gourmand, titanium, slowGray, titaniumVein, loneGray, grayVein),
			)
			// Mithril scores as the goal has it; a Pickobulus aim counts no Titanium.
			assertEquals(score(goal, grayVein), score(gourmand, grayVein), 1e-12)
			assertEquals(0.0, gourmand.blockValue("titanium", 1.0, direct = false))
			// Titanium alone: a finite score the pick takes (no waiting); next to Mithril never drawn, at full Variation too.
			val alone = doubleArrayOf(score(gourmand, titanium))
			assertTrue(alone[0].isFinite())
			assertEquals(0, AutoMinerScoring.pickIndex(alone, 1.0, random, gourmand.variationScale(alone[0])))
			val mixed = doubleArrayOf(score(gourmand, titaniumVein), score(gourmand, slowGray), score(gourmand, titanium))
			repeat(200) { assertEquals(1, AutoMinerScoring.pickIndex(mixed, 1.0, random, gourmand.variationScale(mixed.max()))) }
			// Among Titanium the Variation measures its own scores: a near-equal one may be drawn.
			val twoTitanium = doubleArrayOf(score(gourmand, titanium), score(gourmand, titanium.copyWithTicks(41.0)))
			assertTrue((0 until 200).map { AutoMinerScoring.pickIndex(twoTitanium, 1.0, random, gourmand.variationScale(twoTitanium.max())) }.toSet().size == 2)
		}
	}

	private fun Option.copyWithTicks(ticks: Double) = Option(name, family, powder, ticks, extra, ringSize, memberPowder)

	@Test
	fun `MINESHAFT weighs pity and the portal roll per minute`() {
		val mineshaft = AutoMinerScoring.Mineshaft(wished = null, wishedBonus = 0.5)
		// Aquamarine: 10 pity + 1 roll in 50 ticks beats a lone Mithril's 2 + 1 in 15 ticks; FASTEST says the opposite.
		assertEquals(11.0 / 50.0 * 1200.0, score(mineshaft, aquamarine), 1e-9)
		assertEquals(listOf("aquamarine", "loneGray"), order(mineshaft, loneGray, aquamarine))
		assertEquals(listOf("loneGray", "aquamarine"), order(AutoMinerScoring.Fastest, loneGray, aquamarine))
		// Spread blocks add half their pity but a full roll: 3 + 3 * (1 + 1) in 12 ticks.
		assertEquals(9.0 / 12.0 * 1200.0, score(mineshaft, grayVein), 1e-9)
		assertEquals(listOf("grayVein", "umber", "titanium", "aquamarine", "loneGray"), order(mineshaft, titanium, umber, aquamarine, loneGray, grayVein))
	}

	@Test
	fun `MINESHAFT takes a Mithril vein over a lone Titanium once the spread takes a block or two`() {
		// la's report (2026-12-19): no Titanium in the Mineshaft preset. By the pity model that is right next to Mithril
		// veins: a prismarine Mithril with two spread blocks brings 3 + 2 * 2 = 7 points, a lone Titanium 9, but
		// Titanium (strength 2000) takes 2.5 times as long as prismarine (800). Lone Mithril still loses to Titanium.
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
		val mineshaft = AutoMinerScoring.Mineshaft(wished = null, wishedBonus = 0.0)
		// Break overhead and two blocks of distance, as MiningScene.timeTicks counts them.
		val overhead = 3.1 + 2 * 1.2
		for (speed in listOf(3000.0, 5000.0, 8000.0)) {
			val prismarine = HypixelOres.miningTicks(800, speed) + overhead
			val titanium = Option("titanium", "titanium", 1.0, HypixelOres.miningTicks(2000, speed) + overhead)
			val lone = Option("lone", "mithril", 2.0, prismarine)
			val oneSpread = Option("oneSpread", "mithril", 2.0, prismarine, extra = 1.0, ringSize = 4)
			val vein = Option("vein", "mithril", 2.0, prismarine, extra = 2.0, ringSize = 4)
			assertEquals(listOf("vein", "titanium", "lone"), order(mineshaft, vein, titanium, lone), "at $speed Mining Speed")
			// With one spread block on average the two are close: Titanium wins only from about 5,000 Mining Speed on.
			assertEquals(speed >= 5000.0, score(mineshaft, titanium) > score(mineshaft, oneSpread), "one spread block at $speed")
		}
	}

	@Test
	fun `pity is halved for blocks the spread or Pickobulus breaks, and Hard Stone never counts`() {
		assertEquals(9.0, AutoMinerScoring.portalProgress("titanium", direct = true))
		assertEquals(5.0, AutoMinerScoring.portalProgress("titanium", direct = false))
		assertEquals(3.0, AutoMinerScoring.portalProgress("mithril", direct = true))
		assertEquals(2.0, AutoMinerScoring.portalProgress("mithril", direct = false))
		assertEquals(5.0, AutoMinerScoring.portalProgress("umber", direct = true))
		assertEquals(9.0, AutoMinerScoring.portalProgress("gemstone:red", direct = true))
		assertEquals(6.0, AutoMinerScoring.portalProgress("gemstone:black", direct = false))
		// Blocks without pity still roll; Hard Stone does not.
		assertEquals(1.0, AutoMinerScoring.portalProgress("block:minecraft:polished_diorite", direct = true))
		assertEquals(0.0, AutoMinerScoring.portalProgress(AutoMinerScoring.HARD_STONE, direct = true))
		val mineshaft = AutoMinerScoring.Mineshaft(null, 0.0)
		assertEquals(5.0, mineshaft.blockValue("titanium", 1.0, direct = false))
	}

	@Test
	fun `the wished shaft type's blocks get the bonus`() {
		// Without a wish Umber (5 in 20 ticks) beats Titanium (9 in 40 ticks).
		assertEquals(listOf("umber", "titanium"), order(AutoMinerScoring.Mineshaft(null, 0.5), titanium, umber))
		val wishTitanium = AutoMinerScoring.Mineshaft(AutoMinerScoring.wishedShaftFamily("Titanium"), 0.5)
		assertEquals(9.0 * 1.5 / 40.0 * 1200.0, score(wishTitanium, titanium), 1e-9)
		assertEquals(listOf("titanium", "umber"), order(wishTitanium, titanium, umber))
		// The bonus applies to the wished type only, to spread blocks too, and a bad bonus counts as none.
		assertEquals(2.0, wishTitanium.blockValue("mithril", 1.0, direct = false))
		assertEquals(7.5, wishTitanium.blockValue("titanium", 1.0, direct = false))
		assertEquals(9.0, AutoMinerScoring.Mineshaft("titanium", Double.NaN).blockValue("titanium", 1.0, direct = true))
		assertEquals(9.0, AutoMinerScoring.Mineshaft("titanium", -1.0).blockValue("titanium", 1.0, direct = true))
		val wishAquamarine = AutoMinerScoring.Mineshaft(AutoMinerScoring.wishedShaftFamily("aquamarine"), 1.0)
		assertEquals(22.0, wishAquamarine.blockValue("gemstone:blue", 1.0, direct = true))
	}

	@Test
	fun `wished shaft types resolve to families`() {
		assertEquals("titanium", AutoMinerScoring.wishedShaftFamily(" Titanium "))
		assertEquals("tungsten", AutoMinerScoring.wishedShaftFamily("TUNGSTEN"))
		assertEquals("umber", AutoMinerScoring.wishedShaftFamily("umber"))
		assertEquals("gemstone:red", AutoMinerScoring.wishedShaftFamily("Ruby"))
		assertEquals("gemstone:light_blue", AutoMinerScoring.wishedShaftFamily("sapphire"))
		assertEquals("gemstone:light_blue", AutoMinerScoring.wishedShaftFamily("Light Blue"))
		assertEquals("gemstone:blue", AutoMinerScoring.wishedShaftFamily("gemstone:blue"))
		assertEquals("gemstone:black", AutoMinerScoring.wishedShaftFamily("gemstone:onyx"))
		assertNull(AutoMinerScoring.wishedShaftFamily("mithril"))
		assertNull(AutoMinerScoring.wishedShaftFamily("gemstone:nothing"))
		assertNull(AutoMinerScoring.wishedShaftFamily(""))
		assertNull(AutoMinerScoring.wishedShaftFamily(null))
	}

	@Test
	fun `the advisor's goal keeps the former formulas exactly`() {
		val random = Random(31)
		repeat(5_000) {
			val shares = HashMap<String, List<Pair<Double, Int>>>()
			if (random.nextBoolean()) shares["mithril"] = List(1 + random.nextInt(2)) { 100.0 / (100 + random.nextInt(300)) to random.nextInt(300) }
			if (random.nextBoolean()) shares["titanium"] = listOf(100.0 / (5 + random.nextInt(10)) to random.nextInt(10))
			val titaniumPowder = if (random.nextBoolean()) 0.0 else random.nextInt(30).toDouble()
			val mined = if (random.nextBoolean()) null else NextBlockValue.MinedOre(
				listOf("umber", "tungsten", "glacite", "coal").random(kotlin.random.Random(random.nextLong())),
				1.0, random.nextDouble() * 4.0, 4 + random.nextInt(60),
			)
			val titaniumTicks = if (random.nextBoolean()) null else 4 + random.nextInt(40)
			val goal = NextBlockValue(shares, titaniumPowder, mined, titaniumTicks)

			// The advisor's update() before the goal moved into NextBlockValue.
			val commissionMode = shares.isNotEmpty()
			val powderWeight = if (commissionMode) 0.01 else 1.0
			fun valueOf(family: String, powder: Double) = powderWeight * if (family == "titanium") titaniumPowder else powder
			fun commissionValue(family: String, blocks: Double) = shares[family]?.sumOf { (perBlock, left) -> perBlock * min(blocks, left.toDouble()) } ?: 0.0
			fun commissionPerBlock(family: String) = shares[family]?.sumOf { it.first } ?: 0.0
			val titaniumBlockValue = powderWeight * titaniumPowder + commissionPerBlock("titanium")
			val runningRate = mined?.let { (1.0 + it.extraBlocks) * (valueOf(it.family, it.powder) + commissionPerBlock(it.family)) / (it.ticks + 12.0) }
				?: (powderWeight * 0.30 + 0.30 / 1.9 * commissionPerBlock("mithril") + 0.15 * titaniumBlockValue / 20.0)
			val titaniumSpawnValue = if (titaniumBlockValue > 0.0 && titaniumTicks != null) {
				0.15 / 3.5 * max(0.0, titaniumBlockValue - runningRate * (titaniumTicks + 12.0))
			} else 0.0
			fun extraValue(family: String, blocks: Double) = commissionValue(family, blocks) + if (family == "mithril") titaniumSpawnValue * blocks else 0.0

			assertEquals(commissionMode, goal.commissionMode)
			assertEquals(runningRate, goal.runningRate)
			for (family in listOf("mithril", "titanium", "umber")) {
				val powder = listOf(1.0, 2.0, 5.0).random(kotlin.random.Random(random.nextLong()))
				val blocks = 1.0 + random.nextDouble() * 5.0
				assertEquals(valueOf(family, powder), goal.blockValue(family, powder, direct = random.nextBoolean()))
				assertEquals(extraValue(family, blocks), goal.extraValue(family, blocks))
				val value = random.nextDouble() * 20.0
				val time = 5.0 + random.nextDouble() * 40.0
				assertEquals(value - runningRate * time, goal.score(value, time))
			}
			assertEquals(runningRate * NextBlockValue.AVERAGE_BREAK_TICKS, goal.variationScale(0.0))
		}
	}

	@Test
	fun `variation 0 takes the first best score without drawing`() {
		val scores = doubleArrayOf(3.0, 7.5, Double.NaN, 7.5, -2.0)
		assertEquals(1, AutoMinerScoring.pickIndex(scores, 0.0, noDraws, 1.0))
		assertEquals(1, AutoMinerScoring.pickIndex(scores, Double.NaN, noDraws, 1.0))
		assertEquals(-1, AutoMinerScoring.pickIndex(doubleArrayOf(Double.NaN), 0.5, Random(1), 1.0))
		// Negative gains (BEST) pick the highest one too.
		assertEquals(2, AutoMinerScoring.pickIndex(doubleArrayOf(-3.0, -2.5, -0.5), 0.0, noDraws, 1.0))
	}

	@Test
	fun `varied picks are deterministic for a seed and stay within the margin`() {
		val scores = doubleArrayOf(300.0, 290.0, 280.0, 240.0, 140.0, 299.0)
		fun draws(seed: Long, variation: Double) = Random(seed).let { random -> List(200) { AutoMinerScoring.pickIndex(scores, variation, random, scores.max()) } }
		assertEquals(draws(42L, 0.5), draws(42L, 0.5))
		val varied = draws(42L, 0.5)
		assertTrue(varied.toSet().size > 1, "variation 0.5 strays sometimes: ${varied.toSet()}")
		for (variation in doubleArrayOf(0.2, 0.5, 1.0)) {
			val margin = AutoMinerScoring.margin(variation, scores.max())
			for (index in draws(7L, variation)) assertTrue(scores.max() - scores[index] <= margin + 1e-9, "picked ${scores[index]} at $variation")
		}
		// The 140 lies beyond even variation 1's margin (50 % of 300).
		assertTrue(140.0 < 300.0 - AutoMinerScoring.margin(1.0, 300.0))
		assertTrue(4 !in draws(9L, 1.0))
	}

	@Test
	fun `an explicit scale measures the gap in score units`() {
		// Gains near 0: one point apart is nothing against an average break worth 100, so both are drawn about evenly.
		val scores = doubleArrayOf(0.5, -0.5)
		val random = Random(5)
		val second = (0 until 20_000).count { AutoMinerScoring.pickIndex(scores, 1.0, random, 100.0) == 1 }.toDouble() / 20_000
		assertEquals(0.5, second, 0.03)
		// Against a scale of 1 (an average break worth 1) the same gap is large: the worse one is rarely drawn.
		val rare = (0 until 20_000).count { AutoMinerScoring.pickIndex(scores, 1.0, random, 1.0) == 1 }.toDouble() / 20_000
		assertTrue(rare < 0.01, "share $rare")
	}

	@Test
	fun `box sums match summing the cube directly`() {
		val random = Random(3)
		val side = 6
		val values = DoubleArray(side * side * side) { if (random.nextInt(3) == 0) 0.0 else random.nextInt(10).toDouble() }
		val sums = AutoMinerScoring.prefixSums(values, side)
		assertEquals(sums, AutoMinerScoring.prefixSums(values, side, sums), "a large enough buffer is reused")
		repeat(2_000) {
			val x0 = random.nextInt(side + 4) - 2
			val y0 = random.nextInt(side + 4) - 2
			val z0 = random.nextInt(side + 4) - 2
			val x1 = x0 + random.nextInt(7) - 1
			val y1 = y0 + random.nextInt(7) - 1
			val z1 = z0 + random.nextInt(7) - 1
			var direct = 0.0
			for (x in max(0, x0)..min(side - 1, x1)) for (y in max(0, y0)..min(side - 1, y1)) for (z in max(0, z0)..min(side - 1, z1)) {
				direct += values[(x * side + y) * side + z]
			}
			assertEquals(direct, AutoMinerScoring.boxSum(sums, side, x0, y0, z0, x1, y1, z1), 1e-9)
		}
	}

	@Test
	fun `the bot's turn costs every degree, and a far one the head start on the next block`() {
		assertEquals(0.0, AutoMinerScoring.botTurnTicks(-0.1))
		assertEquals(AutoMinerScoring.BOT_TURN_TICKS_PER_RADIAN * Math.PI + AutoMinerScoring.LOST_HEAD_START_TICKS, AutoMinerScoring.botTurnTicks(Math.PI), 1e-9)
		fun ticks(degrees: Double) = AutoMinerScoring.botTurnTicks(Math.toRadians(degrees))
		for (degrees in 1..180) assertTrue(ticks(degrees.toDouble()) > ticks(degrees - 1.0), "$degrees degrees")
		for ((degrees, measured) in listOf(11.0 to 0.8, 20.0 to 2.1, 32.0 to 4.1, 50.0 to 5.7, 95.0 to 7.9)) assertEquals(measured, ticks(degrees), 0.5, "$degrees degrees")
	}

	@Test
	fun `the human-like order prefers neighbours in the vein, a kept direction, and the nearest next vein`() {
		fun share(dx: Int, dy: Int, dz: Int, inVein: Boolean = true, sx: Int = 0, sy: Int = 0, sz: Int = 0) =
			AutoMinerScoring.orderShare(dx, dy, dz, inVein, sx, sy, sz)
		// Face and edge neighbours cost nothing without a direction; farther blocks cost per block.
		assertEquals(0.0, share(1, 0, 0))
		assertEquals(0.0, share(1, 1, 0))
		assertTrue(share(1, 1, 1) > 0.0)
		assertTrue(share(3, 0, 0) > share(2, 0, 0))
		// Leaving the vein costs the jump on top of the distance; a near next vein beats a far one.
		assertEquals(AutoMinerScoring.VEIN_JUMP_SHARE, share(1, 0, 0, inVein = false), 1e-9)
		assertTrue(share(4, 0, 0, inVein = false) > share(4, 0, 0))
		assertTrue(share(5, 0, 0, inVein = false) > share(2, 0, 0, inVein = false))
		// Keeping the last step's direction is free, a right angle costs half, a reversal the full sweep.
		assertEquals(0.0, share(1, 0, 0, sx = 1))
		assertEquals(AutoMinerScoring.SWEEP_SHARE / 2.0, share(0, 0, 1, sx = 1), 1e-9)
		assertEquals(AutoMinerScoring.SWEEP_SHARE, share(-1, 0, 0, sx = 1), 1e-9)
		// Outside the vein the direction does not count.
		assertEquals(share(-1, 0, 0, inVein = false), share(-1, 0, 0, inVein = false, sx = 1), 1e-9)
		// Shares, so they outweigh the default Variation's near-best margin (15 %) also on slow gemstones.
		assertTrue(share(4, 0, 0) > 0.15)
	}

	@Test
	fun `the order prefers the block next to the crosshair and hardly ever turns around`() {
		assertEquals(0.0, AutoMinerScoring.turnShare(0.0, 0.0))
		// A neighbour in front of the player: next to nothing.
		assertTrue(AutoMinerScoring.turnShare(20.0, 0.0) < 0.03)
		assertEquals(AutoMinerScoring.TURN_SHARE_AT_RIGHT_ANGLE, AutoMinerScoring.turnShare(-90.0, 0.0), 1e-9)
		// Yaw and pitch count together, in either direction.
		assertEquals(AutoMinerScoring.turnShare(50.0, 0.0), AutoMinerScoring.turnShare(-30.0, 40.0), 1e-9)
		assertEquals(AutoMinerScoring.MAX_TURN_SHARE, AutoMinerScoring.turnShare(180.0, 60.0))
		// A turn of 60 degrees already costs more than the default Variation (15 %) lets a pick stray.
		assertTrue(AutoMinerScoring.turnShare(60.0, 0.0) > 0.15)
	}
}
