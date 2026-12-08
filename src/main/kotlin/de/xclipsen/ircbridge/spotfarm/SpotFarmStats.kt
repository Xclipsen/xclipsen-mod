package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.DurationText
import java.util.Locale
import java.util.Random

/** Click pacing: a random interval per click for a CPS range. Pure. */
object SpotFarmClicks {
	const val MIN_CPS = 1
	/** One click per client tick at most. */
	const val MAX_CPS = 20

	/** The CPS range from the settings: both within [MIN_CPS]..[MAX_CPS], ordered. */
	fun range(minCps: Int, maxCps: Int): IntRange {
		val low = minCps.coerceIn(MIN_CPS, MAX_CPS)
		val high = maxCps.coerceIn(MIN_CPS, MAX_CPS)
		return minOf(low, high)..maxOf(low, high)
	}

	/** Milliseconds until the next click, uniform between the intervals of the fastest and the slowest CPS. */
	fun intervalMs(minCps: Int, maxCps: Int, random: Random): Long {
		val cps = range(minCps, maxCps)
		val shortest = 1000.0 / cps.last
		val longest = 1000.0 / cps.first
		return (shortest + random.nextDouble() * (longest - shortest)).toLong().coerceAtLeast(MIN_INTERVAL_MS)
	}

	private const val MIN_INTERVAL_MS = 50L
}

/**
 * The farm bot's statistics adapter: the bot reports runs and kills here, the HUD renders [snapshot]. A minimal
 * in-memory session ([SpotFarmSession]) stands behind it for now; the coordinator rewires these calls to the shared
 * loot layer (package `loot`: per-session, per-spot and lifetime counting with persistence per account, coins, drops,
 * prices), so this must not grow into a second statistics system.
 */
object SpotFarmStats {
	/** What the HUD shows of the farm statistics. */
	data class Snapshot(
		val running: Boolean,
		val spotName: String,
		val botTimeMs: Long,
		val kills: Int,
		val killsPerHour: Double?,
		val killsByLabel: List<Pair<String, Int>>,
	)

	private val session = SpotFarmSession()
	private var spotId = ""
	private var spotName = ""

	/** A run starts farming [spotName] ([spotId]). */
	fun onRunStart(spotId: String, spotName: String) {
		this.spotId = spotId
		this.spotName = spotName
		session.start(System.currentTimeMillis())
	}

	fun onRunStop() = session.stop(System.currentTimeMillis())

	/** A kill of a mob of rule [label] was confirmed. */
	fun onKill(label: String) = session.recordKill(label)

	/** Whether the HUD has anything to show: a run since the last reset (allocation-free, asked every frame). */
	fun hasData(): Boolean = session.running || session.runs > 0

	/** Kills of the session (allocation-free, for the HUD's change check). */
	fun kills(): Int = session.kills

	fun snapshot(): Snapshot {
		val now = System.currentTimeMillis()
		return Snapshot(session.running, spotName, session.activeMs(now), session.kills, session.killsPerHour(now), session.killsByLabel())
	}

	/** `/xclipsen spotfarm stats reset confirm`. */
	fun reset() = session.reset(System.currentTimeMillis())
}

/**
 * Session statistics behind [SpotFarmStats]: bot time (only while it runs) and kills in total and per mob label.
 * Pure (time is passed in), so the math is unit tested.
 */
class SpotFarmSession {
	var runs = 0
		private set
	var kills = 0
		private set
	private val killsByLabel = LinkedHashMap<String, Int>()
	private var activeMs = 0L
	private var runStartMs = 0L

	val running: Boolean get() = runStartMs > 0L

	fun start(nowMs: Long) {
		if (running) return
		runs++
		runStartMs = nowMs.coerceAtLeast(1L)
	}

	fun stop(nowMs: Long) {
		if (!running) return
		activeMs += (nowMs - runStartMs).coerceAtLeast(0L)
		runStartMs = 0L
	}

	fun recordKill(label: String) {
		kills++
		killsByLabel[label] = (killsByLabel[label] ?: 0) + 1
	}

	/** Bot time in milliseconds, including the running run. */
	fun activeMs(nowMs: Long): Long = activeMs + if (running) (nowMs - runStartMs).coerceAtLeast(0L) else 0L

	/** Kills per mob label, most kills first. */
	fun killsByLabel(): List<Pair<String, Int>> = killsByLabel.entries.sortedByDescending { it.value }.map { it.key to it.value }

	fun killsPerHour(nowMs: Long): Double? = perHour(kills.toDouble(), activeMs(nowMs))

	fun reset(nowMs: Long) {
		val wasRunning = running
		runs = if (wasRunning) 1 else 0
		kills = 0
		killsByLabel.clear()
		activeMs = 0L
		runStartMs = if (wasRunning) nowMs.coerceAtLeast(1L) else 0L
	}

	companion object {
		/** Rates need this much bot time; below it they would be noise. */
		const val MIN_RATE_MS = 60_000L

		/** [amount] per hour of [activeMs], or null below [MIN_RATE_MS]. */
		fun perHour(amount: Double, activeMs: Long): Double? =
			if (activeMs < MIN_RATE_MS) null else amount * 3_600_000.0 / activeMs

		/** 412, 36.6K, 5.12M, 1.25B. */
		fun compact(value: Double): String {
			val abs = kotlin.math.abs(value)
			return when {
				abs >= 1e9 -> String.format(Locale.ROOT, "%.2fB", value / 1e9)
				abs >= 1e6 -> String.format(Locale.ROOT, "%.2fM", value / 1e6)
				abs >= 1e3 -> String.format(Locale.ROOT, "%.1fK", value / 1e3)
				else -> String.format(Locale.ROOT, "%.0f", value)
			}
		}

		/** A rate for the HUD: "412/h", or "-" while [perHour] is still null. */
		fun rate(value: Double?): String = value?.let { "${compact(it)}/h" } ?: "-"

		fun duration(ms: Long): String = DurationText.format(ms)
	}
}
