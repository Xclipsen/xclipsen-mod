package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.automation.safety.BotScreenPolicy
import de.xclipsen.ircbridge.debug.DebugUploadChannel
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.util.UUID

/** What a run has brought so far: [count] of [unit] (one of it, e.g. "commission") and the coins, where the macro measures them. */
internal data class MacroProgress(val count: Long, val unit: String, val profit: Double? = null) {
	operator fun plus(other: MacroProgress?): MacroProgress = when {
		other == null -> this
		profit == null && other.profit == null -> copy(count = count + other.count)
		else -> copy(count = count + other.count, profit = (profit ?: 0.0) + (other.profit ?: 0.0))
	}

	/** What came on top of [base]. */
	operator fun minus(base: MacroProgress?): MacroProgress =
		if (base == null) this else copy(count = count - base.count, profit = profit?.minus(base.profit ?: 0.0))

	/** "9 commissions", "1 kill". */
	fun countText(): String = "${TrackerFormat.count(count)} ${if (count == 1L) unit else "${unit}s"}"
}

/** One finished run of a macro; times are epoch milliseconds, and [activeMs] leaves out the time it waited for an open screen. */
class MacroRun {
	@JvmField var id: String = ""
	@JvmField var macro: String = ""
	@JvmField var island: String = ""
	@JvmField var startedAt: Long = 0L
	@JvmField var endedAt: Long = 0L
	@JvmField var activeMs: Long = 0L
	@JvmField var stopReason: String = ""
	@JvmField var modVersion: String = ""
	@JvmField var count: Long? = null
	@JvmField var unit: String? = null
	@JvmField var profit: Double? = null
	/** The mod backend has it, see [PlayerSync]. */
	@JvmField var sent: Boolean = false

	internal fun progress(): MacroProgress? = unit?.let { MacroProgress(count ?: 0L, it, profit) }
}

/** The runs of one Minecraft account as they are on disk, oldest first. */
class MacroRunFile {
	@JvmField var runs: MutableList<MacroRun?>? = mutableListOf()
}

/**
 * Follows the one macro that runs, tick by tick, and keeps the finished runs. A macro that an opened screen stopped can
 * go on with the same run: while `hold` is true its run stays [open] and only its time stands still. Pure.
 */
internal class MacroRunLog(private val limit: Int = 200, private val newId: () -> String = { UUID.randomUUID().toString() }) {
	class Open(val macro: String, val island: String, val startedAt: Long) {
		var running = true
			internal set
		var activeMs = 0L
			internal set
		var stopReason = ""
			internal set
		internal var lastMs = startedAt
		internal var readMs = startedAt
		internal var endedAt = startedAt
		/** What the macro's counters showed when it started or went on: some count for the whole session. */
		private var base: MacroProgress? = null
		private var shown: MacroProgress? = null
		/** What the run had before it was interrupted or the counters were set back. */
		private var before: MacroProgress? = null
		private var since: MacroProgress? = null

		val progress: MacroProgress? get() = since?.plus(before) ?: before

		/** The macro starts or goes on with its counters at [now]. */
		internal fun count(now: MacroProgress?) {
			before = progress
			since = null
			base = now
			shown = now
		}

		/** The counters show [now]; a lower count was set back to zero meanwhile, e.g. by a new tracker session. */
		internal fun read(now: MacroProgress?) {
			now ?: return
			if (now.count < (shown?.count ?: 0L)) count(null)
			shown = now
			since = now - base
		}
	}

	var open: Open? = null
		private set
	private val kept = ArrayList<MacroRun>()
	val runs: List<MacroRun> get() = kept

	fun load(runs: List<MacroRun>) {
		kept.clear()
		runs.filterTo(kept) { it.macro.isNotBlank() && it.activeMs >= 0L }
		trim()
	}

	fun last(macro: String): MacroRun? = kept.lastOrNull { it.macro == macro }

	/**
	 * One tick at [now] with the macro [running] on [island] (null: none). [hold] keeps a stopped run open, [progress] and
	 * [stopReason] ask a macro by its id. Returns the run that ended with this tick, if it was long enough to keep.
	 */
	fun tick(now: Long, running: String?, island: String, hold: Boolean, progress: (String) -> MacroProgress?, stopReason: (String) -> String): MacroRun? {
		val current = open
		if (current != null && running == current.macro) {
			if (current.running) {
				current.activeMs += (now - current.lastMs).coerceIn(0L, MAX_STEP_MS)
			} else {
				current.running = true
				current.count(progress(running))
				current.readMs = now
			}
			current.lastMs = now
			if (now - current.readMs >= READ_EVERY_MS) {
				current.readMs = now
				current.read(progress(running))
			}
			return null
		}
		var ended: MacroRun? = null
		if (current != null) {
			if (current.running) {
				current.running = false
				current.endedAt = now
				current.stopReason = stopReason(current.macro)
				current.read(progress(current.macro))
			}
			if (running == null && hold) return null
			ended = finish()
		}
		if (running != null) open = Open(running, island, now).also { it.count(progress(running)) }
		return ended
	}

	/** Ends the open run, if there is one; the macro itself is stopped by then. */
	fun finish(): MacroRun? {
		val run = open ?: return null
		open = null
		if (run.activeMs < MIN_RUN_MS) return null
		return MacroRun().also {
			it.id = newId()
			it.macro = run.macro
			it.island = run.island
			it.startedAt = run.startedAt
			it.endedAt = if (run.running) run.lastMs else run.endedAt
			it.activeMs = run.activeMs
			it.stopReason = run.stopReason
			run.progress?.let { progress ->
				it.count = progress.count
				it.unit = progress.unit
				it.profit = progress.profit
			}
			kept += it
			trim()
		}
	}

	private fun trim() {
		if (kept.size > limit) kept.subList(0, kept.size - limit).clear()
	}

	private companion object {
		/** A longer gap between two ticks is the game standing still, not a macro working. */
		const val MAX_STEP_MS = 1_000L
		const val READ_EVERY_MS = 1_000L
		/** A start that fails right away is no run. */
		const val MIN_RUN_MS = 10_000L
	}
}

/**
 * The runs of the macros of [MacroLauncher]: what the Macros window shows as running, interrupted and last run. Kept per
 * Minecraft account in `config/Xclipsen/runs/<uuid>.json`. Client thread.
 */
internal object MacroRuns {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/macros")
	private val store = TrackerFileStore(MacroRunFile::class.java, LOGGER, "xclipsen-macro-runs-save", "macro runs")
	private val log = MacroRunLog()
	private var profileId: UUID? = null

	val open: MacroRunLog.Open? get() = log.open

	fun last(macro: LauncherMacro): MacroRun? = log.last(macro.id)

	/** The oldest runs the mod backend does not have, at most [limit]. */
	fun unsent(limit: Int): List<MacroRun> = log.runs.asSequence().filter { !it.sent }.take(limit).toList()

	fun unsentCount(): Int = log.runs.count { !it.sent }

	fun markSent(ids: Collection<String>) {
		log.runs.forEach { if (it.id in ids) it.sent = true }
		saveAll()
	}

	/** The macro an opened screen has stopped and that may go on, until the player is back in the game. */
	fun interrupted(): LauncherMacro? =
		log.open?.takeIf { !it.running && it.stopReason == BotScreenPolicy.OWN_SCREEN }?.let { macro(it.macro) }

	/** [pending]: the macro that is about to start, so its interrupted run goes on. */
	fun onTick(client: Minecraft, pending: LauncherMacro?) {
		ensureProfile(client)
		val current = log.open?.let { macro(it.macro) }
		val running = current?.takeIf { it.isRunning() } ?: MacroLauncher.macros.firstOrNull { it.isRunning() }
		if (running == null && current == null) return
		val island = LocationTracker.currentIsland.takeUnless { it == IslandType.NONE }?.name.orEmpty()
		val hold = current != null && (pending === current || client.gui.screen() != null && wasInterrupted(current))
		val ended = log.tick(
			System.currentTimeMillis(), running?.id, island, hold,
			progress = { macro(it)?.progress?.invoke() },
			stopReason = { macro(it)?.stopReason?.invoke().orEmpty() },
		)
		if (ended != null) save(ended)
	}

	/** The player ends the interrupted run instead of going on with it. */
	fun finish() {
		log.finish()?.let(::save)
	}

	fun shutdown() {
		log.finish()?.let { save(it, sync = true) }
		store.shutdown()
	}

	private fun macro(id: String): LauncherMacro? = MacroLauncher.macros.firstOrNull { it.id == id }

	private fun wasInterrupted(macro: LauncherMacro): Boolean =
		(log.open?.takeIf { !it.running }?.stopReason ?: macro.stopReason()) == BotScreenPolicy.OWN_SCREEN

	private fun save(run: MacroRun, sync: Boolean = false) {
		run.modVersion = DebugUploadChannel.modVersion
		saveAll(sync)
	}

	private fun saveAll(sync: Boolean = false) {
		val path = path(profileId ?: return)
		store.save(path, MacroRunFile().also { it.runs = ArrayList(log.runs) }, sync)
	}

	/** Another account has runs of its own; the old one's open run ends. */
	private fun ensureProfile(client: Minecraft) {
		val id = client.user.profileId
		if (id == profileId) return
		finish()
		profileId = id
		log.load(store.load(path(id))?.runs.orEmpty().filterNotNull())
	}

	private fun path(id: UUID): Path =
		FabricLoader.getInstance().configDir.resolve("Xclipsen").resolve("runs").resolve("$id.json")
}
