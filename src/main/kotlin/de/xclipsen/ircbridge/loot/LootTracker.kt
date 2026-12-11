package de.xclipsen.ircbridge.loot

import de.xclipsen.ircbridge.TrackerFileStore
import de.xclipsen.ircbridge.TrackerFormat
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.network.chat.Component
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.util.Locale
import java.util.UUID

/** A counter of a snapshot (kills of one mob, or another counter) with its rate over the bot's running time. */
data class LootCounterRow(val label: String, val count: Long, val perHour: Double?)

/** One kind of drop of a snapshot, valued at the current price ([unitPrice]/[value] null: unpriced or [pending]). */
data class LootDropRow(
	val id: String,
	val name: String,
	val count: Long,
	val perHour: Double?,
	val unitPrice: Double?,
	val value: Double?,
	val valuePerHour: Double?,
	/** "Bazaar", "Lowest BIN", "Fallback" or "" when unpriced. */
	val priceSource: String,
	/** Instant Sell asked, but only the Bazaar sell-offer reference is known for this item. */
	val approximate: Boolean,
	val pending: Boolean,
)

/**
 * Everything a profit HUD shows for one [scope], valued at the prices of the moment ([priceLabel] side). [drops] are the
 * top drops (most valuable first, then unpriced ones by count); [otherDrops]/[otherDropsValue] sum up the rest.
 * [profit] = coins + the value of all priced drops − [costs]. Rates are null during the first minute of bot time.
 */
data class LootSnapshot(
	val scope: LootScope,
	val source: String,
	val running: Boolean,
	val spotId: String?,
	val spotName: String?,
	val activeMs: Long,
	val runMs: Long,
	val runs: Long,
	/** Epoch ms of the last stop (0 before the first): a HUD may linger for a while after it. */
	val stoppedAtMs: Long,
	val coins: Double,
	val coinsPerHour: Double?,
	val kills: Long,
	val killsPerHour: Double?,
	val killRows: List<LootCounterRow>,
	val counterRows: List<LootCounterRow>,
	val drops: List<LootDropRow>,
	val otherDrops: Long,
	val otherDropsValue: Double,
	val dropKinds: Int,
	val dropsValue: Double,
	val dropsValuePerHour: Double?,
	val unpricedKinds: Int,
	val pendingKinds: Int,
	val profit: Double,
	val profitPerHour: Double?,
	/** "Instant Sell" or "Sell Offer". */
	val priceLabel: String,
	/** False when some value comes from the hardcoded fallback or a stale price source. */
	val pricesLive: Boolean,
	val approximate: Boolean,
	/** A short note for the price row: "offline", "~ Sell Offer ref" or null. */
	val priceNote: String?,
	/** Coins the run paid itself (slayer quests). */
	val costs: Double = 0.0,
)

/**
 * Loot and profit tracking for the bots, first the Spot Farming bot: kills (counted by the bot), coins (purse gains from
 * the sidebar), drops ("… DROP!" chat lines, "[Sacks]" summaries and inventory gains, each counted once, see
 * [DropLedger]) valued with [ItemPrices]. Tallies: this launch's session, every farm spot and the lifetime, the latter two
 * persisted per Minecraft account in `config/Xclipsen/loot/<uuid>.<source>.json`. Everything runs on the client thread;
 * files are written on the thread of a [TrackerFileStore].
 *
 * Hooks (the client calls them): [init], [onGameMessage] (every game message), [onTick] (every client tick),
 * [onWorldChange] (world change and disconnect), [shutdown] (client stop).
 */
object LootTracker {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_loot")
	const val DEFAULT_SOURCE = "spotfarm"
	private const val SAVE_INTERVAL_MS = 60_000L
	private const val INVENTORY_INTERVAL_TICKS = 5L
	private const val PURSE_INTERVAL_TICKS = 10L
	/** Ticks to wait after a container screen closed before the next inventory baseline (server corrections). */
	private const val SCREEN_SETTLE_TICKS = 10
	/** Ticks to wait after a world change before the next inventory baseline (the server resends the inventory). */
	private const val WORLD_SETTLE_TICKS = 40
	/** A "[Sacks]" summary covers the last 10 s: a server container open in that window may have been a deposit. */
	private const val SACK_WINDOW_MS = 12_000L
	private val SOURCE_PATTERN = Regex("^[a-z0-9_-]{1,32}$")
	/** How long [hudVisible] stays true after a stop, so the result of the run can still be read. */
	const val HUD_LINGER_MS = 120_000L

	private val store = TrackerFileStore(LootFile::class.java, LOGGER, "xclipsen-loot-save", "loot tallies")

	internal val tally = ProfitTally()
	private val ledger = DropLedger(tally)
	private val inventory = InventoryDiff()
	private val purse = PurseWatcher()

	private var source = DEFAULT_SOURCE
	private var profileId: UUID? = null
	private var dataPath: Path? = null
	private var dirty = false
	private var lastSaveMs = 0L
	private var tick = 0L
	private var settleTicks = 0
	private var lastServerScreenMs = 0L
	private var lastPurse = PurseWatcher.Reading(PurseWatcher.Outcome.NONE)
	private var lastDrop = ""
	private var skippedSackAdditions = 0L

	/** At client start, after the config: loads the account's tallies and starts the shared price refresher. */
	fun init() {
		ItemPrices.start()
		ensureProfile(source)
	}

	val running: Boolean get() = tally.running

	/** While a run counts, and [lingerMs] after its stop (a reset of the session ends that). */
	fun hudVisible(lingerMs: Long = HUD_LINGER_MS): Boolean {
		if (tally.running) return true
		val stoppedAt = tally.clock.lastStopMs()
		return stoppedAt > 0L && System.currentTimeMillis() - stoppedAt in 0L..lingerMs
	}

	/**
	 * Starts counting a run of [source] (e.g. "spotfarm": names the file) at the farm spot [spotId] ([spotName] is shown).
	 * False when a run is already counting or an argument is unusable. Kills come from [countKill]; coins and drops are
	 * detected while the run counts and up to [ActiveClock.LATE_GRACE_MS] after [stop].
	 */
	fun start(source: String, spotId: String, spotName: String): Boolean {
		if (tally.running) return false
		val sourceKey = source.trim().lowercase(Locale.ROOT).takeIf(SOURCE_PATTERN::matches) ?: return false
		val spot = LootScope.spotId(spotId) ?: return false
		ensureProfile(sourceKey)
		val now = System.currentTimeMillis()
		if (!tally.start(spot, LootText.label(spotName, spot, LootText.MAX_NAME_LENGTH), now)) return false
		inventory.rebaseline()
		purse.reset()
		settleTicks = 0
		dirty = true
		LOGGER.debug("[Loot] START {} at {}", sourceKey, spot)
		return true
	}

	/** Ends the run (its time is booked) and saves; drops of the last kill still count for a few seconds. */
	fun stop() {
		if (!tally.running) return
		tally.stop(System.currentTimeMillis())
		save()
		LOGGER.debug("[Loot] STOP {}", tally.spotId)
	}

	/** One kill of a mob [label] (e.g. "Golden Ghoul"); false when no run counts. */
	fun countKill(label: String): Boolean {
		val counted = tally.countKill(label, System.currentTimeMillis())
		if (counted) dirty = true
		return counted
	}

	/** Books [coins] the run paid (a slayer quest's cost); false when no run counts. */
	fun bookCost(coins: Double): Boolean {
		val booked = tally.addCost(coins, System.currentTimeMillis())
		if (booked) dirty = true
		return booked
	}

	/** Adds [amount] to the counter [label] (e.g. "Deaths"); false when no run counts. */
	fun count(label: String, amount: Long = 1L): Boolean {
		val counted = tally.count(label, amount, System.currentTimeMillis())
		if (counted) dirty = true
		return counted
	}

	/** Clears one tally. Spot and lifetime resets cannot be undone: commands must ask for a confirmation first. */
	fun reset(scope: LootScope) {
		ensureProfile(source)
		tally.reset(scope, System.currentTimeMillis())
		if (scope != LootScope.Session) save()
	}

	// ── Hooks ──────────────────────────────────────────────────────────

	/** Every game message (ClientReceiveMessageEvents.GAME): drop lines and "[Sacks]" summaries. */
	fun onGameMessage(message: Component, overlay: Boolean) {
		if (overlay) return
		val now = System.currentTimeMillis()
		if (!tally.acceptsEvents(now)) return
		val text = message.string
		val drop = DropMessages.parse(text)
		if (drop != null) {
			if (ledger.onChatDrop(drop.name, drop.amount, now) > 0L) dirty = true
			ItemPrices.request(listOf(ledger.keyFor(drop.name)))
			lastDrop = "${drop.kind} ${drop.amount}x ${drop.name}${drop.magicFind?.let { " (MF $it)" }.orEmpty()}"
			return
		}
		if (!SackMessages.isSummary(text)) return
		val additionsCount = lastServerScreenMs == 0L || now - lastServerScreenMs >= SACK_WINDOW_MS
		val wanted = ArrayList<String>()
		for (hover in LootHover.texts(message)) {
			for (change in SackMessages.parseHover(hover)) {
				if (change.delta > 0 && !additionsCount) {
					skippedSackAdditions += change.delta
					continue
				}
				if (ledger.onSackChange(change.name, change.delta, now) != 0L) dirty = true
				if (change.delta > 0) wanted += ledger.keyFor(change.name)
			}
		}
		if (wanted.isNotEmpty()) ItemPrices.request(wanted)
	}

	/** Every client tick: saves now and then, and while a run counts reads the inventory and the purse. */
	fun onTick(client: Minecraft) {
		tick++
		ensureProfile(source)
		val now = System.currentTimeMillis()
		val screen = client.gui.screen()
		val containerOpen = screen is AbstractContainerScreen<*>
		val serverScreen = containerOpen && screen !is InventoryScreen && screen !is CreativeModeInventoryScreen
		if (serverScreen) lastServerScreenMs = now
		if ((dirty || tally.running) && now - lastSaveMs >= SAVE_INTERVAL_MS) save()
		if (!tally.acceptsEvents(now)) {
			inventory.rebaseline()
			purse.reset()
			return
		}
		val player = client.player ?: return
		when {
			containerOpen -> {
				inventory.rebaseline()
				settleTicks = SCREEN_SETTLE_TICKS
			}
			settleTicks > 0 -> settleTicks--
			tick % INVENTORY_INTERVAL_TICKS == 0L -> readInventory(player.inventory, now)
		}
		if (tick % PURSE_INTERVAL_TICKS == 0L) {
			val reading = purse.read(PurseLines.find(LootSidebar.lines(client)), now, serverScreen, lastServerScreenMs)
			if (reading.outcome != PurseWatcher.Outcome.NONE) lastPurse = reading
			if (reading.outcome == PurseWatcher.Outcome.GAIN && tally.addCoins(reading.delta, now)) dirty = true
		}
	}

	/** World change or disconnect: the inventory and purse start a new baseline once the new world settled. */
	fun onWorldChange() {
		inventory.rebaseline()
		purse.reset()
		settleTicks = WORLD_SETTLE_TICKS
		SkyBlockItems.clearCache()
	}

	/** Client stop: books the running time and writes the tallies right away. */
	fun shutdown() {
		tally.stop(System.currentTimeMillis())
		save(sync = true)
		store.shutdown()
	}

	// ── Snapshots ──────────────────────────────────────────────────────

	/**
	 * The rows of a profit HUD for [scope]: drops valued at the Instant Sell price, or with [sellOffer] at the Sell Offer
	 * price; at most [maxDrops] drop rows. Cheap enough for a HUD that rebuilds a few times per second.
	 */
	fun snapshot(scope: LootScope, sellOffer: Boolean, maxDrops: Int = 8): LootSnapshot {
		val now = System.currentTimeMillis()
		val totals = tally.totals(scope) ?: LootTotals()
		val spotId = (scope as? LootScope.Spot)?.id ?: tally.spotId
		val scopeRuns = tally.running && (scope !is LootScope.Spot || scope.id == tally.spotId)
		val activeMs = tally.activeMs(scope, now)
		val quotes = ItemPrices.quotes(totals.items.keys, sellOffer)
		val rows = totals.items.map { (id, item) ->
			val quote = quotes[id] ?: PriceQuote.UNPRICED
			val value = quote.perUnit?.let { it * item.count }
			LootDropRow(
				id = id,
				name = item.name.ifBlank { id },
				count = item.count,
				perHour = ProfitMath.perHour(item.count.toDouble(), activeMs),
				unitPrice = quote.perUnit,
				value = value,
				valuePerHour = value?.let { ProfitMath.perHour(it, activeMs) },
				priceSource = sourceLabel(quote.source),
				approximate = quote.approximate,
				pending = quote.pending,
			)
		}.sortedWith(compareByDescending<LootDropRow> { it.value ?: -1.0 }.thenByDescending { it.count })
		val shown = rows.take(maxDrops.coerceAtLeast(0))
		val rest = rows.drop(shown.size)
		val dropsValue = rows.sumOf { it.value ?: 0.0 }
		val priced = rows.filter { it.value != null }
		val pricedQuotes = priced.mapNotNull { quotes[it.id] }
		val live = pricedQuotes.all { it.live }
		val approximate = pricedQuotes.any { it.approximate }
		val profit = totals.coins + dropsValue - totals.costs
		return LootSnapshot(
			scope = scope,
			source = source,
			running = scopeRuns,
			spotId = spotId,
			spotName = spotId?.let { tally.spot(it)?.name },
			activeMs = activeMs,
			runMs = if (scopeRuns) tally.clock.currentRunMs(now) else 0L,
			runs = totals.runs,
			stoppedAtMs = tally.clock.lastStopMs(),
			coins = totals.coins,
			coinsPerHour = ProfitMath.perHour(totals.coins, activeMs),
			kills = totals.totalKills,
			killsPerHour = ProfitMath.perHour(totals.totalKills.toDouble(), activeMs),
			killRows = counterRows(totals.kills, activeMs),
			counterRows = counterRows(totals.counters, activeMs),
			drops = shown,
			otherDrops = rest.sumOf { it.count },
			otherDropsValue = rest.sumOf { it.value ?: 0.0 },
			dropKinds = rows.size,
			dropsValue = dropsValue,
			dropsValuePerHour = ProfitMath.perHour(dropsValue, activeMs),
			unpricedKinds = rows.count { it.value == null && !it.pending },
			pendingKinds = rows.count { it.pending },
			profit = profit,
			profitPerHour = ProfitMath.perHour(profit, activeMs),
			priceLabel = priceLabel(sellOffer),
			pricesLive = live,
			approximate = approximate,
			priceNote = when {
				!live -> "offline"
				approximate -> "~ Sell Offer ref"
				else -> null
			},
			costs = totals.costs,
		)
	}

	fun priceLabel(sellOffer: Boolean): String = if (sellOffer) "Sell Offer" else "Instant Sell"

	/** For `/xclipsen dev loot status`. */
	fun statusLine(): String {
		val now = System.currentTimeMillis()
		val session = tally.session
		val lifetime = tally.lifetime
		val spot = tally.spotId?.let(tally::spot)
		return "running=${tally.running}, source=$source, spot=${spot?.let { "${it.id} (${it.name})" } ?: "none"}, " +
			"session kills=${session.totalKills} coins=${TrackerFormat.compact(session.coins)} drops=${session.items.values.sumOf { it.count }} " +
			"kinds=${session.items.size} active=${TrackerFormat.duration(tally.activeMs(LootScope.Session, now))} runs=${session.runs}, " +
			"lifetime kills=${lifetime.totalKills} coins=${TrackerFormat.compact(lifetime.coins)} active=${TrackerFormat.duration(tally.activeMs(LootScope.Lifetime, now))}, " +
			"spots=${tally.spotList().size}, purse=${purse.baseline?.let(TrackerFormat::compact) ?: "none"} (${lastPurse.outcome.name.lowercase(Locale.ROOT)}), " +
			"inventory=${if (inventory.hasBaseline) "tracking" else "waiting"}, credits=${ledger.openCredits}, " +
			"skippedSackAdds=$skippedSackAdditions, lastDrop=${lastDrop.ifBlank { "none" }}, prices: ${ItemPrices.statusLine()}, " +
			"file=${dataPath?.fileName ?: "none"}"
	}

	// ── Internals ──────────────────────────────────────────────────────

	private fun readInventory(playerInventory: net.minecraft.world.entity.player.Inventory, now: Long) {
		val changes = inventory.diff(SkyBlockItems.countInventory(playerInventory))
		if (changes.isEmpty()) return
		val gained = ArrayList<String>()
		for (change in changes) {
			if (ledger.onInventoryChange(change.id, change.name, change.delta, now) != 0L) dirty = true
			if (change.delta > 0) gained += change.id
		}
		if (gained.isNotEmpty()) ItemPrices.request(gained)
	}

	private fun counterRows(counts: Map<String, Long>, activeMs: Long): List<LootCounterRow> =
		counts.entries.sortedByDescending { it.value }.map { LootCounterRow(it.key, it.value, ProfitMath.perHour(it.value.toDouble(), activeMs)) }

	private fun sourceLabel(source: PriceSource): String = when (source) {
		PriceSource.BAZAAR -> "Bazaar"
		PriceSource.AUCTION_BIN -> "Lowest BIN"
		PriceSource.FALLBACK -> "Fallback"
		PriceSource.NONE -> ""
	}

	/** Loads the tallies of the current account and [wanted] source when either changed (the old ones are saved first). */
	private fun ensureProfile(wanted: String) {
		val id = Minecraft.getInstance().user.profileId
		if (id == profileId && wanted == source && dataPath != null) return
		val now = System.currentTimeMillis()
		if (dataPath != null) {
			tally.stop(now)
			save(sync = true)
		}
		profileId = id
		source = wanted
		val path = FabricLoader.getInstance().configDir.resolve("Xclipsen").resolve("loot")
			.resolve("${id.toString().lowercase(Locale.ROOT)}.$wanted.json")
		dataPath = path
		LootFiles.adopt(store.load(path), tally, now)
		tally.reset(LootScope.Session, now)
		ledger.clear()
		inventory.rebaseline()
		purse.reset()
		dirty = false
		lastSaveMs = now
	}

	/** Books the running time, then writes the spot and lifetime tallies off the client thread (or here with [sync]). */
	private fun save(sync: Boolean = false) {
		val path = dataPath ?: return
		val now = System.currentTimeMillis()
		tally.checkpoint(now)
		dirty = false
		lastSaveMs = now
		store.save(path, LootFiles.toFile(tally), sync)
	}
}

/** The file `config/Xclipsen/loot/<uuid>.<source>.json` (version 1); Gson reads and writes it as is. */
class LootFile {
	@JvmField var version: Int = LootFiles.VERSION
	@JvmField var lifetime: LootTotals? = null
	/** Farm spot id → its tally. */
	@JvmField var spots: MutableMap<String, LootSpotFile>? = null
}

class LootSpotFile {
	@JvmField var name: String = ""
	@JvmField var lastUsedMs: Long = 0L
	@JvmField var totals: LootTotals? = null
}

/** Conversion between [ProfitTally] and [LootFile]. */
internal object LootFiles {
	const val VERSION = 1

	fun toFile(tally: ProfitTally): LootFile = LootFile().also { file ->
		file.lifetime = tally.lifetime
		file.spots = tally.spotList().associateTo(LinkedHashMap()) { spot ->
			spot.id to LootSpotFile().also {
				it.name = spot.name
				it.lastUsedMs = spot.lastUsedMs
				it.totals = spot.totals
			}
		}
	}

	/** Adopts a loaded file (null or unknown parts become empty tallies; bad spot ids are dropped). */
	fun adopt(file: LootFile?, tally: ProfitTally, nowMs: Long) {
		val rawSpots: Map<*, *>? = file?.spots
		val spots = rawSpots.orEmpty().entries.mapNotNull { (key, value) ->
			val id = (key as? String)?.let(LootScope::spotId)?.takeIf { it == key } ?: return@mapNotNull null
			val spot = value as? LootSpotFile ?: return@mapNotNull null
			val name: String? = spot.name
			ProfitTally.Spot(id, LootText.label(name.orEmpty(), id, LootText.MAX_NAME_LENGTH), spot.totals ?: LootTotals(), spot.lastUsedMs.coerceAtLeast(0L))
		}
		tally.adopt(file?.lifetime ?: LootTotals(), spots, nowMs)
	}
}
