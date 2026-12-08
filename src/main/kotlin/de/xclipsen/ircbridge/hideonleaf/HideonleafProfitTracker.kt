package de.xclipsen.ircbridge.hideonleaf

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.HideonleafShardTracker
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.Tuple
import de.xclipsen.ircbridge.XclipsenHudElement
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * Profit tracker of the Hideonleaf macro: counts caught Hideonleaf Shards, kills, hits taken and Hunting XP while the
 * bot runs ([HideonleafProfitSession], time only while it runs) and shows them with per-hour rates and the coin value at
 * the live Bazaar price in [HideonleafProfitHudElement]. Prices come from the shard tracker's shared refresher
 * ([HideonleafShardTracker.bazaarPrice]). The session lasts until the client closes (or a reset); the lifetime totals
 * are kept per account in `config/Xclipsen/hideonleaf-tracker/<uuid>.macro.json`.
 */
object HideonleafProfitTracker {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_hideonleaf_profit")
	private val GSON: Gson = GsonBuilder().setPrettyPrinting().create()
	const val SHARD_NAME = "Hideonleaf Shards"
	private const val SAVE_INTERVAL_MS = 60_000L
	/** After a stop the HUD stays this long on Galatea, so the result of the run can still be read. */
	private const val LINGER_MS = 120_000L

	private val saveExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
		Thread(runnable, "xclipsen-hideonleaf-profit-save").apply { isDaemon = true }
	}

	internal val session = HideonleafProfitSession()
	private var profileId: UUID? = null
	private var dataPath: Path? = null
	private var dirty = false
	private var lastSaveMs = 0L

	fun init() {
		ensureProfile()
	}

	/** Called by [HideonleafBot.start]. */
	internal fun onBotStart() {
		ensureProfile()
		session.start(System.currentTimeMillis())
		dirty = true
	}

	/** Called by [HideonleafBot.stop]. */
	internal fun onBotStop() {
		session.stop(System.currentTimeMillis())
		save()
	}

	/** Levitation onset while the bot runs ([HideonleafRunStats.tick]): a bullet hit us. */
	internal fun onHit() {
		if (session.onHit(System.currentTimeMillis())) dirty = true
	}

	/** Every game (system) message: shard lines, the win line and the action bar's Hunting XP. */
	fun onGameMessage(message: Component, overlay: Boolean) {
		val now = System.currentTimeMillis()
		if (!session.acceptsEvents(now)) return
		val text = message.string
		if (overlay) {
			val gain = HideonleafProfitChat.huntingXp(text) ?: return
			if (session.onHuntingXp(gain, now)) dirty = true
			return
		}
		val shards = HideonleafProfitChat.caughtShards(text)
		if (shards != null) {
			if (session.onShards(shards, now)) dirty = true
			return
		}
		if (HideonleafFightMessages.parse(text) == HideonleafFightMessages.Kind.WIN && session.onKill(now)) dirty = true
	}

	/** Once per client tick: saves the lifetime now and then while there is something new (or the bot runs). */
	fun onTick() {
		if (!dirty && !session.running) return
		if (System.currentTimeMillis() - lastSaveMs >= SAVE_INTERVAL_MS) save()
	}

	fun onWorldChange() {
		session.onWorldChange()
	}

	fun shutdown() {
		session.stop(System.currentTimeMillis())
		save(sync = true)
		saveExecutor.shutdown()
		try {
			saveExecutor.awaitTermination(2, TimeUnit.SECONDS)
		} catch (_: InterruptedException) {
			Thread.currentThread().interrupt()
		}
	}

	fun resetSession() {
		session.resetSession(System.currentTimeMillis())
		save()
	}

	/** While the bot runs, and [LINGER_MS] after a stop on Galatea. */
	fun hudVisible(): Boolean {
		if (session.running) return true
		val stoppedAt = session.lastStopMs()
		return stoppedAt > 0L && System.currentTimeMillis() - stoppedAt <= LINGER_MS && LocationTracker.isOnGalatea
	}

	fun sellOfferPrices(config: BridgeConfig? = XclipsenIrcBridgeClient.instance?.config()): Boolean =
		config?.hideonleafMacroProfitSellOffer == true

	fun price(config: BridgeConfig? = XclipsenIrcBridgeClient.instance?.config()): HideonleafShardTracker.ShardPrice? =
		HideonleafShardTracker.bazaarPrice(SHARD_NAME, sellOfferPrices(config))

	fun priceLabel(sellOffer: Boolean): String = if (sellOffer) "Sell Offer" else "Instant Sell"

	fun statusLine(): String {
		val now = System.currentTimeMillis()
		val totals = session.session
		val lifetime = session.lifetime
		val price = price()
		return "running=${session.running}, session shards=${totals.shards} kills=${totals.kills} hits=${totals.hits} " +
			"xp=${HideonleafProfitMath.compact(totals.huntingXp)} active=${HideonleafProfitMath.duration(session.sessionActiveMs(now))} runs=${totals.runs}, " +
			"lifetime shards=${lifetime.shards} kills=${lifetime.kills} active=${HideonleafProfitMath.duration(session.lifetimeActiveMs(now))}, " +
			"price=${price?.let { HideonleafProfitMath.compact(it.perUnit) } ?: "none"} (${priceLabel(sellOfferPrices())}, " +
			"${if (price?.live == true) "live" else "fallback"}), file=${dataPath?.fileName ?: "none"}"
	}

	// ── Persistence ────────────────────────────────────────────────────

	private fun ensureProfile() {
		val id = Minecraft.getInstance().user.profileId
		if (id == profileId) return
		if (profileId != null) save(sync = true)
		profileId = id
		val path = FabricLoader.getInstance().configDir.resolve("Xclipsen").resolve("hideonleaf-tracker")
			.resolve("${id.toString().lowercase(Locale.ROOT)}.macro.json")
		dataPath = path
		session.adoptLifetime(load(path) ?: HideonleafProfitTotals(), System.currentTimeMillis())
		session.resetSession(System.currentTimeMillis())
		dirty = false
	}

	private fun load(path: Path): HideonleafProfitTotals? {
		if (!Files.isRegularFile(path)) return null
		return try {
			Files.newBufferedReader(path).use { GSON.fromJson(it, HideonleafProfitTotals::class.java) }
		} catch (exception: Exception) {
			LOGGER.warn("Hideonleaf profit lifetime in {} is unreadable; starting from zero and keeping a .broken copy", path, exception)
			try {
				Files.copy(path, path.resolveSibling("${path.fileName}.broken"), StandardCopyOption.REPLACE_EXISTING)
			} catch (_: IOException) {
			}
			null
		}
	}

	/** Books the running time, then writes the lifetime off the client thread (or here with [sync]). */
	private fun save(sync: Boolean = false) {
		val path = dataPath ?: return
		val now = System.currentTimeMillis()
		session.checkpoint(now)
		val json = GSON.toJson(session.lifetime)
		dirty = false
		lastSaveMs = now
		val write = Runnable { write(path, json) }
		if (sync) {
			write.run()
			return
		}
		try {
			saveExecutor.execute(write)
		} catch (_: RejectedExecutionException) {
			write.run()
		}
	}

	@Synchronized
	private fun write(path: Path, json: String) {
		try {
			Files.createDirectories(path.parent)
			val temporary = path.resolveSibling("${path.fileName}.tmp")
			Files.writeString(temporary, json)
			try {
				Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
			} catch (_: AtomicMoveNotSupportedException) {
				Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING)
			}
		} catch (exception: IOException) {
			LOGGER.warn("Failed to save the Hideonleaf profit lifetime to {}", path, exception)
		}
	}
}

/**
 * The macro profit HUD: plain shadowed text in three aligned columns (label, total, per hour) with SkyBlock colours:
 * coins gold, shards aqua, kills green, Hunting XP dark aqua, hits red. Rebuilt at most every [REFRESH_MS], not per frame.
 */
object HideonleafProfitHudElement : XclipsenHudElement(
	id = "hideonleaf_macro_profit",
	displayName = "Hideonleaf Macro Profit",
) {
	private const val REFRESH_MS = 250L
	private const val COLUMN_GAP = 6
	private const val TEXT_COLOR = 0xFFFFFFFF.toInt()

	private class Row(val label: Component, val value: Component, val extra: Component?)

	private class Layout(val title: Component, val rows: List<Row>, val valueX: Int, val extraX: Int, val width: Int)

	private var cached: Layout? = null
	private var cachedExample = false
	private var cachedAtMs = 0L

	override fun isEnabled(config: BridgeConfig): Boolean =
		config.hideonleafMacroEnabled && config.hideonleafMacroProfitHudEnabled

	override fun shouldDraw(config: BridgeConfig): Boolean = isEnabled(config) && HideonleafProfitTracker.hudVisible()

	override fun defaultX(context: GuiGraphicsExtractor): Float = 4f

	override fun defaultY(context: GuiGraphicsExtractor): Float = 80f

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> {
		val font = Minecraft.getInstance().font
		val now = System.currentTimeMillis()
		val layout = cached?.takeIf { cachedExample == example && now - cachedAtMs < REFRESH_MS }
			?: buildLayout(example, now).also {
				cached = it
				cachedExample = example
				cachedAtMs = now
			}
		val lineHeight = font.lineHeight + 1
		context.text(font, layout.title, 0, 0, TEXT_COLOR, true)
		var y = lineHeight + 2
		for (row in layout.rows) {
			context.text(font, row.label, 0, y, TEXT_COLOR, true)
			context.text(font, row.value, layout.valueX, y, TEXT_COLOR, true)
			row.extra?.let { context.text(font, it, layout.extraX, y, TEXT_COLOR, true) }
			y += lineHeight
		}
		return layout.width.toFloat() to (y - 1).toFloat()
	}

	private fun buildLayout(example: Boolean, now: Long): Layout {
		val data = if (example) EXAMPLE else snapshot(now)
		// Siblings inherit their parent's style, so the bold title is a sibling of an empty root, not the parent.
		val title = Component.empty()
			.append(text("Hideonleaf Profit", ChatFormatting.GOLD).withStyle(ChatFormatting.BOLD))
			.append(text("  ", ChatFormatting.WHITE))
			.append(if (data.running) text("● Running", ChatFormatting.GREEN) else text("■ Stopped", ChatFormatting.RED))
		val rows = rows(data)
		val font = Minecraft.getInstance().font
		val labelWidth = rows.maxOf { font.width(it.label) }
		val valueX = labelWidth + COLUMN_GAP
		val valueWidth = rows.maxOf { font.width(it.value) }
		val extraX = valueX + valueWidth + COLUMN_GAP
		val extraWidth = rows.maxOf { row -> row.extra?.let(font::width) ?: 0 }
		val width = maxOf(font.width(title), extraX + extraWidth)
		return Layout(title, rows, valueX, extraX, width)
	}

	private fun rows(data: Snapshot): List<Row> {
		val price = data.price
		val coins = price?.let { data.shards * it }
		val rows = ArrayList<Row>(9)
		rows += Row(label("Shards"), text(HideonleafProfitMath.count(data.shards), ChatFormatting.AQUA), rate(data.shards.toDouble(), data.activeMs, ChatFormatting.AQUA))
		rows += Row(
			label("Profit"),
			coins?.let { text(HideonleafProfitMath.compact(it), ChatFormatting.GOLD) } ?: text("?", ChatFormatting.DARK_GRAY),
			coins?.let { rate(it, data.activeMs, ChatFormatting.GOLD) },
		)
		rows += Row(label("Kills"), text(HideonleafProfitMath.count(data.kills), ChatFormatting.GREEN), rate(data.kills.toDouble(), data.activeMs, ChatFormatting.GREEN))
		rows += Row(
			label("Per Kill"),
			HideonleafProfitMath.perKill(data.shards.toDouble(), data.kills)
				?.let { text(String.format(Locale.ROOT, "%.2f", it), ChatFormatting.AQUA) } ?: text("-", ChatFormatting.DARK_GRAY),
			text("shards", ChatFormatting.GRAY),
		)
		rows += Row(label("Hunting XP"), text(HideonleafProfitMath.compact(data.huntingXp), ChatFormatting.DARK_AQUA), rate(data.huntingXp, data.activeMs, ChatFormatting.DARK_AQUA))
		rows += Row(
			label("Hits Taken"),
			text(HideonleafProfitMath.count(data.hits), ChatFormatting.RED),
			HideonleafProfitMath.perKill(data.hits.toDouble(), data.kills)
				?.let { text(String.format(Locale.ROOT, "%.2f", it), ChatFormatting.RED).append(text("/kill", ChatFormatting.GRAY)) },
		)
		rows += Row(
			label("Uptime"),
			text(HideonleafProfitMath.duration(data.activeMs), ChatFormatting.WHITE),
			when {
				data.running && data.runs > 1 -> text("run ", ChatFormatting.GRAY).append(text(HideonleafProfitMath.duration(data.runMs), ChatFormatting.WHITE))
				data.runs > 1 -> text("${data.runs} runs", ChatFormatting.GRAY)
				else -> null
			},
		)
		rows += Row(
			label("Price"),
			price?.let { text(HideonleafProfitMath.compact(it), ChatFormatting.GOLD) } ?: text("?", ChatFormatting.DARK_GRAY),
			text(HideonleafProfitTracker.priceLabel(data.sellOffer), ChatFormatting.YELLOW).also { label ->
				if (!data.priceLive) label.append(text(" (offline)", ChatFormatting.DARK_GRAY))
			},
		)
		rows += Row(
			label("Lifetime"),
			price?.let { text(HideonleafProfitMath.compact(data.lifetimeShards * it), ChatFormatting.GOLD) }
				?: text(HideonleafProfitMath.count(data.lifetimeShards), ChatFormatting.AQUA),
			text(HideonleafProfitMath.count(data.lifetimeShards), ChatFormatting.AQUA)
				.append(text(" shards in ", ChatFormatting.GRAY))
				.append(text(HideonleafProfitMath.duration(data.lifetimeMs), ChatFormatting.WHITE)),
		)
		return rows
	}

	private fun rate(amount: Double, activeMs: Long, color: ChatFormatting): MutableComponent {
		val perHour = HideonleafProfitMath.perHour(amount, activeMs) ?: return text("-/h", ChatFormatting.DARK_GRAY)
		return text(HideonleafProfitMath.compact(perHour), color).append(text("/h", ChatFormatting.GRAY))
	}

	private fun label(name: String): MutableComponent = text(name, ChatFormatting.GRAY)

	private fun text(value: String, color: ChatFormatting): MutableComponent = Component.literal(value).withStyle(color)

	private class Snapshot(
		val running: Boolean,
		val shards: Long,
		val kills: Long,
		val hits: Long,
		val huntingXp: Double,
		val activeMs: Long,
		val runMs: Long,
		val runs: Long,
		val price: Double?,
		val priceLive: Boolean,
		val sellOffer: Boolean,
		val lifetimeShards: Long,
		val lifetimeMs: Long,
	)

	private fun snapshot(now: Long): Snapshot {
		val session = HideonleafProfitTracker.session
		val totals = session.session
		val price = HideonleafProfitTracker.price()
		return Snapshot(
			running = session.running,
			shards = totals.shards,
			kills = totals.kills,
			hits = totals.hits,
			huntingXp = totals.huntingXp,
			activeMs = session.sessionActiveMs(now),
			runMs = session.currentRunMs(now),
			runs = totals.runs,
			price = price?.perUnit,
			priceLive = price?.live == true,
			sellOffer = HideonleafProfitTracker.sellOfferPrices(),
			lifetimeShards = session.lifetime.shards,
			lifetimeMs = session.lifetimeActiveMs(now),
		)
	}

	private val EXAMPLE = Snapshot(
		running = true,
		shards = 128,
		kills = 43,
		hits = 7,
		huntingXp = 36_610.0,
		activeMs = 18 * 60_000L + 42_000L,
		runMs = 6 * 60_000L + 10_000L,
		runs = 2,
		price = 40_012.0,
		priceLive = true,
		sellOffer = false,
		lifetimeShards = 1_204,
		lifetimeMs = 7 * 3_600_000L + 12 * 60_000L,
	)
}
