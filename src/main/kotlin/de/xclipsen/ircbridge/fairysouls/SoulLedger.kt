package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

/** Where one island stands. */
internal class IslandSouls(
	/** Known to be found, and nothing speaks against it. */
	val found: List<FairySoul>,
	/** Surely not found yet. */
	val missing: List<FairySoul>,
	/** Found or not; the ones most likely found already last. */
	val unsure: List<FairySoul>,
	/** How many are still to be found; null while the game's count has to be read, for the first time or again. */
	val left: Int?,
	/** The game's count is over another number of souls than the list has: one of the two is out of date. */
	val outdated: Boolean = false,
	/** How many there are: the game's number where it counts more than the list has. */
	val total: Int = found.size + missing.size + unsure.size,
) {
	/** "78/81", or "3+/81" while only so many are known for sure. */
	val label: String get() = left?.let { "${total - it}/$total" } ?: "${found.size}+/$total"
}

/** Puts together what clicks, the game's counts and other mods' lists say about a profile's souls. Never forgets a soul. Pure. */
internal object SoulLedger {
	/**
	 * The soul of [souls] that hangs where the clicked entity's [box] is: at most [REACH] blocks away and clearly nearer than any
	 * other (two souls in the Hub are 2.4 blocks apart). Null when it is none or cannot be told.
	 */
	fun match(box: AABB, souls: List<FairySoul>): FairySoul? {
		val near = souls.map { it to box.distanceToSqr(Vec3.atCenterOf(it.at)) }.filter { (_, distance) -> distance <= REACH_SQR }.sortedBy { it.second }
		val (nearest, distance) = near.firstOrNull() ?: return null
		val second = near.getOrNull(1)?.second ?: return nearest
		return nearest.takeIf { Math.sqrt(second) - Math.sqrt(distance) >= CLEAR }
	}

	/** Whether [box] is near any of [souls], so that a click on it may have been one on a soul. */
	fun isNear(box: AABB, souls: List<FairySoul>): Boolean = souls.any { box.distanceToSqr(Vec3.atCenterOf(it.at)) <= REACH_SQR }

	/** Notes that [soul] is found; true when that is news. Weaker evidence never replaces stronger. */
	fun found(profile: FairySoulProfile, soul: FairySoul, by: SoulEvidence, now: Long): Boolean {
		val old = profile.found[soul.id]
		// "You found a Fairy Soul!" always counts: until now it was missing, whatever was known before.
		if (old != null && by <= old.by && by != SoulEvidence.CLICK) return false
		profile.found[soul.id] = FoundSoul(by, if (old == null || by == SoulEvidence.CLICK) now else old.foundSince)
		return true
	}

	/** An answer at [now] about a soul that could not be told: the counts of the [islands] it may be on have to be read again. */
	fun stray(profile: FairySoulProfile, islands: Collection<IslandType>, now: Long) {
		for (island in islands) profile.strays[island.name] = now
	}

	/** The [profile] comes from a backup: souls were found since, so its counts have to be read again. */
	fun restored(profile: FairySoulProfile) {
		for (island in profile.counts.keys) profile.strays.putIfAbsent(island, 0L)
	}

	/**
	 * Takes the game's count [found]/[total] of an island with the listed [souls], as it was at [at] (for a menu: when it
	 * opened); true when that is news. For [LAG_MS] after a find a count without it is only behind the chat.
	 */
	fun count(profile: FairySoulProfile, souls: List<FairySoul>, found: Int, total: Int, at: Long): Boolean {
		val island = souls.firstOrNull()?.island?.name ?: return false
		if (total <= 0 || found !in 0..total) return false
		val old = profile.counts[island]
		if (old != null && at < old.at) return false
		val before = old?.let { countNow(profile, souls, it) }
		val justFound = souls.any { soul -> profile.found[soul.id]?.let { it.by == SoulEvidence.CLICK && at - it.foundSince < LAG_MS } == true }
		if (justFound && (before == null || found < before)) return false
		val stray = profile.strays[island]
		if (stray != null && at - stray < LAG_MS && (before == null || found <= before)) return false
		profile.counts[island] = SoulCount(found, total, at)
		profile.strays.remove(island)
		var news = old == null || stray != null || before != found || old.total != total
		// A total from before the list grew says nothing about the new souls.
		if (found == total && total >= souls.size) for (soul in souls) if (soul.id !in profile.found) news = found(profile, soul, SoulEvidence.ISLAND_FULL, at) || news
		return news
	}

	/** What is found, missing and unsure of one island's [souls]. */
	fun status(profile: FairySoulProfile, souls: List<FairySoul>): IslandSouls {
		val (known, rest) = souls.partition { it.id in profile.found }
		val island = souls.firstOrNull()?.island?.name
		val count = profile.counts[island] ?: return IslandSouls(known, emptyList(), rest, null)
		val found = countNow(profile, souls, count)
		val left = count.total - found
		val outdated = count.total != souls.size
		val total = maxOf(count.total, souls.size)
		return when {
			left == 0 && count.total >= souls.size -> IslandSouls(souls, emptyList(), emptyList(), 0, outdated, total)
			island in profile.strays || count.total < souls.size -> IslandSouls(known, emptyList(), rest, null, outdated, total)
			found == 0 -> IslandSouls(emptyList(), souls, emptyList(), left, outdated, total)
			known.size > found -> {
				// Some of the known ones are not found: doubt the weakest evidence first, a whole kind at once.
				val doubtful = LinkedHashSet<FairySoul>()
				for (by in SoulEvidence.entries) if (doubtful.size < known.size - found) known.filterTo(doubtful) { profile.found[it.id]?.by == by }
				IslandSouls(known.filter { it !in doubtful }, emptyList(), rest + doubtful, left, outdated, total)
			}
			known.size == found -> IslandSouls(known, rest, emptyList(), left, outdated, total)
			else -> IslandSouls(known, emptyList(), rest, left, outdated, total)
		}
	}

	/** The game's count with what was found since it was read. */
	private fun countNow(profile: FairySoulProfile, souls: List<FairySoul>, count: SoulCount): Int {
		val since = souls.count { soul -> profile.found[soul.id]?.let { it.by == SoulEvidence.CLICK && it.foundSince > count.at } == true }
		return (count.found + since).coerceAtMost(count.total)
	}

	private const val REACH = 3.0
	private const val REACH_SQR = REACH * REACH

	/** How much nearer than the next soul, in blocks. */
	private const val CLEAR = 1.0

	/** How long the menu and the tab list may be behind the chat. */
	const val LAG_MS = 10_000L
}
