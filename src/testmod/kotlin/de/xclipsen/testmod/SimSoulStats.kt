package de.xclipsen.testmod

import java.util.Locale
import kotlin.math.sqrt

/**
 * What a run of the Auto Fairy Souls bot did, as the server saw it: finds and their times, warps, menu reads, deaths, stalls, and
 * clicks on souls the mod knew to be found ("double visits", the one thing that must never happen). Ticks count from [reset]. Pure.
 */
internal class SimSoulStats {
	private class Tally {
		var clicks = 0
		var answers = 0
		var tooFar = 0
		/** Blocks from the eye to where it hangs, at the nearest. */
		var nearest = Double.MAX_VALUE
	}

	private class Stall(val ticks: Int, val at: String)

	private var start = 0
	private var lastFind = 0
	private val tallies = LinkedHashMap<String, Tally>()
	/** The souls the mod knows to be found, and since when. */
	private val known = HashMap<String, Int>()
	private val findTicks = ArrayList<Int>()
	private val doubles = ArrayList<String>()
	private val unsure = ArrayList<String>()
	private val deaths = ArrayList<String>()
	private val menus = LinkedHashMap<String, Int>()
	private var warps = 0
	private var warpCommands = 0

	private val stalls = ArrayList<Stall>()
	private var anchor: DoubleArray? = null
	private var anchorAt = 0

	val finds: Int get() = findTicks.size
	val doubleVisits: Int get() = doubles.size

	/** A new run at [now], with the souls the mod already [knows]. */
	fun reset(now: Int, knows: Collection<String> = emptySet()) {
		start = now
		lastFind = now
		tallies.clear()
		known.clear()
		knows.forEach { known[it] = Int.MIN_VALUE }
		findTicks.clear()
		doubles.clear()
		unsure.clear()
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
		val since = known[id] ?: return
		if (since == Int.MIN_VALUE || now - since > LATE_TICKS) doubles += "$id after ${seconds(now - start)}"
	}

	fun onTooFar(id: String) {
		tally(id).tooFar++
	}

	/** The answer about [id] reached the player: from now on the mod knows it. */
	fun onAnswer(id: String, found: Boolean, now: Int) {
		tally(id).answers++
		if (found) {
			findTicks += now - lastFind
			lastFind = now
		} else if (id !in known) {
			unsure += id
		}
		known.putIfAbsent(id, now)
	}

	fun onMenu(title: String) {
		menus.merge(title, 1, Int::plus)
	}

	fun onWarp(command: Boolean) {
		if (command) warpCommands++ else warps++
	}

	fun onDeath(id: String?, now: Int) {
		deaths += "${id ?: "on the way"} after ${seconds(now - start)}"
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

	/** Why the run is no good, empty when it is; [botRan] false when there was no bot to start. */
	fun failures(botRan: Boolean): List<String> = buildList {
		if (!botRan) add("no bot ran")
		if (doubles.isNotEmpty()) add("${doubles.size} known souls visited again")
	}

	/** The report, one line each; [before] souls were found at the start of [ids], [missing] are still to be found. */
	fun report(now: Int, ids: List<String>, before: Int, missing: List<String>): List<String> = buildList {
		anchor?.let { endStall(now, it) }
		anchor = null
		add("souls: ${ids.size - missing.size} of ${ids.size} found ($before before the start, $finds now), ${missing.size} left")
		val each = if (findTicks.isEmpty()) "no find" else "${seconds((lastFind - start) / finds)} per soul, fastest ${seconds(findTicks.min())}, slowest ${seconds(findTicks.max())}"
		add("time: ${seconds(now - start)}, $each")
		add("ways: $warps warps, $warpCommands /warp, ${deaths.size} deaths${list(deaths)}")
		add("menus: ${if (menus.isEmpty()) "none" else menus.entries.joinToString { "${it.key} ${it.value}" }}")
		add("stalls: ${stalls.size}, ${seconds(stalls.sumOf { it.ticks })} in all${list(stalls.sortedByDescending { it.ticks }.take(LISTED).map { "${seconds(it.ticks)} at ${it.at}" })}")
		add("unsure: ${unsure.size} visited that were found and not known to the mod${list(unsure)}")
		add("double: ${doubles.size} known to be found and clicked again${list(doubles)}")
		for (id in missing) add("left $id: ${why(tallies[id])}")
	}

	private fun why(tally: Tally?): String = when {
		tally == null || tally.nearest == Double.MAX_VALUE -> "never near"
		tally.clicks > 0 -> "${tally.clicks} clicks, not enough"
		tally.tooFar > 0 -> "${tally.tooFar} clicks from too far away"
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
		private const val LISTED = 8

		fun distance(dx: Double, dy: Double, dz: Double): Double = sqrt(dx * dx + dy * dy + dz * dz)
	}
}
