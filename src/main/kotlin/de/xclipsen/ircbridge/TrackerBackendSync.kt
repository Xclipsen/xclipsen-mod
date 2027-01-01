package de.xclipsen.ircbridge

import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import org.slf4j.Logger
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Lifetime totals in the generic shape the mod backend stores under `/api/trackers/<kind>`: named counters (coins, XP,
 * play counts; whole numbers stay exact up to 2^53) and item counts. Each tracker maps its own totals to and from it.
 */
class TrackerCounts {
	@JvmField var counters: LinkedHashMap<String, Double> = LinkedHashMap()
	@JvmField var items: LinkedHashMap<String, Long> = LinkedHashMap()

	fun counter(key: String): Double = counters[key] ?: 0.0

	fun count(key: String): Long = counter(key).toLong()

	fun item(name: String): Long = items[name] ?: 0L

	fun isEmpty(): Boolean = counters.values.all { it == 0.0 } && items.values.all { it == 0L }

	fun copy(): TrackerCounts = TrackerCounts().also {
		it.counters = LinkedHashMap(counters)
		it.items = LinkedHashMap(items)
	}

	/** Adds [other] into this one and returns it. */
	fun add(other: TrackerCounts): TrackerCounts {
		for ((key, value) in other.counters) counters[key] = counter(key) + value
		for ((name, amount) in other.items) items[name] = item(name) + amount
		return this
	}

	/** Without the items that came to nothing: where items can be taken back, the backend drops those, too. */
	fun withoutEmptyItems(): TrackerCounts = also { items.values.removeAll { it <= 0L } }

	/**
	 * What this has on top of [base], key by key. A key that shrank contributes nothing (totals only grow), except for
	 * [movable] items: those can be taken back or filed under another id.
	 */
	fun growthSince(base: TrackerCounts, movable: (String) -> Boolean = { false }): TrackerCounts = TrackerCounts().also { delta ->
		for ((key, value) in counters) {
			val growth = value - base.counter(key)
			if (growth > 0.0) delta.counters[key] = growth
		}
		for ((name, amount) in items) {
			val growth = amount - base.item(name)
			if (growth > 0L || growth < 0L && movable(name)) delta.items[name] = growth
		}
		for ((name, amount) in base.items) if (amount > 0L && name !in items && movable(name)) delta.items[name] = -amount
	}

	/** The backend's bounds: valid keys and names, finite non-negative values (below zero only [movable] items), at most the record limits. */
	fun sanitized(movable: (String) -> Boolean = { false }): TrackerCounts = TrackerCounts().also { clean ->
		for ((key, value) in counters) {
			if (clean.counters.size >= MAX_COUNTERS) break
			if (COUNTER_KEY.matches(key) && value.isFinite() && value in 0.0..MAX_VALUE) clean.counters[key] = value
		}
		for ((rawName, amount) in items) {
			if (clean.items.size >= MAX_ITEMS) break
			val name = cleanItemName(rawName) ?: continue
			if (amount in (if (movable(name)) -MAX_SAFE_INTEGER else 0L)..MAX_SAFE_INTEGER) clean.items[name] = clean.item(name) + amount
		}
	}

	companion object {
		const val MAX_COUNTERS = 64
		const val MAX_ITEMS = 1024
		/** Items one mutation may carry (backend limit); a larger growth is split over several mutations. */
		const val MAX_ITEMS_PER_MUTATION = 256
		const val MAX_VALUE = 1e15
		const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L
		private const val MAX_ITEM_NAME_LENGTH = 96
		private val COUNTER_KEY = Regex("^[a-z][A-Za-z0-9]{0,47}$")
		private val CONTROL_CHARACTERS = Regex("[\\u0000-\\u001f\\u007f-\\u009f]")

		fun cleanItemName(name: String): String? =
			CONTROL_CHARACTERS.replace(name, "").trim().takeIf { it.isNotEmpty() && it.length <= MAX_ITEM_NAME_LENGTH }
	}
}

/** A mutation not yet confirmed by the backend: an increment of [counts], or a [reset] to zero. */
class TrackerPendingMutation {
	@JvmField var requestId: String = ""
	@JvmField var reset: Boolean = false
	@JvmField var counts: TrackerCounts = TrackerCounts()
	/** Sent at least once: the backend may have applied it, so its payload must never change again. */
	@JvmField var attempted: Boolean = false
}

/** The per-account cache file: the last backend record and the mutations still to send. */
class TrackerSyncFile {
	@JvmField var revision: Long = 0L
	@JvmField var canonical: TrackerCounts = TrackerCounts()
	@JvmField var pending: ArrayList<TrackerPendingMutation> = ArrayList()
}

/**
 * The sync bookkeeping of one tracker and account, free of IO so it is unit tested. The lifetime the tracker shows is
 * the backend's [canonical] record with the [pending] mutations applied on top; [commit] books what the tracker counted
 * since then as a new increment. Increments commute, so a revision mismatch only re-bases the head onto the newer
 * record and sends it again. Items for which [movable] holds may also shrink; the
 * backend must list the kind as one with signed items.
 */
internal class TrackerSyncState(
	file: TrackerSyncFile? = null,
	private val movable: ((String) -> Boolean)? = null,
	private val newRequestId: () -> String = ::randomRequestId,
) {
	private val shrinks: (String) -> Boolean = movable ?: { false }
	var revision: Long = file?.revision?.coerceIn(0L, TrackerCounts.MAX_SAFE_INTEGER) ?: 0L
		private set
	var canonical: TrackerCounts = file?.canonical?.sanitized() ?: TrackerCounts()
		private set
	val pending: MutableList<TrackerPendingMutation> = file?.pending.orEmpty()
		.filter { REQUEST_ID.matches(it.requestId) }
		.onEach { it.counts = if (it.reset) TrackerCounts() else it.counts.sanitized(shrinks) }
		.toMutableList()
	/** The backend answered once since the load: only then are mutations sent (their expected revision is known). */
	var fetched = false
		private set
	/** Request id of the mutation on the wire, if any. */
	var sending: String? = null
		private set
	/**
	 * Earliest time the next mutation goes out once the backend answered the last one: answering books the running time
	 * since the last commit as new growth, so without this pause a running tracker would send again on the next tick.
	 */
	private var sendNotBeforeMs = 0L
	/** The lifetime the tracker was last given or booked: [canonical] with [pending] applied. */
	private var baseline: TrackerCounts = projected()

	fun projected(): TrackerCounts {
		var result = canonical.copy()
		for (mutation in pending) result = if (mutation.reset) TrackerCounts() else applied(result, mutation.counts)
		return result
	}

	private fun applied(totals: TrackerCounts, increment: TrackerCounts): TrackerCounts =
		totals.add(increment).let { if (movable != null) it.withoutEmptyItems() else it }

	/**
	 * Books the growth of [lifetime] since the last commit as an increment: merged into the last pending one while
	 * that was never sent, otherwise a new one. Returns whether anything new was booked.
	 */
	fun commit(lifetime: TrackerCounts): Boolean {
		val growth = lifetime.sanitized().growthSince(baseline, shrinks)
		if (growth.isEmpty()) return false
		val last = pending.lastOrNull()
		if (last != null && !last.reset && !last.attempted && last.counts.items.size + growth.items.size <= TrackerCounts.MAX_ITEMS_PER_MUTATION) {
			last.counts.add(growth)
		} else {
			for (part in splitItems(growth)) pending.add(TrackerPendingMutation().also {
				it.requestId = newRequestId()
				it.counts = part
			})
		}
		applied(baseline, growth)
		return true
	}

	/** Queues a reset to zero; increments never sent are dropped (the reset wipes them anyway). */
	fun reset() {
		pending.removeAll { !it.attempted && it.requestId != sending }
		pending.add(TrackerPendingMutation().also {
			it.requestId = newRequestId()
			it.reset = true
		})
		baseline = TrackerCounts()
	}

	/** Takes the backend's record; returns the lifetime the tracker shows from now on. */
	fun adopt(remoteRevision: Long, remote: TrackerCounts): TrackerCounts {
		revision = remoteRevision
		canonical = remote.sanitized()
		fetched = true
		limitMoves(headToo = false)
		baseline = projected()
		return baseline.copy()
	}

	/** The tracker kept only the items of [lifetime], e.g. because it holds fewer kinds: what it left out was not taken back. */
	fun onShown(lifetime: TrackerCounts) {
		if (movable != null) baseline.items = LinkedHashMap(lifetime.items)
	}

	/** The backend has a newer record and did not apply the head, which may therefore still change. */
	fun onConflict(remoteRevision: Long, remote: TrackerCounts): TrackerCounts {
		onRetry()
		canonical = remote.sanitized()
		limitMoves(headToo = true)
		return adopt(remoteRevision, remote)
	}

	/**
	 * Where the record shrank (a reset on another device), pending moves from one item to another would bring back what
	 * the reset cleared, so they are cut to what is there. A mutation that was sent stays as it is unless [headToo]: the
	 * backend may have applied it.
	 */
	private fun limitMoves(headToo: Boolean) {
		if (movable == null) return
		var totals = canonical.copy()
		for (mutation in pending) {
			if (mutation.reset) totals = TrackerCounts() else {
				if ((headToo || !mutation.attempted) && limitMoves(mutation.counts, totals)) mutation.requestId = newRequestId()
				totals = applied(totals, mutation.counts)
			}
		}
		pending.removeAll { !it.reset && it.counts.isEmpty() }
	}

	/**
	 * Takes back no more than [totals] holds and adds as much less: to the same id under another prefix first, then to
	 * the other items that can move. Returns whether [increment] changed.
	 */
	private fun limitMoves(increment: TrackerCounts, totals: TrackerCounts): Boolean {
		val items = increment.items
		var changed = false
		for (name in items.keys.toList()) {
			var missing = -items.getValue(name) - totals.item(name)
			if (items.getValue(name) >= 0L || missing <= 0L) continue
			changed = true
			items[name] = items.getValue(name) + missing
			val id = name.substringAfter(':')
			for (target in items.keys.filter(shrinks).sortedByDescending { it.substringAfter(':') == id }) {
				val cut = minOf(missing, items.getValue(target)).coerceAtLeast(0L)
				items[target] = items.getValue(target) - cut
				missing -= cut
			}
		}
		if (changed) items.values.removeAll { it == 0L }
		return changed
	}

	/**
	 * The head mutation to send at [nowMs] (marked attempted and on the wire), or null while one is out, none is due or
	 * the pause after the last answered one ([SEND_INTERVAL_MS]) still runs. A reset skips the pause.
	 */
	fun nextToSend(nowMs: Long): TrackerPendingMutation? {
		if (!fetched || sending != null) return null
		val head = pending.firstOrNull() ?: return null
		if (!head.reset && pauseLeftMs(nowMs) > 0L) return null
		head.attempted = true
		sending = head.requestId
		return head
	}

	/** Time left of the pause after the last answered mutation; a clock set back never stretches it past [SEND_INTERVAL_MS]. */
	fun pauseLeftMs(nowMs: Long): Long = (sendNotBeforeMs - nowMs).takeIf { it in 1L..SEND_INTERVAL_MS } ?: 0L

	/** The backend applied the head (now or earlier: a replay, or its id is taken because it was applied before). */
	fun onApplied(requestId: String, remoteRevision: Long, remote: TrackerCounts, nowMs: Long): TrackerCounts {
		sending = null
		sendNotBeforeMs = nowMs + SEND_INTERVAL_MS
		if (pending.firstOrNull()?.requestId == requestId) pending.removeAt(0)
		return adopt(remoteRevision, remote)
	}

	/** The backend refused the head for good (malformed or over its limits): it is dropped. */
	fun onRejected(requestId: String, nowMs: Long) {
		sending = null
		sendNotBeforeMs = nowMs + SEND_INTERVAL_MS
		if (pending.firstOrNull()?.requestId == requestId) pending.removeAt(0)
		baseline = projected()
	}

	/** No usable answer, or a newer record to re-base onto ([adopt] first): the head stays and is sent again. */
	fun onRetry() {
		sending = null
	}

	fun toFile(): TrackerSyncFile = TrackerSyncFile().also { file ->
		file.revision = revision
		file.canonical = canonical.copy()
		file.pending = ArrayList(pending.map { mutation ->
			TrackerPendingMutation().also {
				it.requestId = mutation.requestId
				it.reset = mutation.reset
				it.counts = mutation.counts.copy()
				it.attempted = mutation.attempted
			}
		})
	}

	private fun splitItems(growth: TrackerCounts): List<TrackerCounts> {
		if (growth.items.size <= TrackerCounts.MAX_ITEMS_PER_MUTATION) return listOf(growth)
		val chunks = growth.items.entries.chunked(TrackerCounts.MAX_ITEMS_PER_MUTATION)
		return chunks.mapIndexed { index, chunk ->
			TrackerCounts().also { part ->
				if (index == 0) part.counters = growth.counters
				chunk.forEach { (name, amount) -> part.items[name] = amount }
			}
		}
	}

	companion object {
		/** At most one answered mutation per tracker this often (the backend's `trackers` limit is 120 per minute and account). */
		const val SEND_INTERVAL_MS = 60_000L
		private val REQUEST_ID = Regex("^[A-Za-z0-9_-]{8,128}$")

		fun randomRequestId(): String = UUID.randomUUID().toString().replace("-", "")
	}
}

/**
 * Keeps one profit tracker's lifetime in the mod backend (`/api/trackers/<kind>`), per Minecraft account, so every
 * device of the account shows the same totals. The backend record is the truth: on [load] the tracker gets the cached
 * record plus the unsent mutations, then the backend's record once it answers. What the tracker counts is booked with
 * [commit] and sent one mutation at a time from [tick], at most one per [TrackerSyncState.SEND_INTERVAL_MS]; offline it
 * waits in the cache file (`config/Xclipsen/trackers/<kind>/<uuid>.json`). The old local-only lifetime file is uploaded
 * once as an increment and then renamed to `.migrated`. Items for which [movable] holds can be taken back; the
 * backend must know the kind as one with signed items. Everything runs on the client thread; HTTP runs on a daemon thread.
 *
 * [current] returns the tracker's lifetime now (booking any running time first); [apply] replaces it.
 */
class TrackerBackendSync<T : Any>(
	private val kind: String,
	private val label: String,
	private val logger: Logger,
	private val legacyType: Class<T>,
	private val toCounts: (T) -> TrackerCounts,
	private val fromCounts: (TrackerCounts) -> T,
	private val current: () -> T,
	private val apply: (T) -> Unit,
	private val movable: ((String) -> Boolean)? = null,
) {
	private val store = TrackerFileStore(TrackerSyncFile::class.java, logger, "xclipsen-tracker-$kind-save", "$label sync state")
	private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
		Thread(runnable, "xclipsen-tracker-$kind-sync").apply { isDaemon = true }
	}

	private var profileId: UUID? = null
	private var path: Path? = null
	private var state = TrackerSyncState(movable = movable)
	/** Bumped on every load, so an answer for an earlier account or load is ignored. */
	private var epoch = 0L
	private var fetchInFlight = false
	private var nextAttemptAt = 0L
	private var nextRefreshAt = 0L
	private var failures = 0
	private var lastProblem = "none"

	/**
	 * Switches to account [id] and returns its lifetime as cached; the backend's record follows through [apply].
	 * [legacyPath] is the tracker's old local-only file, uploaded once when no cache file exists yet.
	 */
	fun load(id: UUID, legacyPath: Path): T = load(id) { migrateLegacy(legacyPath) }

	/** The same for a tracker that keeps its own file: [first] is what it counted before there was a cache file, booked once. */
	fun load(id: UUID, first: T?): T = load(id) { if (first != null) commit(first, sync = true) }

	private fun load(id: UUID, startWithoutCache: () -> Unit): T {
		epoch++
		profileId = id
		val cachePath = FabricLoader.getInstance().configDir.resolve("Xclipsen").resolve("trackers").resolve(kind)
			.resolve("${id.toString().lowercase(Locale.ROOT)}.json")
		path = cachePath
		val cached = store.load(cachePath)
		state = try {
			TrackerSyncState(cached, movable)
		} catch (exception: RuntimeException) {
			logger.warn("{} cache {} is malformed; starting from the backend record", label, cachePath, exception)
			TrackerSyncState(movable = movable)
		}
		if (cached == null) startWithoutCache()
		fetchInFlight = false
		nextAttemptAt = 0L
		nextRefreshAt = 0L
		failures = 0
		return shown(state.projected())
	}

	/** [totals] as the tracker holds them from now on. */
	private fun shown(totals: TrackerCounts): T = fromCounts(totals).also { state.onShown(toCounts(it)) }

	/** Books what [lifetime] gained since the last commit and writes the cache (off the client thread unless [sync]). */
	fun commit(lifetime: T, sync: Boolean = false) {
		if (profileId == null) return
		if (state.commit(toCounts(lifetime))) save(sync)
	}

	/** Sets the lifetime back to zero here and, once sent, in the backend (on every device). Returns the new lifetime. */
	fun resetLifetime(): T {
		state.reset()
		save()
		return fromCounts(TrackerCounts())
	}

	/**
	 * Client tick: sends the next pending mutation. While the tracker is [active] (shown or counting) it also fetches the
	 * record after a load and every few minutes; otherwise it fetches only when there is something to send. While it keeps
	 * counting, an increment is nearly always pending and no refresh runs: the answer to that once-a-minute mutation brings
	 * the record instead.
	 */
	fun tick(active: Boolean) {
		val id = profileId ?: return
		val now = System.currentTimeMillis()
		if (fetchInFlight || state.sending != null || now < nextAttemptAt) return
		val bridge = XclipsenIrcBridgeClient.instance?.backendBridge() ?: return
		val generation = ClientSessionLifecycle.snapshot()
		val loadEpoch = epoch
		val fetch = if (!state.fetched) active || state.pending.isNotEmpty() else active && state.pending.isEmpty() && now >= nextRefreshAt
		if (fetch) {
			fetchInFlight = true
			submit {
				val remote = bridge.fetchTracker(kind, generation)
				onClient(loadEpoch, id) {
					fetchInFlight = false
					val counts = remote?.let(::validState)
					if (counts == null) {
						failed(if (remote == null) "no answer" else "invalid record")
						return@onClient
					}
					adopt(remote.revision, counts)
					succeeded()
				}
			}
			return
		}
		val head = state.nextToSend(now) ?: return
		val request = BackendTrackerMutationRequest().also {
			it.requestId = head.requestId
			it.expectedRevision = state.revision
			it.mutation = if (head.reset) {
				BackendTrackerResetMutation()
			} else {
				BackendTrackerIncrementMutation().also { increment ->
					increment.counters = LinkedHashMap(head.counts.counters)
					increment.items = LinkedHashMap(head.counts.items)
				}
			}
		}
		save()
		submit {
			val result = bridge.mutateTracker(kind, request, generation)
			onClient(loadEpoch, id) { handleMutationResult(head.requestId, result) }
		}
	}

	fun statusLine(): String {
		val pause = state.pauseLeftMs(System.currentTimeMillis())
		return "sync[rev=${state.revision} fetched=${state.fetched} pending=${state.pending.size}" +
			"${if (state.sending != null) " sending" else ""}${if (pause > 0L) " next=${(pause + 999) / 1000}s" else ""} " +
			"failures=$failures last=$lastProblem]"
	}

	/** Stops the sync thread; after queued writes drain, the cache is written once more so the newest state wins. */
	fun shutdown() {
		executor.shutdownNow()
		store.shutdown()
		save(sync = true)
	}

	private fun handleMutationResult(requestId: String, result: BackendTrackerMutationResult?) {
		val status = result?.httpStatus ?: -1
		val remote = result?.response?.state
		val counts = remote?.let(::validState)
		when {
			status == 200 && remote != null && counts != null -> {
				commitCurrent()
				apply(shown(state.onApplied(requestId, remote.revision, counts, System.currentTimeMillis())))
				save()
				succeeded()
			}
			// The id is already taken: requestIds are random, so the backend applied this mutation in an earlier attempt.
			status == 409 && result?.response?.error == "requestId already used for a different mutation" && remote != null && counts != null -> {
				commitCurrent()
				apply(shown(state.onApplied(requestId, remote.revision, counts, System.currentTimeMillis())))
				save()
				succeeded()
			}
			status == 409 && remote != null && counts != null -> {
				commitCurrent()
				apply(shown(state.onConflict(remote.revision, counts)))
				save()
				nextAttemptAt = System.currentTimeMillis() + CONFLICT_RETRY_MS
			}
			status == 400 -> {
				logger.warn("Dropping a {} mutation the backend refused (HTTP 400)", label)
				commitCurrent()
				state.onRejected(requestId, System.currentTimeMillis())
				apply(shown(state.projected()))
				save()
				lastProblem = "HTTP 400"
			}
			else -> {
				state.onRetry()
				failed(if (status < 0) "no answer" else "HTTP $status")
			}
		}
	}

	/** Books the tracker's unsaved counts first, so taking the backend's record never loses them. */
	private fun adopt(remoteRevision: Long, counts: TrackerCounts) {
		commitCurrent()
		apply(shown(state.adopt(remoteRevision, counts)))
		save()
	}

	private fun commitCurrent() {
		state.commit(toCounts(current()))
	}

	/** The record's counts within the backend's bounds, or null when it is not a record of this tracker. */
	private fun validState(remote: BackendTrackerState): TrackerCounts? {
		if (remote.kind != kind || remote.revision !in 0L..TrackerCounts.MAX_SAFE_INTEGER) return null
		return try {
			TrackerCounts().also {
				it.counters = LinkedHashMap(remote.counters)
				it.items = LinkedHashMap(remote.items)
			}.sanitized()
		} catch (_: RuntimeException) {
			null // Gson leaves nulls in for JSON nulls
		}
	}

	private fun succeeded() {
		failures = 0
		lastProblem = "none"
		val now = System.currentTimeMillis()
		nextAttemptAt = 0L
		nextRefreshAt = now + REFRESH_INTERVAL_MS
	}

	private fun failed(problem: String) {
		lastProblem = problem
		failures++
		val backoff = (FIRST_RETRY_MS shl (failures - 1).coerceAtMost(5)).coerceAtMost(MAX_RETRY_MS)
		nextAttemptAt = System.currentTimeMillis() + backoff
	}

	private fun migrateLegacy(legacyPath: Path) {
		if (!Files.isRegularFile(legacyPath)) return
		val legacy = TrackerFileStore(legacyType, logger, "xclipsen-tracker-$kind-legacy", "$label old lifetime").load(legacyPath) ?: return
		if (state.commit(toCounts(legacy))) {
			// The cache file is written before the old file is renamed, so a crash in between uploads it again at worst.
			store.save(path ?: return, state.toFile(), sync = true)
			logger.info("Moving the local {} into the mod backend", label)
		}
		try {
			Files.move(legacyPath, legacyPath.resolveSibling("${legacyPath.fileName}.migrated"), StandardCopyOption.REPLACE_EXISTING)
		} catch (exception: IOException) {
			logger.warn("Could not rename the old {} file {}", label, legacyPath, exception)
		}
	}

	private fun save(sync: Boolean = false) {
		store.save(path ?: return, state.toFile(), sync)
	}

	private fun submit(task: () -> Unit) {
		try {
			executor.execute(task)
		} catch (_: RejectedExecutionException) {
			fetchInFlight = false
			state.onRetry()
		}
	}

	private fun onClient(loadEpoch: Long, id: UUID, block: () -> Unit) {
		Minecraft.getInstance().execute {
			if (epoch == loadEpoch && profileId == id) block()
		}
	}

	private companion object {
		const val FIRST_RETRY_MS = 15_000L
		const val MAX_RETRY_MS = 5 * 60_000L
		const val CONFLICT_RETRY_MS = 1_000L
		/** While idle, the record is fetched again this often, so totals from another device show up. */
		const val REFRESH_INTERVAL_MS = 5 * 60_000L
	}
}
