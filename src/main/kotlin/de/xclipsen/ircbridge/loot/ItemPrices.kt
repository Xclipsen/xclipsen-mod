package de.xclipsen.ircbridge.loot

import de.xclipsen.ircbridge.ClientBackendBridgeService
import de.xclipsen.ircbridge.TrackerFormat
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.activeModBackendBaseUrl
import net.minecraft.client.Minecraft
import org.slf4j.LoggerFactory
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The unit price of one item for the chosen Bazaar side. [perUnit] is null when the item has no price (yet: [pending]).
 * [live] is false for an old or stale answer; [approximate] marks a Bazaar item priced at its sell offers although
 * Instant Sell was asked, because its buy orders are not known.
 */
internal data class PriceQuote(
	val perUnit: Double?,
	val live: Boolean = true,
	val approximate: Boolean = false,
	val pending: Boolean = false,
) {
	companion object {
		val UNPRICED = PriceQuote(null, live = false)
		val PENDING = PriceQuote(null, live = false, pending = true)
	}
}

/**
 * What the backend knows about one item: the top buy order ([instantSell]) and the lowest sell offer ([sellOffer]) on
 * the Bazaar, the mean of the first sell offers there ([sellReference]) and the lowest BIN of the Auction House.
 */
internal data class MarketPrice(
	val instantSell: Double? = null,
	val sellOffer: Double? = null,
	val sellReference: Double? = null,
	val lowestBin: Double? = null,
) {
	val none: Boolean get() = instantSell == null && sellOffer == null && sellReference == null && lowestBin == null
}

/** The price cache of [ItemPrices] and its lookup queue, without Minecraft or threads (client thread only), so it is unit tested. */
internal class PriceBook(
	private val ttlMs: Long = 5 * 60_000L,
	private val maxAgeMs: Long = 60 * 60_000L,
	private val negativeTtlMs: Long = 30 * 60_000L,
	private val failureBackoffMs: Long = 30_000L,
	private val maxEntries: Int = 1024,
	private val maxPending: Int = 256,
) {
	/** An answer; [stale] when the backend answered from an old copy or without one of its sources. */
	private class Entry(val price: MarketPrice, val stale: Boolean, val receivedMs: Long)

	private val entries = object : LinkedHashMap<String, Entry>(64, 0.75f, true) {
		override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean = size > maxEntries
	}
	private val retryAtMs = HashMap<String, Long>()
	private val pending = LinkedHashSet<String>()
	private val inFlight = HashSet<String>()

	var failedLookups = 0L
		private set
	val pendingCount: Int get() = pending.size
	val inFlightCount: Int get() = inFlight.size
	val cachedCount: Int get() = entries.size

	fun quote(itemId: String, sellOffer: Boolean, nowMs: Long): PriceQuote {
		val entry = entries[itemId]?.takeIf { nowMs - it.receivedMs <= maxAgeMs }
		if (entry != null) {
			val live = !entry.stale && nowMs - entry.receivedMs <= ttlMs * 2
			val price = entry.price
			(if (sellOffer) price.sellOffer else price.instantSell)?.let { return PriceQuote(it, live) }
			price.sellReference?.let { return PriceQuote(it, live, approximate = !sellOffer) }
			price.lowestBin?.let { return PriceQuote(it, live) }
		}
		return if (itemId in pending || itemId in inFlight) PriceQuote.PENDING else PriceQuote.UNPRICED
	}

	/** Queues a lookup for [itemId] unless its answer is fresh, a failed one backs off, or the id is not valid. */
	fun want(itemId: String, nowMs: Long) {
		if (itemId in pending || itemId in inFlight || pending.size >= maxPending) return
		entries[itemId]?.let { entry ->
			// "No price" is kept longer, but not when a source was missing.
			val keepMs = if (entry.price.none && !entry.stale) negativeTtlMs else ttlMs
			if (nowMs - entry.receivedMs in 0L until keepMs) return
		}
		if ((retryAtMs[itemId] ?: 0L) > nowMs || !ClientBackendBridgeService.isValidAuctionItemId(itemId)) return
		pending += itemId
	}

	/** Up to [max] queued ids, now in flight. */
	fun takeBatch(max: Int): List<String> {
		val batch = pending.take(max)
		pending.removeAll(batch.toSet())
		inFlight.addAll(batch)
		return batch
	}

	/** The answer for [ids]: null means the request failed (each id backs off), an id without a price may be missing. */
	fun complete(ids: List<String>, prices: Map<String, MarketPrice>?, stale: Boolean, nowMs: Long) {
		inFlight.removeAll(ids.toSet())
		if (prices == null) {
			failedLookups++
			for (id in ids) retryAtMs[id] = nowMs + failureBackoffMs
			return
		}
		for (id in ids) {
			retryAtMs.remove(id)
			entries[id] = Entry(prices[id] ?: MarketPrice(), stale, nowMs)
		}
	}

	fun clear() {
		entries.clear()
		retryAtMs.clear()
		pending.clear()
		inFlight.clear()
	}
}

/**
 * Prices of SkyBlock items by [de.xclipsen.ircbridge.SkyBlockItemIds.priceId], from the mod backend: the Auction House
 * route says for up to 32 ids at once which are on the Bazaar and what the others cost as lowest BIN, the Bazaar route
 * then gives both sides of those that are. One lookup at a time on a background thread, at least [LOOKUP_GAP_MS] apart;
 * answers are applied and read on the client thread.
 */
internal object ItemPrices {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_item_prices")
	private const val LOOKUP_GAP_MS = 2_000L

	private class Answer(val prices: Map<String, MarketPrice>, val stale: Boolean)

	private val book = PriceBook()
	private val executor = ThreadPoolExecutor(
		1, 1, 30L, TimeUnit.SECONDS, ArrayBlockingQueue(1),
		{ runnable -> Thread(runnable, "xclipsen-item-prices").apply { isDaemon = true } },
	).apply { allowCoreThreadTimeOut(true) }
	private var lookupInFlight = false
	private var lastLookupMs = 0L
	/** Backend the cached prices come from; another one starts over. */
	private var origin = ""

	/** The price of each id for the chosen Bazaar side as known now; unknown and old ones are looked up in the background. */
	fun quotes(itemIds: Collection<String>, sellOffer: Boolean): Map<String, PriceQuote> {
		val now = System.currentTimeMillis()
		val active = XclipsenIrcBridgeClient.instance?.config()?.let(::activeModBackendBaseUrl).orEmpty()
		if (active != origin) {
			origin = active
			book.clear()
			lookupInFlight = false
		}
		for (id in itemIds) book.want(id, now)
		lookUpNext(now)
		return itemIds.associateWith { book.quote(it, sellOffer, now) }
	}

	fun shutdown() {
		executor.shutdownNow()
	}

	fun statusLine(): String =
		"cached=${book.cachedCount} pending=${book.pendingCount} inFlight=${book.inFlightCount} failed=${book.failedLookups} " +
			"last=${if (lastLookupMs == 0L) "never" else TrackerFormat.duration(System.currentTimeMillis() - lastLookupMs) + " ago"}"

	private fun lookUpNext(nowMs: Long) {
		if (lookupInFlight || book.pendingCount == 0 || nowMs - lastLookupMs < LOOKUP_GAP_MS) return
		val backend = XclipsenIrcBridgeClient.instance?.backendBridge() ?: return
		val batch = book.takeBatch(ClientBackendBridgeService.MAX_AUCTION_PRICE_ITEMS)
		val askedOrigin = origin
		lookupInFlight = true
		lastLookupMs = nowMs
		try {
			executor.execute {
				val answer = try {
					lookUp(backend, batch)
				} catch (exception: RuntimeException) {
					LOGGER.warn("Item price lookup failed", exception)
					null
				}
				Minecraft.getInstance().execute {
					if (askedOrigin != origin) return@execute
					lookupInFlight = false
					book.complete(batch, answer?.prices, answer?.stale == true, System.currentTimeMillis())
				}
			}
		} catch (_: RejectedExecutionException) {
			lookupInFlight = false
			book.complete(batch, null, stale = false, nowMs)
		}
	}

	/** Blocks on the backend: price thread only. */
	private fun lookUp(backend: ClientBackendBridgeService, itemIds: List<String>): Answer? {
		val auction = backend.fetchAuctionHousePrices(itemIds) ?: return null
		val onBazaar = auction.items.filter { it.bazaarSellReference != null }.map { it.itemId }
		val bazaar = if (onBazaar.isEmpty()) emptyMap() else backend.fetchBazaarPrices(onBazaar)?.prices.orEmpty()
		val prices = auction.items.associate { item ->
			val sides = bazaar[item.itemId]
			item.itemId to MarketPrice(
				instantSell = sides?.sellPrice?.takeIf(::isPrice),
				sellOffer = sides?.buyPrice?.takeIf(::isPrice),
				sellReference = item.bazaarSellReference,
				lowestBin = item.lowestBin,
			)
		}
		return Answer(prices, stale = auction.partial || auction.sources.lowestBin.stale || auction.sources.bazaar.stale)
	}

	private fun isPrice(value: Double): Boolean = value.isFinite() && value > 0.0
}
