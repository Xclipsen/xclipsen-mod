package de.xclipsen.ircbridge.loot

/** A tally: the current or last [Run], this launch's [Session], one [Place] (an island; persisted per account) or the account's [Lifetime] (persisted). */
sealed interface LootScope {
	data object Run : LootScope

	data object Session : LootScope

	data object Lifetime : LootScope

	/** [id] in its stored form, see [placeId]. */
	data class Place(val id: String) : LootScope

	companion object {
		private val PLACE_ID_INVALID = Regex("[^A-Za-z0-9_.:-]")
		private const val MAX_PLACE_ID_LENGTH = 64

		/** A place id as stored: letters, digits, `_ . : -`, at most 64 characters; null when nothing is left. */
		fun placeId(raw: String): String? =
			PLACE_ID_INVALID.replace(raw.trim(), "_").take(MAX_PLACE_ID_LENGTH).trim('_').takeIf(String::isNotEmpty)
	}
}

/** One item of a tally; Gson writes it as is. */
class LootItem {
	@JvmField var name: String = ""
	@JvmField var count: Long = 0L
	/** Only ever gained in the Rift. */
	@JvmField var rift: Boolean = false
}

/** Counters of one tally; Gson writes the persisted ones (places, lifetime) as is. */
class LootTotals {
	/** Bot running time only: stopped time never counts. */
	@JvmField var activeMs: Long = 0L
	@JvmField var runs: Long = 0L
	/** Coins gained in the purse (see [BalanceWatcher]). */
	@JvmField var coins: Double = 0.0
	/** Coins a bot spent of its own accord (slayer quests); taken off the profit. */
	@JvmField var costs: Double = 0.0
	/** Motes gained in the Rift; never part of [coins] or the profit. */
	@JvmField var motes: Double = 0.0
	/** Kills by mob label. */
	@JvmField var kills: MutableMap<String, Long> = LinkedHashMap()
	/** Drops by SkyBlock item id (a name-derived id for an item that never reached the inventory). */
	@JvmField var items: MutableMap<String, LootItem> = LinkedHashMap()

	val totalKills: Long get() = kills.values.sum()

	/** A copy with every value bounded and cleaned (a hand-edited or broken file can hold anything, even nulls). */
	fun sanitized(): LootTotals = LootTotals().also { copy ->
		copy.activeMs = activeMs.coerceAtLeast(0L)
		copy.runs = runs.coerceAtLeast(0L)
		copy.coins = coins.takeIf(Double::isFinite)?.coerceIn(0.0, MAX_BALANCE) ?: 0.0
		copy.costs = costs.takeIf(Double::isFinite)?.coerceIn(0.0, MAX_BALANCE) ?: 0.0
		copy.motes = motes.takeIf(Double::isFinite)?.coerceIn(0.0, MAX_BALANCE) ?: 0.0
		copy.kills = sanitizedCounts(kills)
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
					it.rift = item.rift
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
		const val MAX_BALANCE = 1e15
		const val OTHER_LABEL = "Other"
		/** A SkyBlock item id (also pets "BABY_YETI;4" and runes "MUSIC_RUNE;1") or a name-derived one. */
		val ITEM_KEY = Regex("^[A-Z0-9_:;+-]{1,96}$")
	}
}

/**
 * Tallies of the loot tracker: the run, this launch's session, the places and the lifetime of the account. Everything counted
 * while a run is going (and [ActiveClock.LATE_GRACE_MS] after a stop) lands in the run, the session, the run's place
 * and the lifetime; the time only while the bot runs. Rates are per hour of that time. Pure: times are passed in, epoch ms.
 */
internal class ProfitTally(private val maxPlaces: Int = MAX_PLACES) : ItemSink {
	class Place(val id: String, var name: String, var totals: LootTotals, var lastUsedMs: Long)

	val clock = ActiveClock()
	/** Of the current or last run alone. */
	private var run = LootTotals()
	var session = LootTotals()
		private set
	var lifetime = LootTotals()
		private set
	private val places = LinkedHashMap<String, Place>()
	/** Place of the current or last run; events of the late grace still land there. */
	var placeId: String? = null
		private set
	/** The player is in the Rift: items gained now are marked ([LootItem.rift]). */
	var inRift = false

	val running: Boolean get() = clock.running

	fun place(id: String): Place? = places[id]

	fun placeList(): List<Place> = places.values.toList()

	/** Starts a run at [placeId]; false when one is already running. */
	fun start(placeId: String, placeName: String, nowMs: Long): Boolean {
		if (!clock.start(nowMs)) return false
		run = LootTotals()
		val place = places.getOrPut(placeId) { Place(placeId, placeName, LootTotals(), nowMs) }
		place.name = placeName
		place.lastUsedMs = nowMs
		this.placeId = placeId
		trimPlaces()
		for (totals in targets()) totals.runs++
		return true
	}

	fun stop(nowMs: Long) = book(clock.stop(nowMs))

	/** Books the running time so far (before saving). */
	fun checkpoint(nowMs: Long) = book(clock.checkpoint(nowMs))

	fun acceptsEvents(nowMs: Long): Boolean = clock.acceptsEvents(nowMs)

	fun countKill(label: String, nowMs: Long): Boolean {
		if (!acceptsEvents(nowMs)) return false
		val name = LootText.label(label, "Mob")
		for (totals in targets()) {
			val key = if (name in totals.kills || totals.kills.size < LootTotals.MAX_LABELS) name else LootTotals.OTHER_LABEL
			totals.kills[key] = (totals.kills[key] ?: 0L) + 1L
		}
		return true
	}

	fun addCoins(amount: Double, nowMs: Long): Boolean {
		if (!amount.isFinite() || amount <= 0.0 || !acceptsEvents(nowMs)) return false
		for (totals in targets()) totals.coins = (totals.coins + amount).coerceAtMost(LootTotals.MAX_BALANCE)
		return true
	}

	fun addCosts(amount: Double, nowMs: Long): Boolean {
		if (!amount.isFinite() || amount <= 0.0 || !acceptsEvents(nowMs)) return false
		for (totals in targets()) totals.costs = (totals.costs + amount).coerceAtMost(LootTotals.MAX_BALANCE)
		return true
	}

	fun addMotes(amount: Double, nowMs: Long): Boolean {
		if (!amount.isFinite() || amount <= 0.0 || !acceptsEvents(nowMs)) return false
		for (totals in targets()) totals.motes = (totals.motes + amount).coerceAtMost(LootTotals.MAX_BALANCE)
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
		LootScope.Run -> run
		LootScope.Session -> session
		LootScope.Lifetime -> lifetime
		is LootScope.Place -> places[scope.id]?.totals
	}

	/** Booked plus still open running time of [scope]. */
	fun activeMs(scope: LootScope, nowMs: Long): Long {
		val totals = totals(scope) ?: return 0L
		val open = if (scope is LootScope.Place && scope.id != placeId) 0L else clock.openMs(nowMs)
		return totals.activeMs + open
	}

	/** Clears one tally; a running run goes on in a fresh one (counted as its first run). */
	fun reset(scope: LootScope, nowMs: Long) {
		checkpoint(nowMs)
		val fresh = LootTotals().also { if (clock.running && (scope !is LootScope.Place || scope.id == placeId)) it.runs = 1 }
		when (scope) {
			LootScope.Session -> {
				session = fresh
				clock.restartTally(nowMs)
			}
			LootScope.Run -> run = fresh
			LootScope.Lifetime -> lifetime = fresh
			is LootScope.Place -> places[scope.id]?.totals = fresh
		}
	}

	/** Replaces the persisted tallies (an account's file); running time so far is booked into the old ones first. */
	fun adopt(lifetime: LootTotals, places: List<Place>, nowMs: Long) {
		checkpoint(nowMs)
		this.lifetime = lifetime.sanitized()
		this.places.clear()
		places.sortedBy { it.lastUsedMs }.forEach { this.places[it.id] = Place(it.id, it.name, it.totals.sanitized(), it.lastUsedMs) }
		trimPlaces()
	}

	/** Replaces the lifetime alone, e.g. by the one of all devices; running time so far is booked into the old one first. */
	fun adoptLifetime(lifetime: LootTotals, nowMs: Long) {
		checkpoint(nowMs)
		this.lifetime = lifetime.sanitized()
	}

	/** Tallies a running run books into: its own, the session, its place and the lifetime. */
	private fun targets(): List<LootTotals> = listOfNotNull(run, session, placeId?.let(places::get)?.totals, lifetime)

	private fun book(elapsedMs: Long) {
		if (elapsedMs <= 0L) return
		for (totals in targets()) totals.activeMs += elapsedMs
	}

	private fun add(totals: LootTotals, key: String, name: String, amount: Long) {
		val existing = totals.items[key]
		if (existing == null && totals.items.size >= LootTotals.MAX_ITEMS) {
			totals.items.minByOrNull { it.value.count }?.let { totals.items.remove(it.key) }
		}
		val item = existing ?: LootItem().also {
			it.rift = inRift
			totals.items[key] = it
		}
		item.rift = item.rift && inRift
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

	/** Keeps at most [maxPlaces] places, dropping the least recently used ones (never the current one). */
	private fun trimPlaces() {
		while (places.size > maxPlaces) {
			val oldest = places.values.filter { it.id != placeId }.minByOrNull { it.lastUsedMs } ?: return
			places.remove(oldest.id)
		}
	}

	companion object {
		const val MAX_PLACES = 64
	}
}
