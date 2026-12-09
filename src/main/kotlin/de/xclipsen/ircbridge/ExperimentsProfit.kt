package de.xclipsen.ircbridge

import java.util.Locale

/**
 * Pure parts of the experiments profit tracker ([ExperimentsProfitTracker]): the chat lines of the Experimentation
 * Table, the Bazaar ids of the drops and the tallies. Nothing here touches Minecraft, so it is unit tested.
 *
 * Hypixel sends a claim line, then one line per reward with exactly one space before the "+" (a skill level-up that
 * lands in between indents its "+" lines further):
 * ```
 * You claimed the Superpairs rewards!
 *  +400k Enchanting Exp
 *  +Grand Experience Bottle
 *  +Butcher VI
 * ```
 */
object ExperimentsProfitChat {
	enum class Game(val displayName: String) { SUPERPAIRS("Superpairs"), CHRONOMATRON("Chronomatron"), ULTRASEQUENCER("Ultrasequencer") }

	sealed interface Reward {
		data class EnchantingXp(val amount: Long) : Reward
		data class SuperpairsClicks(val amount: Int) : Reward
		data class Item(val name: String, val amount: Int) : Reward
	}

	data class BottlePurchase(val name: String, val amount: Int, val coins: Double)

	private val FORMATTING = Regex("§.")
	private val CLAIMED = Regex("^You claimed the (Superpairs|Chronomatron|Ultrasequencer) rewards!$")
	private val REWARD = Regex("^ \\+(\\S.{0,80})$")
	private val XP = Regex("^([\\d.,]+)([kKmMbB]?) Enchanting Exp$")
	private val CLICKS = Regex("^(\\d{1,3}) Superpairs clicks?$")
	private val LEVEL_PREFIX = Regex("^\\[Lvl \\d{1,3}] ")
	private val COUNT_PREFIX = Regex("^(\\d{1,4})x (.+)$")
	private val COUNT_SUFFIX = Regex("^(.+?) x(\\d{1,4})$")
	private val BAZAAR_BOUGHT = Regex("^\\[Bazaar] Bought (\\d[\\d,]*)x (.+?) for ([\\d,]+(?:\\.\\d+)?) coins!$")
	private val BONUS_CHARGE = Regex("You bought a bonus charge for the Experimentation Table! \\((\\d)/3\\)")
	// Bits per bonus charge of the day (the Renew Experiments lore: 150, then 300, then 500).
	private val BONUS_CHARGE_BITS = mapOf(1 to 150L, 2 to 300L, 3 to 500L)

	val BOTTLE_IDS = mapOf(
		"Experience Bottle" to "EXP_BOTTLE",
		"Grand Experience Bottle" to "GRAND_EXP_BOTTLE",
		"Titanic Experience Bottle" to "TITANIC_EXP_BOTTLE",
		"Colossal Experience Bottle" to "COLOSSAL_EXP_BOTTLE",
	)

	fun clean(raw: String): String = FORMATTING.replace(raw, "")

	fun claimedGame(raw: String): Game? {
		val name = CLAIMED.matchEntire(clean(raw).trim())?.groupValues?.get(1) ?: return null
		return Game.entries.firstOrNull { it.displayName == name }
	}

	/** One reward line after a claim, or null for any other line (keeps the leading space: it tells rewards apart). */
	fun reward(raw: String): Reward? {
		val body = REWARD.matchEntire(clean(raw).trimEnd())?.groupValues?.get(1)?.trim() ?: return null
		XP.matchEntire(body)?.let { match ->
			return enchantingXp(match.groupValues[1], match.groupValues[2])?.let(Reward::EnchantingXp)
		}
		CLICKS.matchEntire(body)?.let { return Reward.SuperpairsClicks(it.groupValues[1].toInt()) }
		var name = LEVEL_PREFIX.replace(body, "")
		var amount = 1
		COUNT_PREFIX.matchEntire(name)?.let {
			amount = it.groupValues[1].toInt()
			name = it.groupValues[2]
		} ?: COUNT_SUFFIX.matchEntire(name)?.let {
			name = it.groupValues[1]
			amount = it.groupValues[2].toInt()
		}
		name = name.trim()
		if (name.isEmpty() || amount <= 0) return null
		return Reward.Item(name, amount)
	}

	/** "[Bazaar] Bought 1x Titanic Experience Bottle for 600,182 coins!" for an XP bottle, else null. */
	fun bottlePurchase(raw: String): BottlePurchase? {
		val match = BAZAAR_BOUGHT.matchEntire(clean(raw).trim()) ?: return null
		val name = match.groupValues[2]
		if (name !in BOTTLE_IDS) return null
		val amount = match.groupValues[1].replace(",", "").toIntOrNull()?.takeIf { it > 0 } ?: return null
		val coins = match.groupValues[3].replace(",", "").toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
		return BottlePurchase(name, amount, coins)
	}

	/** Bits spent on the bonus charge of a "You bought a bonus charge ... (2/3)" line, else null. */
	fun bonusChargeBits(raw: String): Long? {
		val index = BONUS_CHARGE.find(clean(raw))?.groupValues?.get(1)?.toIntOrNull() ?: return null
		return BONUS_CHARGE_BITS[index]
	}

	/** 400k, 42,000, 1.2M. */
	private fun enchantingXp(number: String, suffix: String): Long? {
		val value = number.replace(",", "").toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
		val factor = when (suffix.lowercase(Locale.ROOT)) {
			"k" -> 1_000.0
			"m" -> 1_000_000.0
			"b" -> 1_000_000_000.0
			else -> 1.0
		}
		return Math.round(value * factor)
	}
}

/** Bazaar product ids of experiment drops: XP bottles and enchanted books ("Ender Slayer VI" -> ENCHANTMENT_ENDER_SLAYER_6). */
object ExperimentsBazaarIds {
	private val BOOK = Regex("^([A-Za-z][A-Za-z' -]{0,40}) ([IVX]{1,5})$")
	private val NON_ID = Regex("[^A-Z0-9]+")

	fun of(name: String): String? {
		ExperimentsProfitChat.BOTTLE_IDS[name]?.let { return it }
		val match = BOOK.matchEntire(name) ?: return null
		val level = roman(match.groupValues[2]) ?: return null
		val enchant = NON_ID.replace(match.groupValues[1].replace("'", "").uppercase(Locale.ROOT), "_").trim('_')
		if (enchant.isEmpty()) return null
		return "ENCHANTMENT_${enchant}_$level"
	}

	private fun roman(value: String): Int? {
		val digits = mapOf('I' to 1, 'V' to 5, 'X' to 10)
		var total = 0
		for (index in value.indices) {
			val current = digits[value[index]] ?: return null
			val next = value.getOrNull(index + 1)?.let(digits::get) ?: 0
			total += if (current < next) -current else current
		}
		return total.takeIf { it in 1..10 }
	}
}

/** One tally (this launch's session or the persisted lifetime); Gson writes the lifetime as is. */
class ExperimentsProfitTotals {
	@JvmField var superpairs: Long = 0L
	@JvmField var chronomatron: Long = 0L
	@JvmField var ultrasequencer: Long = 0L
	@JvmField var enchantingXp: Long = 0L
	/** Drop name -> count, e.g. "Butcher VI" -> 1. */
	@JvmField var drops: LinkedHashMap<String, Long> = LinkedHashMap()
	/** Coins paid on the Bazaar for XP bottles. */
	@JvmField var coinsSpent: Double = 0.0
	@JvmField var bitsSpent: Long = 0L
	@JvmField var bonusCharges: Long = 0L

	fun addGame(game: ExperimentsProfitChat.Game) {
		when (game) {
			ExperimentsProfitChat.Game.SUPERPAIRS -> superpairs++
			ExperimentsProfitChat.Game.CHRONOMATRON -> chronomatron++
			ExperimentsProfitChat.Game.ULTRASEQUENCER -> ultrasequencer++
		}
	}

	fun addDrop(name: String, amount: Long) {
		if (amount <= 0L) return
		drops[name] = (drops[name] ?: 0L) + amount
	}

	fun isEmpty(): Boolean = superpairs + chronomatron + ultrasequencer == 0L && drops.isEmpty() && coinsSpent == 0.0 && bitsSpent == 0L

	/** Value of the drops at [price] (per unit, null when unknown) and how many drop kinds had no price. */
	fun dropValue(price: (String) -> Double?): Pair<Double, Int> {
		var value = 0.0
		var unpriced = 0
		for ((name, count) in drops) {
			val unit = price(name)
			if (unit == null) unpriced++ else value += unit * count
		}
		return value to unpriced
	}

	fun sanitized(): ExperimentsProfitTotals = ExperimentsProfitTotals().also {
		it.superpairs = superpairs.coerceAtLeast(0L)
		it.chronomatron = chronomatron.coerceAtLeast(0L)
		it.ultrasequencer = ultrasequencer.coerceAtLeast(0L)
		it.enchantingXp = enchantingXp.coerceAtLeast(0L)
		// Gson may hand back null for a missing map, and keys from a hand-edited file are untrusted.
		@Suppress("SENSELESS_COMPARISON")
		if (drops != null) {
			for ((name, count) in drops) {
				if (name.isNotBlank() && name.length <= 80 && count > 0L) it.drops[name] = count
			}
		}
		it.coinsSpent = coinsSpent.takeIf(Double::isFinite)?.coerceAtLeast(0.0) ?: 0.0
		it.bitsSpent = bitsSpent.coerceAtLeast(0L)
		it.bonusCharges = bonusCharges.coerceAtLeast(0L)
	}

	/** The backend shape (`/api/trackers/experiments`): one counter per total, the drops as items. */
	fun toCounts(): TrackerCounts = TrackerCounts().also {
		it.counters["superpairs"] = superpairs.toDouble()
		it.counters["chronomatron"] = chronomatron.toDouble()
		it.counters["ultrasequencer"] = ultrasequencer.toDouble()
		it.counters["enchantingXp"] = enchantingXp.toDouble()
		it.counters["coinsSpent"] = coinsSpent
		it.counters["bitsSpent"] = bitsSpent.toDouble()
		it.counters["bonusCharges"] = bonusCharges.toDouble()
		it.items.putAll(drops)
	}

	companion object {
		fun fromCounts(counts: TrackerCounts): ExperimentsProfitTotals = ExperimentsProfitTotals().also {
			it.superpairs = counts.count("superpairs")
			it.chronomatron = counts.count("chronomatron")
			it.ultrasequencer = counts.count("ultrasequencer")
			it.enchantingXp = counts.count("enchantingXp")
			it.coinsSpent = counts.counter("coinsSpent")
			it.bitsSpent = counts.count("bitsSpent")
			it.bonusCharges = counts.count("bonusCharges")
			it.drops.putAll(counts.items)
		}.sanitized()
	}
}
