package de.xclipsen.ircbridge.loot

import de.xclipsen.ircbridge.ChatHover
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.TrackerBackendSync
import de.xclipsen.ircbridge.TrackerFileStore
import de.xclipsen.ircbridge.TrackerFormat
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Inventory
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.util.Locale
import java.util.UUID

/** The kills of one mob in a snapshot, with their rate over the bot's running time. */
data class LootKillRow(val label: String, val count: Long, val perHour: Double?)

/** One kind of drop in a snapshot; [value] is null while its price is [pending], without a price and when [countOnly]. */
data class LootDropRow(
	val id: String,
	val name: String,
	val count: Long,
	val value: Double?,
	/** Instant Sell asked, but only the sell offers are known for this item. */
	val approximate: Boolean = false,
	val pending: Boolean = false,
	/** A Rift item without a value: listed by its count, not as an unpriced one. */
	val countOnly: Boolean = false,
)

/**
 * Everything a profit HUD shows for one [scope], valued at the prices of the moment ([priceLabel] side). [drops] are the
 * top drops (most valuable first, then by count); [otherDrops]/[otherDropsValue] sum up the rest. [profit] = coins + the
 * value of all priced drops − [costs]; [motes] are never part of it. Rates are null during the first minute of bot time.
 */
data class LootSnapshot(
	val scope: LootScope,
	val running: Boolean,
	val placeId: String?,
	val placeName: String?,
	val activeMs: Long,
	val runMs: Long,
	val runs: Long,
	val kills: Long,
	val killsPerHour: Double?,
	val killRows: List<LootKillRow>,
	val coins: Double,
	val coinsPerHour: Double?,
	/** Motes gained in the Rift, a currency of its own. */
	val motes: Double,
	val motesPerHour: Double?,
	/** The player is in the Rift now, where the sidebar shows Motes instead of the purse. */
	val inRift: Boolean,
	val drops: List<LootDropRow>,
	/** Items of the kinds [drops] leaves out. */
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
	/** A short note for the price row: "offline", "~ sell offers" or null. */
	val priceNote: String?,
	/** Coins a bot spent on slayer quests. */
	val costs: Double = 0.0,
)

/**
 * Loot and profit tracking for the bots that kill mobs: kills (counted by the bot), coins and Motes (sidebar gains) and
 * drops ("… DROP!" chat lines, "[Sacks]" summaries and inventory gains, each counted once, see [DropLedger]) valued with
 * [ItemPrices]. Tallies: this launch's session, every place (island) and the lifetime, the latter two kept per Minecraft
 * account in `config/Xclipsen/loot/<uuid>.<source>.json`; the lifetime of Mob Killing is the one of all devices with Backend
 * Sync on ([TrackerBackendSync]). Everything runs on the client thread; prices and files have
 * their own threads. Details: `docs/loot-tracking.md`.
 */
object LootTracker {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_loot")
	const val DEFAULT_SOURCE = "mobkilling"
	/** How long [hudVisible] stays true after a stop, so the result of the run can still be read. */
	const val HUD_LINGER_MS = 120_000L
	private const val SAVE_INTERVAL_MS = 60_000L
	private const val INVENTORY_INTERVAL_TICKS = 5L
	private const val SIDEBAR_INTERVAL_TICKS = 10L
	/** Ticks to wait after a container screen closed before the next inventory baseline (server corrections). */
	private const val SCREEN_SETTLE_TICKS = 10
	/** Ticks to wait after a world change before the next inventory baseline (the server resends the inventory). */
	private const val WORLD_SETTLE_TICKS = 40
	/** A "[Sacks]" summary covers the last 10 s: a server container open in that window may have been a deposit. */
	private const val SACK_WINDOW_MS = 12_000L
	private val SOURCE_PATTERN = Regex("^[a-z0-9_-]{1,32}$")

	private val store = TrackerFileStore(LootFile::class.java, LOGGER, "xclipsen-loot-save", "loot tallies")
	private val tally = ProfitTally()
	/** Display names of the lifetime's items; the backend knows only their ids. */
	private val names = HashMap<String, String>()
	/** The lifetime lives here; it goes to the backend only with Backend Sync on, and until then waits in its file. */
	private val sync = TrackerBackendSync(
		kind = "loot-$DEFAULT_SOURCE",
		label = "Mob Killing lifetime",
		logger = LOGGER,
		legacyType = LootTotals::class.java,
		toCounts = LootCounts::of,
		fromCounts = { LootCounts.totals(it, names) },
		current = {
			tally.checkpoint(System.currentTimeMillis())
			tally.lifetime
		},
		apply = { tally.adoptLifetime(it, System.currentTimeMillis()) },
		movable = LootCounts::isDrop,
	)
	private val ledger = DropLedger(tally)
	private val inventory = InventoryDiff()
	private val purse = BalanceWatcher(BalanceWatcher.MAX_COINS_GAIN)
	private val motes = BalanceWatcher(BalanceWatcher.MAX_MOTES_GAIN)

	private var source = DEFAULT_SOURCE
	private var profileId: UUID? = null
	private var dataPath: Path? = null
	private var dirty = false
	private var lastSaveMs = 0L
	private var tick = 0L
	private var settleTicks = 0
	private var lastServerScreenMs = 0L
	private var lastDrop = "none"

	val running: Boolean get() = tally.running

	/**
	 * Starts counting a run of [source] (`[a-z0-9_-]{1,32}`, it names the file) at the place [placeId], the island the bot
	 * works on ([placeName] is shown). False when a run is already counting or an argument is unusable. Kills come from
	 * [countKill]; coins, Motes and drops are detected while the run counts and up to [ActiveClock.LATE_GRACE_MS] after
	 * [stop].
	 */
	fun start(source: String, placeId: String, placeName: String): Boolean {
		if (tally.running) return false
		val sourceKey = source.trim().lowercase(Locale.ROOT).takeIf(SOURCE_PATTERN::matches) ?: return false
		val place = LootScope.placeId(placeId) ?: return false
		ensureProfile(sourceKey)
		if (!tally.start(place, LootText.label(placeName, place, LootText.MAX_NAME_LENGTH), System.currentTimeMillis())) return false
		dirty = true
		LOGGER.debug("Loot run {} started at {}", sourceKey, place)
		return true
	}

	/** Ends the run (its time is booked) and saves; the loot of the last kill still counts for a few seconds. */
	fun stop() {
		if (!tally.running) return
		tally.stop(System.currentTimeMillis())
		save()
		LOGGER.debug("Loot run stopped at {}", tally.placeId)
	}

	/** One kill of a mob [label] (e.g. "Golden Ghoul"); false when no run counts. */
	fun countKill(label: String): Boolean {
		val counted = tally.countKill(label, System.currentTimeMillis())
		if (counted) dirty = true
		return counted
	}

	/** Takes [coins] a bot spent (a slayer quest) off the profit; false when no run counts. */
	fun bookCosts(coins: Double): Boolean {
		val booked = tally.addCosts(coins, System.currentTimeMillis())
		if (booked) dirty = true
		return booked
	}

	/** While a run counts, and [lingerMs] after its stop (a reset of the session ends that). */
	fun hudVisible(lingerMs: Long = HUD_LINGER_MS): Boolean {
		if (tally.running) return true
		val stoppedAt = tally.clock.lastStopMs
		return stoppedAt > 0L && System.currentTimeMillis() - stoppedAt in 0L..lingerMs
	}

	/** Clears one tally. Place and lifetime resets cannot be undone: commands must ask for a confirmation first. */
	fun reset(scope: LootScope) {
		if (scope == LootScope.Lifetime && source == DEFAULT_SOURCE) sync.resetLifetime()
		tally.reset(scope, System.currentTimeMillis())
		if (scope != LootScope.Session) save()
	}

	// ── Client hooks ───────────────────────────────────────────────────

	/** Client start, after the config: loads the account's tallies. */
	fun init() = ensureProfile(source)

	/** Every game message: drop lines and "[Sacks]" summaries. */
	fun onGameMessage(message: Component, overlay: Boolean) {
		if (overlay) return
		val now = System.currentTimeMillis()
		if (!tally.acceptsEvents(now)) return
		val text = message.string
		val drop = DropMessages.parse(text)
		if (drop != null) {
			if (ledger.onChatDrop(drop.name, drop.amount, now) > 0L) dirty = true
			lastDrop = "${drop.amount}x ${drop.name}"
			return
		}
		if (!SackMessages.isSummary(text)) return
		val mayBeDeposit = now - lastServerScreenMs < SACK_WINDOW_MS
		for (change in ChatHover.texts(message).flatMap(SackMessages::parseHover)) {
			if (change.delta > 0 && mayBeDeposit) continue
			if (ledger.onSackChange(change.name, change.delta, now) != 0L) dirty = true
		}
	}

	/** Every client tick: saves now and then, and while a run counts reads the inventory and the sidebar. */
	fun onTick(client: Minecraft) {
		tick++
		ensureProfile(source)
		val now = System.currentTimeMillis()
		val screen = client.gui.screen()
		val containerOpen = screen is AbstractContainerScreen<*>
		val serverScreen = containerOpen && screen !is InventoryScreen && screen !is CreativeModeInventoryScreen
		if (serverScreen) lastServerScreenMs = now
		if ((dirty || tally.running) && now - lastSaveMs >= SAVE_INTERVAL_MS) save()
		if (source == DEFAULT_SOURCE && XclipsenIrcBridgeClient.instance?.config()?.backendSyncEnabled == true) sync.tick(hudVisible())
		tally.inRift = LocationTracker.isOnHypixelSkyBlock && LocationTracker.currentIsland == IslandType.THE_RIFT
		if (!tally.acceptsEvents(now)) {
			forgetBaselines()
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
		if (tick % SIDEBAR_INTERVAL_TICKS == 0L) readSidebar(client, now, serverScreen)
	}

	/** World change or disconnect: the inventory and the sidebar start from a new baseline once the new world settled. */
	fun onWorldChange() {
		forgetBaselines()
		settleTicks = WORLD_SETTLE_TICKS
		LootInventory.clearCache()
	}

	/** Client stop: books the running time and writes the tallies right away. */
	fun shutdown() {
		ItemPrices.shutdown()
		store.shutdown()
		endRunAndSave(sync = true)
		sync.shutdown()
	}

	// ── Snapshots ──────────────────────────────────────────────────────

	/**
	 * What a profit HUD shows for [scope]: drops valued at the Instant Sell price, or with [sellOffer] at the Sell Offer
	 * price; at most [maxDrops] drop rows. Items gained in the Rift are listed by count only unless [priceRiftItems] is
	 * set, which values the ones that have a market price outside. Cheap enough for a HUD that rebuilds a few times per
	 * second; it also asks for the prices still missing.
	 */
	fun snapshot(scope: LootScope, sellOffer: Boolean, maxDrops: Int = 8, priceRiftItems: Boolean = false): LootSnapshot {
		val now = System.currentTimeMillis()
		val totals = tally.totals(scope) ?: LootTotals()
		val placeId = (scope as? LootScope.Place)?.id ?: tally.placeId
		val scopeRuns = tally.running && (scope !is LootScope.Place || scope.id == tally.placeId)
		val activeMs = tally.activeMs(scope, now)
		val quotes = ItemPrices.quotes(totals.items.filterValues { priceRiftItems || !it.rift }.keys, sellOffer)
		val rows = totals.items.map { (id, item) -> dropRow(id, item, quotes[id] ?: PriceQuote.UNPRICED) }
			.sortedWith(compareByDescending<LootDropRow> { it.value ?: -1.0 }.thenByDescending { it.count })
		val shown = rows.take(maxDrops.coerceAtLeast(0))
		val rest = rows.drop(shown.size)
		val dropsValue = rows.sumOf { it.value ?: 0.0 }
		val profit = totals.coins + dropsValue - totals.costs
		return LootSnapshot(
			scope = scope,
			running = scopeRuns,
			placeId = placeId,
			placeName = placeId?.let { tally.place(it)?.name },
			activeMs = activeMs,
			runMs = if (scopeRuns) tally.clock.currentRunMs(now) else 0L,
			runs = totals.runs,
			kills = totals.totalKills,
			killsPerHour = ProfitMath.perHour(totals.totalKills.toDouble(), activeMs),
			killRows = totals.kills.entries.sortedByDescending { it.value }
				.map { LootKillRow(it.key, it.value, ProfitMath.perHour(it.value.toDouble(), activeMs)) },
			coins = totals.coins,
			coinsPerHour = ProfitMath.perHour(totals.coins, activeMs),
			motes = totals.motes,
			motesPerHour = ProfitMath.perHour(totals.motes, activeMs),
			inRift = tally.inRift,
			drops = shown,
			otherDrops = rest.sumOf { it.count },
			otherDropsValue = rest.sumOf { it.value ?: 0.0 },
			dropKinds = rows.size,
			dropsValue = dropsValue,
			dropsValuePerHour = ProfitMath.perHour(dropsValue, activeMs),
			unpricedKinds = rows.count { it.value == null && !it.pending && !it.countOnly },
			pendingKinds = rows.count { it.pending },
			profit = profit,
			profitPerHour = ProfitMath.perHour(profit, activeMs),
			priceLabel = priceLabel(sellOffer),
			priceNote = when {
				quotes.values.any { it.perUnit != null && !it.live } -> "offline"
				rows.any { it.approximate } -> "~ sell offers"
				else -> null
			},
			costs = totals.costs,
		)
	}

	fun priceLabel(sellOffer: Boolean): String = if (sellOffer) "Sell Offer" else "Instant Sell"

	/** For `/xclipsen dev loot status`. */
	fun statusLine(): String {
		val now = System.currentTimeMillis()
		fun line(name: String, scope: LootScope): String {
			val totals = tally.totals(scope) ?: LootTotals()
			return "$name[kills=${totals.totalKills} coins=${TrackerFormat.compact(totals.coins)} motes=${TrackerFormat.compact(totals.motes)} " +
				"items=${totals.items.values.sumOf { it.count }} kinds=${totals.items.size} runs=${totals.runs} " +
				"active=${TrackerFormat.duration(tally.activeMs(scope, now))}]"
		}
		return "running=${tally.running}, source=$source, place=${tally.placeId ?: "none"} of ${tally.placeList().size}, rift=${tally.inRift}, " +
			"${line("session", LootScope.Session)}, ${line("lifetime", LootScope.Lifetime)}, " +
			"purse=${purse.baseline?.let(TrackerFormat::compact) ?: "none"}, motes=${motes.baseline?.let(TrackerFormat::compact) ?: "none"}, " +
			"inventory=${if (inventory.hasBaseline) "tracking" else "waiting"}, credits=${ledger.openCredits}, lastDrop=$lastDrop, " +
			"prices[${ItemPrices.statusLine()}], ${sync.statusLine()}"
	}

	// ── Internals ──────────────────────────────────────────────────────

	private fun dropRow(id: String, item: LootItem, quote: PriceQuote): LootDropRow = LootDropRow(
		id = id,
		name = item.name.ifBlank { id },
		count = item.count,
		value = quote.perUnit?.let { it * item.count },
		approximate = quote.approximate,
		pending = quote.pending,
		countOnly = item.rift && quote.perUnit == null && !quote.pending,
	)

	private fun readInventory(playerInventory: Inventory, now: Long) {
		for (change in inventory.diff(LootInventory.count(playerInventory))) {
			if (ledger.onInventoryChange(change.id, change.name, change.delta, now) != 0L) dirty = true
		}
	}

	private fun readSidebar(client: Minecraft, now: Long, serverScreen: Boolean) {
		val lines = LocationTracker.sidebarLines(client)
		val coins = purse.read(BalanceLines.purse(lines), now, serverScreen, lastServerScreenMs)
		if (coins.outcome == BalanceWatcher.Outcome.GAIN && tally.addCoins(coins.delta, now)) dirty = true
		val gained = motes.read(BalanceLines.motes(lines), now, serverScreen, lastServerScreenMs)
		if (gained.outcome == BalanceWatcher.Outcome.GAIN && tally.addMotes(gained.delta, now)) dirty = true
	}

	private fun forgetBaselines() {
		inventory.rebaseline()
		purse.reset()
		motes.reset()
	}

	/** Loads the tallies of the current account and [wanted] source when either changed (the old ones are saved first). */
	private fun ensureProfile(wanted: String) {
		val id = Minecraft.getInstance().user.profileId
		if (id == profileId && wanted == source) return
		endRunAndSave()
		profileId = id
		source = wanted
		val path = FabricLoader.getInstance().configDir.resolve("Xclipsen").resolve("loot")
			.resolve("${id.toString().lowercase(Locale.ROOT)}.$wanted.json")
		dataPath = path
		val now = System.currentTimeMillis()
		val file = store.load(path)
		LootFiles.adopt(file, tally, now)
		names.clear()
		if (wanted == DEFAULT_SOURCE) {
			names += LootFiles.names(file, tally)
			tally.adoptLifetime(sync.load(id, first = tally.lifetime.takeIf { file?.lifetime != null }), now)
		}
		tally.reset(LootScope.Session, now)
		ledger.clear()
		forgetBaselines()
		lastSaveMs = now
	}

	/** Ends a run and saves, if there is anything new. */
	private fun endRunAndSave(sync: Boolean = false) {
		if (!dirty && !tally.running) return
		tally.stop(System.currentTimeMillis())
		save(sync)
	}

	/** Books the running time, then writes the place and lifetime tallies off the client thread (or here with [sync]). */
	private fun save(sync: Boolean = false) {
		val path = dataPath ?: return
		val now = System.currentTimeMillis()
		tally.checkpoint(now)
		dirty = false
		lastSaveMs = now
		val file = LootFiles.toFile(tally)
		if (source == DEFAULT_SOURCE) {
			for ((itemId, item) in tally.lifetime.items) names[itemId] = item.name
			this.sync.commit(tally.lifetime, sync)
			// The lifetime is in the sync's own file; a second copy here could be booked twice.
			file.lifetime = null
			file.names = HashMap(names)
		}
		store.save(path, file, sync)
	}
}

/** The file `config/Xclipsen/loot/<uuid>.<source>.json`; Gson reads and writes it as is. */
class LootFile {
	@JvmField var version: Int = 1
	@JvmField var lifetime: LootTotals? = null
	/** Display names of the lifetime's items by id, where the lifetime is kept by [TrackerBackendSync]. */
	@JvmField var names: MutableMap<String, String>? = null
	/** Place id → its tally. */
	@JvmField var places: MutableMap<String, LootPlaceFile>? = null
}

class LootPlaceFile {
	@JvmField var name: String = ""
	@JvmField var lastUsedMs: Long = 0L
	@JvmField var totals: LootTotals? = null
}

/** Conversion between [ProfitTally] and [LootFile]. */
internal object LootFiles {
	fun toFile(tally: ProfitTally): LootFile = LootFile().also { file ->
		file.lifetime = tally.lifetime
		file.places = tally.placeList().associateTo(LinkedHashMap()) { place ->
			place.id to LootPlaceFile().also {
				it.name = place.name
				it.lastUsedMs = place.lastUsedMs
				it.totals = place.totals
			}
		}
	}

	/** The display names [file] and the adopted places know, by item id. */
	fun names(file: LootFile?, tally: ProfitTally): Map<String, String> {
		val saved: Map<*, *>? = file?.names
		return saved.orEmpty().entries.mapNotNull { (id, name) -> if (id is String && name is String) id to name else null }.toMap() +
			(tally.placeList().map { it.totals } + tally.lifetime).flatMap { totals -> totals.items.map { (id, item) -> id to item.name } }
	}

	/** Adopts a loaded file (null or unknown parts become empty tallies; bad place ids are dropped). */
	fun adopt(file: LootFile?, tally: ProfitTally, nowMs: Long) {
		val rawPlaces: Map<*, *>? = file?.places
		val places = rawPlaces.orEmpty().entries.mapNotNull { (key, value) ->
			val id = (key as? String)?.takeIf { LootScope.placeId(it) == it } ?: return@mapNotNull null
			val place = value as? LootPlaceFile ?: return@mapNotNull null
			val name: String? = place.name
			ProfitTally.Place(id, LootText.label(name.orEmpty(), id, LootText.MAX_NAME_LENGTH), place.totals ?: LootTotals(), place.lastUsedMs.coerceAtLeast(0L))
		}
		tally.adopt(file?.lifetime ?: LootTotals(), places, nowMs)
	}
}
