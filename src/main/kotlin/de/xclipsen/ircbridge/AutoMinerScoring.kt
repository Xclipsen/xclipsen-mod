package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.automation.NearBestChoice
import java.util.Random
import kotlin.math.sqrt

/**
 * Pure scoring for the Auto Miner's target choice ([AutoMinerTargeting]): the FASTEST and MINESHAFT goals (BEST is the
 * Next Block Advisor's [NextBlockValue]), the bot's turn time and human-like order, the varied pick among near-best
 * blocks, and the box sums behind the Pickobulus aim. No world or client state, so it is unit-tested.
 */
internal object AutoMinerScoring {
	/**
	 * Expected blocks per minute: every block counts 1, the mined one and each one its Mining Spread is expected to take,
	 * over the break's mining ticks plus aiming and turning. For the Mithril Gourmand event (30 % Tasty Mithril per
	 * Mithril block of any tier) with Mithril as the targets and Titanium as the [Fallback].
	 */
	object Fastest : MiningValueModel {
		override fun blockValue(family: String, powder: Double, direct: Boolean): Double = 1.0

		override fun score(value: Double, ticks: Double): Double = value / ticks * TICKS_PER_MINUTE
	}

	/**
	 * [goal] plus [fallback] families that are mined only while no other target can be: the Mithril Gourmand's Titanium,
	 * which drops no Tasty Mithril but, left standing, keeps a Mithril spot (Titanium Insanium turns mined Mithril into
	 * Titanium, which turns back into Mithril only once it is mined). A fallback block is worth nothing to the goal (a
	 * Pickobulus aim ignores it), and a fallback break scores below every other break ([FALLBACK_FLOOR]), among
	 * themselves by blocks per minute. Its break is told apart by its value, the negative of its blocks ([extraValue]),
	 * as every goal's own values are never negative.
	 */
	class Fallback(private val goal: MiningValueModel, private val fallback: Set<String>) : MiningValueModel {
		override fun blockValue(family: String, powder: Double, direct: Boolean): Double =
			if (family in fallback) 0.0 else goal.blockValue(family, powder, direct)

		override fun extraValue(family: String, blocks: Double): Double =
			if (family in fallback) -blocks.coerceAtLeast(1.0) else goal.extraValue(family, blocks)

		override fun score(value: Double, ticks: Double): Double =
			if (value < 0.0) FALLBACK_FLOOR - value / ticks * TICKS_PER_MINUTE else goal.score(value, ticks)

		override fun variationScale(bestScore: Double): Double =
			if (bestScore < FALLBACK_FLOOR / 2) NearBestChoice.relativeScale(bestScore - FALLBACK_FLOOR) else goal.variationScale(bestScore)
	}

	/**
	 * Mineshaft portal progress per minute in the Glacite Tunnels, in pity points. Every block broken there except Hard
	 * Stone rolls the portal chance (base 0.05 %) and adds its [pity] to the counter that guarantees a portal at 2,000
	 * (halved for blocks Mining Spread or Pickobulus breaks). One roll at 1 in 2,000 is worth as much as one pity point of
	 * the 2,000, so a block is worth its pity plus one. The block that triggers the portal adds 650 weight (of 1,700) to
	 * its own shaft type, so blocks of the [wished] shaft type ([wishedShaftFamily]) are worth [wishedBonus] (a share,
	 * 0.5 = +50 %) more.
	 */
	class Mineshaft(private val wished: String?, wishedBonus: Double) : MiningValueModel {
		private val wishedFactor = 1.0 + if (wishedBonus.isNaN()) 0.0 else wishedBonus.coerceIn(0.0, MAX_WISHED_BONUS)

		override fun blockValue(family: String, powder: Double, direct: Boolean): Double {
			val progress = portalProgress(family, direct)
			return if (wished != null && family == wished) progress * wishedFactor else progress
		}

		override fun score(value: Double, ticks: Double): Double = value / ticks * TICKS_PER_MINUTE
	}

	/** Pity a directly mined block of [family] adds towards a guaranteed portal (wiki); 0 for anything not listed. */
	fun pity(family: String): Double = PITY[family] ?: 0.0

	/** Portal progress of one block of [family] in pity points: its pity (halved unless [direct]) plus its roll. */
	fun portalProgress(family: String, direct: Boolean): Double {
		if (family == HARD_STONE) return 0.0
		val pity = pity(family)
		return (if (direct) pity else pity * INDIRECT_PITY_SHARE) + PORTAL_ROLL_PITY
	}

	/**
	 * The family of a wished shaft type: "titanium", "tungsten", "umber", a gemstone name ("ruby", "aquamarine", …), a
	 * glass colour ("red", "light_blue", …) or "gemstone:<colour>", case and spaces ignored; null when it names none.
	 */
	fun wishedShaftFamily(type: String?): String? {
		val key = type?.trim()?.lowercase()?.replace(' ', '_')?.takeIf { it.isNotEmpty() } ?: return null
		if (key in SHAFT_ORES) return key
		val color = key.removePrefix(HypixelOres.GEMSTONE_PREFIX)
		GEMSTONE_COLORS[color]?.let { return HypixelOres.GEMSTONE_PREFIX + it }
		return if (color in GEMSTONE_COLORS.values) HypixelOres.GEMSTONE_PREFIX + color else null
	}

	/**
	 * Index of the block to take among [scores] (higher is better; NaN and infinite never): the first best at variation
	 * 0 without drawing, else a weighted draw near the best ([NearBestChoice]) with gaps measured in [scale] score units.
	 */
	fun pickIndex(scores: DoubleArray, variation: Double, random: Random, scale: Double): Int {
		val costs = DoubleArray(scores.size) { -scores[it] }
		return NearBestChoice.pickNearBest(costs, variation, random, scale)
	}

	/**
	 * Ticks a turn of the Auto Miner's camera by [radians] to a new block costs, more than one to the block's neighbour under
	 * the crosshair (fit on 950 turns of the mining simulation, 2026-12-27: about 1 tick at 11°, 2 at 20°, 4 at 32°, 6 at 50°,
	 * 8 at 95°; the fixed part is in the break overhead). The hop itself takes longer with every degree, and a far one also
	 * loses the head start: ticks the held key spends on the mined block count for the next one only when it follows at once.
	 */
	fun botTurnTicks(radians: Double): Double {
		val turn = radians.coerceAtLeast(0.0)
		return BOT_TURN_TICKS_PER_RADIAN * turn + LOST_HEAD_START_TICKS * ((turn - HEAD_START_KEPT) / (HEAD_START_LOST - HEAD_START_KEPT)).coerceIn(0.0, 1.0)
	}

	/**
	 * The share of a block's own break time the Auto Miner's human-like order adds to the next block at offset ([dx],
	 * [dy], [dz]) from the last one, so it works along a vein like a player instead of hopping between near-equal blocks.
	 * A share, not fixed ticks: on a slow gemstone a few ticks would vanish in the Variation's near-best margin and the
	 * order would look random again. Each block of distance beyond a face or edge neighbour adds
	 * [STEP_SHARE_PER_BLOCK]; leaving the vein (no face/edge path of the same ore or already mined blocks, [inVein]) adds
	 * [VEIN_JUMP_SHARE], so the vein is finished before the nearest next one; within the vein, turning away from the last
	 * step ([sweepX], [sweepY], [sweepZ], zero when unknown) adds up to [SWEEP_SHARE] for a reversal, so it keeps a
	 * direction (row by row) instead of zig-zagging.
	 */
	fun orderShare(dx: Int, dy: Int, dz: Int, inVein: Boolean, sweepX: Int, sweepY: Int, sweepZ: Int): Double {
		val distance = sqrt((dx * dx + dy * dy + dz * dz).toDouble())
		var share = STEP_SHARE_PER_BLOCK * (distance - NEIGHBOUR_DISTANCE).coerceAtLeast(0.0)
		if (!inVein) return share + VEIN_JUMP_SHARE
		val sweep = sqrt((sweepX * sweepX + sweepY * sweepY + sweepZ * sweepZ).toDouble())
		if (sweep > 0.0 && distance > 0.0) {
			val cos = (dx * sweepX + dy * sweepY + dz * sweepZ) / (distance * sweep)
			share += SWEEP_SHARE * (1.0 - cos) / 2.0
		}
		return share
	}

	/**
	 * The share of a block's own break time a camera turn of ([yaw], [pitch]) degrees to it adds to the human-like order.
	 * [botTurnTicks] is what the turn really costs, a few ticks, which let the camera flip back and forth over near-equal
	 * blocks; a player sweeps on to a block next to the crosshair. Measured as the camera moves (yaw and pitch, not the
	 * angle in space), so spinning on the spot over blocks at the feet or right above the head counts fully. It grows
	 * with the square of the turn: hardly anything up to 20 degrees, [TURN_SHARE_AT_RIGHT_ANGLE] at 90, at most
	 * [MAX_TURN_SHARE].
	 */
	fun turnShare(yaw: Double, pitch: Double): Double {
		val rightAngles = sqrt(yaw * yaw + pitch * pitch) / 90.0
		return (TURN_SHARE_AT_RIGHT_ANGLE * rightAngles * rightAngles).coerceAtMost(MAX_TURN_SHARE)
	}

	/** How far below the best score a varied pick may still reach, for the search's pruning. */
	fun margin(variation: Double, scale: Double): Double = NearBestChoice.maxGap(variation, scale)

	/**
	 * Prefix sums of a cube of [side]³ [values] (index (x · side + y) · side + z), with a zero border: (side + 1)³
	 * entries for [boxSum]. [into] is reused when it is large enough.
	 */
	fun prefixSums(values: DoubleArray, side: Int, into: DoubleArray? = null): DoubleArray {
		val outer = side + 1
		val sums = into?.takeIf { it.size >= outer * outer * outer }?.also { it.fill(0.0) } ?: DoubleArray(outer * outer * outer)
		for (x in 1..side) for (y in 1..side) for (z in 1..side) {
			sums[(x * outer + y) * outer + z] = values[((x - 1) * side + (y - 1)) * side + (z - 1)] +
				sums[((x - 1) * outer + y) * outer + z] + sums[(x * outer + (y - 1)) * outer + z] + sums[(x * outer + y) * outer + (z - 1)] -
				sums[((x - 1) * outer + (y - 1)) * outer + z] - sums[((x - 1) * outer + y) * outer + (z - 1)] -
				sums[(x * outer + (y - 1)) * outer + (z - 1)] + sums[((x - 1) * outer + (y - 1)) * outer + (z - 1)]
		}
		return sums
	}

	/** Sum of the values with x in [x0]..[x1], y in [y0]..[y1], z in [z0]..[z1] (inclusive, clamped to the cube). */
	fun boxSum(sums: DoubleArray, side: Int, x0: Int, y0: Int, z0: Int, x1: Int, y1: Int, z1: Int): Double {
		val outer = side + 1
		val ax = x0.coerceAtLeast(0)
		val ay = y0.coerceAtLeast(0)
		val az = z0.coerceAtLeast(0)
		val bx = (x1 + 1).coerceAtMost(side)
		val by = (y1 + 1).coerceAtMost(side)
		val bz = (z1 + 1).coerceAtMost(side)
		if (ax >= bx || ay >= by || az >= bz) return 0.0
		fun at(x: Int, y: Int, z: Int): Double = sums[(x * outer + y) * outer + z]
		return at(bx, by, bz) - at(ax, by, bz) - at(bx, ay, bz) - at(bx, by, az) +
			at(ax, ay, bz) + at(ax, by, az) + at(bx, ay, az) - at(ax, ay, az)
	}

	/** The Auto Miner's turn time per radian ([botTurnTicks]). */
	const val BOT_TURN_TICKS_PER_RADIAN = 2.8
	/** The head start on the next block a turn loses: nothing up to about 5 degrees, all of it from about 35. */
	const val LOST_HEAD_START_TICKS = 3.0
	private const val HEAD_START_KEPT = 0.09
	private const val HEAD_START_LOST = 0.6
	/**
	 * The human-like order's share per block of distance beyond a face or edge neighbour ([orderShare]). The default
	 * Variation (30 %) draws among blocks up to 15 % worse, weighted down by e per 4.8 %: a block three steps away
	 * (+16 %) or a reversal (+10 %) is then rarely taken over a neighbour that keeps the direction.
	 */
	const val STEP_SHARE_PER_BLOCK = 0.1
	/** Distance of an edge neighbour: steps up to it cost nothing. */
	private const val NEIGHBOUR_DISTANCE = 1.415
	/** Leaving the vein for another one ([orderShare]). */
	const val VEIN_JUMP_SHARE = 0.25
	/** Reversing the last step within a vein ([orderShare]); a right angle costs half. */
	const val SWEEP_SHARE = 0.1
	/** The camera's turn to a block ([turnShare]): its share at 90 degrees, and the most it counts (from about 155 degrees). */
	const val TURN_SHARE_AT_RIGHT_ANGLE = 0.5
	const val MAX_TURN_SHARE = 1.5

	/** The family the Auto Miner gives a targeted Hard Stone block (it breaks alone and never rolls a portal). */
	const val HARD_STONE = "hard_stone"
	/** Scores of the rate goals are per minute. */
	const val TICKS_PER_MINUTE = 1200.0
	/**
	 * Where [Fallback] breaks score: far below any goal's break (BEST's gains reach about −R · ticks, a few hundred at
	 * most), so a fallback block never wins against a target of the goal, however slow.
	 */
	const val FALLBACK_FLOOR = -1.0e9
	/** MINESHAFT's default extra worth of the wished shaft type's blocks. */
	const val DEFAULT_WISHED_BONUS = 0.5
	private const val MAX_WISHED_BONUS = 10.0
	/** Base portal chance per block broken in the Glacite Tunnels, and the pity that guarantees a portal. */
	private const val BASE_PORTAL_CHANCE = 0.0005
	private const val PITY_GUARANTEE = 2000.0
	/** One roll's chance in pity points: 0.05 % of 2,000 = 1. */
	private const val PORTAL_ROLL_PITY = BASE_PORTAL_CHANCE * PITY_GUARANTEE
	/** Blocks broken by Mining Spread or Pickobulus add half their pity. */
	private const val INDIRECT_PITY_SHARE = 0.5
	/** The mineshaft types named after an ore (the others are gemstones, [GEMSTONE_COLORS]). */
	val SHAFT_ORES = setOf("titanium", "tungsten", "umber")
	/** Gemstone names by their glass colour (the gemstone families of [HypixelOres]). */
	val GEMSTONE_COLORS = mapOf(
		"ruby" to "red", "amber" to "orange", "amethyst" to "purple", "jade" to "lime", "sapphire" to "light_blue",
		"topaz" to "yellow", "jasper" to "magenta", "opal" to "white", "aquamarine" to "blue", "citrine" to "brown",
		"peridot" to "green", "onyx" to "black",
	)
	/** Mineshaft pity per directly mined block (wiki): Mithril 2, Titanium 8, Umber/Tungsten/Glacite 4, gemstones 8 or 10. */
	private val PITY: Map<String, Double> = mapOf(
		"mithril" to 2.0, "titanium" to 8.0, "umber" to 4.0, "tungsten" to 4.0, "glacite" to 4.0,
	) + listOf("red", "orange", "purple", "lime", "light_blue", "yellow").associate { HypixelOres.GEMSTONE_PREFIX + it to 8.0 } +
		listOf("blue", "green", "brown", "black").associate { HypixelOres.GEMSTONE_PREFIX + it to 10.0 }
}
