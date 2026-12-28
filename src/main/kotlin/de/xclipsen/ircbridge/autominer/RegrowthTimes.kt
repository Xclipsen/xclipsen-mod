package de.xclipsen.ircbridge.autominer

import java.util.LongSummaryStatistics
import java.util.TreeMap

/**
 * How long mined ore really took to come back, per ore: the wiki is the only source for the times the Route Miner plans
 * with ([VeinRegrowth.regrowthMs]). Pure, bounded; for `/xclipsen dev routeminer status`.
 */
internal class RegrowthTimes {
	private class Mined(val family: String, val atMs: Long)

	private val mined = LinkedHashMap<Long, Mined>()
	private val seconds = TreeMap<String, LongSummaryStatistics>()

	fun mined(pos: Long, family: String, nowMs: Long) {
		mined.remove(pos)
		if (mined.size >= CAPACITY) mined.remove(mined.keys.first())
		mined[pos] = Mined(family, nowMs)
	}

	/** There is ore at [pos] again; one back after a moment was never mined (the server said no). */
	fun grew(pos: Long, nowMs: Long) {
		val block = mined.remove(pos) ?: return
		val after = (nowMs - block.atMs) / 1000
		if (after >= SHORTEST_S) seconds.getOrPut(block.family, ::LongSummaryStatistics).accept(after)
	}

	/** Another server: what is still gone there never comes back here. */
	fun forgetMined() = mined.clear()

	fun reset() {
		mined.clear()
		seconds.clear()
	}

	fun statusText(): String =
		seconds.entries.joinToString(" ") { (family, times) -> "$family=${times.min}-${times.max}s(avg ${times.average.toInt()}, ${times.count}x)" }.ifEmpty { "none seen" }

	private companion object {
		const val CAPACITY = 4096
		const val SHORTEST_S = 5L
	}
}
