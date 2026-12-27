package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.IslandType

/**
 * Blocks of the Auto Miner's vein mined around where its run started, until they are due back. Hypixel turns a mined
 * ore into bedrock (or air) and back after the island's regrowth time ([regrowthMs]); an empty vein waits for that, and
 * the wait must not end the run (la 2026-12-20). While one block is still [due], the engine's idle stop holds; once none
 * is (nothing mined there, or the regrowth is overdue), the normal idle timeout runs again.
 *
 * Pure (positions as [net.minecraft.core.BlockPos.asLong], times in ms), so it is unit-tested; bounded by [capacity].
 */
internal class VeinRegrowth(private val capacity: Int = CAPACITY) {
	/** Mined position → when it stops being due (mined + regrowth + [MARGIN_MS]), oldest first. */
	private val dueUntil = LinkedHashMap<Long, Long>()

	/** The block at [pos] was mined at [nowMs] and grows back after [regrowthMs]. */
	fun mined(pos: Long, nowMs: Long, regrowthMs: Long) {
		dueUntil.remove(pos)
		if (dueUntil.size >= capacity) dueUntil.remove(dueUntil.keys.first())
		dueUntil[pos] = nowMs + regrowthMs + MARGIN_MS
	}

	/** The block at [pos] is ore again. */
	fun grew(pos: Long) {
		dueUntil.remove(pos)
	}

	/** How many mined blocks are still due back at [nowMs]; the overdue ones are dropped. */
	fun due(nowMs: Long): Int {
		if (dueUntil.isNotEmpty()) dueUntil.values.removeIf { it <= nowMs }
		return dueUntil.size
	}

	/** The mined block that [accepts] and is due back first, or null. */
	fun next(accepts: (Long) -> Boolean): Long? = dueUntil.keys.firstOrNull(accepts)

	fun clear() = dueUntil.clear()

	companion object {
		/** Past the regrowth time a block still counts this long (server lag, the block update arriving late). */
		const val MARGIN_MS = 30_000L
		const val CAPACITY = 2048

		/**
		 * The Glacite Tunnels' regrowth (wiki, [Glacite Tunnels](https://hypixelskyblock.minecraft.wiki/w/Glacite_Tunnels)):
		 * Glacite and gemstones 3 minutes, Umber and Tungsten 2 minutes, Hard Stone and Mithril 15 s.
		 */
		private const val GLACITE_MS = 180_000L
		private const val UMBER_TUNGSTEN_MS = 120_000L
		private const val GLACITE_MITHRIL_MS = 15_000L

		/**
		 * The rest of the Dwarven Mines, for all its ore (Titanium too): Mithril is back after at most 20 s, measured by
		 * la in game on 2026-12-20 (the wiki's Mithril, Titanium and Dwarven Mines pages name no time).
		 */
		private const val DWARVEN_MS = 20_000L

		/**
		 * How long a mined [family] block takes to grow back on [island] ([glacite]: in the Glacite Tunnels), or null where
		 * it is not known (the Crystal Hollows, the other islands): there the normal idle timeout applies.
		 */
		fun regrowthMs(island: IslandType?, glacite: Boolean, family: String): Long? = when {
			island != IslandType.DWARVEN_MINES -> null
			!glacite -> DWARVEN_MS
			family == "glacite" || HypixelOres.isGemstone(family) -> GLACITE_MS
			family == "umber" || family == "tungsten" -> UMBER_TUNGSTEN_MS
			family in AutoMinerTargets.MITHRIL_VEIN -> GLACITE_MITHRIL_MS
			else -> GLACITE_MS
		}
	}
}
