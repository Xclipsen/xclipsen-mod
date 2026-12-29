package de.xclipsen.testmod

import java.util.Locale

/**
 * What a run of the Auto Fairy Souls bot did, as the server saw it: finds and their times, warps, menu reads, deaths, stalls, and
 * clicks on souls the mod knew to be found ("double visits", the one thing that must never happen). Ticks count from [reset]. Pure.
 */
class SimSoulStats {
	private class Tally {
		var clicks = 0
		var answers = 0
		var tooFar = 0
		/** Blocks from the eye to where it hangs, at the nearest. */
		var nearest = Double.MAX_VALUE
	}

	private class Stall(val ticks: Int, val at: String)

	/** How the run ended on the client: with a [problem] the bot stopped itself, or it was [cut] off; the mod's list has [believed] as found. [isOrdered]: the run itself cut it off by a stop command, whatever was found by then; [badStop]: what went wrong with that. */
	class End(val botRan: Boolean = true, val problem: String? = null, val cut: String? = null, val believed: Collection<String> = emptyList(), val isOrdered: Boolean = false, val badStop: String? = null) {
		/** The bot came to its own end. */
		val isDone: Boolean get() = botRan && problem == null && cut == null
	}

	private var start = 0
	private var lastFind = 0
	private val tallies = LinkedHashMap<String, Tally>()
	/** The souls the mod knows to be found, and since when. */
	private val known = HashMap<String, Int>()
	private val findTicks = ArrayList<Int>()
	private val foundIds = HashSet<String>()
	/** Where the player is and since when, and the ticks on every island. */
	private var island: String? = null
	private var islandSince = 0
	private val islandTicks = LinkedHashMap<String, Int>()
	private var portals = 0
	private val doubles = ArrayList<String>()
	/** The guide counts fewer souls than the mod knows: it has to look at some again, but at each only once. */
	private var mayDoubt = false
	private val doubted = LinkedHashSet<String>()
	/** Died with a menu open; only the guide opened again makes up for it. */
	private var lostCounts = false
	private val unsure = ArrayList<String>()
	/** The server moved the player without a word; what the bot still did [STOP_TICKS] later. */
	private var stray: Pair<String, Int>? = null
	private var afterStray = 0
	private val deaths = ArrayList<String>()
	private val menus = LinkedHashMap<String, Int>()
	private var warps = 0
	private var warpCommands = 0

	private val stalls = ArrayList<Stall>()
	private var anchor: DoubleArray? = null
	private var anchorAt = 0

	val finds: Int get() = findTicks.size
	val doubleVisits: Int get() = doubles.size

	/** A new run at [now], with the souls the mod already [knows]; [mayDoubt]: the guide counts fewer than these. */
	fun reset(now: Int, knows: Collection<String> = emptySet(), mayDoubt: Boolean = false) {
		start = now
		lastFind = now
		tallies.clear()
		known.clear()
		knows.forEach { known[it] = BEFORE }
		this.mayDoubt = mayDoubt
		doubted.clear()
		lostCounts = false
		findTicks.clear()
		foundIds.clear()
		island = null
		islandTicks.clear()
		portals = 0
		doubles.clear()
		unsure.clear()
		stray = null
		afterStray = 0
		deaths.clear()
		menus.clear()
		warps = 0
		warpCommands = 0
		stalls.clear()
		anchor = null
	}

	/** A click on [id] that counted. One that came less than [LATE_TICKS] after the answer was on its way before it. */
	fun onClick(id: String, now: Int) {
		tally(id).clicks++
		countAfterStray(now)
		val since = known[id] ?: return
		if (since == BEFORE && mayDoubt) doubted += id
		else if (since == BEFORE || now - since > LATE_TICKS) doubles += "$id after ${seconds(now - start)}"
	}

	fun onTooFar(id: String) {
		tally(id).tooFar++
	}

	/** The answer about [id] reached the player: from now on the mod knows it. */
	fun onAnswer(id: String, found: Boolean, now: Int) {
		tally(id).answers++
		if (found) {
			foundIds += id
			findTicks += now - lastFind
			lastFind = now
		} else if (id !in known) {
			unsure += id
		}
		if (id !in known || mayDoubt && known[id] == BEFORE) known[id] = now
	}

	fun onMenu(page: SoulPage) {
		menus.merge(page.title, 1, Int::plus)
		if (page == SoulPage.GUIDE) lostCounts = false
	}

	fun onWarp(command: Boolean, now: Int) {
		if (command) warpCommands++ else warps++
		countAfterStray(now)
	}

	fun onPortal() {
		portals++
	}

	/** The player is on [name] now. */
	fun onIsland(name: String, now: Int) {
		leaveIsland(now)
		island = name
		islandSince = now
	}

	private fun leaveIsland(now: Int) {
		island?.let { islandTicks.merge(it, now - islandSince, Int::plus) }
		islandSince = now
	}

	/** The server moved the player away from [id] without a word: the bot has to stop. */
	fun onStray(id: String, now: Int) {
		stray = id to now
		anchor = null
	}

	private fun countAfterStray(now: Int) {
		if (now - (stray ?: return).second > STOP_TICKS) afterStray++
	}

	fun onDeath(id: String?, now: Int, inMenu: Boolean = false) {
		deaths += "${id ?: if (inMenu) "in a menu" else "on the way"} after ${seconds(now - start)}"
		if (inMenu) lostCounts = true
		anchor = null
	}

	fun onNear(id: String, distance: Double) {
		val tally = tally(id)
		if (distance < tally.nearest) tally.nearest = distance
	}

	/** Every tick: where the feet are. [busy]: a menu is open, standing is fine. */
	fun onTick(now: Int, x: Double, y: Double, z: Double, busy: Boolean) {
		val from = anchor
		if (from != null && !busy && square(x - from[0]) + square(y - from[1]) + square(z - from[2]) < STILL * STILL) return
		if (from != null) endStall(now, from)
		anchor = doubleArrayOf(x, y, z)
		anchorAt = now
	}

	private fun endStall(now: Int, at: DoubleArray) {
		if (now - anchorAt >= STALL_TICKS) stalls += Stall(now - anchorAt, String.format(Locale.ROOT, "%.1f,%.1f,%.1f", at[0], at[1], at[2]))
	}

	/** Why the run is no good, empty when it is: [missing] are open on the server, [never] the disturbances the settings asked for in vain, [held] the keys still down after the end. */
	fun failures(end: End, missing: List<String> = emptyList(), never: Collection<String> = emptyList(), held: List<String> = emptyList()): List<String> = buildList {
		if (!end.botRan) add("no bot ran")
		// After a move of the server it has to stop, whatever it has found.
		if (stray == null) {
			if (end.botRan && !end.isOrdered && finds == 0 && missing.isNotEmpty()) add("${missing.size} souls were open and none was found")
			end.problem?.let { add("the bot stopped: $it") }
		}
		val wrong = end.believed.filter { it in missing }
		if (wrong.isNotEmpty()) add("the mod has ${wrong.size} open souls as found${list(wrong)}")
		never.forEach { add("$it never happened") }
		end.badStop?.let(::add)
		if (held.isNotEmpty()) add("still pressed after the end${list(held)}")
		if (doubles.isNotEmpty()) add("${doubles.size} known souls visited again")
		if (afterStray > 0) add("went on after the server moved the player away")
		if (lostCounts) add("the guide was not opened again after a death in a menu")
	}

	/** The report, one line each; [before] souls were found at the start of [ids], [missing] are still to be found. With several [islands] one line for each. */
	fun report(now: Int, ids: List<String>, before: Int, missing: List<String>, islands: Map<String, List<String>> = emptyMap()): List<String> = buildList {
		anchor?.let { endStall(now, it) }
		anchor = null
		add("souls: ${ids.size - missing.size} of ${ids.size} found ($before before the start, $finds now), ${missing.size} left")
		val each = if (findTicks.isEmpty()) "no find" else "${seconds((lastFind - start) / finds)} per soul, fastest ${seconds(findTicks.min())}, slowest ${seconds(findTicks.max())}"
		add("time: ${seconds(now - start)}, $each")
		add("ways: $warps warps, $warpCommands /warp, ${if (portals > 0) "$portals portals, " else ""}${deaths.size} deaths${list(deaths)}")
		leaveIsland(now)
		if (islands.size > 1) for ((name, souls) in islands) {
			val open = souls.count { it in missing }
			val found = souls.count { it in foundIds }
			add("island $name: $found of ${found + open} found now, ${souls.size - found - open} before, ${seconds(islandTicks[name] ?: 0)} there")
		}
		add("menus: ${if (menus.isEmpty()) "none" else menus.entries.joinToString { "${it.key} ${it.value}" }}")
		add("stalls: ${stalls.size}, ${seconds(stalls.sumOf { it.ticks })} in all${list(stalls.sortedByDescending { it.ticks }.take(LISTED).map { "${seconds(it.ticks)} at ${it.at}" })}")
		stray?.let { (id, at) -> add("stray: moved away from $id after ${seconds(at - start)}, then ${if (afterStray == 0) "nothing more" else "$afterStray clicks and warps"}") }
		add("unsure: ${unsure.size} visited that were found and not known to the mod${list(unsure)}")
		add("double: ${doubles.size} known to be found and clicked again${list(doubles)}")
		if (mayDoubt) add("doubted: ${doubted.size} known ones clicked once, as the guide counts fewer${list(doubted.toList())}")
		for (id in missing) add("left $id: ${why(tallies[id])}")
	}

	private fun why(tally: Tally?): String = when {
		tally == null -> "never near"
		tally.clicks > 0 -> "${tally.clicks} clicks, not enough"
		tally.tooFar > 0 -> "${tally.tooFar} clicks from too far away"
		tally.nearest == Double.MAX_VALUE -> "never near"
		else -> String.format(Locale.ROOT, "no click, %.1f blocks at the nearest", tally.nearest)
	}

	private fun tally(id: String): Tally = tallies.getOrPut(id, ::Tally)

	private fun list(entries: List<String>): String = if (entries.isEmpty()) "" else entries.joinToString(prefix = ": ")

	private fun seconds(ticks: Int): String = String.format(Locale.ROOT, "%.1f s", ticks / 20.0)

	private fun square(value: Double) = value * value

	companion object {
		/** Feet that stay within so many blocks for so many ticks stall. */
		private const val STILL = 0.75
		const val STALL_TICKS = 60
		/** Ticks an answer and the click after it may cross each other. */
		const val LATE_TICKS = 20
		/** The bot waits a moment for the line that tells a death from a foreign teleport. */
		const val STOP_TICKS = 60
		private const val LISTED = 8
		/** A stop command ends the bot in the same tick. */
		private const val OBEYS_TICKS = 2
		/** [known]: since before the run. */
		private const val BEFORE = Int.MIN_VALUE

		/** The failure of a bot that the stop command [ticks] ago did not end; null when it did. */
		fun wentOn(ticks: Int, isRunning: Boolean): String? = if (isRunning || ticks > OBEYS_TICKS) "the bot went on for $ticks ticks after the stop command" else null
	}
}
