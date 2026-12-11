package de.xclipsen.ircbridge.loot

/** A tally: this launch's [Session], one farm [Spot] (persisted per account) or the account's [Lifetime] (persisted). */
sealed class LootScope {
	object Session : LootScope() {
		override fun toString(): String = "session"
	}

	object Lifetime : LootScope() {
		override fun toString(): String = "lifetime"
	}

	data class Spot(val id: String) : LootScope() {
		override fun toString(): String = "spot:$id"
	}

	companion object {
		private val SPOT_ID_INVALID = Regex("[^A-Za-z0-9_.:-]")

		/** "session", "lifetime" or "spot:<id>", else null. */
		fun parse(text: String): LootScope? {
			val value = text.trim()
			return when {
				value.equals("session", ignoreCase = true) -> Session
				value.equals("lifetime", ignoreCase = true) -> Lifetime
				value.startsWith("spot:", ignoreCase = true) -> spotId(value.substring(5))?.let(::Spot)
				else -> null
			}
		}

		/** A farm spot id as stored: letters, digits, `_ . : -`, at most 64 characters; null when nothing is left. */
		fun spotId(raw: String): String? =
			SPOT_ID_INVALID.replace(raw.trim(), "_").take(MAX_SPOT_ID_LENGTH).trim('_').takeIf(String::isNotEmpty)

		const val MAX_SPOT_ID_LENGTH = 64
	}
}

/** One item of a tally; Gson writes it as is. */
class LootItem {
	@JvmField var name: String = ""
	@JvmField var count: Long = 0L
}

/** Counters of one tally; Gson writes the persisted ones (farm spots, lifetime) as is. */
class LootTotals {
	/** Bot running time only: stopped time never counts. */
	@JvmField var activeMs: Long = 0L
	@JvmField var runs: Long = 0L
	/** Coins gained in the purse (see [PurseWatcher]). */
	@JvmField var coins: Double = 0.0
	/** Coins the run spent on its own (slayer quest costs); taken off the profit. */
	@JvmField var costs: Double = 0.0
	/** Kills by mob label. */
	@JvmField var kills: MutableMap<String, Long> = LinkedHashMap()
	/** Other counters by label. */
	@JvmField var counters: MutableMap<String, Long> = LinkedHashMap()
	/** Drops by SkyBlock item id (a name-derived id for an item that never reached the inventory). */
	@JvmField var items: MutableMap<String, LootItem> = LinkedHashMap()

	val totalKills: Long get() = kills.values.sum()

	/** A copy with every value bounded and cleaned (a hand-edited or broken file can hold anything, even nulls). */
	fun sanitized(): LootTotals = LootTotals().also { copy ->
		copy.activeMs = activeMs.coerceAtLeast(0L)
		copy.runs = runs.coerceAtLeast(0L)
		copy.coins = coins.takeIf(Double::isFinite)?.coerceIn(0.0, MAX_COINS) ?: 0.0
		copy.costs = costs.takeIf(Double::isFinite)?.coerceIn(0.0, MAX_COINS) ?: 0.0
		copy.kills = sanitizedCounts(kills)
		copy.counters = sanitizedCounts(counters)
		val rawItems: Map<*, *>? = items
		rawItems.orEmpty().entries
			.mapNotNull { (key, value) ->
				val id = (key as? String)?.takeIf(ITEM_KEY::matches) ?: return@mapNotNull null
				val item = value as? LootItem ?: return@mapNotNull null
				val count = item.count.takeIf { it > 0L } ?: return@mapNotNull null
				val name: String? = item.name
				id to LootItem().also {
					it.name = LootText.displayName(name.orEmpty()).ifBlank { id }
					it.count = count
				}
			}
			.sortedByDescending { it.second.count }
			.take(MAX_ITEMS)
			.forEach { (id, item) -> copy.items[id] = item }
	}

	private fun sanitizedCounts(source: Map<*, *>?): MutableMap<String, Long> {
		val result = LinkedHashMap<String, Long>()
		for ((key, value) in source.orEmpty()) {
			if (result.size >= MAX_LABELS) break
			val label = (key as? String)?.let { LootText.clean(it, LootText.MAX_LABEL_LENGTH) }?.takeIf(String::isNotBlank) ?: continue
			val count = (value as? Number)?.toLong()?.takeIf { it > 0L } ?: continue
			result[label] = (result[label] ?: 0L) + count
		}
		return result
	}

	companion object {
		const val MAX_ITEMS = 512
		const val MAX_LABELS = 64
		const val MAX_COINS = 1e15
		const val OTHER_LABEL = "Other"
		/** A SkyBlock item id (also pets "BABY_YETI;4" and books "SMITE;6") or a name-derived one. */
		val ITEM_KEY = Regex("^[A-Z0-9_:;+-]{1,96}$")
	}
}

/**
 * Tallies of the loot tracker: this launch's session, the farm spots and the lifetime of the account. Everything counted
 * while a run is going (and [ActiveClock.LATE_GRACE_MS] after a stop) lands in the session, the run's spot and the
 * lifetime; the time only while the bot runs. Rates are per hour of that time. Pure: times are passed in, epoch ms.
 */
internal class ProfitTally(private val maxSpots: Int = MAX_SPOTS) : ItemSink {
	class Spot(val id: String, var name: String, var totals: LootTotals, var lastUsedMs: Long)

	val clock = ActiveClock()
	var session = LootTotals()
		private set
	var lifetime = LootTotals()
		private set
	private val spots = LinkedHashMap<String, Spot>()
	/** Spot of the current or last run; events of the late grace still land there. */
	var spotId: String? = null
		private set

	val running: Boolean get() = clock.running

	fun spot(id: String): Spot? = spots[id]

	fun spotList(): List<Spot> = spots.values.toList()

	/** Starts a run on [spotId]; false when one is already running. */
	fun start(spotId: String, spotName: String, nowMs: Long): Boolean {
		if (clock.running) return false
		val spot = spots.getOrPut(spotId) { Spot(spotId, spotName, LootTotals(), nowMs) }
		spot.name = spotName
		spot.lastUsedMs = nowMs
		this.spotId = spotId
		trimSpots()
		clock.start(nowMs)
		for (totals in targets()) totals.runs++
		return true
	}

	fun stop(nowMs: Long) {
		if (!clock.running) return
		book(clock.stop(nowMs))
	}

	/** Books the running time so far (before saving). */
	fun checkpoint(nowMs: Long) = book(clock.checkpoint(nowMs))

	fun acceptsEvents(nowMs: Long): Boolean = clock.acceptsEvents(nowMs)

	fun countKill(label: String, nowMs: Long): Boolean {
		if (!acceptsEvents(nowMs)) return false
		val name = LootText.label(label, "Mob")
		for (totals in targets()) increment(totals.kills, name, 1L)
		return true
	}

	fun count(label: String, amount: Long, nowMs: Long): Boolean {
		if (amount <= 0L || !acceptsEvents(nowMs)) return false
		val name = LootText.label(label, "Count")
		for (totals in targets()) increment(totals.counters, name, amount)
		return true
	}

	fun addCoins(amount: Double, nowMs: Long): Boolean {
		if (!amount.isFinite() || amount <= 0.0 || !acceptsEvents(nowMs)) return false
		for (totals in targets()) totals.coins = (totals.coins + amount).coerceAtMost(LootTotals.MAX_COINS)
		return true
	}

	/** Coins the run paid (a slayer quest's cost): booked as costs, taken off the profit. */
	fun addCost(amount: Double, nowMs: Long): Boolean {
		if (!amount.isFinite() || amount <= 0.0 || !acceptsEvents(nowMs)) return false
		for (totals in targets()) totals.costs = (totals.costs + amount).coerceAtMost(LootTotals.MAX_COINS)
		return true
	}

	override fun addItem(key: String, name: String, amount: Long, nowMs: Long) {
		if (amount <= 0L || !LootTotals.ITEM_KEY.matches(key) || !acceptsEvents(nowMs)) return
		for (totals in targets()) add(totals, key, name, amount)
	}

	override fun removeItem(key: String, amount: Long, nowMs: Long) {
		if (amount <= 0L || !acceptsEvents(nowMs)) return
		for (totals in targets()) take(totals, key, amount)
	}

	override fun moveItem(from: String, to: String, name: String, amount: Long, nowMs: Long) {
		if (amount <= 0L || from == to || !LootTotals.ITEM_KEY.matches(to) || !acceptsEvents(nowMs)) return
		for (totals in targets()) {
			val moved = take(totals, from, amount)
			if (moved > 0L) add(totals, to, name, moved)
		}
	}

	fun totals(scope: LootScope): LootTotals? = when (scope) {
		LootScope.Session -> session
		LootScope.Lifetime -> lifetime
		is LootScope.Spot -> spots[scope.id]?.totals
	}

	/** Booked plus still open running time of [scope]. */
	fun activeMs(scope: LootScope, nowMs: Long): Long {
		val totals = totals(scope) ?: return 0L
		val open = if (scope is LootScope.Spot && scope.id != spotId) 0L else clock.openMs(nowMs)
		return totals.activeMs + open
	}

	/** Clears one tally; a running run goes on in a fresh one (counted as its first run). */
	fun reset(scope: LootScope, nowMs: Long) {
		checkpoint(nowMs)
		val fresh = LootTotals().also { if (clock.running && (scope !is LootScope.Spot || scope.id == spotId)) it.runs = 1 }
		when (scope) {
			LootScope.Session -> {
				session = fresh
				clock.restartTally(nowMs)
			}
			LootScope.Lifetime -> lifetime = fresh
			is LootScope.Spot -> spots[scope.id]?.totals = fresh
		}
	}

	/** Replaces the persisted tallies (an account's file); running time so far is booked into the old ones first. */
	fun adopt(lifetime: LootTotals, spots: List<Spot>, nowMs: Long) {
		checkpoint(nowMs)
		this.lifetime = lifetime.sanitized()
		this.spots.clear()
		spots.sortedBy { it.lastUsedMs }.forEach { this.spots[it.id] = Spot(it.id, it.name, it.totals.sanitized(), it.lastUsedMs) }
		val current = spotId
		if (current != null && clock.running) {
			this.spots.getOrPut(current) { Spot(current, current, LootTotals(), nowMs) }
		}
		trimSpots()
	}

	/** Tallies a running run books into: the session, its spot and the lifetime. */
	private fun targets(): List<LootTotals> {
		val spot = spotId?.let(spots::get)?.totals
		return if (spot == null) listOf(session, lifetime) else listOf(session, spot, lifetime)
	}

	private fun book(elapsedMs: Long) {
		if (elapsedMs <= 0L) return
		for (totals in targets()) totals.activeMs += elapsedMs
	}

	private fun increment(counts: MutableMap<String, Long>, label: String, amount: Long) {
		val key = if (label in counts || counts.size < LootTotals.MAX_LABELS) label else LootTotals.OTHER_LABEL
		counts[key] = (counts[key] ?: 0L) + amount
	}

	private fun add(totals: LootTotals, key: String, name: String, amount: Long) {
		val existing = totals.items[key]
		if (existing == null && totals.items.size >= LootTotals.MAX_ITEMS) {
			totals.items.minByOrNull { it.value.count }?.let { totals.items.remove(it.key) }
		}
		val item = existing ?: LootItem().also { totals.items[key] = it }
		if (item.name.isBlank() || existing == null) item.name = LootText.displayName(name).ifBlank { key }
		item.count += amount
	}

	/** Removes up to [amount] of [key]; returns how many were there to remove. */
	private fun take(totals: LootTotals, key: String, amount: Long): Long {
		val item = totals.items[key] ?: return 0L
		val taken = minOf(amount, item.count)
		item.count -= taken
		if (item.count <= 0L) totals.items.remove(key)
		return taken
	}

	/** Keeps at most [maxSpots] spots, dropping the least recently used ones (never the current one). */
	private fun trimSpots() {
		while (spots.size > maxSpots) {
			val oldest = spots.values.filter { it.id != spotId }.minByOrNull { it.lastUsedMs } ?: return
			spots.remove(oldest.id)
		}
	}

	companion object {
		const val MAX_SPOTS = 64
	}
}
