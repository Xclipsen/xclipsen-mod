package de.xclipsen.ircbridge.loot

import de.xclipsen.ircbridge.BackendAuctionHousePriceResponse
import de.xclipsen.ircbridge.BackendPricePayload
import de.xclipsen.ircbridge.ClientBackendBridgeService
import de.xclipsen.ircbridge.ClientSessionLifecycle
import de.xclipsen.ircbridge.ItemPrice
import de.xclipsen.ircbridge.TrackerFormat
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.activeModBackendBaseUrl
import net.minecraft.client.Minecraft
import org.slf4j.LoggerFactory
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Where a price comes from. */
internal enum class PriceSource { BAZAAR, AUCTION_BIN, FALLBACK, NONE }

/**
 * The unit price of one item for the chosen Bazaar side. [perUnit] is null when the item has no price (yet: [pending]).
 * [live] is false for the hardcoded fallback or a stale backend source; [approximate] marks a Bazaar item priced at its
 * sell-offer reference although Instant Sell was asked (the backend has no instant-sell price for it).
 */
internal data class PriceQuote(
	val perUnit: Double?,
	val source: PriceSource,
	val live: Boolean = true,
	val approximate: Boolean = false,
	val pending: Boolean = false,
) {
	companion object {
		val UNPRICED = PriceQuote(null, PriceSource.NONE, live = false)
		val PENDING = PriceQuote(null, PriceSource.NONE, live = false, pending = true)
	}
}

/** One item's answer from the backend's Auction House price endpoint. */
internal data class AuctionQuote(val lowestBin: Double?, val bazaarSellReference: Double?)

/**
 * Price state of [ItemPrices], without Minecraft or threads (client thread only), so it is unit tested.
 *
 * Two backend sources: the Bazaar list (`/api/skyblock/prices`, both sides, by display name, the Hideonleaf shards) and
 * per-id lookups (`/api/skyblock/auction-house/prices`, lowest BIN and the Bazaar sell-offer reference of any item).
 * A quote for an item id takes, in order: the Bazaar list side, the per-id Bazaar reference, the lowest BIN, the
 * hardcoded instant-sell fallback, else none (pending while a lookup is queued or running).
 */
internal class PriceBook(
	private val ttlMs: Long = 5 * 60_000L,
	private val maxAgeMs: Long = 60 * 60_000L,
	private val negativeTtlMs: Long = 30 * 60_000L,
	private val failureBackoffMs: Long = 30_000L,
	private val maxEntries: Int = 1024,
	private val maxPending: Int = 256,
	private val validId: (String) -> Boolean = ClientBackendBridgeService::isValidAuctionItemId,
) {
	private class Entry(val quote: AuctionQuote, val stale: Boolean, val receivedMs: Long) {
		val negative: Boolean get() = quote.lowestBin == null && quote.bazaarSellReference == null
	}

	private val entries = object : LinkedHashMap<String, Entry>(64, 0.75f, true) {
		override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean = size > maxEntries
	}
	private val retryAtMs = HashMap<String, Long>()
	private val pending = LinkedHashSet<String>()
	private val inFlight = HashSet<String>()

	/** Bazaar list, display name → instant-sell price (> 0), as the shard tracker values its items. */
	var listInstantSell: Map<String, Double> = emptyMap()
		private set
	/** Bazaar list, display name → both sides (finite only). */
	var listSides: Map<String, ItemPrice> = emptyMap()
		private set
	var listRefreshedMs = 0L
		private set
	var lookups = 0L
		private set
	var failedLookups = 0L
		private set

	/** A refreshed Bazaar list (the payload's entries, unfiltered). */
	fun applyList(prices: Map<String, ItemPrice>, nowMs: Long) {
		val fresh = HashMap<String, Double>()
		for ((name, price) in prices) if (price.sellPrice > 0) fresh[name] = price.sellPrice
		listInstantSell = fresh
		listSides = prices.filterValues { it.buyPrice.isFinite() && it.sellPrice.isFinite() }
		listRefreshedMs = nowMs
	}

	/** The Bazaar list price of a display name ("Hideonleaf Shards"), or its hardcoded instant-sell fallback. */
	fun byName(displayName: String, sellOffer: Boolean): PriceQuote? {
		listSides[displayName]?.let { price ->
			val value = if (sellOffer) price.buyPrice else price.sellPrice
			if (value > 0.0) return PriceQuote(value, PriceSource.BAZAAR)
		}
		return FALLBACK_INSTANT_SELL[displayName]?.let { PriceQuote(it, PriceSource.FALLBACK, live = false) }
	}

	/** Instant-sell price of a display name: live from the Bazaar list, else the hardcoded fallback. */
	fun instantSellByName(displayName: String): Double? = listInstantSell[displayName] ?: FALLBACK_INSTANT_SELL[displayName]

	fun knowsName(displayName: String): Boolean =
		listInstantSell.containsKey(displayName) || FALLBACK_INSTANT_SELL.containsKey(displayName)

	fun quote(itemId: String, sellOffer: Boolean, nowMs: Long): PriceQuote {
		val listName = LIST_NAMES_BY_ID[itemId]
		if (listName != null) {
			listSides[listName]?.let { price ->
				val value = if (sellOffer) price.buyPrice else price.sellPrice
				if (value > 0.0) return PriceQuote(value, PriceSource.BAZAAR)
			}
		}
		val entry = entries[itemId]?.takeIf { nowMs - it.receivedMs <= maxAgeMs }
		if (entry != null) {
			val live = !entry.stale && nowMs - entry.receivedMs <= ttlMs * 2
			entry.quote.bazaarSellReference?.let { return PriceQuote(it, PriceSource.BAZAAR, live, approximate = !sellOffer) }
			entry.quote.lowestBin?.let { return PriceQuote(it, PriceSource.AUCTION_BIN, live) }
		}
		listName?.let { name -> FALLBACK_INSTANT_SELL[name]?.let { return PriceQuote(it, PriceSource.FALLBACK, live = false) } }
		return if (itemId in pending || itemId in inFlight) PriceQuote.PENDING else PriceQuote.UNPRICED
	}

	/** Queues a lookup for [itemId] unless it is fresh, known to have no price, backing off, or not a valid id. */
	fun want(itemId: String, nowMs: Long): Boolean {
		if (itemId in pending || itemId in inFlight) return true
		if (!validId(itemId)) return false
		if (LIST_NAMES_BY_ID[itemId]?.let { listSides[it] } != null) return false
		entries[itemId]?.let { entry ->
			val age = nowMs - entry.receivedMs
			if (age in 0L until (if (entry.negative) negativeTtlMs else ttlMs)) return false
		}
		if ((retryAtMs[itemId] ?: 0L) > nowMs) return false
		if (pending.size >= maxPending) return false
		pending += itemId
		return true
	}

	val pendingCount: Int get() = pending.size
	val inFlightCount: Int get() = inFlight.size
	val cachedCount: Int get() = entries.size
	val unpricedCount: Int get() = entries.values.count { it.negative }

	/** Up to [max] queued ids, now in flight. */
	fun takeBatch(max: Int): List<String> {
		val batch = pending.asSequence().take(max).toList()
		pending.removeAll(batch.toSet())
		inFlight.addAll(batch)
		return batch
	}

	/** The answer for [ids]: [result] null means the request failed (each id backs off), else one quote per id. */
	fun complete(ids: List<String>, result: Map<String, AuctionQuote>?, stale: Boolean, nowMs: Long) {
		inFlight.removeAll(ids.toSet())
		lookups++
		if (result == null) {
			failedLookups++
			for (id in ids) retryAtMs[id] = nowMs + failureBackoffMs
			return
		}
		for (id in ids) {
			retryAtMs.remove(id)
			entries[id] = Entry(result[id] ?: AuctionQuote(null, null), stale, nowMs)
		}
	}

	/** Forgets the per-id answers (the backend changed); the Bazaar list stays. */
	fun clearLookups() {
		entries.clear()
		retryAtMs.clear()
		pending.clear()
		inFlight.clear()
	}

	companion object {
		/** The backend's Bazaar list: item id → its display name there. */
		val LIST_NAMES_BY_ID: Map<String, String> = mapOf(
			"SHARD_HIDEONLEAF" to "Hideonleaf Shards",
			"SHARD_HIDEONBOX" to "Hideonbox Shards",
			"SHARD_HIDEONCAVE" to "Hideoncave Shards",
			"SHARD_HIDEONDRA" to "Hideondra Shards",
			"SHARD_HIDEONGEON" to "Hideongeon Shards",
			"SHARD_HIDEONGIFT" to "Hideongift Shards",
			"SHARD_HIDEONRING" to "Hideonring Shards",
			"SHARD_HIDEONSACK" to "Hideonsack Shards",
		)

		/** Used before live Bazaar prices arrive. Hypixel Bazaar instant-sell prices as of 2026-12-07. */
		val FALLBACK_INSTANT_SELL: Map<String, Double> = mapOf(
			"Hideonleaf Shards" to 39_279.0,
			"Hideonbox Shards" to 581_247.0,
			"Hideoncave Shards" to 140_180.0,
			"Hideondra Shards" to 233_480.0,
			"Hideongeon Shards" to 583_342.0,
			"Hideongift Shards" to 95_220.0,
			"Hideonring Shards" to 273_220.0,
			"Hideonsack Shards" to 231_056.0,
		)
	}
}

/**
 * Shared SkyBlock price cache of the mod (Hideonleaf shard tracker, macro profit HUD, loot tracker). Refreshes the
 * backend's Bazaar list every five minutes (developer backend first, production as fallback) and looks up unknown item
 * ids in batches of up to 32 on the same single background thread, one request at a time. Results are applied on the
 * client thread; all reads happen there too.
 */
object ItemPrices {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_item_prices")
	private const val LIST_REFRESH_MINUTES = 5L
	/** Gap between two Auction House lookups. */
	private const val LOOKUP_GAP_MS = 2_000L

	internal val book = PriceBook()
	private var scheduler: ScheduledExecutorService? = null
	private val listListeners = CopyOnWriteArrayList<(Map<String, Double>) -> Unit>()
	/** Logs a failed list refresh once, not every five minutes. Only touched on the refresher thread. */
	private var listFailureLogged = false
	private var lookupInFlight = false
	private var lastLookupStartMs = 0L
	private var lookupOrigin = ""
	private var lookupError = ""

	/** Starts the price thread and the Bazaar list refresh (first after 5 s); a second call does nothing. */
	fun start() {
		if (scheduler != null) return
		scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
			Thread(runnable, "xclipsen-price-refresher").apply { isDaemon = true }
		}.also { it.scheduleAtFixedRate(::refreshList, 5L, LIST_REFRESH_MINUTES * 60L, TimeUnit.SECONDS) }
	}

	fun shutdown() {
		scheduler?.shutdownNow()
		scheduler = null
		lookupInFlight = false
	}

	/** Called on the client thread after every Bazaar list refresh with display name → instant-sell price. */
	fun addListListener(listener: (Map<String, Double>) -> Unit) {
		listListeners += listener
	}

	/** Bazaar list price per unit of a display name; with [sellOffer] the lowest sell offer, else the top buy order. */
	data class BazaarPrice(val perUnit: Double, val live: Boolean)

	/**
	 * Price of a Bazaar list [displayName] (e.g. "Hideonleaf Shards"): the instant-sell price (top buy order), or with
	 * [sellOffer] the lowest sell offer. Before the first live refresh the hardcoded instant-sell fallback; else null.
	 */
	fun bazaarPrice(displayName: String, sellOffer: Boolean): BazaarPrice? =
		book.byName(displayName, sellOffer)?.let { quote -> quote.perUnit?.let { BazaarPrice(it, quote.live) } }

	/** Instant-sell price of a Bazaar list display name (live, else the fallback); null when neither is known. */
	fun instantSellByName(displayName: String): Double? = book.instantSellByName(displayName)

	fun knowsBazaarName(displayName: String): Boolean = book.knowsName(displayName)

	val listRefreshedAtMs: Long get() = book.listRefreshedMs

	/** Price of a SkyBlock item id for the chosen Bazaar side; asks the backend when it is not known (or stale). */
	internal fun quote(itemId: String, sellOffer: Boolean): PriceQuote = quotes(listOf(itemId), sellOffer).getValue(itemId)

	/** [quote] for many ids at once (one lookup request for all unknown ones). */
	internal fun quotes(itemIds: Collection<String>, sellOffer: Boolean): Map<String, PriceQuote> {
		val now = System.currentTimeMillis()
		val result = HashMap<String, PriceQuote>(itemIds.size * 2)
		val missing = ArrayList<String>()
		for (id in itemIds) {
			val quote = book.quote(id, sellOffer, now)
			result[id] = quote
			if (quote.perUnit == null && !quote.pending || !quote.live) missing += id
		}
		if (missing.isNotEmpty()) {
			request(missing)
			for (id in missing) if (result[id]?.perUnit == null) result[id] = book.quote(id, sellOffer, now)
		}
		return result
	}

	/** Queues lookups for [itemIds] (unknown or expired only) and sends the next batch when none is running. */
	internal fun request(itemIds: Collection<String>) {
		val now = System.currentTimeMillis()
		val origin = XclipsenIrcBridgeClient.instance?.config()?.let(::activeModBackendBaseUrl).orEmpty()
		if (origin != lookupOrigin) {
			lookupOrigin = origin
			book.clearLookups()
			lookupInFlight = false
		}
		var queued = false
		for (id in itemIds) queued = book.want(id, now) || queued
		if (queued || book.pendingCount > 0) pump(now)
	}

	private fun pump(nowMs: Long) {
		val executor = scheduler ?: return
		if (lookupInFlight || nowMs - lastLookupStartMs < LOOKUP_GAP_MS) return
		val backend = XclipsenIrcBridgeClient.instance?.backendBridge() ?: return
		val batch = book.takeBatch(ClientBackendBridgeService.MAX_AUCTION_PRICE_ITEMS)
		if (batch.isEmpty()) return
		lookupInFlight = true
		lastLookupStartMs = nowMs
		val origin = lookupOrigin
		try {
			executor.execute {
				val response = try {
					backend.fetchAuctionHousePrices(batch)
				} catch (exception: RuntimeException) {
					LOGGER.debug("Item price lookup failed", exception)
					null
				}
				Minecraft.getInstance().execute { completeLookup(batch, response, origin) }
			}
		} catch (_: RejectedExecutionException) {
			lookupInFlight = false
			book.complete(batch, null, stale = false, nowMs)
		}
	}

	private fun completeLookup(batch: List<String>, response: BackendAuctionHousePriceResponse?, origin: String) {
		if (origin != lookupOrigin) return
		lookupInFlight = false
		val now = System.currentTimeMillis()
		val result = response?.items?.associate { it.itemId to AuctionQuote(it.lowestBin, it.bazaarSellReference) }
		lookupError = if (response == null) "lookup failed" else ""
		val stale = response != null && (response.sources.lowestBin.stale || response.sources.bazaar.stale)
		book.complete(batch, result, stale, now)
		if (book.pendingCount > 0) pump(now)
	}

	private fun refreshList() {
		// An exception escaping a scheduleAtFixedRate task cancels every later refresh.
		try {
			refreshListOnce()
		} catch (exception: RuntimeException) {
			LOGGER.warn("Bazaar price refresh failed", exception)
		}
	}

	private fun refreshListOnce() {
		val backend = XclipsenIrcBridgeClient.instance?.backendBridge() ?: return
		val payload: BackendPricePayload? = backend.fetchSkyblockPrices()
		if (payload == null) {
			if (!listFailureLogged) {
				listFailureLogged = true
				LOGGER.warn("Could not load live Bazaar prices; using fallback prices until a refresh succeeds")
			}
			return
		}
		listFailureLogged = false
		val prices = payload.prices
		val generation = ClientSessionLifecycle.snapshot()
		Minecraft.getInstance().execute {
			if (!ClientSessionLifecycle.isCurrent(generation)) return@execute
			book.applyList(prices, System.currentTimeMillis())
			val fresh = book.listInstantSell
			for (listener in listListeners) listener(fresh)
			LOGGER.debug("Bazaar prices refreshed: {}", fresh)
		}
	}

	fun statusLine(): String {
		val now = System.currentTimeMillis()
		val listAge = book.listRefreshedMs.takeIf { it > 0L }?.let { TrackerFormat.duration(now - it) + " ago" } ?: "never"
		return "bazaarList=${book.listSides.size} (refreshed $listAge), lookups cached=${book.cachedCount} " +
			"unpriced=${book.unpricedCount} pending=${book.pendingCount} inFlight=${book.inFlightCount} " +
			"done=${book.lookups} failed=${book.failedLookups}${if (lookupError.isBlank()) "" else ", last=$lookupError"}"
	}
}
