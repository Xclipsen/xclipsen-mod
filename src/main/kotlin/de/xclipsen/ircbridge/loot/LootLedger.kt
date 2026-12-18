package de.xclipsen.ircbridge.loot

/** Where [DropLedger] books items: the tallies ([ProfitTally]), which ignore everything outside a run. */
internal interface ItemSink {
	fun addItem(key: String, name: String, amount: Long, nowMs: Long)
	fun removeItem(key: String, amount: Long, nowMs: Long)
	/** Re-files up to [amount] counted under [from] to [to] (the inventory knows the exact id of a chat drop). */
	fun moveItem(from: String, to: String, name: String, amount: Long, nowMs: Long)
}

/**
 * Counts each drop once, although Hypixel reports one drop through up to two of three sources:
 *
 * - a "… DROP!" chat line (at once; a display name only),
 * - the inventory (by SkyBlock item id, seen by [InventoryDiff] a few ticks later; sometimes a moment before the line),
 * - the "[Sacks]" summary (every 10 s, for items that went straight into a sack).
 *
 * The rule: a chat line counts at once and leaves a credit for its item ([CREDIT_MS]); an inventory or sack gain of the
 * same item (matched by display name) first pays off that credit and only the rest counts, and an inventory gain that
 * pays off a credit re-files the chat count under the inventory's exact id. A chat line arriving at most [EARLY_ITEM_MS]
 * after an inventory gain of its item is that item. Besides:
 *
 * - inventory losses take back what the inventory brought in before (an item dropped, sold or compacted by a
 *   Personal Compactor no longer counts; the compacted item does), and losses of items that were there before the
 *   session become a returned-items credit ([RETURN_MS]): picking up what one dropped is no drop,
 * - a "[Sacks]" removal within [RETRACT_MS] of an inventory gain of that item (not explained by a chat line) is a
 *   transfer from the sack to the inventory (/gfs), so that gain is taken back.
 *
 * The caller passes only events while a run counts; sack additions during an open server container (a manual deposit
 * looks the same) are not passed at all. Pure: times are passed in, epoch ms.
 */
internal class DropLedger(private val sink: ItemSink) {
	private class Credit(val nameKey: String, val key: String, var amount: Long, val expiresAtMs: Long)

	private class Arrival(val nameKey: String, val id: String, var unannounced: Long, var retractable: Long, val atMs: Long)

	private class Returned(var amount: Long, var expiresAtMs: Long)

	private val credits = ArrayDeque<Credit>()
	private val arrivals = ArrayDeque<Arrival>()
	private val returned = HashMap<String, Returned>()
	/** Item id → how much of it the inventory brought in (taken back when it leaves again). */
	private val fromInventory = HashMap<String, Long>()
	/** Display name key → SkyBlock id, learned from inventory items. */
	private val knownIds = object : LinkedHashMap<String, String>(64, 0.75f, true) {
		override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > MAX_KNOWN_NAMES
	}

	/** The id a display name is counted under: learned from the inventory, the shard list, else a name-derived guess. */
	fun keyFor(name: String): String {
		val nameKey = LootText.nameKey(name)
		knownIds[nameKey]?.let { return it }
		SHARD_IDS[nameKey]?.let { return it }
		return LootText.guessId(name) ?: UNKNOWN_KEY
	}

	/** Remembers the id of an item seen in the inventory. */
	fun learn(id: String, name: String) {
		val nameKey = LootText.nameKey(name)
		if (nameKey.isNotEmpty() && knownIds[nameKey] != id) knownIds[nameKey] = id
	}

	/** A "… DROP!" line; returns how many it counted. */
	fun onChatDrop(name: String, amount: Int, nowMs: Long): Long {
		prune(nowMs)
		if (amount <= 0) return 0L
		val nameKey = LootText.nameKey(name)
		var remaining = amount.toLong()
		for (arrival in arrivals) {
			if (remaining == 0L) break
			if (arrival.nameKey != nameKey || nowMs - arrival.atMs > EARLY_ITEM_MS || arrival.unannounced <= 0L) continue
			val matched = minOf(remaining, arrival.unannounced)
			arrival.unannounced -= matched
			arrival.retractable = (arrival.retractable - matched).coerceAtLeast(0L)
			remaining -= matched
		}
		if (remaining <= 0L) return 0L
		val key = keyFor(name)
		sink.addItem(key, LootText.displayName(name), remaining, nowMs)
		credits.addLast(Credit(nameKey, key, remaining, nowMs + CREDIT_MS))
		while (credits.size > MAX_CREDITS) credits.removeFirst()
		return remaining
	}

	/** One line of a "[Sacks]" summary: an addition counts unless a chat line announced it; a removal may retract. */
	fun onSackChange(name: String, delta: Int, nowMs: Long): Long {
		prune(nowMs)
		val nameKey = LootText.nameKey(name)
		if (delta > 0) {
			val counted = delta - payCredits(nameKey, delta.toLong(), null, name, nowMs)
			if (counted > 0L) sink.addItem(keyFor(name), LootText.displayName(name), counted, nowMs)
			return counted
		}
		var wanted = -delta.toLong()
		var retracted = 0L
		for (arrival in arrivals) {
			if (wanted == 0L) break
			if (arrival.nameKey != nameKey || arrival.retractable <= 0L || nowMs - arrival.atMs > RETRACT_MS) continue
			val taken = minOf(wanted, arrival.retractable)
			arrival.retractable -= taken
			arrival.unannounced = (arrival.unannounced - taken).coerceAtLeast(0L)
			wanted -= taken
			retracted += taken
			sink.removeItem(arrival.id, taken, nowMs)
			fromInventory[arrival.id] = ((fromInventory[arrival.id] ?: 0L) - taken).coerceAtLeast(0L)
		}
		return -retracted
	}

	/** A change of one item id in the inventory between two snapshots; returns the net count change it caused. */
	fun onInventoryChange(id: String, name: String, delta: Int, nowMs: Long): Long {
		prune(nowMs)
		learn(id, name)
		if (delta < 0) return -takeBack(id, -delta.toLong(), nowMs)
		var amount = delta.toLong()
		returned[id]?.let { credit ->
			val matched = minOf(amount, credit.amount)
			credit.amount -= matched
			amount -= matched
			if (credit.amount <= 0L) returned.remove(id)
		}
		if (amount <= 0L) return 0L
		val nameKey = LootText.nameKey(name)
		val counted = amount - payCredits(nameKey, amount, id, name, nowMs)
		if (counted > 0L) sink.addItem(id, LootText.displayName(name), counted, nowMs)
		if (fromInventory.size < MAX_TRACKED_IDS || id in fromInventory) fromInventory[id] = (fromInventory[id] ?: 0L) + amount
		arrivals.addLast(Arrival(nameKey, id, counted, counted, nowMs))
		while (arrivals.size > MAX_ARRIVALS) arrivals.removeFirst()
		return counted
	}

	/** Forgets pending matches (account change); what the inventory brought in is forgotten too. */
	fun clear() {
		credits.clear()
		arrivals.clear()
		returned.clear()
		fromInventory.clear()
	}

	val openCredits: Int get() = credits.count { it.amount > 0L }

	/** Pays off chat credits of [nameKey] with up to [amount]; re-files them to [id] when it is known. */
	private fun payCredits(nameKey: String, amount: Long, id: String?, name: String, nowMs: Long): Long {
		var paid = 0L
		for (credit in credits) {
			if (paid == amount) break
			if (credit.nameKey != nameKey || credit.amount <= 0L) continue
			val matched = minOf(amount - paid, credit.amount)
			credit.amount -= matched
			paid += matched
			if (id != null && credit.key != id) sink.moveItem(credit.key, id, LootText.displayName(name), matched, nowMs)
		}
		return paid
	}

	private fun takeBack(id: String, loss: Long, nowMs: Long): Long {
		val counted = fromInventory[id] ?: 0L
		val taken = minOf(loss, counted)
		if (taken > 0L) {
			sink.removeItem(id, taken, nowMs)
			if (counted - taken > 0L) fromInventory[id] = counted - taken else fromInventory.remove(id)
		}
		val rest = loss - taken
		if (rest > 0L && (returned.size < MAX_TRACKED_IDS || id in returned)) {
			val credit = returned.getOrPut(id) { Returned(0L, 0L) }
			credit.amount += rest
			credit.expiresAtMs = nowMs + RETURN_MS
		}
		return taken
	}

	private fun prune(nowMs: Long) {
		while (credits.isNotEmpty() && (credits.first().expiresAtMs < nowMs || credits.first().amount <= 0L)) credits.removeFirst()
		while (arrivals.isNotEmpty() && nowMs - arrivals.first().atMs > maxOf(RETRACT_MS, EARLY_ITEM_MS)) arrivals.removeFirst()
		if (returned.isNotEmpty()) returned.values.removeAll { it.expiresAtMs < nowMs || it.amount <= 0L }
	}

	companion object {
		/** A chat-announced drop waits this long for its item (the sack summary comes every 10 s). */
		const val CREDIT_MS = 20_000L
		/** An inventory gain this recent may be the item of a chat line that arrives after it. */
		const val EARLY_ITEM_MS = 3_000L
		/** A sack removal this soon after an unexplained inventory gain of that item retracts the gain (/gfs). */
		const val RETRACT_MS = 20_000L
		/** Items that left the inventory without having been counted may come back this long without counting. */
		const val RETURN_MS = 60_000L
		const val UNKNOWN_KEY = "UNKNOWN_ITEM"
		private const val MAX_CREDITS = 128
		private const val MAX_ARRIVALS = 256
		private const val MAX_TRACKED_IDS = 1024
		private const val MAX_KNOWN_NAMES = 1024

		/** Shard names as the chat and sacks write them → their ids (the plural is the Bazaar list's name). */
		private val SHARD_IDS: Map<String, String> = PriceBook.LIST_NAMES_BY_ID.entries
			.flatMap { (id, plural) -> listOf(plural.lowercase() to id, plural.removeSuffix("s").lowercase() to id) }
			.toMap()
	}
}

/**
 * Per-id item counts of the player inventory between two snapshots. Counts are summed over all slots (hotbar, main,
 * armor, offhand), so moving an item between slots changes nothing; snapshots are only taken without an open container
 * screen, so items on the cursor never show. After [rebaseline] the next snapshot is the new baseline.
 */
internal class InventoryDiff {
	data class Stack(val count: Int, val name: String)

	data class Change(val id: String, val name: String, val delta: Int)

	private var last: Map<String, Stack>? = null

	fun rebaseline() {
		last = null
	}

	val hasBaseline: Boolean get() = last != null

	/** The changes since the last snapshot (none for the first one after a rebaseline). */
	fun diff(current: Map<String, Stack>): List<Change> {
		val previous = last
		last = current
		if (previous == null) return emptyList()
		val changes = ArrayList<Change>()
		for ((id, stack) in current) {
			val delta = stack.count - (previous[id]?.count ?: 0)
			if (delta != 0) changes += Change(id, stack.name, delta)
		}
		for ((id, stack) in previous) {
			if (id !in current) changes += Change(id, stack.name, -stack.count)
		}
		return changes
	}
}

/**
 * Coins gained in the purse, from successive sidebar readings ("Purse:"/"Piggy:"). The rule:
 *
 * - the first reading (after a start, a world change, or [ABSENT_RESET_MS] without a purse line) is only the baseline,
 * - losses never count (purchases, death penalties, bank deposits) and gains only count when no server container
 *   screen is open or was open in the last [screenQuietMs] (NPC sales, Bazaar, Auction House, bank, trades),
 * - a single gain above [maxGain] is a jump that farming cannot explain (a dice roll, a coop or bank transfer) and is
 *   ignored; the baseline still follows every reading.
 */
internal class PurseWatcher(
	private val maxGain: Double = MAX_GAIN,
	private val screenQuietMs: Long = SCREEN_QUIET_MS,
) {
	enum class Outcome { NONE, BASELINE, GAIN, SPENT, SCREEN, JUMP }

	data class Reading(val outcome: Outcome, val delta: Double = 0.0)

	private var last: Double? = null
	private var lastSeenMs = 0L

	fun reset() {
		last = null
	}

	val baseline: Double? get() = last

	/** One sidebar read; [purse] null when no purse line was found. [lastServerScreenMs] 0 = none so far. */
	fun read(purse: Double?, nowMs: Long, serverScreenOpen: Boolean, lastServerScreenMs: Long): Reading {
		if (purse == null) {
			if (last != null && nowMs - lastSeenMs > ABSENT_RESET_MS) last = null
			return Reading(Outcome.NONE)
		}
		val previous = last
		last = purse
		lastSeenMs = nowMs
		if (previous == null) return Reading(Outcome.BASELINE)
		val delta = purse - previous
		return when {
			delta == 0.0 -> Reading(Outcome.NONE)
			delta < 0.0 -> Reading(Outcome.SPENT, delta)
			serverScreenOpen || (lastServerScreenMs > 0L && nowMs - lastServerScreenMs < screenQuietMs) -> Reading(Outcome.SCREEN, delta)
			delta > maxGain -> Reading(Outcome.JUMP, delta)
			else -> Reading(Outcome.GAIN, delta)
		}
	}

	companion object {
		/** Coins one reading (half a second) may gain from farming. */
		const val MAX_GAIN = 1_000_000.0
		const val SCREEN_QUIET_MS = 3_000L
		const val ABSENT_RESET_MS = 5_000L
	}
}
