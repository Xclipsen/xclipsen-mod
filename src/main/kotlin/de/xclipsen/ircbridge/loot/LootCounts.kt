package de.xclipsen.ircbridge.loot

import de.xclipsen.ircbridge.TrackerCounts
import java.util.Locale

/**
 * [LootTotals] in the shape the mod backend keeps (`loot-mobkilling`, "Profit trackers" in its README): a drop under its
 * item id, one only ever gained in the Rift under `rift:<id>`, and the kills of a mob under `kill:<label>`. Names of
 * items stay here.
 */
internal object LootCounts {
	private const val RIFT = "rift:"
	private const val KILL = "kill:"

	/** A drop can be taken back or get another id; kills only grow. */
	fun isDrop(key: String): Boolean = !key.startsWith(KILL)

	fun of(totals: LootTotals): TrackerCounts = TrackerCounts().also { counts ->
		counts.counters["activeMs"] = totals.activeMs.toDouble()
		counts.counters["runs"] = totals.runs.toDouble()
		counts.counters["coins"] = totals.coins
		counts.counters["costs"] = totals.costs
		counts.counters["motes"] = totals.motes
		counts.counters["kills"] = totals.totalKills.toDouble()
		for ((label, count) in totals.kills) counts.items[KILL + label] = count
		for ((id, item) in totals.items) counts.items[if (item.rift) RIFT + id else id] = item.count
	}

	/**
	 * Within the bounds of a tally, which holds fewer kinds than a record. An id without an entry in [names] is shown as its
	 * words. An item under both keys was gained outside the Rift, too.
	 */
	fun totals(counts: TrackerCounts, names: Map<String, String>): LootTotals = LootTotals().also { totals ->
		totals.activeMs = counts.count("activeMs")
		totals.runs = counts.count("runs")
		totals.coins = counts.counter("coins")
		totals.costs = counts.counter("costs")
		totals.motes = counts.counter("motes")
		for ((key, count) in counts.items) {
			if (key.startsWith(KILL)) {
				totals.kills[key.removePrefix(KILL)] = count
				continue
			}
			val id = key.removePrefix(RIFT)
			val item = totals.items.getOrPut(id) { LootItem().also { it.name = names[id] ?: words(id); it.rift = true } }
			item.count += count
			item.rift = item.rift && key.startsWith(RIFT)
		}
	}.sanitized()

	private fun words(id: String): String =
		id.split('_').filter(String::isNotEmpty).joinToString(" ") { it.lowercase(Locale.ROOT).replaceFirstChar(Char::uppercaseChar) }.ifEmpty { id }
}
