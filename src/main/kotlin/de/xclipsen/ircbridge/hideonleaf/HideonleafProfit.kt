package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.TrackerCounts

import de.xclipsen.ircbridge.TrackerFormat

/**
 * Pure parts of the Hideonleaf macro profit tracker ([HideonleafProfitTracker]): chat and action-bar parsing, the
 * bot-time clock and the rate maths. Nothing here touches Minecraft, so it is unit tested.
 */
internal object HideonleafProfitChat {
	private val CAUGHT = Regex("^You caught (?:x(\\d{1,5}) |an? )?Hideonleaf Shards?!?$")
	private val HUNTING_XP = Regex("\\+(\\d[\\d,]*(?:\\.\\d+)?) Hunting \\(([^)]{1,40})\\)")
	private val FORMATTING = Regex("§.")
	private val WHITESPACE = Regex("\\s+")

	/** Shards of a "You caught x3 Hideonleaf Shards!" / "You caught a Hideonleaf Shard!" line, else null. */
	fun caughtShards(raw: String): Int? {
		val match = CAUGHT.matchEntire(clean(raw)) ?: return null
		val amount = match.groupValues[1].ifEmpty { "1" }.toIntOrNull() ?: return null
		return amount.takeIf { it > 0 }
	}

	/**
	 * The Hunting XP gain shown in the action bar ("+851.2 Hunting (58.72%)"), else null. [HuntingXp.key] is the whole
	 * gain text: the action bar repeats it for a few seconds, and the progress in brackets changes with every new gain.
	 */
	fun huntingXp(raw: String): HuntingXp? {
		val match = HUNTING_XP.find(clean(raw)) ?: return null
		val xp = match.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
		if (!xp.isFinite() || xp <= 0.0) return null
		return HuntingXp(xp, match.value)
	}

	private fun clean(raw: String): String = FORMATTING.replace(raw, "").replace(WHITESPACE, " ").trim()

	data class HuntingXp(val xp: Double, val key: String)
}

/** Counters of one tally (this launch's session or the persisted lifetime); Gson writes the lifetime as is. */
class HideonleafProfitTotals {
	@JvmField var shards: Long = 0L
	@JvmField var kills: Long = 0L
	@JvmField var hits: Long = 0L
	@JvmField var huntingXp: Double = 0.0
	/** Bot running time only: stopped time never counts. */
	@JvmField var activeMs: Long = 0L
	@JvmField var runs: Long = 0L

	fun sanitized(): HideonleafProfitTotals = HideonleafProfitTotals().also {
		it.shards = shards.coerceAtLeast(0L)
		it.kills = kills.coerceAtLeast(0L)
		it.hits = hits.coerceAtLeast(0L)
		it.huntingXp = huntingXp.takeIf(Double::isFinite)?.coerceAtLeast(0.0) ?: 0.0
		it.activeMs = activeMs.coerceAtLeast(0L)
		it.runs = runs.coerceAtLeast(0L)
	}

	/** The backend shape (`/api/trackers/hideonleaf-profit`): one counter per total. */
	fun toCounts(): TrackerCounts = TrackerCounts().also {
		it.counters["shards"] = shards.toDouble()
		it.counters["kills"] = kills.toDouble()
		it.counters["hits"] = hits.toDouble()
		it.counters["huntingXp"] = huntingXp
		it.counters["activeMs"] = activeMs.toDouble()
		it.counters["runs"] = runs.toDouble()
	}

	companion object {
		fun fromCounts(counts: TrackerCounts): HideonleafProfitTotals = HideonleafProfitTotals().also {
			it.shards = counts.count("shards")
			it.kills = counts.count("kills")
			it.hits = counts.count("hits")
			it.huntingXp = counts.counter("huntingXp")
			it.activeMs = counts.count("activeMs")
			it.runs = counts.count("runs")
		}.sanitized()
	}
}

/**
 * Session of the macro profit tracker: counts shards, kills, hits taken and Hunting XP into this launch's [session] and
 * the [lifetime], with the time only while the bot runs. Events count while the bot runs and up to [LATE_GRACE_MS]
 * after a stop (the shard line of the last kill can arrive after it). All times are passed in, in epoch ms.
 */
internal class HideonleafProfitSession(lifetime: HideonleafProfitTotals = HideonleafProfitTotals()) {
	var session = HideonleafProfitTotals()
		private set
	var lifetime = lifetime.sanitized()
		private set
	var running = false
		private set
	/** Start of the not yet booked running time (the run start or the last [checkpoint]). */
	private var openSinceMs = 0L
	private var runStartMs = 0L
	private var lastStopMs = 0L
	private var lastXpKey: String? = null

	fun start(nowMs: Long) {
		if (running) return
		running = true
		runStartMs = nowMs
		openSinceMs = nowMs
		session.runs++
		lifetime.runs++
	}

	fun stop(nowMs: Long) {
		if (!running) return
		checkpoint(nowMs)
		running = false
		lastStopMs = nowMs
	}

	/** Books the running time so far into both tallies (before saving the lifetime). */
	fun checkpoint(nowMs: Long) {
		if (!running) return
		val elapsed = (nowMs - openSinceMs).coerceAtLeast(0L)
		session.activeMs += elapsed
		lifetime.activeMs += elapsed
		openSinceMs = maxOf(openSinceMs, nowMs)
	}

	fun sessionActiveMs(nowMs: Long): Long = session.activeMs + openMs(nowMs)

	fun lifetimeActiveMs(nowMs: Long): Long = lifetime.activeMs + openMs(nowMs)

	/** Time of the current run, or 0 while stopped. */
	fun currentRunMs(nowMs: Long): Long = if (running) (nowMs - runStartMs).coerceAtLeast(0L) else 0L

	/** Epoch ms of the last stop, 0 before the first. */
	fun lastStopMs(): Long = lastStopMs

	fun acceptsEvents(nowMs: Long): Boolean =
		running || (lastStopMs > 0L && nowMs - lastStopMs in 0L..LATE_GRACE_MS)

	fun onShards(amount: Int, nowMs: Long): Boolean {
		if (amount <= 0 || !acceptsEvents(nowMs)) return false
		session.shards += amount
		lifetime.shards += amount
		return true
	}

	fun onKill(nowMs: Long): Boolean {
		if (!acceptsEvents(nowMs)) return false
		session.kills++
		lifetime.kills++
		return true
	}

	fun onHit(nowMs: Long): Boolean {
		if (!acceptsEvents(nowMs)) return false
		session.hits++
		lifetime.hits++
		return true
	}

	/** One action-bar Hunting XP reading; the same gain text repeated by the action bar counts once. */
	fun onHuntingXp(gain: HideonleafProfitChat.HuntingXp, nowMs: Long): Boolean {
		if (gain.key == lastXpKey) return false
		lastXpKey = gain.key
		if (!acceptsEvents(nowMs)) return false
		session.huntingXp += gain.xp
		lifetime.huntingXp += gain.xp
		return true
	}

	/** World change: the action bar starts fresh. */
	fun onWorldChange() {
		lastXpKey = null
	}

	/** Clears this launch's session; the lifetime stays. A running bot starts a new run now. */
	fun resetSession(nowMs: Long) {
		checkpoint(nowMs)
		session = HideonleafProfitTotals()
		if (running) {
			session.runs = 1
			runStartMs = nowMs
		}
		lastStopMs = 0L
	}

	/** Replaces the lifetime (loaded from disk for a new account); time already running is booked from now on. */
	fun adoptLifetime(loaded: HideonleafProfitTotals, nowMs: Long) {
		checkpoint(nowMs)
		lifetime = loaded.sanitized()
	}

	private fun openMs(nowMs: Long): Long = if (running) (nowMs - openSinceMs).coerceAtLeast(0L) else 0L

	companion object {
		const val LATE_GRACE_MS = 15_000L
	}
}

internal object HideonleafProfitMath {
	/** Below this much bot time rates are not shown: one early kill would read as hundreds per hour. */
	const val MIN_RATE_MS = 60_000L

	fun perHour(amount: Double, activeMs: Long): Double? =
		if (activeMs < MIN_RATE_MS) null else amount * 3_600_000.0 / activeMs

	fun perKill(amount: Double, kills: Long): Double? = if (kills <= 0L) null else amount / kills

	fun compact(value: Double): String = TrackerFormat.compact(value)

	fun count(value: Long): String = TrackerFormat.count(value)

	fun duration(ms: Long): String = TrackerFormat.duration(ms)
}
