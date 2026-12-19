package de.xclipsen.ircbridge.autominer.walk

import de.xclipsen.ircbridge.HypixelOres

/**
 * When a ready Pickobulus is worth throwing for a goal (a commission's ore family), pure and unit-tested; the caller
 * finds the best throw ([de.xclipsen.ircbridge.AutoMinerTargeting.pickobulusAim] in the Auto Miner) and asks [decide].
 *
 * Value of a throw: the mining time it saves on goal blocks, the sum of [HypixelOres.miningTicks] of every goal-family
 * ore in the predicted blast ([blastValue]); other blocks count [OTHER_WEIGHT] of their time. So one Glacite block
 * (strength 6000, 73 ticks at la's 2466 Mining Speed) is worth as much as twelve gray Mithril (6 ticks each), which is
 * why a throw on Glacite, Umber or Tungsten pays and one on Mithril hardly does.
 *
 * Holding costs: the cooldown only starts with the throw, so holding a ready ability for h ticks delays every later
 * throw by h; at an average throw value V and a cooldown of C ticks that loses h · V / C ticks of mining. Hence:
 * - THROW when a throw saves at least [Options.minShare] of the average value (or [Options.minTicks] while there is no
 *   average yet) and no better throw is ahead;
 * - HOLD for a throw [Options.aheadTicks] away that saves more than the delay costs (`ahead - now > h · V / C`);
 * - HOLD a weak throw (below the share) for at most [Options.maxHoldTicks]: the next spot may hold a cluster; after that
 *   throw anything that saves at least [Options.floorTicks];
 * - NONE without a goal block in reach of a throw.
 * [observeThrow] keeps V as a running average of the values thrown.
 *
 * Facts (sources in docs/commission-walker.md): blast = the exposed SkyBlock ores within -3..+2 blocks of the impact on
 * each axis (the Pickobulus Helper's rule, checked against "Your Pickobulus destroyed N blocks!"; the wiki says a 3 block
 * radius); Mining Spread does not apply to it; cooldown 60/50/40 s by ability level (wiki), 35.5 to 36 s measured in la's
 * trace of 2026-12-19 (45 s earlier that day).
 */
internal object PickobulusPolicy {
	enum class Decision { THROW, HOLD, NONE }

	class Options(
		/** A throw saving at least this share of the average throw value goes at once. */
		val minShare: Double = 0.6,
		/** Without an average yet: a throw saving at least this many ticks goes at once. */
		val minTicks: Double = 200.0,
		/** A weaker throw waits at most this long for a better spot. */
		val maxHoldTicks: Int = 300,
		/** After [maxHoldTicks]: any throw saving at least this goes. */
		val floorTicks: Double = 20.0,
	)

	class State {
		/** Running average of the values thrown (ticks saved), NaN before the first throw. */
		var average = Double.NaN
			private set
		var throws = 0
			private set

		fun observeThrow(value: Double) {
			throws++
			average = if (average.isNaN()) value else average + (value - average) * AVERAGE_WEIGHT
		}

		fun reset() {
			average = Double.NaN
			throws = 0
		}
	}

	/**
	 * Throw now? [valueNow]: ticks the best throw from here saves; [readyTicks]: how long the ability has been ready;
	 * [cooldownTicks]: its cooldown; [aheadValue] and [aheadTicks]: the best throw expected at the next spot and when the
	 * walker gets there (NaN when unknown).
	 */
	fun decide(
		valueNow: Double, readyTicks: Int, cooldownTicks: Double, state: State, options: Options = Options(),
		aheadValue: Double = Double.NaN, aheadTicks: Double = Double.NaN,
	): Decision {
		if (valueNow <= 0.0 && (aheadValue.isNaN() || aheadValue <= 0.0)) return Decision.NONE
		val average = if (state.average.isNaN()) options.minTicks / options.minShare else state.average
		if (!aheadValue.isNaN() && !aheadTicks.isNaN() && aheadValue - valueNow > aheadTicks * average / cooldownTicks.coerceAtLeast(1.0)) {
			return Decision.HOLD
		}
		if (valueNow <= 0.0) return Decision.HOLD
		if (valueNow >= options.minShare * average) return Decision.THROW
		if (readyTicks >= options.maxHoldTicks && valueNow >= options.floorTicks) return Decision.THROW
		return Decision.HOLD
	}

	/**
	 * Ticks a blast saves: the mining ticks ([HypixelOres.miningTicks] at [miningSpeed]) of each block with its
	 * [strengths], full for goal blocks ([goal] true) and [OTHER_WEIGHT] for the rest.
	 */
	fun blastValue(strengths: IntArray, goal: BooleanArray, miningSpeed: Double): Double {
		var total = 0.0
		for (i in strengths.indices) {
			val ticks = HypixelOres.miningTicks(strengths[i], miningSpeed).toDouble()
			total += if (goal[i]) ticks else ticks * OTHER_WEIGHT
		}
		return total
	}

	/** Weight of a non-goal block's mining time (it still drops something, but not for the commission). */
	const val OTHER_WEIGHT = 0.1
	private const val AVERAGE_WEIGHT = 0.3

	/** Pickobulus cooldown when nothing better is known: level 3 (wiki). */
	const val DEFAULT_COOLDOWN_TICKS = 40.0 * 20

	/** The fixed blast rule: offsets from the impact block on each axis (PickobulusHelperFeature.calculate). */
	const val BLAST_LOW = -3
	const val BLAST_HIGH = 2
}
