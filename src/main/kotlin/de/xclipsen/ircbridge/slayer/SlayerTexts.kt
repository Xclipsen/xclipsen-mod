package de.xclipsen.ircbridge.slayer

import de.xclipsen.ircbridge.EspRule
import de.xclipsen.ircbridge.MobNametag
import java.util.Locale

/**
 * Hypixel's slayer texts, parsed without game state so they are unit tested: the sidebar's quest block, the quest chat
 * lines, the owner nametag above a boss, the Revenant boss and miniboss names, and Maddox's call answers and menus.
 * Sources and the uncertain parts are in `docs/spot-farming.md` ("Revenant slayer"); every input is cleaned of
 * formatting codes and length-limited first.
 */

/** The slayer types of Hypixel's quests; the Spot Farming bot farms [REVENANT] only (decision 26). */
enum class SlayerType(val label: String, internal val bossNames: List<String>, internal val mobWords: List<String>) {
	REVENANT("Revenant Horror", listOf("Revenant Horror", "Atoned Horror"), listOf("Zombie", "Zombies")),
	TARANTULA("Tarantula Broodfather", listOf("Tarantula Broodfather", "Conjoined Brood"), listOf("Spider", "Spiders")),
	SVEN("Sven Packmaster", listOf("Sven Packmaster", "Packmaster Soul"), listOf("Wolf", "Wolves")),
	VOIDGLOOM("Voidgloom Seraph", listOf("Voidgloom Seraph"), listOf("Enderman", "Endermen")),
	INFERNO("Inferno Demonlord", listOf("Inferno Demonlord"), listOf("Blaze", "Blazes")),
	RIFTSTALKER("Riftstalker Bloodfiend", listOf("Riftstalker Bloodfiend", "Bloodfiend"), listOf("Vampire", "Vampires")),
	;

	companion object {
		/** The type whose boss is named [name] (with or without its tier numeral), or null. */
		fun ofBoss(name: String): SlayerType? = entries.firstOrNull { type -> type.bossNames.any { name.startsWith(it) } }

		/** The type whose mobs are called [word] ("Zombies", "Zombie"), or null. */
		fun ofMobWord(word: String): SlayerType? = entries.firstOrNull { type -> type.mobWords.any { it.equals(word, ignoreCase = true) } }
	}
}

/** Roman tier numerals I–V. */
object SlayerTiers {
	const val MIN = 1
	const val MAX = 5
	private val NUMERALS = listOf("I", "II", "III", "IV", "V")

	fun roman(tier: Int): String = NUMERALS[tier.coerceIn(MIN, MAX) - 1]

	fun value(numeral: String): Int? = NUMERALS.indexOf(numeral.uppercase(Locale.ROOT)).takeIf { it >= 0 }?.plus(1)
}

/** One read of the sidebar's slayer quest block. [tier] is null when the boss line shows none (T5 "Atoned Horror"). */
data class SidebarQuest(val type: SlayerType, val tier: Int?, val phase: Phase, val progress: Double? = null, val total: Double? = null) {
	enum class Phase {
		/** Combat XP is still being collected: `(1,234/5k) Combat XP`. */
		GRINDING,
		/** `Slay the boss!`: the boss is alive. */
		BOSS,
		/** `Boss slain!`: killed, the XP not claimed yet (no Auto-Slayer restart). */
		SLAIN,
		/** The block shows no state line (yet). */
		UNKNOWN,
	}
}

/**
 * The sidebar's quest block, read from the cleaned lines in any order (Hypixel's scores are not sorted):
 * ```
 * Slayer Quest
 * Revenant Horror IV
 * (1,234/5k) Combat XP   |   Slay the boss!   |   Boss slain!
 * ```
 * The T5 boss line is expected as `Revenant Horror V`; `Atoned Horror` is accepted too (research: uncertain).
 */
object SlayerSidebar {
	private const val MAX_LINE = 64
	private val BOSS_LINE = Regex(
		"""\b(Revenant Horror|Atoned Horror|Tarantula Broodfather|Conjoined Brood|Sven Packmaster|Packmaster Soul|Voidgloom Seraph|Inferno Demonlord|Riftstalker Bloodfiend|Bloodfiend)(?:\s+(V|IV|III|II|I))?\b""",
	)
	private val PROGRESS = Regex("""^\(?([0-9][0-9,.]*[kKmM]?)\s*/\s*([0-9][0-9,.]*[kKmM]?)\)?\s+(?:Combat XP|Kills)\b""")

	/** The quest the sidebar shows, or null without a slayer quest block. */
	fun parse(lines: List<String>): SidebarQuest? {
		var header = false
		var boss: MatchResult? = null
		var phase = SidebarQuest.Phase.UNKNOWN
		var progress: Double? = null
		var total: Double? = null
		for (raw in lines) {
			val line = EspRule.cleanText(raw, MAX_LINE)
			when {
				line == "Slayer Quest" -> header = true
				line == "Slay the boss!" -> phase = SidebarQuest.Phase.BOSS
				line == "Boss slain!" -> phase = SidebarQuest.Phase.SLAIN
				else -> {
					val match = PROGRESS.find(line)
					if (match != null) {
						if (phase == SidebarQuest.Phase.UNKNOWN) phase = SidebarQuest.Phase.GRINDING
						progress = compact(match.groupValues[1])
						total = compact(match.groupValues[2])
					} else if (boss == null) {
						boss = BOSS_LINE.find(line)
					}
				}
			}
		}
		val bossMatch = boss ?: return null
		if (!header && phase == SidebarQuest.Phase.UNKNOWN) return null
		val type = SlayerType.ofBoss(bossMatch.groupValues[1]) ?: return null
		val numeral = bossMatch.groupValues[2]
		val tier = if (numeral.isNotEmpty()) SlayerTiers.value(numeral) else if (bossMatch.groupValues[1] == "Atoned Horror") 5 else null
		return SidebarQuest(type, tier, phase, progress, total)
	}

	private fun compact(text: String): Double? {
		val suffix = text.lastOrNull()?.takeIf(Char::isLetter)?.toString().orEmpty()
		return MobNametag.compactNumber(text.removeSuffix(suffix), suffix)
	}
}

/** One slayer chat line ([SlayerChat.parse]); [name] is the boss or miniboss name, [type] the slayer of the line. */
data class SlayerChatLine(val kind: Kind, val name: String = "", val type: SlayerType? = null, val coins: Double? = null) {
	enum class Kind {
		QUEST_STARTED,
		/** `» Slay 10,000 Combat XP worth of Zombies.` right after the start: names the quest's type. */
		OBJECTIVE,
		BOSS_SPAWNED,
		MINIBOSS_SPAWNED,
		/** `SLAYER QUEST COMPLETE!`: killed with Auto-Slayer claiming the XP (a start may follow). */
		QUEST_COMPLETE,
		/** `NICE! SLAYER BOSS SLAIN!`: killed, Maddox must be talked to (no Auto-Slayer restart). */
		BOSS_SLAIN,
		QUEST_FAILED,
		QUEST_CANCELLED,
		/** `Took 1.9k coins from your bank for auto-slayer...` */
		AUTO_SLAYER_BANK,
		/** `Zombie Slayer LVL 7 - Next LVL in …` after a completed quest. */
		SLAYER_LEVEL,
		/** `Your Slayer Kill gave you 200 HP healing …` */
		KILL_HEAL,
	}
}

/** The quest chat lines of Hypixel's slayers (trimmed: Hypixel indents them). */
object SlayerChat {
	private const val MAX_LINE = 160
	private val OBJECTIVE = Regex("""^»\s*Slay [0-9][0-9,.]*[kKmM]? Combat XP worth of (\w+)\.?$""")
	private val BOSS = Regex("""^SLAYER BOSS! The (.+?) spawned!$""")
	private val MINIBOSS = Regex("""^SLAYER MINI-?BOSS!? (?:The )?(.+?) (?:has )?spawned!\s*(?:\(x\d+\))?$""")
	private val BANK = Regex("""^Took ([0-9][0-9,.]*[kKmMbB]?) coins from your bank for auto-slayer\.*$""")
	private val LEVEL = Regex("""^(Zombie|Spider|Wolf|Enderman|Blaze|Vampire) Slayer LVL \d+\b""")
	private val CLAIM = Regex("""^»\s*Talk to Maddox to claim your (\w+) Slayer XP!$""")

	fun parse(raw: String): SlayerChatLine? {
		val text = EspRule.cleanText(raw, MAX_LINE)
		if (text.isEmpty()) return null
		return when (text) {
			"SLAYER QUEST STARTED!" -> SlayerChatLine(SlayerChatLine.Kind.QUEST_STARTED)
			"SLAYER QUEST COMPLETE!" -> SlayerChatLine(SlayerChatLine.Kind.QUEST_COMPLETE)
			"NICE! SLAYER BOSS SLAIN!" -> SlayerChatLine(SlayerChatLine.Kind.BOSS_SLAIN)
			"SLAYER QUEST FAILED!" -> SlayerChatLine(SlayerChatLine.Kind.QUEST_FAILED)
			"Your Slayer Quest has been cancelled!" -> SlayerChatLine(SlayerChatLine.Kind.QUEST_CANCELLED)
			else -> parseOther(text)
		}
	}

	private fun parseOther(text: String): SlayerChatLine? {
		OBJECTIVE.matchEntire(text)?.let { return SlayerChatLine(SlayerChatLine.Kind.OBJECTIVE, type = SlayerType.ofMobWord(it.groupValues[1])) }
		BOSS.matchEntire(text)?.let { return SlayerChatLine(SlayerChatLine.Kind.BOSS_SPAWNED, it.groupValues[1], SlayerType.ofBoss(it.groupValues[1])) }
		MINIBOSS.matchEntire(text)?.let { return SlayerChatLine(SlayerChatLine.Kind.MINIBOSS_SPAWNED, it.groupValues[1]) }
		BANK.matchEntire(text)?.let { match ->
			val number = match.groupValues[1]
			val suffix = number.lastOrNull()?.takeIf(Char::isLetter)?.toString().orEmpty()
			return SlayerChatLine(SlayerChatLine.Kind.AUTO_SLAYER_BANK, coins = MobNametag.compactNumber(number.removeSuffix(suffix), suffix))
		}
		LEVEL.find(text)?.let { return SlayerChatLine(SlayerChatLine.Kind.SLAYER_LEVEL, type = SlayerType.ofMobWord(it.groupValues[1])) }
		CLAIM.matchEntire(text)?.let { return SlayerChatLine(SlayerChatLine.Kind.BOSS_SLAIN, type = SlayerType.ofMobWord(it.groupValues[1])) }
		if (text.startsWith("Your Slayer Kill gave you")) return SlayerChatLine(SlayerChatLine.Kind.KILL_HEAL)
		return null
	}
}

/**
 * The owner nametag above a slayer boss: `<name>'s SLAYER BOSS` (`<name>' SLAYER BOSS` for names ending in s), Hypixel's
 * form since 2026-10-28, and the older `Spawned by: <name>` (decision 38). Never a name merely contained in the text.
 */
object SlayerOwnerTag {
	private const val MAX_LINE = 64
	private val OWNER = Regex("""^([A-Za-z0-9_]{1,16})'s? SLAYER BOSS$""")
	private val LEGACY = Regex("""(?i)\bSpawned by:\s*(?:\[[^\]]+]\s*)?([A-Za-z0-9_]{1,16})\b""")

	/** The owner a label names, or null when it is no owner tag. */
	fun owner(text: String): String? {
		val clean = EspRule.cleanText(text, MAX_LINE)
		OWNER.matchEntire(clean)?.let { return it.groupValues[1] }
		return LEGACY.find(clean)?.groupValues?.get(1)
	}

	/** The first owner among [texts], or null. */
	fun ownerOf(texts: Iterable<String>): String? = texts.firstNotNullOfOrNull(::owner)

	/** Whether [owner] is the player [playerName] (case-insensitive, as Hypixel shows the name). */
	fun isPlayer(owner: String?, playerName: String): Boolean = owner != null && playerName.isNotEmpty() && owner.equals(playerName, ignoreCase = true)
}

/**
 * The Revenant Horror's names (the bare nametag names [MobNametag.parse] leaves: `Revenant Horror IV`, `Atoned Horror`,
 * `Revenant Sycophant`), its health and quest cost per tier.
 */
object RevenantNames {
	private val BOSS = Regex("""^(?:Revenant Horror\s+(V|IV|III|II|I)|Atoned Horror)$""")

	/** The minibosses and the lowest quest tier that spawns them. */
	val MINIBOSSES: Map<String, Int> = linkedMapOf(
		"Revenant Sycophant" to 3,
		"Revenant Champion" to 4,
		"Deformed Revenant" to 4,
		"Atoned Champion" to 5,
		"Atoned Revenant" to 5,
	)

	/** Minibosses spawn from this quest tier on. */
	const val MINIBOSS_TIER = 3

	/** The boss's tier for a bare nametag name, or null when it is no Revenant boss. */
	fun bossTier(bareName: String): Int? {
		val match = BOSS.matchEntire(bareName.trim()) ?: return null
		val numeral = match.groupValues[1]
		return if (numeral.isEmpty()) 5 else SlayerTiers.value(numeral)
	}

	fun isMiniboss(bareName: String): Boolean = MINIBOSSES.containsKey(bareName.trim())

	/** The boss's maximum health per tier. */
	fun bossHealth(tier: Int): Double = BOSS_HEALTH[tier.coerceIn(SlayerTiers.MIN, SlayerTiers.MAX) - 1]

	/** What Maddox charges to start a quest of [tier] (without slayer-level discounts). */
	fun questCost(tier: Int): Long = QUEST_COST[tier.coerceIn(SlayerTiers.MIN, SlayerTiers.MAX) - 1]

	private val BOSS_HEALTH = doubleArrayOf(500.0, 20_000.0, 400_000.0, 1_500_000.0, 10_000_000.0)
	private val QUEST_COST = longArrayOf(2_000L, 7_500L, 20_000L, 50_000L, 100_000L)
}

/** Maddox's answers to `/call` and his menus (`Slayer`, `Revenant Horror`, `Confirm`), picked by name and lore. */
object MaddoxTexts {
	const val SLAYER_TITLE = "Slayer"
	const val REVENANT_TITLE = "Revenant Horror"
	const val CONFIRM_TITLE = "Confirm"
	private const val MAX_LINE = 120

	/** One item of a menu: its [slot] in the container and the cleaned name and lore lines. */
	data class MenuItem(val slot: Int, val name: String, val lore: List<String>)

	enum class Reply {
		/** `✆ Ring...`: the call goes through. */
		RINGING,
		/** Another `✆` line: Maddox answered; the `[OPEN MENU]` link comes with it. */
		ANSWER,
		/** Red `✆` lines on the phone's cooldown, `HEY IT'S NOT PICKING UP STOP TRYING!`. */
		NO_ANSWER,
		/** `There is no reception in here!` (Dungeons, the Rift). */
		NO_RECEPTION,
		/** `It's too late now, the phone line is off! Call again!`: an old link. */
		TOO_LATE,
		/** `You can't use this … while in combat!` */
		IN_COMBAT,
	}

	private val NO_ANSWER_LINES = listOf(
		"Please leave your message after the beep", "No answer", "Seems like it's not picking up", "The phone picks up but it immediately hangs up",
	)
	private val MENU_COMMAND = Regex("""^/cb [0-9A-Za-z-]{8,64}$""")
	private val COST = Regex("""Cost to start:\s*([0-9][0-9,.]*[kKmM]?)\s*coins""", RegexOption.IGNORE_CASE)

	/** What a chat line says about our call, or null when it is not about a call. */
	fun reply(raw: String): Reply? {
		val text = EspRule.cleanText(raw, MAX_LINE)
		return when {
			text.startsWith("✆") -> {
				val body = text.removePrefix("✆").trim()
				when {
					body.uppercase(Locale.ROOT).startsWith("RING") -> Reply.RINGING
					NO_ANSWER_LINES.any { body.startsWith(it, ignoreCase = true) } -> Reply.NO_ANSWER
					body.startsWith("HEY IT'S NOT PICKING UP") -> Reply.NO_ANSWER
					else -> Reply.ANSWER
				}
			}
			text.startsWith("HEY IT'S NOT PICKING UP") -> Reply.NO_ANSWER
			text == "There is no reception in here!" -> Reply.NO_RECEPTION
			text.startsWith("It's too late now, the phone line is off") -> Reply.TOO_LATE
			text.startsWith("You can't use this") && text.contains("in combat") -> Reply.IN_COMBAT
			else -> null
		}
	}

	/** Whether [command] is the `[OPEN MENU]` link's command: `/cb <id>`, nothing else. */
	fun isMenuCommand(command: String): Boolean = MENU_COMMAND.matches(command)

	/** The `Slayer` menu's Revenant Horror item ("Click to view boss!"). */
	fun revenantItem(items: List<MenuItem>): MenuItem? = items.firstOrNull { item ->
		MobNametag.cleanName(item.name) == "Revenant Horror" && item.lore.any { it.contains("Click to view boss", ignoreCase = true) }
	}

	/** The `Revenant Horror` menu's item of [tier], named `Revenant Horror <numeral>`, whether locked or not. */
	fun tierItem(items: List<MenuItem>, tier: Int): MenuItem? {
		val wanted = "Revenant Horror ${SlayerTiers.roman(tier)}"
		return items.firstOrNull { MobNametag.cleanName(it.name) == wanted }
	}

	/** Why the tier [item] cannot be started: a `Requires …` line, or no "Click to slay!"; null when it can. */
	fun tierProblem(item: MenuItem): String? {
		item.lore.firstOrNull { it.trim().startsWith("Requires") }?.let { return it.trim() }
		if (item.lore.none { it.contains("Click to slay", ignoreCase = true) }) return "no \"Click to slay!\" on ${item.name}"
		return null
	}

	/** The `Confirm` menu's Confirm item ("Click to start quest!"). */
	fun confirmItem(items: List<MenuItem>): MenuItem? = items.firstOrNull { item ->
		MobNametag.cleanName(item.name) == "Confirm" && item.lore.any { it.contains("Click to start", ignoreCase = true) }
	}

	/** The quest cost in [lore] ("Cost to start: 2,000 coins"), or null. */
	fun cost(lore: List<String>): Double? = lore.firstNotNullOfOrNull { line ->
		COST.find(line)?.groupValues?.get(1)?.let { number ->
			val suffix = number.lastOrNull()?.takeIf(Char::isLetter)?.toString().orEmpty()
			MobNametag.compactNumber(number.removeSuffix(suffix), suffix)
		}
	}
}
