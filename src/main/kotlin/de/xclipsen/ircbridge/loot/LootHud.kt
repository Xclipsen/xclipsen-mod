package de.xclipsen.ircbridge.loot

import de.xclipsen.ircbridge.TrackerFormat
import de.xclipsen.ircbridge.TrackerHud
import de.xclipsen.ircbridge.TrackerHud.label
import de.xclipsen.ircbridge.TrackerHud.text
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent

/**
 * The rows of a bot's loot profit HUD, built from a [LootSnapshot] for the shared [TrackerHud] layout: spot, kills,
 * coins, the most valuable drops (unpriced ones with "?", lookups still running with "…", approximations with "~"),
 * profit, bot time and the price side. A bot's HUD element only picks the scope and the price side:
 *
 * ```
 * private val hud = TrackerHud.Cache { example ->
 *     LootHud.layout("Spot Farming", if (example) LootHud.EXAMPLE else LootTracker.snapshot(LootScope.Session, sellOffer))
 * }
 * override fun draw(context: GuiGraphicsExtractor, example: Boolean) = hud.draw(context, example)
 * ```
 */
object LootHud {
	/** Mob and counter rows shown at most; the totals keep all of them. */
	private const val MAX_LABEL_ROWS = 3
	private const val MAX_NAME_CHARS = 24

	/** The whole HUD: [title] with the run state, then the [rows]. */
	fun layout(title: String, data: LootSnapshot): TrackerHud.Layout =
		TrackerHud.layout(TrackerHud.title(title, data.running), rows(data))

	fun rows(data: LootSnapshot): List<TrackerHud.Row> {
		val rows = ArrayList<TrackerHud.Row>(12 + data.drops.size)
		if (data.scope !is LootScope.Lifetime) {
			data.spotName?.takeIf(String::isNotBlank)?.let { rows += TrackerHud.Row(label("Spot"), text(short(it), ChatFormatting.WHITE), null) }
		}
		rows += TrackerHud.Row(label("Kills"), text(TrackerFormat.count(data.kills), ChatFormatting.GREEN), TrackerHud.rate(data.killsPerHour, ChatFormatting.GREEN))
		if (data.killRows.size > 1) {
			for (row in data.killRows.take(MAX_LABEL_ROWS)) rows += subRow(row.label, text(TrackerFormat.count(row.count), ChatFormatting.GREEN), TrackerHud.rate(row.perHour, ChatFormatting.GREEN))
		}
		for (row in data.counterRows.take(MAX_LABEL_ROWS)) {
			rows += TrackerHud.Row(label(short(row.label)), text(TrackerFormat.count(row.count), ChatFormatting.WHITE), TrackerHud.rate(row.perHour, ChatFormatting.WHITE))
		}
		rows += TrackerHud.Row(label("Coins"), text(TrackerFormat.compact(data.coins), ChatFormatting.GOLD), TrackerHud.rate(data.coinsPerHour, ChatFormatting.GOLD))
		rows += TrackerHud.Row(label("Drops"), text(TrackerFormat.compact(data.dropsValue), ChatFormatting.GOLD), TrackerHud.rate(data.dropsValuePerHour, ChatFormatting.GOLD))
		for (drop in data.drops) rows += subRow(drop.name, text(TrackerFormat.count(drop.count), ChatFormatting.AQUA), dropValue(drop))
		if (data.otherDrops > 0L) {
			rows += subRow(
				"+${data.dropKinds - data.drops.size} more",
				text(TrackerFormat.count(data.otherDrops), ChatFormatting.AQUA),
				if (data.otherDropsValue > 0.0) text(TrackerFormat.compact(data.otherDropsValue), ChatFormatting.GOLD) else null,
			)
		}
		if (data.costs > 0.0) rows += TrackerHud.Row(label("Costs"), text("-" + TrackerFormat.compact(data.costs), ChatFormatting.RED), null)
		rows += TrackerHud.Row(
			label("Profit"),
			text(TrackerFormat.compact(data.profit), ChatFormatting.GOLD).withStyle(ChatFormatting.BOLD),
			TrackerHud.rate(data.profitPerHour, ChatFormatting.GOLD),
		)
		rows += TrackerHud.Row(
			label("Uptime"),
			text(TrackerFormat.duration(data.activeMs), ChatFormatting.WHITE),
			when {
				data.running && data.runs > 1 -> text("run ", ChatFormatting.GRAY).append(text(TrackerFormat.duration(data.runMs), ChatFormatting.WHITE))
				data.runs > 1 -> text("${data.runs} runs", ChatFormatting.GRAY)
				else -> null
			},
		)
		val notes = listOfNotNull(
			data.priceNote,
			data.unpricedKinds.takeIf { it > 0 }?.let { "$it unpriced" },
			data.pendingKinds.takeIf { it > 0 }?.let { "$it pending" },
		)
		rows += TrackerHud.Row(
			label("Price"),
			text(data.priceLabel, ChatFormatting.YELLOW),
			notes.takeIf { it.isNotEmpty() }?.let { text(it.joinToString(", "), ChatFormatting.DARK_GRAY) },
		)
		return rows
	}

	/** Sample data for the HUD editor. */
	val EXAMPLE: LootSnapshot by lazy { example() }

	private fun subRow(name: String, value: Component, extra: Component?): TrackerHud.Row =
		TrackerHud.Row(text("  ${short(name)}", ChatFormatting.WHITE), value, extra)

	private fun dropValue(drop: LootDropRow): MutableComponent {
		val value = drop.value
		return when {
			value != null && drop.approximate -> text("~", ChatFormatting.DARK_GRAY).append(text(TrackerFormat.compact(value), ChatFormatting.GOLD))
			value != null -> text(TrackerFormat.compact(value), ChatFormatting.GOLD)
			drop.pending -> text("…", ChatFormatting.DARK_GRAY)
			else -> text("?", ChatFormatting.DARK_GRAY)
		}
	}

	private fun short(name: String): String = if (name.length <= MAX_NAME_CHARS) name else name.take(MAX_NAME_CHARS - 1) + "…"

	private fun example(): LootSnapshot {
		val activeMs = 72 * 60_000L
		fun perHour(amount: Double) = ProfitMath.perHour(amount, activeMs)
		fun drop(id: String, name: String, count: Long, unitPrice: Double, approximate: Boolean = false) = LootDropRow(
			id = id,
			name = name,
			count = count,
			perHour = perHour(count.toDouble()),
			unitPrice = unitPrice,
			value = unitPrice * count,
			valuePerHour = perHour(unitPrice * count),
			priceSource = "Bazaar",
			approximate = approximate,
			pending = false,
		)
		val drops = listOf(
			drop("ENCHANTED_ROTTEN_FLESH", "Enchanted Rotten Flesh", 38, 1_302.0),
			drop("GOLDEN_POWDER", "Golden Powder", 12, 2_350.0),
			drop("ENCHANTED_BONE", "Enchanted Bone", 9, 1_120.0, approximate = true),
		)
		val otherValue = 4_310.0
		val coins = 1_281_400.0
		val dropsValue = drops.sumOf { it.value ?: 0.0 } + otherValue
		return LootSnapshot(
			scope = LootScope.Session,
			source = LootTracker.DEFAULT_SOURCE,
			running = true,
			spotId = "hub-graveyard",
			spotName = "Hub Graveyard",
			activeMs = activeMs,
			runMs = 24 * 60_000L + 10_000L,
			runs = 2,
			stoppedAtMs = 0L,
			coins = coins,
			coinsPerHour = perHour(coins),
			kills = 1_204,
			killsPerHour = perHour(1_204.0),
			killRows = listOf(
				LootCounterRow("Crypt Ghoul", 1_100, perHour(1_100.0)),
				LootCounterRow("Golden Ghoul", 104, perHour(104.0)),
			),
			counterRows = emptyList(),
			drops = drops,
			otherDrops = 431,
			otherDropsValue = otherValue,
			dropKinds = 6,
			dropsValue = dropsValue,
			dropsValuePerHour = perHour(dropsValue),
			unpricedKinds = 1,
			pendingKinds = 0,
			profit = coins + dropsValue,
			profitPerHour = perHour(coins + dropsValue),
			priceLabel = LootTracker.priceLabel(sellOffer = false),
			pricesLive = true,
			approximate = true,
			priceNote = "~ Sell Offer ref",
		)
	}
}
