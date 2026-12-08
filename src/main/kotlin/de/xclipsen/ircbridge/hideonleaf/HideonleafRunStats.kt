package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.EtherwarpRays
import net.minecraft.core.BlockPos
import java.util.Locale

/**
 * Run statistics of the Hideonleaf bot, fed by hook calls at the bot's existing events plus one [tick] per client
 * tick while it runs (a few array increments, nothing per frame). Two tallies: the current run (reset on every bot
 * start) and the session total (all runs until disconnect or `/xclipsen dev hideonleaf stats reset`).
 *
 * Time is split into phases ([Phase]) by the bot state of each tick. A "kill cycle" is everything from the run start
 * or the previous win to the next win (hops and idle time included), so the per-kill average adds up to the real
 * cost of a kill; per spawn position only the ticks while that shulker was the target are counted.
 *
 * On stop the run summary is written as `[HLDBG t=..] RUN summary ...` lines (always, even with the debug trace off)
 * and a short chat line; the dev command prints the same lines.
 */
object HideonleafRunStats {
	internal enum class Phase(val label: String) {
		TRAVEL("travel"), WAIT("wait"), ESCAPE("escape"), FIGHT("fight"), HOP("hop"), IDLE("idle"),
	}

	private val PHASES = Phase.entries
	private const val MAX_KEYS = 24
	private const val MAX_SPAWNS = 256
	private const val MAX_KILL_SAMPLES = 2000
	private const val SPAWN_LOG_LINES = 15
	private val DIGITS = Regex("\\d+(\\.\\d+)?")

	private class SpawnStat {
		var attempts = 0
		var kills = 0
		val phaseTicks = LongArray(PHASES.size)
	}

	private class Tally {
		var runs = 0
		var ticks = 0L
		var wallMs = 0L
		val phaseTicks = LongArray(PHASES.size)
		var kills = 0
		val killPhaseTicks = LongArray(PHASES.size)
		val killTicks = ArrayList<Int>()
		var fights = 0
		var fightsLost = 0
		/** Clean deflects: the bullet turned back after a click with no hit ([HideonleafDeflects]). */
		var deflects = 0
		/** Levitation starts (bullet hits; also outside the fight state). */
		var hits = 0
		var falls = 0
		var fallbacks = 0
		var escapeClicks = 0
		var escapeLanded = 0
		var escapeRetries = 0
		var plans = 0
		var planPartials = 0
		var planEmpty = 0
		var manaWaits = 0
		var manaWaitTicks = 0L
		var hops = 0
		var skips = 0
		/** Kills whose shard line was awaited, lobby hops held for one, shard lines that never came, observed delays. */
		var rewardsPending = 0
		var rewardWaits = 0
		var rewardTimeouts = 0
		val rewardDelaysMs = ArrayList<Int>()
		val escapeKinds = LinkedHashMap<String, Int>()
		val fallbackReasons = LinkedHashMap<String, Int>()
		val fallStates = LinkedHashMap<String, Int>()
		val lostReasons = LinkedHashMap<String, Int>()
		val skipReasons = LinkedHashMap<String, Int>()
		val hopReasons = LinkedHashMap<String, Int>()
		val stopReasons = LinkedHashMap<String, Int>()
		val spawns = LinkedHashMap<Long, SpawnStat>()
	}

	private var run = Tally()
	private var total = Tally()
	private var running = false
	private var runStartMs = 0L
	private val cycle = LongArray(PHASES.size)
	private var lastTargetCell = EtherwarpRays.NONE
	private var wasLevitating = false
	private var wasWaitingMana = false

	// ── Lifecycle ──────────────────────────────────────────────────────

	internal fun onStart() {
		run = Tally()
		run.runs = 1
		total.runs++
		running = true
		runStartMs = System.currentTimeMillis()
		cycle.fill(0)
		lastTargetCell = EtherwarpRays.NONE
		wasLevitating = false
		wasWaitingMana = false
	}

	/** Bot stop: closes the run, logs its summary and returns the short chat line. */
	internal fun onStop(reason: String): String {
		if (!running) return chatLine(run)
		running = false
		val elapsed = System.currentTimeMillis() - runStartMs
		run.wallMs = elapsed
		total.wallMs += elapsed
		val key = reasonKey(reason)
		count(run.stopReasons, key)
		count(total.stopReasons, key)
		summaryLines(run, "run").forEach { HideonleafDebug.write("RUN summary $it") }
		if (total.runs > 1) summaryLines(total, "total").forEach { HideonleafDebug.write("RUN summary $it") }
		return chatLine(run)
	}

	/** Disconnect: the session total ends (the bot itself was already stopped). */
	fun onDisconnect() {
		if (total.runs > 0) HideonleafDebug.write("RUN session ended by disconnect after ${total.runs} runs, ${total.kills} kills")
		total = Tally()
	}

	/** Once per client tick while the bot runs, with the phase of the current bot state. */
	internal fun tick(phase: Phase, levitating: Boolean, waitingMana: Boolean, targetCell: Long) {
		if (!running) return
		val index = phase.ordinal
		run.ticks++
		total.ticks++
		run.phaseTicks[index]++
		total.phaseTicks[index]++
		cycle[index]++
		if (targetCell != EtherwarpRays.NONE) {
			val newAttempt = targetCell != lastTargetCell
			for (tally in tallies()) {
				val spawn = spawn(tally, targetCell) ?: continue
				if (newAttempt) spawn.attempts++
				spawn.phaseTicks[index]++
			}
		}
		lastTargetCell = targetCell
		if (levitating && !wasLevitating) {
			both { it.hits++ }
			HideonleafProfitTracker.onHit()
		}
		wasLevitating = levitating
		if (waitingMana) {
			if (!wasWaitingMana) both { it.manaWaits++ }
			both { it.manaWaitTicks++ }
		}
		wasWaitingMana = waitingMana
	}

	// ── Events ─────────────────────────────────────────────────────────

	/** A fight began; [continuation] = the same shulker's fight resumed (not counted again). */
	internal fun onFightStart(continuation: Boolean) {
		if (!continuation) both { it.fights++ }
	}

	/** A clean deflect ([HideonleafDeflects.Kind.DEFLECT]). */
	internal fun onDeflect() = both { it.deflects++ }

	internal fun onFightFallback(reason: String) {
		val key = reasonKey(reason)
		both {
			it.fallbacks++
			count(it.fallbackReasons, key)
		}
	}

	/** End of a fight: a win closes the kill cycle (also for the spawn at [targetCell]). */
	internal fun onFightEnd(won: Boolean, reason: String, targetCell: Long) {
		if (!running) return
		if (!won) {
			val key = reasonKey(reason.ifEmpty { "abandoned" })
			both {
				it.fightsLost++
				count(it.lostReasons, key)
			}
			return
		}
		val cycleTicks = cycle.sum().toInt()
		for (tally in tallies()) {
			tally.kills++
			for (index in cycle.indices) tally.killPhaseTicks[index] += cycle[index]
			if (tally.killTicks.size < MAX_KILL_SAMPLES) tally.killTicks += cycleTicks
			if (targetCell != EtherwarpRays.NONE) spawn(tally, targetCell)?.let { it.kills++ }
		}
		cycle.fill(0)
	}

	internal fun onFall(state: String) {
		both {
			it.falls++
			count(it.fallStates, state)
		}
	}

	/** Escape click with its kind (AOTV/ETHER) and landing band. */
	internal fun onEscapeClick(ether: Boolean, band: String) {
		val key = "${if (ether) "ETHER" else "AOTV"}/$band"
		both {
			it.escapeClicks++
			count(it.escapeKinds, key)
		}
	}

	internal fun onEscapeLanded() = both { it.escapeLanded++ }

	internal fun onEscapeRetry() = both { it.escapeRetries++ }

	internal fun onPlan(complete: Boolean, empty: Boolean) {
		both {
			it.plans++
			if (empty) it.planEmpty++ else if (!complete) it.planPartials++
		}
	}

	internal fun onSkip(reason: String) {
		val key = reasonKey(reason)
		both {
			it.skips++
			count(it.skipReasons, key)
		}
	}

	internal fun onRewardPending() = both { it.rewardsPending++ }

	internal fun onRewardWait() = both { it.rewardWaits++ }

	internal fun onRewardTimeout() = both { it.rewardTimeouts++ }

	/** A shard line [delayMs] after its kill was registered. */
	internal fun onRewardCaught(delayMs: Long) {
		val delay = delayMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
		both { if (it.rewardDelaysMs.size < MAX_KILL_SAMPLES) it.rewardDelaysMs.add(delay) }
	}

	internal fun onHop(reason: String) {
		val key = reasonKey(reason)
		both {
			it.hops++
			count(it.hopReasons, key)
		}
	}

	// ── Output ─────────────────────────────────────────────────────────

	/** Summary of the current (or last) run, or of the session total. */
	fun summaryLines(total: Boolean): List<String> =
		if (total) summaryLines(this.total, "total") else summaryLines(snapshotRun(), "run")

	fun hasData(): Boolean = total.runs > 0

	fun reset() {
		run = Tally()
		total = Tally()
		cycle.fill(0)
		if (running) {
			run.runs = 1
			total.runs = 1
			runStartMs = System.currentTimeMillis()
		}
	}

	/** The running run with its wall time so far. */
	private fun snapshotRun(): Tally {
		if (running) run.wallMs = System.currentTimeMillis() - runStartMs
		return run
	}

	private fun chatLine(tally: Tally): String =
		"run: ${tally.kills} kills in ${clock(tally.wallMs)} (${perHour(tally)}/h), ${tally.deflects} deflects, ${tally.hits} hits, ${tally.falls} falls, " +
			"${tally.fallbacks} fallbacks, ${tally.hops} hops - /xclipsen dev hideonleaf stats"

	private fun summaryLines(tally: Tally, label: String): List<String> {
		val lines = ArrayList<String>()
		lines += "$label runs=${tally.runs} time=${clock(tally.wallMs)} (${tally.ticks}t) kills=${tally.kills} kills/h=${perHour(tally)} " +
			"fights=${tally.fights} lost=${tally.fightsLost} deflects=${tally.deflects} hits=${tally.hits} falls=${tally.falls} fallbacks=${tally.fallbacks} " +
			"hops=${tally.hops} skips=${tally.skips}"
		lines += "$label phases ${phaseText(tally.phaseTicks, tally.ticks)}"
		if (tally.kills > 0) {
			val sorted = tally.killTicks.sorted()
			lines += "$label per kill avg ${seconds(tally.killPhaseTicks.sum().toDouble() / tally.kills)}: " +
				PHASES.joinToString(" ") { "${it.label}=${seconds(tally.killPhaseTicks[it.ordinal].toDouble() / tally.kills)}" } +
				if (sorted.isEmpty()) "" else " | min/med/max ${seconds(sorted.first().toDouble())}/${seconds(median(sorted))}/${seconds(sorted.last().toDouble())}"
		}
		lines += "$label escape clicks=${tally.escapeClicks} landed=${tally.escapeLanded} retries=${tally.escapeRetries} kinds=${mapText(tally.escapeKinds)}"
		if (tally.rewardsPending > 0) {
			val delays = tally.rewardDelaysMs.sorted()
			lines += "$label rewards pending=${tally.rewardsPending} heldHops=${tally.rewardWaits} timeouts=${tally.rewardTimeouts} " +
				"shardDelay=${if (delays.isEmpty()) "n/a" else "${delays.first()}/${median(delays).toInt()}/${delays.last()} ms (min/med/max of ${delays.size})"}"
		}
		lines += "$label plans=${tally.plans} partial=${tally.planPartials} empty=${tally.planEmpty} manaWaits=${tally.manaWaits} (${seconds(tally.manaWaitTicks.toDouble())})"
		if (tally.fallbacks > 0) lines += "$label fallbacks: ${mapText(tally.fallbackReasons)}"
		if (tally.falls > 0) lines += "$label falls by state: ${mapText(tally.fallStates)}"
		if (tally.fightsLost > 0) lines += "$label lost fights: ${mapText(tally.lostReasons)}"
		if (tally.skips > 0) lines += "$label skips: ${mapText(tally.skipReasons)}"
		if (tally.hops > 0) lines += "$label hops: ${mapText(tally.hopReasons)}"
		if (tally.stopReasons.isNotEmpty()) lines += "$label stops: ${mapText(tally.stopReasons)}"
		val spawns = tally.spawns.entries.sortedWith(compareByDescending<Map.Entry<Long, SpawnStat>> { it.value.kills }.thenByDescending { it.value.attempts })
		for ((cell, spawn) in spawns.take(SPAWN_LOG_LINES)) {
			val ticks = spawn.phaseTicks.sum()
			val per = if (spawn.kills > 0) spawn.kills.toDouble() else 1.0
			lines += "$label spawn [${BlockPos.getX(cell)},${BlockPos.getY(cell)},${BlockPos.getZ(cell)}] kills=${spawn.kills} tries=${spawn.attempts} " +
				"${if (spawn.kills > 0) "per kill" else "spent"} ${seconds(ticks / per)}: " +
				PHASES.filter { spawn.phaseTicks[it.ordinal] > 0 }.joinToString(" ") { "${it.label}=${seconds(spawn.phaseTicks[it.ordinal] / per)}" }
		}
		if (spawns.size > SPAWN_LOG_LINES) lines += "$label ... ${spawns.size - SPAWN_LOG_LINES} more spawn positions"
		return lines
	}

	private fun phaseText(phaseTicks: LongArray, ticks: Long): String =
		PHASES.joinToString(" ") {
			val value = phaseTicks[it.ordinal]
			"${it.label}=${seconds(value.toDouble())}(${if (ticks > 0) value * 100 / ticks else 0}%)"
		}

	private fun mapText(map: Map<String, Int>): String =
		if (map.isEmpty()) "none" else map.entries.sortedByDescending { it.value }.joinToString(", ") { "${it.key}=${it.value}" }

	private fun perHour(tally: Tally): String =
		if (tally.wallMs < 1000) "n/a" else String.format(Locale.ROOT, "%.1f", tally.kills * 3_600_000.0 / tally.wallMs)

	private fun seconds(ticks: Double): String = String.format(Locale.ROOT, "%.1fs", ticks / 20.0)

	private fun clock(ms: Long): String {
		val totalSeconds = ms / 1000
		return if (totalSeconds >= 3600) "${totalSeconds / 3600}h${(totalSeconds % 3600) / 60}m" else "${totalSeconds / 60}m${totalSeconds % 60}s"
	}

	private fun median(sorted: List<Int>): Double =
		if (sorted.size % 2 == 1) sorted[sorted.size / 2].toDouble() else (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0

	// ── Helpers ────────────────────────────────────────────────────────

	private fun tallies(): Array<Tally> = arrayOf(run, total)

	private inline fun both(action: (Tally) -> Unit) {
		if (!running) return
		action(run)
		action(total)
	}

	private fun spawn(tally: Tally, cell: Long): SpawnStat? =
		tally.spawns[cell] ?: if (tally.spawns.size >= MAX_SPAWNS) null else SpawnStat().also { tally.spawns[cell] = it }

	/** Bounded counter keyed by a reason with its numbers replaced by `#`, so "within 12t" and "within 14t" merge. */
	private fun count(map: LinkedHashMap<String, Int>, key: String) {
		val bounded = if (map.size >= MAX_KEYS && key !in map) "other" else key
		map[bounded] = (map[bounded] ?: 0) + 1
	}

	private fun reasonKey(reason: String): String = DIGITS.replace(reason, "#").take(80)
}
