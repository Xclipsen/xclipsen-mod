package de.xclipsen.ircbridge.loot

import de.xclipsen.ircbridge.loot.ProfitHudTable.Companion.label
import de.xclipsen.ircbridge.loot.ProfitHudTable.Companion.text
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent

/**
 * The rows of a bot's loot profit HUD, built from a [LootSnapshot] for [ProfitHudTable]: spot, kills, coins, the most
 * valuable drops (unpriced ones with "?", lookups still running with "…", approximations with "~"), profit, bot time and
 * the price side. A bot's HUD element only picks the scope and the price side:
 *
 * ```
 * private val table = ProfitHudTable()
 * override fun draw(context: GuiGraphicsExtractor, example: Boolean) = table.draw(context, example) { isExample ->
 *     LootHud.content("Spot Farming", if (isExample) LootHud.EXAMPLE else LootTracker.snapshot(LootScope.Session, sellOffer))
 * }
 * ```
 */
object LootHud {
	/** Mob and counter rows shown at most; the totals keep all of them. */
	private const val MAX_LABEL_ROWS = 3
	private const val MAX_NAME_CHARS = 24

	fun content(title: String, data: LootSnapshot): ProfitHudTable.Content =
		ProfitHudTable.Content(ProfitHudTable.title(title, data.running), rows(data))

	fun rows(data: LootSnapshot): List<ProfitHudTable.Row> {
		val rows = ArrayList<ProfitHudTable.Row>(12 + data.drops.size)
		if (data.scope !is LootScope.Lifetime) {
			data.spotName?.takeIf(String::isNotBlank)?.let { rows += ProfitHudTable.Row(label("Spot"), text(short(it), ChatFormatting.WHITE), null) }
		}
		rows += ProfitHudTable.Row(label("Kills"), text(ProfitMath.count(data.kills), ChatFormatting.GREEN), ProfitHudTable.rate(data.killsPerHour, ChatFormatting.GREEN))
		if (data.killRows.size > 1) {
			for (row in data.killRows.take(MAX_LABEL_ROWS)) rows += subRow(row.label, text(ProfitMath.count(row.count), ChatFormatting.GREEN), ProfitHudTable.rate(row.perHour, ChatFormatting.GREEN))
		}
		for (row in data.counterRows.take(MAX_LABEL_ROWS)) {
			rows += ProfitHudTable.Row(label(short(row.label)), text(ProfitMath.count(row.count), ChatFormatting.WHITE), ProfitHudTable.rate(row.perHour, ChatFormatting.WHITE))
		}
		rows += ProfitHudTable.Row(label("Coins"), text(ProfitMath.compact(data.coins), ChatFormatting.GOLD), ProfitHudTable.rate(data.coinsPerHour, ChatFormatting.GOLD))
		rows += ProfitHudTable.Row(label("Drops"), text(ProfitMath.compact(data.dropsValue), ChatFormatting.GOLD), ProfitHudTable.rate(data.dropsValuePerHour, ChatFormatting.GOLD))
		for (drop in data.drops) rows += subRow(drop.name, text(ProfitMath.count(drop.count), ChatFormatting.AQUA), dropValue(drop))
		if (data.otherDrops > 0L) {
			rows += subRow(
				"+${data.dropKinds - data.drops.size} more",
				text(ProfitMath.count(data.otherDrops), ChatFormatting.AQUA),
				if (data.otherDropsValue > 0.0) text(ProfitMath.compact(data.otherDropsValue), ChatFormatting.GOLD) else null,
			)
		}
		rows += ProfitHudTable.Row(
			label("Profit"),
			text(ProfitMath.compact(data.profit), ChatFormatting.GOLD).withStyle(ChatFormatting.BOLD),
			ProfitHudTable.rate(data.profitPerHour, ChatFormatting.GOLD),
		)
		rows += ProfitHudTable.Row(
			label("Uptime"),
			text(ProfitMath.duration(data.activeMs), ChatFormatting.WHITE),
			when {
				data.running && data.runs > 1 -> text("run ", ChatFormatting.GRAY).append(text(ProfitMath.duration(data.runMs), ChatFormatting.WHITE))
				data.runs > 1 -> text("${data.runs} runs", ChatFormatting.GRAY)
				else -> null
			},
		)
		val notes = listOfNotNull(
			data.priceNote,
			data.unpricedKinds.takeIf { it > 0 }?.let { "$it unpriced" },
			data.pendingKinds.takeIf { it > 0 }?.let { "$it pending" },
		)
		rows += ProfitHudTable.Row(
			label("Price"),
			text(data.priceLabel, ChatFormatting.YELLOW),
			notes.takeIf { it.isNotEmpty() }?.let { text(it.joinToString(", "), ChatFormatting.DARK_GRAY) },
		)
		return rows
	}

	/** Sample data for the HUD editor. */
	val EXAMPLE: LootSnapshot by lazy { example() }

	private fun subRow(name: String, value: Component, extra: Component?): ProfitHudTable.Row =
		ProfitHudTable.Row(text("  ${short(name)}", ChatFormatting.WHITE), value, extra)

	private fun dropValue(drop: LootDropRow): MutableComponent {
		val value = drop.value
		return when {
			value != null && drop.approximate -> text("~", ChatFormatting.DARK_GRAY).append(text(ProfitMath.compact(value), ChatFormatting.GOLD))
			value != null -> text(ProfitMath.compact(value), ChatFormatting.GOLD)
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
