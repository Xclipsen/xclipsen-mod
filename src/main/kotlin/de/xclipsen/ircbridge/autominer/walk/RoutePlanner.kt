package de.xclipsen.ircbridge.autominer.walk

import de.xclipsen.ircbridge.HypixelOres
import kotlin.math.max
import kotlin.math.min

/**
 * The Route Miner's round (la 2026-12-28): a closed tour over the listed spots ([GlaciteSpots]) of the ticked ores, on which
 * every ore gets about the same mining time and which takes somewhat longer than the ore needs to grow back
 * ([ROUND_REGROWTHS]), so each spot is full again on the next visit.
 *
 * From some of the biggest spots of every ore a tour grows: the next spot is one of the ore that has the least mining time so far, the
 * one that leaves the largest share of the round to mining, put where it is the smallest detour; crossed ways are turned
 * round ([uncross]). The best of these tours wins. Pure, and a few milliseconds of work; not for the client thread.
 */
internal object RoutePlanner {
	/**
	 * A ticked ore: [miningTicks] for one block at the player's Mining Speed, [spread] more blocks a break takes (Mining Spread
	 * or Gemstone Spread over 100), and the ticks until a mined block is back.
	 */
	class Ore(val family: String, miningTicks: Double, spread: Double, val regrowTicks: Double) {
		/** Ticks at a spot per block of it: by hand with the turns to the next one, less what Pickobulus takes meanwhile. */
		val ticksPerBlock = (miningTicks + TURN_TICKS) / fullBreak(spread) * if (HypixelOres.isGemstone(family)) GEMSTONES_BY_HAND else METALS_BY_HAND
	}

	class Stop(val spot: GlaciteSpots.Spot, val family: String)

	/** The [stops] in order, the last one leads back to the first; [ticks] one round takes, [stayTicks] the longest stay at a stop. */
	class Route(val stops: List<Stop>, val ticks: Double, val stayTicks: Double)

	/** The round for [ores] at [ticksPerWalkedBlock]; null when the [list] has none of them. */
	fun plan(list: GlaciteSpots.SpotList, ores: List<Ore>, ticksPerWalkedBlock: Double): Route? {
		val listed = ores.filter { !list.spots[it.family].isNullOrEmpty() }
		if (listed.isEmpty()) return null
		val round = roundTicks(listed.map { it.regrowTicks })
		val longestStay = longestStayTicks(listed.map { it.regrowTicks })
		val stops = ArrayList<Stop>()
		val oreOf = ArrayList<Int>()
		for ((i, ore) in listed.withIndex()) for (spot in list.spots.getValue(ore.family)) {
			stops += Stop(spot, ore.family)
			oreOf += i
		}
		val stay = DoubleArray(stops.size) { min(stops[it].spot.blocks * listed[oreOf[it]].ticksPerBlock, longestStay) }
		val ways = Array(stops.size) { from ->
			val walk = list.walkFrom(stops[from].spot)
			DoubleArray(stops.size) { if (it == from) 0.0 else walk[stops[it].spot.index] * ticksPerWalkedBlock + TRIP_TICKS }
		}
		// Best first per ore.
		val starts = stops.indices.groupBy { oreOf[it] }.values.flatMap { it.take(max(2, STARTS / listed.size)) }
		val best = starts
			.map { Tour(stay, ways, oreOf.toIntArray(), listed.size).apply { grow(it, round) } }
			.maxBy { it.mining / max(it.ticks, round / ROUND_REGROWTHS) }
		return Route(best.order.map { stops[it] }, best.ticks, longestStay)
	}

	private fun roundTicks(regrowTicks: Collection<Double>): Double = regrowTicks.max() * ROUND_REGROWTHS

	/** The longest stay at a spot on a round of ores that grow back in [regrowTicks]: with many ores each gets its part of the round, so the round stays short; one ore alone is mined out. */
	fun longestStayTicks(regrowTicks: Collection<Double>): Double =
		if (regrowTicks.size < 2) Double.POSITIVE_INFINITY else min(roundTicks(regrowTicks) / regrowTicks.size, LONGEST_STAY_TICKS)

	/** A round while it grows: [order] of the spots, [stay] and [ways] in ticks. */
	private class Tour(private val stay: DoubleArray, private val ways: Array<DoubleArray>, private val oreOf: IntArray, ores: Int) {
		val order = ArrayList<Int>()
		var mining = 0.0
			private set
		private var walking = 0.0
		val ticks: Double get() = mining + walking
		private val given = DoubleArray(ores)
		private val free = BooleanArray(stay.size) { true }

		fun grow(start: Int, round: Double) {
			add(start, 0)
			while (order.size < MAX_STOPS && (ticks < round || given.any { it == 0.0 })) {
				val least = oreOf.indices.filter { free[it] }.minOfOrNull { given[oreOf[it]] } ?: return
				var best = -1
				var bestAt = 0
				var bestShare = 0.0
				for (spot in stay.indices) {
					if (!free[spot] || given[oreOf[spot]] > least) continue
					val at = order.indices.minBy { detour(spot, it) }
					val share = (mining + stay[spot]) / (ticks + stay[spot] + detour(spot, at))
					if (share <= bestShare) continue
					best = spot
					bestAt = at
					bestShare = share
				}
				if (best < 0) return
				add(best, bestAt)
			}
		}

		private fun add(spot: Int, at: Int) {
			order.add(at, spot)
			free[spot] = false
			mining += stay[spot]
			given[oreOf[spot]] += stay[spot]
			uncross()
			walking = order.indices.sumOf { ways[before(it)][order[it]] }
		}

		private fun before(at: Int): Int = order[(at + order.size - 1) % order.size]

		private fun detour(spot: Int, at: Int): Double = ways[before(at)][spot] + ways[spot][order[at]] - ways[before(at)][order[at]]

		/** Turns a part of the tour round as long as that makes it shorter (2-opt). */
		private fun uncross() {
			var shorter = true
			while (shorter) {
				shorter = false
				for (from in 0 until order.size - 1) for (to in from + 1 until order.size) {
					val after = order[(to + 1) % order.size]
					val now = ways[before(from)][order[from]] + ways[order[to]][after]
					if (to - from >= order.size - 1 || ways[before(from)][order[to]] + ways[order[from]][after] >= now - 1e-6) continue
					order.subList(from, to + 1).reverse()
					shorter = true
				}
			}
		}
	}

	/** A round takes this many times the slowest regrowth: a shorter one comes back too early, a longer one brings nothing. */
	const val ROUND_REGROWTHS = 1.4
	/** With several ores no stay is longer (la 2026-12-28: every ticked ore gets about the same time). */
	const val LONGEST_STAY_TICKS = 600.0
	/** On top of the walk: getting going, slowing down and the first look at the next ore. */
	private const val TRIP_TICKS = 20.0
	/** From one block to the next. */
	private const val TURN_TICKS = 4.5
	/**
	 * What is left to do by hand at a spot while Pickobulus is thrown whenever it is ready (calculated, 36 s cooldown), a
	 * tenth added for breaks near the end, whose Mining Spread finds fewer blocks.
	 */
	private const val METALS_BY_HAND = 0.83
	private const val GEMSTONES_BY_HAND = 0.66
	/** The blocks of a break with ore all around it: the mined one and its [spread]. */
	fun fullBreak(spread: Double): Double = 1 + min(spread, MAX_SPREAD)

	/** More Mining Spread than this finds no more blocks of a vein beside the mined one. */
	private const val MAX_SPREAD = 4.0
	/** So many of the biggest spots are tried as the first one, through all ores; of many ores two each. */
	private const val STARTS = 16
	private const val MAX_STOPS = 40
}
