package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.IslandTrip
import de.xclipsen.ircbridge.automation.travel.WarpChoice
import de.xclipsen.ircbridge.automation.travel.WarpPocket
import de.xclipsen.ircbridge.automation.travel.Warps

/**
 * Which islands a run goes to, and in which order: the one the player is on, then those with the most missing souls for their
 * time, and last those where nobody can say which of the souls are missing. Pure.
 */
internal class IslandOrder(
	private val souls: (IslandType) -> IslandSouls,
	/** Why no trip can lead there now, or null ([IslandTrip.blocker]). */
	private val blocker: (IslandTrip.Target) -> String?,
	private val isWorkshopOpen: () -> Boolean = { WorkshopSeason.isOpen(System.currentTimeMillis()) },
) {
	/** An island to go to, [entry] first: that decides which `/warp` is taken. Null where the player is already. */
	class Stop(val island: IslandType, val entry: FairySoul?)

	/** An island with souls left that no trip leads to now. */
	class Skipped(val island: IslandType, val reason: String)

	class Plan(val stops: List<Stop>, val skipped: List<Skipped>)

	private val order = SoulOrder()

	/** The [islands] with souls left. [here]: where the player is; null when that is not known. */
	fun plan(islands: Collection<IslandType>, here: IslandType?): Plan {
		val stops = ArrayList<Pair<Stop, Double>>()
		val skipped = ArrayList<Skipped>()
		for (island in islands) {
			val status = souls(island)
			if (status.left == 0) continue
			if (island == here) {
				stops += Stop(island, null) to Double.POSITIVE_INFINITY
				continue
			}
			val reason = closed(island, status) ?: run {
				val open = reachable(island, status)
				val entry = entry(open)
				if (entry != null) stops += Stop(island, entry) to worth(status, open, entry)
				if (entry == null) blocker(target(open(status).first())) ?: "no way there" else null
			}
			if (reason != null) skipped += Skipped(island, reason)
		}
		return Plan(stops.sortedByDescending { it.second }.map { it.first }, skipped)
	}

	/** Where a trip back to [island] leads, [next] first; its main part when no `/warp` leads to that one. */
	fun back(island: IslandType, next: FairySoul?): IslandTrip.Target {
		val soul = next ?: entry(reachable(island, souls(island)))
		return soul?.let(::target)?.takeIf { blocker(it) == null } ?: IslandTrip.Target(island)
	}

	private fun closed(island: IslandType, status: IslandSouls): String? = when {
		// The ticket is gone after one visit, and an NPC lets the player in.
		island == IslandType.SAFARI -> "needs a Safari ticket"
		island == IslandType.WINTER && !isWorkshopOpen() -> "closed until Late Winter"
		status.left == null -> "its count is not known"
		open(status).isEmpty() -> if ((status.missing + status.unsure).any { it.isSold }) "an NPC wants coins for what is left" else "none of the listed souls is left"
		else -> null
	}

	/** What a visit would go to: not what [SoulRun] leaves out anyway. */
	private fun open(status: IslandSouls): List<FairySoul> = certain(status).ifEmpty { status.unsure.filterNot { it.isSold } }

	private fun certain(status: IslandSouls): List<FairySoul> = status.missing.filterNot { it.isSold }

	/** The souls in the parts of [island] a trip leads to: no way on foot joins them ([Warps.pocket]). */
	private fun reachable(island: IslandType, status: IslandSouls): Map<WarpPocket?, List<FairySoul>> =
		open(status).groupBy { Warps.pocket(island, it.place.x, it.place.y, it.place.z) }.filterValues { blocker(target(it.first())) == null }

	/** In the part with the most souls the one nearest to where a `/warp` lands. */
	private fun entry(parts: Map<WarpPocket?, List<FairySoul>>): FairySoul? = parts.values.maxByOrNull { it.size }?.minByOrNull { soul ->
		Warps.on(soul.island).mapNotNull { it.landing.takeIf { _ -> it.usable } }.minOfOrNull { WarpChoice.guess(soul.island, it, soul.place, ticksPerBlock = 1.0) } ?: Double.POSITIVE_INFINITY
	}

	/** Souls to be found per tick, trip included; below zero, so after all others, where it is not known which are missing. */
	private fun worth(status: IslandSouls, parts: Map<WarpPocket?, List<FairySoul>>, entry: FairySoul): Double {
		val all = parts.values.flatten()
		val blocks = order.length(order.round(all, entry.place.x, entry.place.y, entry.place.z), entry.place.x, entry.place.y, entry.place.z)
		val ticks = TRIP_TICKS + blocks * TICKS_PER_BLOCK + all.size * SOUL_TICKS
		return if (certain(status).isNotEmpty()) all.size / ticks else -ticks / minOf(status.left ?: 1, all.size)
	}

	private fun target(soul: FairySoul) = IslandTrip.Target(soul.island, soul.place)

	private companion object {
		/** `/warp`, the new server, the choice of the first soul. */
		const val TRIP_TICKS = 200.0

		/** With the AOTV at Speed 400, by the offline tours over the Hub. */
		const val TICKS_PER_BLOCK = 0.85
		const val SOUL_TICKS = 40.0
	}
}
