package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.TrackerHud.Row
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent
import org.slf4j.LoggerFactory
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Profit tracker of the Experimentation Table (Private Island only): counts played experiments, Enchanting Exp and the
 * drops from the claim messages, and the coins paid for XP bottles plus the Bits for bonus charges. Drops are valued at
 * the live instant-sell Bazaar price from the mod backend (`/api/skyblock/bazaar/prices`). The session lasts until
 * the client closes (or a reset); the lifetime is kept per account in the mod backend ([TrackerBackendSync], kind
 * `experiments`), so every device of the account shows the same totals.
 */
object ExperimentsProfitTracker {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_experiments_profit")
	/** Reward lines follow their claim line in the same tick; anything later is unrelated chat. */
	private const val REWARD_WINDOW_MS = 2_000L
	private const val SAVE_INTERVAL_MS = 60_000L
	private const val PRICE_REFRESH_MS = 5 * 60_000L
	/** A drop without a known price triggers an early refresh, but not more often than this. */
	private const val NEW_ID_REFRESH_MS = 15_000L

	private val sync = TrackerBackendSync(
		kind = "experiments",
		label = "experiments profit lifetime",
		logger = LOGGER,
		legacyType = ExperimentsProfitTotals::class.java,
		toCounts = ExperimentsProfitTotals::toCounts,
		fromCounts = ExperimentsProfitTotals::fromCounts,
		current = { lifetime },
		apply = { lifetime = it },
	)
	private val priceExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
		Thread(runnable, "xclipsen-experiments-prices").apply { isDaemon = true }
	}
	private val priceFetchRunning = AtomicBoolean(false)

	internal var session = ExperimentsProfitTotals()
		private set
	internal var lifetime = ExperimentsProfitTotals()
		private set
	private var profileId: UUID? = null
	private var dirty = false
	private var lastSaveMs = 0L
	private var rewardWindowUntil = 0L

	/** Bazaar id -> instant-sell price per unit; written on the client thread only. */
	private var prices: Map<String, Double> = emptyMap()
	private var pricesUpdatedAt = 0L
	private var nextPriceFetchAt = 0L

	fun init() {
		ensureProfile()
	}

	fun onGameMessage(message: Component, overlay: Boolean) {
		if (overlay || !trackingActive()) return
		val now = System.currentTimeMillis()
		for (line in message.string.split('\n')) handleLine(line, now)
	}

	private fun handleLine(line: String, now: Long) {
		ExperimentsProfitChat.claimedGame(line)?.let { game ->
			ensureProfile()
			session.addGame(game)
			lifetime.addGame(game)
			rewardWindowUntil = now + REWARD_WINDOW_MS
			dirty = true
			return
		}
		if (now <= rewardWindowUntil) {
			when (val reward = ExperimentsProfitChat.reward(line)) {
				is ExperimentsProfitChat.Reward.EnchantingXp -> {
					session.enchantingXp += reward.amount
					lifetime.enchantingXp += reward.amount
					dirty = true
					return
				}
				is ExperimentsProfitChat.Reward.Item -> {
					session.addDrop(reward.name, reward.amount.toLong())
					lifetime.addDrop(reward.name, reward.amount.toLong())
					val id = ExperimentsBazaarIds.of(reward.name)
					if (id != null && id !in prices) nextPriceFetchAt = minOf(nextPriceFetchAt, now + NEW_ID_REFRESH_MS)
					dirty = true
					return
				}
				is ExperimentsProfitChat.Reward.SuperpairsClicks -> return
				null -> Unit
			}
		}
		ExperimentsProfitChat.bottlePurchase(line)?.let { purchase ->
			session.coinsSpent += purchase.coins
			lifetime.coinsSpent += purchase.coins
			dirty = true
			return
		}
		ExperimentsProfitChat.bonusChargeBits(line)?.let { bits ->
			session.bitsSpent += bits
			lifetime.bitsSpent += bits
			session.bonusCharges++
			lifetime.bonusCharges++
			dirty = true
		}
	}

	/** Once per client tick: saves now and then while there is something new, refreshes prices every few minutes. */
	fun onTick() {
		val now = System.currentTimeMillis()
		if (trackingEnabled()) ensureProfile()
		if (dirty && now - lastSaveMs >= SAVE_INTERVAL_MS) save()
		if (now >= nextPriceFetchAt && trackingEnabled()) requestPrices(now)
		sync.tick(trackingActive())
	}

	fun onWorldChange() {
		rewardWindowUntil = 0L
	}

	fun shutdown() {
		if (dirty) save(sync = true)
		sync.shutdown()
		priceExecutor.shutdownNow()
		try {
			priceExecutor.awaitTermination(1, TimeUnit.SECONDS)
		} catch (_: InterruptedException) {
			Thread.currentThread().interrupt()
		}
	}

	fun resetSession() {
		session = ExperimentsProfitTotals()
	}

	/** Sets the lifetime back to zero, in the mod backend too (every device of the account). */
	fun resetLifetime() {
		ensureProfile()
		if (dirty) save()
		lifetime = sync.resetLifetime()
	}

	/** Instant-sell price per unit of a drop name, or null when unknown. */
	fun price(name: String): Double? = ExperimentsBazaarIds.of(name)?.let(prices::get)

	fun pricesLive(): Boolean = pricesUpdatedAt > 0L

	fun statusLine(): String {
		val (sessionValue, sessionUnpriced) = session.dropValue(::price)
		return "tracking=${trackingActive()}, session superpairs=${session.superpairs} addons=${session.chronomatron + session.ultrasequencer} " +
			"xp=${TrackerFormat.compact(session.enchantingXp.toDouble())} drops=${session.drops.size} value=${TrackerFormat.compact(sessionValue)} " +
			"unpriced=$sessionUnpriced coins=${TrackerFormat.compact(session.coinsSpent)} bits=${session.bitsSpent}, " +
			"lifetime superpairs=${lifetime.superpairs} drops=${lifetime.drops.size}, prices=${prices.size} " +
			"(${if (pricesLive()) "updated ${TrackerFormat.duration(System.currentTimeMillis() - pricesUpdatedAt)} ago" else "none"}), " +
			sync.statusLine()
	}

	internal fun trackingEnabled(config: BridgeConfig? = XclipsenIrcBridgeClient.instance?.config()): Boolean =
		config?.experimentationTableModuleEnabled == true && config.autoExperimentsProfitTrackerEnabled

	internal fun onPrivateIsland(): Boolean =
		LocationTracker.isOnHypixelSkyBlock && LocationTracker.currentIsland == IslandType.PRIVATE_ISLAND

	private fun trackingActive(): Boolean = trackingEnabled() && onPrivateIsland()

	// ── Prices ─────────────────────────────────────────────────────────

	private fun requestPrices(now: Long) {
		nextPriceFetchAt = now + PRICE_REFRESH_MS
		val ids = (lifetime.drops.keys + session.drops.keys).mapNotNullTo(LinkedHashSet()) { ExperimentsBazaarIds.of(it) }
		if (ids.isEmpty() || !priceFetchRunning.compareAndSet(false, true)) return
		val backend = XclipsenIrcBridgeClient.instance?.backendBridge() ?: run {
			priceFetchRunning.set(false)
			return
		}
		try {
			priceExecutor.execute {
				try {
					val payload = backend.fetchBazaarPrices(ids)
					if (payload == null) {
						LOGGER.debug("Experiments tracker could not load Bazaar prices; keeping the old ones")
						return@execute
					}
					val fresh = payload.prices.mapValues { it.value.sellPrice }.filterValues { it.isFinite() && it > 0.0 }
					Minecraft.getInstance().execute {
						prices = prices + fresh
						pricesUpdatedAt = System.currentTimeMillis()
					}
				} catch (exception: RuntimeException) {
					LOGGER.warn("Experiments tracker price refresh failed", exception)
				} finally {
					priceFetchRunning.set(false)
				}
			}
		} catch (_: RejectedExecutionException) {
			priceFetchRunning.set(false)
		}
	}

	// ── Persistence ────────────────────────────────────────────────────

	private fun ensureProfile() {
		val id = Minecraft.getInstance().user.profileId
		if (id == profileId) return
		if (profileId != null && dirty) save(sync = true)
		profileId = id
		val legacyPath = FabricLoader.getInstance().configDir.resolve("Xclipsen").resolve("experiments-tracker")
			.resolve("${id.toString().lowercase(Locale.ROOT)}.json")
		lifetime = sync.load(id, legacyPath)
		session = ExperimentsProfitTotals()
		dirty = false
		nextPriceFetchAt = 0L
	}

	/** Books the lifetime's growth for the backend and writes the local cache (off the client thread unless [sync]). */
	private fun save(sync: Boolean = false) {
		dirty = false
		lastSaveMs = System.currentTimeMillis()
		this.sync.commit(lifetime, sync)
	}
}

/**
 * The experiments profit HUD: plain shadowed text, totals only (no per-hour rates: a session is a few games a day).
 * Coins gold, Enchanting Exp dark aqua, books blue, bottles green, costs red. Rebuilt at most every [REFRESH_MS].
 */
object ExperimentsProfitHudElement : XclipsenHudElement(
	id = "experiments_profit",
	displayName = "Experiments Profit",
) {
	private const val REFRESH_MS = 500L
	private const val MAX_DROP_ROWS = 8

	private var cached: TrackerHud.Layout? = null
	private var cachedExample = false
	private var cachedAtMs = 0L

	override fun isEnabled(config: BridgeConfig): Boolean = ExperimentsProfitTracker.trackingEnabled(config)

	override fun shouldDraw(config: BridgeConfig): Boolean =
		isEnabled(config) && ExperimentsProfitTracker.onPrivateIsland() &&
			(!ExperimentsProfitTracker.session.isEmpty() || ExperimentationTableFeature.isMacroRunning())

	override fun defaultX(context: GuiGraphicsExtractor): Float = 4f

	override fun defaultY(context: GuiGraphicsExtractor): Float = 80f

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> {
		val now = System.currentTimeMillis()
		val layout = cached?.takeIf { cachedExample == example && now - cachedAtMs < REFRESH_MS }
			?: buildLayout(example).also {
				cached = it
				cachedExample = example
				cachedAtMs = now
			}
		return TrackerHud.draw(context, layout)
	}

	private fun buildLayout(example: Boolean): TrackerHud.Layout {
		val session = if (example) EXAMPLE_SESSION else ExperimentsProfitTracker.session
		val lifetime = if (example) EXAMPLE_LIFETIME else ExperimentsProfitTracker.lifetime
		val price: (String) -> Double? = if (example) EXAMPLE_PRICES::get else ExperimentsProfitTracker::price
		val title = Component.empty().append(text("Experiments Profit", ChatFormatting.LIGHT_PURPLE).withStyle(ChatFormatting.BOLD))
		val rows = ArrayList<Row>(16)

		val (value, unpriced) = session.dropValue(price)
		rows += Row(label("Profit"), coins(value - session.coinsSpent), unpricedNote(unpriced))
		rows += Row(label("Enchanting Exp"), text(TrackerFormat.compact(session.enchantingXp.toDouble()), ChatFormatting.DARK_AQUA))
		val addons = session.chronomatron + session.ultrasequencer
		rows += Row(
			label("Superpairs"),
			text(TrackerFormat.count(session.superpairs), ChatFormatting.WHITE),
			if (addons > 0L) text("+${TrackerFormat.count(addons)} add-ons", ChatFormatting.GRAY) else null,
		)
		if (session.coinsSpent > 0.0 || session.bitsSpent > 0L) {
			rows += Row(
				label("Spent"),
				text("-" + TrackerFormat.compact(session.coinsSpent), ChatFormatting.RED),
				if (session.bitsSpent > 0L) text("${TrackerFormat.count(session.bitsSpent)} Bits", ChatFormatting.AQUA) else null,
			)
		}

		val drops = session.drops.entries
			.sortedWith(compareByDescending<Map.Entry<String, Long>> { entry -> price(entry.key)?.let { it * entry.value } ?: -1.0 }.thenByDescending { it.value })
		for ((name, count) in drops.take(MAX_DROP_ROWS)) {
			val unit = price(name)
			rows += Row(
				text(name, if (name in ExperimentsProfitChat.BOTTLE_IDS) ChatFormatting.GREEN else ChatFormatting.BLUE),
				text("x${TrackerFormat.count(count)}", ChatFormatting.WHITE),
				unit?.let { text(TrackerFormat.compact(it * count), ChatFormatting.GOLD) } ?: text("?", ChatFormatting.DARK_GRAY),
			)
		}
		if (drops.size > MAX_DROP_ROWS) rows += Row(text("+${drops.size - MAX_DROP_ROWS} more", ChatFormatting.DARK_GRAY), Component.empty())

		val (lifetimeValue, _) = lifetime.dropValue(price)
		rows += Row(
			label("Lifetime"),
			coins(lifetimeValue - lifetime.coinsSpent),
			text("${TrackerFormat.count(lifetime.superpairs)} Superpairs", ChatFormatting.GRAY),
		)
		if (!example && !ExperimentsProfitTracker.pricesLive() && session.drops.isNotEmpty()) {
			rows += Row(text("No Bazaar prices yet", ChatFormatting.DARK_GRAY), Component.empty())
		}
		return TrackerHud.layout(title, rows)
	}

	private fun coins(value: Double): MutableComponent =
		text(TrackerFormat.compact(value), if (value < 0.0) ChatFormatting.RED else ChatFormatting.GOLD)

	private fun unpricedNote(unpriced: Int): MutableComponent? =
		if (unpriced > 0) text("+$unpriced unpriced", ChatFormatting.DARK_GRAY) else null

	private fun label(name: String): MutableComponent = TrackerHud.label(name)

	private fun text(value: String, color: ChatFormatting): MutableComponent = TrackerHud.text(value, color)

	private val EXAMPLE_PRICES = mapOf(
		"Butcher VI" to 5_690_000.0,
		"Ender Slayer VI" to 64_600.0,
		"Titanic Experience Bottle" to 580_000.0,
		"Grand Experience Bottle" to 2_730.0,
	)

	private val EXAMPLE_SESSION = ExperimentsProfitTotals().apply {
		superpairs = 3
		chronomatron = 3
		ultrasequencer = 3
		enchantingXp = 2_412_000
		drops["Butcher VI"] = 1
		drops["Titanic Experience Bottle"] = 1
		drops["Ender Slayer VI"] = 1
		drops["Grand Experience Bottle"] = 2
		coinsSpent = 1_800_546.0
		bitsSpent = 150
	}

	private val EXAMPLE_LIFETIME = ExperimentsProfitTotals().apply {
		superpairs = 41
		drops["Butcher VI"] = 3
		drops["Titanic Experience Bottle"] = 9
		coinsSpent = 9_600_000.0
	}
}
