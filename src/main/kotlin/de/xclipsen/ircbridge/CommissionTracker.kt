package de.xclipsen.ircbridge

import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Inventory
import kotlin.math.roundToInt

/**
 * The active mining commissions, shared by Custom ESP, the Commissions module and the Next Block Advisor.
 *
 * Read from the tab list's "Commissions:" widget (the indented lines below the header, e.g. " Rampart's Quarry
 * Mithril: 78.8%" or " Royal Mines Titanium: DONE"), every second on the mining islands. A commission is marked done
 * right away on "<NAME> Commission Complete!" in chat, before the tab list catches up. The required amounts come from
 * the wiki table and are replaced by the exact number from the /commissions menu lore ("Mine 10 Titanium Ore in Royal
 * Mines.") once the player opens it.
 */
object CommissionTracker {
	enum class Ore(val family: String) { MITHRIL("mithril"), TITANIUM("titanium") }

	/** [reward] is the Mithril Powder plus HOTM Exp the menu listed for it (1 Exp counted as 1 powder), if known. */
	data class Commission(
		val name: String, val percent: Double, val done: Boolean, val required: Int?, val ore: Ore?, val zone: String?, val reward: Double? = null,
	) {
		val doneCount: Int? get() = required?.let { if (done) it else (percent * it / 100.0).roundToInt().coerceIn(0, it) }
		val left: Int? get() = required?.let { it - (doneCount ?: 0) }
	}

	var commissions: List<Commission> = emptyList()
		private set
	var widgetSeen = false
		private set
	private val learnedRequired = HashMap<String, Int>()
	private val learnedReward = HashMap<String, Double>()
	/** Every commission listed the same reward so far, so the last one read stands in for those not seen in the menu. */
	private var lastReward: Double? = null
	/** Chat completions by lowercase name: when, and the percentage the tab showed then (a lower one is a new roll). */
	private val completedByChat = HashMap<String, Pair<Long, Double>>()
	private var tick = 0L

	fun onTick(client: Minecraft) {
		readMenu(client)
		if (++tick % TAB_SCAN_INTERVAL_TICKS != 0L) return
		if (PickobulusHelperFeature.resolveMiningIsland() == null) {
			commissions = emptyList()
			widgetSeen = false
			return
		}
		readTab(client)
	}

	/** Names of commissions that are not finished yet. */
	fun activeNames(): Set<String> = commissions.filterNot { it.done }.mapTo(linkedSetOf()) { it.name }

	/**
	 * Unfinished Mithril/Titanium commissions that count here: anywhere-commissions always, zone commissions only while
	 * the scoreboard shows that zone (the closest client-side stand-in for "the block is in that zone").
	 */
	fun activeOreCommissions(): List<Commission> {
		val zone = normalize(ChatFormatting.stripFormatting(LocationTracker.currentZone).orEmpty())
		return commissions.filter { it.ore != null && !it.done && (it.zone == null || normalize(it.zone).equals(zone, ignoreCase = true)) }
	}

	fun onIncomingGameMessage(message: Component, overlay: Boolean) {
		if (overlay) return
		val text = ChatFormatting.stripFormatting(message.string).orEmpty().trim()
		val name = COMPLETE_PATTERN.matchEntire(text)?.groupValues?.get(1)?.trim() ?: return
		val normalized = normalize(name)
		Minecraft.getInstance().execute {
			val shownPercent = commissions.firstOrNull { it.name.equals(normalized, ignoreCase = true) }?.percent ?: 0.0
			completedByChat[normalized.lowercase()] = System.currentTimeMillis() to shownPercent
			commissions = commissions.map { if (it.name.equals(normalized, ignoreCase = true)) it.copy(done = true, percent = 100.0) else it }
		}
	}

	/** The counting Mithril/Titanium commissions for the Mining Spread recorder: name, percent, blocks left, reward. */
	fun recordInfo(): List<List<Any?>> = activeOreCommissions().map { listOf(it.name, it.percent, it.left, it.reward) }

	fun reset() {
		commissions = emptyList()
		widgetSeen = false
		completedByChat.clear()
	}

	fun statusLine(): String =
		"widget=$widgetSeen, commissions=${commissions.joinToString(" | ") { "${it.name} ${if (it.done) "DONE" else "%.1f%%".format(it.percent)} ${it.left?.let { left -> "($left left)" }.orEmpty()}" }.ifEmpty { "none" }}, " +
			"learned=${learnedRequired.size}, reward=${lastReward?.let { "%.0f".format(it) } ?: "unknown"}, zone=${ChatFormatting.stripFormatting(LocationTracker.currentZone).orEmpty().ifBlank { "unknown" }}"

	/** Reads the indented lines under the "Commissions:" header, in the order the tab list shows them. */
	private fun readTab(client: Minecraft) {
		val lines = client.connection?.listedOnlinePlayers.orEmpty()
			.sortedBy { it.profile.name() }
			.mapNotNull { entry -> entry.tabListDisplayName?.string?.let { ChatFormatting.stripFormatting(it).orEmpty().filterNot(Char::isISOControl) } }
		val header = lines.indexOfFirst { it.trim().equals(HEADER, ignoreCase = true) }
		widgetSeen = header >= 0
		if (header < 0) {
			commissions = emptyList()
			return
		}
		val now = System.currentTimeMillis()
		completedByChat.entries.removeIf { now - it.value.first > CHAT_DONE_MS }
		val found = ArrayList<Commission>()
		for (line in lines.drop(header + 1)) {
			if (!line.startsWith(" ") || line.isBlank()) break
			val match = LINE_PATTERN.matchEntire(line.trim()) ?: continue
			val name = normalize(match.groupValues[1].trim())
			val tabPercent = match.groupValues[3].replace(',', '.').toDoubleOrNull()
			// Claimed at once (Royal Pigeon) and rolled again: the tab shows less than at completion, so it is a new one.
			completedByChat[name.lowercase()]?.let { (_, atCompletion) ->
				if (tabPercent != null && tabPercent < atCompletion) completedByChat.remove(name.lowercase())
			}
			val done = match.groupValues[2].isNotEmpty() || name.lowercase() in completedByChat
			val percent = if (done) 100.0 else tabPercent ?: continue
			found += classify(name, percent, done)
		}
		commissions = found
	}

	private fun classify(name: String, percent: Double, done: Boolean): Commission {
		val zoneOre = ZONE_ORE_PATTERN.matchEntire(name)
		val anyOre = ANY_ORE_PATTERN.matchEntire(name)
		val oreName = zoneOre?.groupValues?.get(2) ?: anyOre?.groupValues?.get(1)
		val ore = when (oreName) {
			"Mithril" -> Ore.MITHRIL
			"Titanium" -> Ore.TITANIUM
			else -> null
		}
		val reward = learnedReward[name.lowercase()] ?: lastReward
		return Commission(name, percent, done, required(name, percent), ore, zoneOre?.groupValues?.get(1), reward)
	}

	/** The menu's number when known, else the wiki's; starter commissions use the candidate that fits the percentage. */
	private fun required(name: String, percent: Double): Int? {
		learnedRequired[name.lowercase()]?.let { return it }
		val candidates = when {
			name.equals("Mithril Miner", ignoreCase = true) || name.equals("Mithril Everywhere", ignoreCase = true) -> listOf(350, 150, 50)
			name.equals("Titanium Miner", ignoreCase = true) || name.equals("Titanium Everywhere", ignoreCase = true) -> listOf(15, 2)
			ZONE_ORE_PATTERN.matches(name) -> listOf(if (name.endsWith("Titanium")) 10 else 250)
			else -> KNOWN_REQUIRED.entries.firstOrNull { name.equals(it.key, ignoreCase = true) }?.let { listOf(it.value) } ?: return null
		}
		return candidates.firstOrNull { required -> fits(percent, required) } ?: candidates.first()
	}

	/** True when some whole number of blocks out of [required] shows as [percent] with one decimal. */
	private fun fits(percent: Double, required: Int): Boolean {
		val count = (percent * required / 100.0).roundToInt()
		return kotlin.math.abs(count * 100.0 / required - percent) <= PERCENT_TOLERANCE
	}

	/**
	 * Learns the exact required amounts and rewards from the /commissions menu the player opened: the name line, then
	 * "Mine 10 Titanium Ore in Royal Mines.", then "Rewards" with lines such as "- +440 HOTM Exp" and "- 500 Mithril Powder".
	 */
	private fun readMenu(client: Minecraft) {
		val screen = client.screen as? AbstractContainerScreen<*> ?: return
		if (ChatFormatting.stripFormatting(screen.title.string)?.trim() != MENU_TITLE) return
		for (slot in screen.menu.slots) {
			if (slot.container is Inventory) continue
			val lore = slot.item.get(DataComponents.LORE)?.lines()?.map { ChatFormatting.stripFormatting(it.string).orEmpty().trim() } ?: continue
			for (index in 0 until lore.size - 1) {
				val amount = TASK_PATTERN.find(lore[index + 1])?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull() ?: continue
				val name = lore[index]
				if (name.isBlank() || name.endsWith(".") || amount <= 0) continue
				val key = normalize(name).lowercase()
				learnedRequired[key] = amount
				rewardOf(lore, index + 2)?.let {
					learnedReward[key] = it
					lastReward = it
				}
			}
		}
	}

	/** Mithril Powder plus HOTM Exp of the reward lines from [from] on, or null when the lore lists neither. */
	private fun rewardOf(lore: List<String>, from: Int): Double? {
		var reward = 0.0
		var found = false
		for (index in from until lore.size) {
			val line = lore[index]
			if (line.equals("Progress", ignoreCase = true) || line.startsWith("COMPLETED") || line.startsWith("Click")) break
			val match = REWARD_PATTERN.matchEntire(line) ?: continue
			val number = match.groupValues[1].replace(",", "").toDoubleOrNull() ?: continue
			val amount = if (match.groupValues[2].isNotEmpty()) number * 1000.0 else number
			reward += if (match.groupValues[3] == "HOTM Exp") HOTM_EXP_POWDER * amount else amount
			found = true
		}
		return reward.takeIf { found && it in 0.0..MAX_REWARD }
	}

	private fun normalize(text: String): String = text.replace('’', '\'').replace('‘', '\'').trim()

	private const val HEADER = "Commissions:"
	private const val MENU_TITLE = "Commissions"
	private const val TAB_SCAN_INTERVAL_TICKS = 20L
	private const val CHAT_DONE_MS = 5_000L
	private const val PERCENT_TOLERANCE = 0.051
	private val LINE_PATTERN = Regex("""^([^:]{1,64}?):\s*(?:(DONE|COMPLETED)|(\d{1,3}(?:[.,]\d{1,2})?)%)$""", RegexOption.IGNORE_CASE)
	private val ZONE_ORE_PATTERN = Regex("""^(Cliffside Veins|Lava Springs|Rampart's Quarry|Royal Mines|Upper Mines) (Mithril|Titanium)$""")
	private val ANY_ORE_PATTERN = Regex("""^(Mithril|Titanium) (?:Miner|Everywhere)$""")
	private val COMPLETE_PATTERN = Regex("""^(.{3,64}?) Commission Complete!.*$""")
	private val REWARD_PATTERN = Regex("""^-\s*\+?([\d,]{1,9}(?:\.\d{1,2})?)([kK]?)\s+(Mithril Powder|HOTM Exp)\b.*$""")
	/** HOTM Exp counted 1:1 as Mithril Powder; both are what a commission pays towards the Heart of the Mountain. */
	private const val HOTM_EXP_POWDER = 1.0
	private const val MAX_REWARD = 100_000.0
	private val TASK_PATTERN = Regex("""^(?:Mine|Collect|Slay|Kill|Deposit|Punch|Loot|Damage|Find|Defeat)\s+([\d,]+)\b""")
	private val KNOWN_REQUIRED = mapOf(
		"Hard Stone Miner" to 1000,
		"Goblin Slayer" to 100,
		"Glacite Walker Slayer" to 50,
		"Treasure Hoarder Puncher" to 10,
		"Star Sentry Puncher" to 10,
		"Goblin Raid Slayer" to 20,
		"Lucky Raffle" to 20,
		"Mines Slayer" to 50,
		"2x Mithril Powder Collector" to 500,
		"Glacite Collector" to 1500,
		"Umber Collector" to 1500,
		"Tungsten Collector" to 1500,
		"Ruby Gemstone Collector" to 1000,
		"Amber Gemstone Collector" to 1000,
		"Amethyst Gemstone Collector" to 1000,
		"Jade Gemstone Collector" to 1000,
		"Sapphire Gemstone Collector" to 1000,
		"Topaz Gemstone Collector" to 1000,
		"Aquamarine Gemstone Collector" to 1500,
		"Citrine Gemstone Collector" to 1500,
		"Onyx Gemstone Collector" to 1500,
		"Peridot Gemstone Collector" to 1500,
	)
}
