package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.HypixelOres

/**
 * How long a Glacite Tunnels commission really takes: ticks per item of its ore, learned from the run's own progress and
 * [seed]ed from recorded runs. One break counts for far more than one item (Mining Spread, Mining Fortune, several drops
 * per block), so the ore's mining ticks per missing item were 40 to 80 times too long and the way to the ore never
 * mattered. Pure, unit-tested; the Commission Macro feeds it every tick.
 */
internal class CommissionPace {
	private class Learned(var items: Double = 0.0, var ticks: Double = 0.0)

	private val learned = HashMap<String, Learned>()
	private var name: String? = null
	private var lastLeft = 0
	/** Ticks mined since [lastLeft] changed. */
	private var ticks = 0

	/** One tick: the commission [name] on [family] still needs [left] items; [mining]: the run is mining its ore. */
	fun tick(name: String?, family: String?, left: Int?, mining: Boolean) {
		if (name == null || family == null || left == null) {
			this.name = null
			return
		}
		// A new commission, or the same one rolled again: its count starts here.
		if (name != this.name || left > lastLeft) {
			this.name = name
			lastLeft = left
			ticks = 0
			return
		}
		if (mining) ticks++
		if (left == lastLeft) return
		val sum = learned.getOrPut(family) { Learned() }
		if (sum.items >= KEEP_ITEMS) {
			sum.items /= 2.0
			sum.ticks /= 2.0
		}
		sum.items += (lastLeft - left).toDouble()
		sum.ticks += ticks.toDouble()
		lastLeft = left
		ticks = 0
	}

	/** Ticks one more item of [family] takes: what the run showed once it is enough, else the recorded pace at [speed]. */
	fun ticksPerItem(family: String, speed: Double?): Double {
		val sum = learned[family]
		if (sum != null && sum.items >= MIN_ITEMS && sum.ticks > 0.0) return sum.ticks / sum.items
		return seed(family) * (SEED_SPEED / (speed ?: SEED_SPEED))
	}

	/** For the status line. */
	fun statusText(): String = learned.entries.sortedBy { it.key }.joinToString(",") { (family, sum) ->
		"$family=${String.format(java.util.Locale.ROOT, "%.2f", sum.ticks / sum.items)}t/item"
	}.ifEmpty { "none" }

	companion object {
		/** Ticks per item in la's runs of December 2026 (a 1,500 commission in about 18, 24, 42 and 34 s). */
		private fun seed(family: String): Double = when {
			family == "tungsten" -> 0.24
			family == "umber" -> 0.32
			family == "glacite" -> 0.56
			HypixelOres.isGemstone(family) -> 0.45
			else -> 1.0
		}

		/** The Mining Speed of those runs. */
		private const val SEED_SPEED = 8344.0
		/** A tenth of a commission shows its pace. */
		const val MIN_ITEMS = 150.0
		/** From here on older progress fades by half, so the pace follows a boost or another drill. */
		private const val KEEP_ITEMS = 1500.0
	}
}
