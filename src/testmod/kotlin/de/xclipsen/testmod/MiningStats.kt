package de.xclipsen.testmod

import java.util.Locale
import java.util.TreeMap

/**
 * Statistics of one mining run on the fake server (one player): blocks per ore family (mined by the player and taken
 * by Mining Spread), Mithril Powder equivalent (1 / 2 / 5 per gray / prismarine / light blue Mithril, Titanium counted
 * apart), Tasty Mithril, how the ticks were spent, and the measured break times against the expected ones. Pure; the
 * server reports to it and logs [summaryLines] as `[MiningSim] RUN ...`.
 */
class MiningStats {
	/** Mithril tiers for the powder value. */
	enum class Tier(val powder: Int) { GRAY(1), PRISMARINE(2), LIGHT_BLUE(5) }

	/** One break of the player's own target: [observed] server ticks it took ([MiningDig.elapsed]), against [required]. */
	data class BreakSample(val family: String, val required: Int, val observed: Int, val carried: Int, val resumed: Int)

	private var startTick = 0
	private var ticks = 0
	private val uses = IntArray(MiningDig.TickUse.entries.size)
	private val mined = TreeMap<String, Int>()
	private val spread = TreeMap<String, Int>()
	private val tiers = IntArray(Tier.entries.size)
	private val samples = ArrayList<BreakSample>()
	var tastyMithril = 0
		private set
	var portals = 0
		private set
	var regenerated = 0
		private set
	var regeneratedAsTitanium = 0
		private set

	fun reset(now: Int) {
		startTick = now
		ticks = 0
		uses.fill(0)
		mined.clear()
		spread.clear()
		tiers.fill(0)
		samples.clear()
		tastyMithril = 0
		portals = 0
		regenerated = 0
		regeneratedAsTitanium = 0
	}

	fun tick(use: MiningDig.TickUse) {
		ticks++
		uses[use.ordinal]++
	}

	/** A block broke: the player's own ([bySpread] false) or one Mining Spread took; [tier] for Mithril. */
	fun onBreak(family: String, tier: Tier?, bySpread: Boolean) {
		val map = if (bySpread) spread else mined
		map.merge(family, 1, Int::plus)
		tier?.let { tiers[it.ordinal]++ }
	}

	fun onSample(sample: BreakSample) {
		if (samples.size < MAX_SAMPLES) samples += sample
	}

	fun onTastyMithril() {
		tastyMithril++
	}

	fun onPortal() {
		portals++
	}

	fun onRegen(asTitanium: Boolean) {
		regenerated++
		if (asTitanium) regeneratedAsTitanium++
	}

	val blocks: Int get() = mined.values.sum() + spread.values.sum()

	val powder: Int get() = Tier.entries.sumOf { tiers[it.ordinal] * it.powder }

	fun count(family: String): Int = (mined[family] ?: 0) + (spread[family] ?: 0)

	fun tierCount(tier: Tier): Int = tiers[tier.ordinal]

	fun ticksSpent(use: MiningDig.TickUse): Int = uses[use.ordinal]

	val totalTicks: Int get() = ticks

	fun perMinute(value: Int): Double = if (ticks == 0) 0.0 else value * 1200.0 / ticks

	/** The run in a few log lines (prefix them with `[MiningSim] RUN `). */
	fun summaryLines(): List<String> {
		val lines = ArrayList<String>()
		val minedTotal = mined.values.sum()
		val spreadTotal = spread.values.sum()
		lines += "time=%s ticks=%d blocks=%d (mined %d + spread %d) blocks/min=%s".format(
			Locale.ROOT, fmt(ticks / 20.0) + "s", ticks, blocks, minedTotal, spreadTotal, fmt(perMinute(blocks)),
		)
		val families = (mined.keys + spread.keys).toSortedSet().joinToString(" ") { family ->
			"$family=${count(family)}(${spread[family] ?: 0} spread)"
		}
		lines += "families ${families.ifEmpty { "none" }}"
		lines += "mithril gray=%d prismarine=%d lightBlue=%d powder=%d powder/min=%s titanium=%d tastyMithril=%d portals=%d".format(
			Locale.ROOT, tierCount(Tier.GRAY), tierCount(Tier.PRISMARINE), tierCount(Tier.LIGHT_BLUE), powder, fmt(perMinute(powder)),
			count(TITANIUM), tastyMithril, portals,
		)
		lines += "ticks digging=%d (%s%%) waiting=%d noOre=%d idle=%d (%s%%) regenerated=%d (%d as titanium)".format(
			Locale.ROOT, ticksSpent(MiningDig.TickUse.DIGGING), pct(ticksSpent(MiningDig.TickUse.DIGGING)), ticksSpent(MiningDig.TickUse.WAITING),
			ticksSpent(MiningDig.TickUse.NO_ORE), ticksSpent(MiningDig.TickUse.IDLE), pct(ticksSpent(MiningDig.TickUse.IDLE)), regenerated, regeneratedAsTitanium,
		)
		lines += breakTimingLines()
		return lines
	}

	/** Per family and expected ticks: how many breaks took how many server ticks ([MiningDig.elapsed]). */
	fun breakTimingLines(): List<String> {
		val groups = samples.groupBy { it.family to it.required }.toSortedMap(compareBy({ it.first }, { it.second }))
		return groups.map { (key, list) ->
			val observed = list.groupingBy { it.observed }.eachCount().toSortedMap().entries.joinToString(",") { "${it.key}t x${it.value}" }
			val plain = list.count { it.carried == 0 && it.resumed == 0 && it.observed == it.required }
			"breaks ${key.first} expected=${key.second}t n=${list.size} observed=$observed plainExact=$plain/${list.count { it.carried == 0 && it.resumed == 0 }}" +
				" carried=${list.count { it.carried > 0 }} resumed=${list.count { it.resumed > 0 }}"
		}
	}

	private fun pct(value: Int): String = if (ticks == 0) "0" else fmt(value * 100.0 / ticks)

	private fun fmt(value: Double): String = String.format(Locale.ROOT, "%.1f", value)

	companion object {
		const val TITANIUM = "titanium"
		private const val MAX_SAMPLES = 100_000
	}
}
