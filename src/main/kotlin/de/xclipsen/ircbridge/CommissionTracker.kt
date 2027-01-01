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
 *
 * While the /commissions menu is open, its "Commission #N" items replace the tab list right away: the tab list lags a
 * few seconds behind a claim. The tab list does not overwrite the menu's list while the menu is open, and after it
 * closed only once it shows the same commissions (or [MENU_HOLD_MS] later).
 */
object CommissionTracker {
	enum class Ore(val family: String) { MITHRIL("mithril"), TITANIUM("titanium") }

	/**
	 * One commission. [ore] is set for the Mithril/Titanium ones the Next Block Advisor counts; [family] is the
	 * [HypixelOres] ore family any mining commission mines ([miningFamily]), null for the others; [zone] is the area a
	 * zone commission ("Royal Mines Titanium") counts in.
	 */
	data class Commission(
		val name: String,
		val percent: Double,
		val done: Boolean,
		val required: Int?,
		val ore: Ore?,
		val zone: String?,
		val family: String? = null,
	) {
		val doneCount: Int? get() = required?.let { if (done) it else (percent * it / 100.0).roundToInt().coerceIn(0, it) }
		val left: Int? get() = required?.let { it - (doneCount ?: 0) }
	}

	var commissions: List<Commission> = emptyList()
		private set
	var widgetSeen = false
		private set
	/** Tab reads in a row without the widget; the tab list is rebuilt after a lobby change. */
	private var readsWithoutWidget = 0
	/** The widget is not just late but off. */
	val widgetMissing: Boolean get() = readsWithoutWidget >= WIDGET_MISSING_READS
	private val learnedRequired = HashMap<String, Int>()
	/** Chat completions by lowercase name: when, and the percentage the tab showed then (a lower one is a new roll). */
	private val completedByChat = HashMap<String, Pair<Long, Double>>()
	/** The commissions (name and done) the menu showed last, held against the lagging tab list; null when not held. */
	private var menuView: List<String>? = null
	private var menuAtMs = 0L
	/** Powder totals from the tab list's "Powders:" widget (Mithril, Gemstone, Glacite), for the Mining Spread recorder. */
	private val powder = LinkedHashMap<String, Long>()
	private var powderAtMs = 0L
	private var tick = 0L

	fun onTick(client: Minecraft) {
		readMenu(client)
		if (++tick % TAB_SCAN_INTERVAL_TICKS != 0L) return
		if (PickobulusHelperFeature.resolveMiningIsland() == null) {
			commissions = emptyList()
			widgetSeen = false
			readsWithoutWidget = 0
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
		val zone = currentZone()
		return commissions.filter { it.ore != null && !it.done && countsIn(it, zone) }
	}

	/** The sidebar zone as zone commissions name it ("Royal Mines"), "" when unknown. */
	fun currentZone(): String = normalize(ChatFormatting.stripFormatting(LocationTracker.currentZone).orEmpty())

	/** Whether [commission] counts in [zone]: anywhere-commissions always, zone commissions only in their zone. */
	fun countsIn(commission: Commission, zone: String): Boolean =
		commission.zone == null || normalize(commission.zone).equals(normalize(zone), ignoreCase = true)

	/**
	 * The ore family a mining commission mines, from its name: Mithril and Titanium ("Mithril Miner", "Titanium
	 * Everywhere", "Royal Mines Titanium"), the Glacite Tunnels' "Glacite/Umber/Tungsten Collector" and the "<Gem>
	 * Gemstone Collector" ones (gemstone:<glass colour>). Null for every other commission (slayers, raids, Hard Stone,
	 * powder, corpses, mineshafts).
	 */
	internal fun miningFamily(name: String): String? {
		val trimmed = normalize(name)
		val ore = ZONE_ORE_PATTERN.matchEntire(trimmed)?.groupValues?.get(2) ?: ANY_ORE_PATTERN.matchEntire(trimmed)?.groupValues?.get(1)
		if (ore != null) return ore.lowercase()
		COLLECTOR_PATTERN.matchEntire(trimmed)?.let { return it.groupValues[1].lowercase() }
		val gem = GEMSTONE_COLLECTOR_PATTERN.matchEntire(trimmed)?.groupValues?.get(1)?.lowercase() ?: return null
		return AutoMinerScoring.GEMSTONE_COLORS[gem]?.let { HypixelOres.GEMSTONE_PREFIX + it }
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

	/** Powder totals and how old they are, or null without the "Powders:" widget in the last few seconds. */
	fun recordPowder(): Map<String, Any?>? {
		val age = System.currentTimeMillis() - powderAtMs
		if (powder.isEmpty() || age > POWDER_FRESH_MS) return null
		return LinkedHashMap<String, Any?>(powder).apply { put("ageMs", age) }
	}

	/** The counting Mithril/Titanium commissions for the Mining Spread recorder: name, percent, blocks left. */
	fun recordInfo(): List<List<Any?>> = activeOreCommissions().map { listOf(it.name, it.percent, it.left) }

	fun reset() {
		commissions = emptyList()
		widgetSeen = false
		readsWithoutWidget = 0
		completedByChat.clear()
		menuView = null
		powder.clear()
	}

	fun statusLine(): String =
		"widget=$widgetSeen, commissions=${commissions.joinToString(" | ") { "${it.name} ${if (it.done) "DONE" else "%.1f%%".format(it.percent)} ${it.left?.let { left -> "($left left)" }.orEmpty()}" }.ifEmpty { "none" }}, " +
			"learned=${learnedRequired.size}, menuHeld=${menuView != null}, zone=${ChatFormatting.stripFormatting(LocationTracker.currentZone).orEmpty().ifBlank { "unknown" }}"

	/** Reads the indented lines under the "Commissions:" header, in the order the tab list shows them. */
	private fun readTab(client: Minecraft) {
		val lines = TabListLines.read(client)
		readPowder(lines)
		val header = lines.indexOfFirst { it.trim().equals(HEADER, ignoreCase = true) }
		widgetSeen = header >= 0
		readsWithoutWidget = if (widgetSeen) 0 else readsWithoutWidget + 1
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
		menuView?.let { held ->
			val menuOpen = now - menuAtMs < MENU_OPEN_MS
			if (menuOpen || (view(found) != held && now - menuAtMs < MENU_HOLD_MS)) return
			menuView = null
		}
		commissions = found
	}

	/** Name and done state of each commission, order-independent, to compare the menu with the tab list. */
	private fun view(list: List<Commission>): List<String> = list.map { "${it.name.lowercase()}|${it.done}" }.sorted()

	/** The indented " Mithril: 99,918" lines under the "Powders:" header. */
	private fun readPowder(lines: List<String>) {
		val header = lines.indexOfFirst { it.trim().equals(POWDER_HEADER, ignoreCase = true) }
		if (header < 0) return
		for (line in lines.drop(header + 1)) {
			if (!line.startsWith(" ") || line.isBlank()) break
			val match = POWDER_PATTERN.matchEntire(line.trim()) ?: continue
			powder[match.groupValues[1].lowercase()] = match.groupValues[2].replace(",", "").toLongOrNull() ?: continue
			powderAtMs = System.currentTimeMillis()
		}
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
		return Commission(name, percent, done, required(name, percent), ore, zoneOre?.groupValues?.get(1), miningFamily(name))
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
	 * Reads the /commissions menu the player opened: the exact required amounts, and the commissions themselves, which
	 * replace the list at once (see the class comment).
	 */
	private fun readMenu(client: Minecraft) {
		val screen = client.gui.screen() as? AbstractContainerScreen<*> ?: return
		if (ChatFormatting.stripFormatting(screen.title.string)?.trim() != MENU_TITLE) return
		val commissionLores = ArrayList<List<String>>()
		var filterArea: String? = null
		for (slot in screen.menu.slots) {
			if (slot.container is Inventory) continue
			val lore = slot.item.get(DataComponents.LORE)?.lines()?.map { ChatFormatting.stripFormatting(it.string).orEmpty().trim() } ?: continue
			for (index in 0 until lore.size - 1) {
				val amount = TASK_PATTERN.find(lore[index + 1])?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull() ?: continue
				val name = lore[index]
				if (name.isBlank() || name.endsWith(".") || amount <= 0) continue
				learnedRequired[normalize(name).lowercase()] = amount
			}
			val title = ChatFormatting.stripFormatting(slot.item.hoverName.string).orEmpty().trim()
			if (COMMISSION_ITEM_PATTERN.matches(title)) commissionLores += lore
			if (title == FILTER_TITLE) filterArea = lore.firstNotNullOfOrNull { line -> line.removePrefix(FILTER_MARKER).takeIf { it != line }?.trim() }
		}
		// The tab list only lists commissions on the mining islands.
		val island = PickobulusHelperFeature.resolveMiningIsland() ?: return
		// A slot without progress or completion (locked or empty) is no commission; any other unreadable one would leave a
		// commission out, so then the tab list stays in charge.
		val fromMenu = commissionLores
			.filter { lore -> lore.any { it == PROGRESS_HEADER || isDoneLine(it) } }
			.map { menuCommission(it) ?: return }
		if (fromMenu.isEmpty()) return
		// The tab list shows the commissions of the area the player is in; the menu's filter can show another area's. The
		// guess from the location can miss (Dwarven Base Camp), so a menu sharing a commission with the list counts too.
		val shown = commissions
		val sameArea = filterArea == null || filterArea.equals(commissionArea(island), ignoreCase = true)
		if (!sameArea && fromMenu.none { menu -> shown.any { it.name.equals(menu.name, ignoreCase = true) } }) return
		fromMenu.filterNot { it.done }.forEach { completedByChat.remove(it.name.lowercase()) }
		menuView = view(fromMenu)
		menuAtMs = System.currentTimeMillis()
		if (fromMenu != shown) commissions = fromMenu
	}

	/**
	 * One "Commission #N" item from its plain lore lines: the name is the first line after the description, the progress
	 * the percentage under "Progress"; "COMPLETED" or "Click to claim rewards!" mark it done. Null when unreadable.
	 */
	internal fun menuCommission(lore: List<String>): Commission? {
		val blank = lore.indexOfFirst { it.isBlank() }
		if (blank < 0) return null
		val name = lore.drop(blank + 1).firstOrNull { it.isNotBlank() }?.let(::normalize) ?: return null
		if (name.length > MAX_NAME_LENGTH) return null
		val done = lore.any(::isDoneLine)
		val percent = if (done) {
			100.0
		} else {
			val header = lore.indexOf(PROGRESS_HEADER).takeIf { it >= 0 } ?: return null
			lore.drop(header + 1)
				.firstNotNullOfOrNull { MENU_PERCENT_PATTERN.matchEntire(it.trim())?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull() }
				?.coerceIn(0.0, 100.0) ?: return null
		}
		return classify(name, percent, done)
	}

	private fun isDoneLine(line: String): Boolean = line.startsWith(COMPLETED_TEXT, ignoreCase = true) || line.contains(CLAIM_TEXT)

	/** The menu filter's name for the commissions the tab list shows on [island]. */
	private fun commissionArea(island: IslandType): String = when {
		island == IslandType.CRYSTAL_HOLLOWS -> "Crystal Hollows"
		island == IslandType.MINESHAFT || HypixelOres.isGlaciteName(LocationTracker.currentArea) ||
			HypixelOres.isGlaciteName(LocationTracker.currentZone) -> "Glacite Tunnels"
		else -> "Dwarven Mines"
	}

	private fun normalize(text: String): String = text.replace('’', '\'').replace('‘', '\'').trim()

	private const val HEADER = "Commissions:"
	private const val POWDER_HEADER = "Powders:"
	private const val POWDER_FRESH_MS = 3_000L
	private val POWDER_PATTERN = Regex("""^(Mithril|Gemstone|Glacite): ([\d,]{1,15})$""")
	private const val MENU_TITLE = "Commissions"
	private const val PROGRESS_HEADER = "Progress"
	private const val COMPLETED_TEXT = "COMPLETED"
	private const val CLAIM_TEXT = "Click to claim rewards!"
	private const val MAX_NAME_LENGTH = 64
	/** How long the menu's list stays after the menu closed while the tab list still shows the old commissions. */
	private const val MENU_HOLD_MS = 5_000L
	/** The menu is read every tick while open, so a read this recent means it is still open. */
	private const val MENU_OPEN_MS = 500L
	private const val FILTER_TITLE = "Filter"
	private const val FILTER_MARKER = "▶"
	private val COMMISSION_ITEM_PATTERN = Regex("""^Commission #\d{1,2}(?: NEW)?$""")
	private val MENU_PERCENT_PATTERN = Regex("""^(\d{1,3}(?:[.,]\d{1,2})?)%$""")
	private const val TAB_SCAN_INTERVAL_TICKS = 20L
	private const val WIDGET_MISSING_READS = 4
	private const val CHAT_DONE_MS = 5_000L
	private const val PERCENT_TOLERANCE = 0.051
	private val LINE_PATTERN = Regex("""^([^:]{1,64}?):\s*(?:(DONE|COMPLETED)|(\d{1,3}(?:[.,]\d{1,2})?)%)$""", RegexOption.IGNORE_CASE)
	private val ZONE_ORE_PATTERN = Regex("""^(Cliffside Veins|Lava Springs|Rampart's Quarry|Royal Mines|Upper Mines) (Mithril|Titanium)$""")
	private val ANY_ORE_PATTERN = Regex("""^(Mithril|Titanium) (?:Miner|Everywhere)$""")
	private val COLLECTOR_PATTERN = Regex("""^(Glacite|Umber|Tungsten) Collector$""")
	private val GEMSTONE_COLLECTOR_PATTERN = Regex("""^([A-Z][a-z]{2,11}) Gemstone Collector$""")
	private val COMPLETE_PATTERN = Regex("""^(.{3,64}?) Commission Complete!.*$""")
	private val TASK_PATTERN = Regex("""^(?:Mine|Collect|Slay|Kill|Deposit|Punch|Loot|Damage|Find|Defeat|Obtain|Enter)\s+([\d,]+)\b""")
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
