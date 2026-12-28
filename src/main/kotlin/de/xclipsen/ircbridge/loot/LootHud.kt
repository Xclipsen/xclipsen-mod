package de.xclipsen.ircbridge.loot

import de.xclipsen.ircbridge.TrackerFormat
import de.xclipsen.ircbridge.TrackerHud
import de.xclipsen.ircbridge.TrackerHud.label
import de.xclipsen.ircbridge.TrackerHud.text
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component

/**
 * The rows of a bot's loot profit HUD, built from a [LootSnapshot] for the shared [TrackerHud] layout: place, kills,
 * coins, Motes, the most valuable drops (unpriced ones with "?", lookups still running with "…", approximations with
 * "~", Rift items by count only), profit, bot time and the price side. A bot's HUD element only picks the scope and the
 * price side:
 *
 * ```
 * private val hud = TrackerHud.Cache { example ->
 *     LootHud.layout("Mob Killing", if (example) LootHud.EXAMPLE else LootTracker.snapshot(LootScope.Session, sellOffer))
 * }
 * override fun draw(context: GuiGraphicsExtractor, example: Boolean) = hud.draw(context, example)
 * ```
 */
object LootHud {
	/** Mob rows shown at most; the total counts all of them. */
	private const val MAX_KILL_ROWS = 3
	private const val MAX_NAME_CHARS = 24

	/** The whole HUD: [title] with the run state, then the [rows]. */
	fun layout(title: String, data: LootSnapshot): TrackerHud.Layout =
		TrackerHud.layout(TrackerHud.title(title, data.running), rows(data))

	fun rows(data: LootSnapshot): List<TrackerHud.Row> {
		val rows = ArrayList<TrackerHud.Row>(12 + data.drops.size)
		val showMotes = data.inRift || data.motes > 0.0
		// A run in the Rift earns no coins: its coin rows would only show zeros.
		val showCoins = !showMotes || data.coins > 0.0 || data.dropsValue > 0.0
		if (data.scope != LootScope.Lifetime) {
			data.placeName?.takeIf(String::isNotBlank)?.let { rows += TrackerHud.Row(label("Place"), text(short(it), ChatFormatting.WHITE)) }
		}
		rows += total("Kills", TrackerFormat.count(data.kills), data.killsPerHour, ChatFormatting.GREEN)
		if (data.killRows.size > 1) {
			for (row in data.killRows.take(MAX_KILL_ROWS)) {
				rows += subRow(row.label, text(TrackerFormat.count(row.count), ChatFormatting.GREEN), TrackerHud.rate(row.perHour, ChatFormatting.GREEN))
			}
		}
		if (showCoins) rows += total("Coins", TrackerFormat.compact(data.coins), data.coinsPerHour, ChatFormatting.GOLD)
		if (showMotes) rows += total("Motes", TrackerFormat.compact(data.motes), data.motesPerHour, ChatFormatting.LIGHT_PURPLE)
		rows += if (showCoins) total("Drops", TrackerFormat.compact(data.dropsValue), data.dropsValuePerHour, ChatFormatting.GOLD)
		else TrackerHud.Row(label("Drops"), text(TrackerFormat.count(data.drops.sumOf { it.count } + data.otherDrops), ChatFormatting.AQUA))
		for (drop in data.drops) rows += subRow(drop.name, text(TrackerFormat.count(drop.count), ChatFormatting.AQUA), dropValue(drop))
		if (data.dropKinds > data.drops.size) {
			rows += subRow(
				"+${data.dropKinds - data.drops.size} more",
				text(TrackerFormat.count(data.otherDrops), ChatFormatting.AQUA),
				if (data.otherDropsValue > 0.0) text(TrackerFormat.compact(data.otherDropsValue), ChatFormatting.GOLD) else null,
			)
		}
		if (data.costs > 0.0) rows += TrackerHud.Row(label("Costs"), text("-" + TrackerFormat.compact(data.costs), ChatFormatting.RED))
		if (showCoins) {
			rows += TrackerHud.Row(
				label("Profit"),
				text(TrackerFormat.compact(data.profit), ChatFormatting.GOLD).withStyle(ChatFormatting.BOLD),
				TrackerHud.rate(data.profitPerHour, ChatFormatting.GOLD),
			)
		}
		rows += TrackerHud.Row(
			label("Uptime"),
			text(TrackerFormat.duration(data.activeMs), ChatFormatting.WHITE),
			when {
				data.running && data.runs > 1 -> text("run ", ChatFormatting.GRAY).append(text(TrackerFormat.duration(data.runMs), ChatFormatting.WHITE))
				data.runs > 1 -> text("${data.runs} runs", ChatFormatting.GRAY)
				else -> null
			},
		)
		if (showCoins) {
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
		}
		return rows
	}

	/** Sample data for the HUD editor. */
	val EXAMPLE: LootSnapshot by lazy(::example)

	private fun total(name: String, value: String, perHour: Double?, color: ChatFormatting): TrackerHud.Row =
		TrackerHud.Row(label(name), text(value, color), TrackerHud.rate(perHour, color))

	private fun subRow(name: String, value: Component, extra: Component?): TrackerHud.Row =
		TrackerHud.Row(text("  ${short(name)}", ChatFormatting.WHITE), value, extra)

	private fun dropValue(drop: LootDropRow): Component? {
		val value = drop.value
		return when {
			value != null && drop.approximate -> text("~", ChatFormatting.DARK_GRAY).append(text(TrackerFormat.compact(value), ChatFormatting.GOLD))
			value != null -> text(TrackerFormat.compact(value), ChatFormatting.GOLD)
			drop.countOnly -> null
			drop.pending -> text("…", ChatFormatting.DARK_GRAY)
			else -> text("?", ChatFormatting.DARK_GRAY)
		}
	}

	private fun short(name: String): String = if (name.length <= MAX_NAME_CHARS) name else name.take(MAX_NAME_CHARS - 1) + "…"

	private fun example(): LootSnapshot {
		val activeMs = 72 * 60_000L
		fun perHour(amount: Double) = ProfitMath.perHour(amount, activeMs)
		val drops = listOf(
			LootDropRow("ENCHANTED_ROTTEN_FLESH", "Enchanted Rotten Flesh", 38, 49_476.0),
			LootDropRow("GOLDEN_POWDER", "Golden Powder", 12, 28_200.0),
			LootDropRow("ENCHANTED_BONE", "Enchanted Bone", 9, 10_080.0),
		)
		val otherValue = 4_310.0
		val coins = 1_281_400.0
		val dropsValue = drops.sumOf { it.value ?: 0.0 } + otherValue
		return LootSnapshot(
			scope = LootScope.Session,
			running = true,
			placeId = "hub",
			placeName = "Hub",
			activeMs = activeMs,
			runMs = 24 * 60_000L + 10_000L,
			runs = 2,
			kills = 1_204,
			killsPerHour = perHour(1_204.0),
			killRows = listOf(
				LootKillRow("Crypt Ghoul", 1_100, perHour(1_100.0)),
				LootKillRow("Golden Ghoul", 104, perHour(104.0)),
			),
			coins = coins,
			coinsPerHour = perHour(coins),
			motes = 0.0,
			motesPerHour = null,
			inRift = false,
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
			priceNote = null,
		)
	}
}
