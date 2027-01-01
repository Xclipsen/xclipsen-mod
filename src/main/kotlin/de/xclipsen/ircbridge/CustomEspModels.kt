package de.xclipsen.ircbridge

import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import java.util.Locale
import java.util.UUID

enum class EspTargetKind(
	val displayName: String,
	val description: String,
) {
	HYPIXEL_MOB("Hypixel Mob", "A known SkyBlock mob group, including disguised and nametag-less variants."),
	NAME("Name", "Any entity whose name or nametag matches your text."),
	MOB("Mob", "Every mob, or only one entity type such as minecraft:zombie."),
	PLAYER("Player", "Every player entity nearby, including Hypixel NPCs."),
	DROPPED_ITEM("Dropped Item", "Dropped items of one item ID such as minecraft:paper."),
	BLOCK("Block", "Placed blocks of one block ID such as minecraft:polished_diorite."),
	DISPLAY("Display", "Block or item display entities showing one block or item ID."),
	SKIN("Skin", "NPCs, players and mobs whose skin or worn head has one texture. Pick it from the skins nearby."),
	LOOKS_LIKE("Looks like", "Everything of one type that shows the same head, items or block, also without a name."),

	// Legacy values from older configs; normalizeRules() migrates them to MOB or DISPLAY.
	ENTITY_TYPE("Mob", ""),
	BLOCK_DISPLAY("Display", ""),
	ITEM_DISPLAY("Display", ""),
	;

	fun canonical(): EspTargetKind = when (this) {
		ENTITY_TYPE -> MOB
		BLOCK_DISPLAY, ITEM_DISPLAY -> DISPLAY
		else -> this
	}

	companion object {
		val selectable: List<EspTargetKind> = listOf(HYPIXEL_MOB, NAME, MOB, PLAYER, DROPPED_ITEM, BLOCK, DISPLAY, SKIN, LOOKS_LIKE)
	}
}

enum class EspHypixelMobGroup(
	val id: String,
	val displayName: String,
	val pluralName: String,
	val mobNames: List<String>,
) {
	GOBLIN(
		"goblin",
		"Goblin",
		"Goblins",
		listOf(
			"Goblin Flamethrower",
			"Golden Goblin",
			"Diamond Goblin",
			"Superprotectron",
			"Creeperlobber",
			"Creepertamer",
			"Knifethrower",
			"Fireslinger",
			"Murderlover",
			"Pitfighter",
			"Weakling",
			"Goblin",
		),
	),
	PESTS(
		"pests",
		"Pests",
		"Pests",
		listOf(
			"Praying Mantis",
			"Field Mouse",
			"Lunar Moth",
			"Dragonfly",
			"Earthworm",
			"Mosquito",
			"Firefly",
			"Cricket",
			"Locust",
			"Beetle",
			"Mite",
			"Moth",
			"Rat",
			"Slug",
			"Fly",
		),
	),
	;

	/** The first of [mobNames] that [name] contains as a whole word (case-insensitive), or null. */
	fun matchedName(name: String): String? = mobNames.firstOrNull { containsBoundedName(name, it) }

	companion object {
		fun fromId(raw: String): EspHypixelMobGroup? = entries.firstOrNull { it.id == raw.trim().lowercase(Locale.ROOT) }

		private fun containsBoundedName(value: String, candidate: String): Boolean {
			var start = value.indexOf(candidate, ignoreCase = true)
			while (start >= 0) {
				val end = start + candidate.length
				val startsAtBoundary = start == 0 || !value[start - 1].isLetterOrDigit()
				val endsAtBoundary = end == value.length || !value[end].isLetterOrDigit()
				if (startsAtBoundary && endsAtBoundary) return true
				start = value.indexOf(candidate, startIndex = start + 1, ignoreCase = true)
			}
			return false
		}
	}
}

enum class EspNameMatchMode {
	CONTAINS,
	EXACT,
	STARTS_WITH,
	;

	/** Whether [value] matches [filter] in this mode; both are compared as given (callers lowercase them for case-insensitive rules). */
	fun matches(value: String, filter: String): Boolean = when (this) {
		CONTAINS -> value.contains(filter)
		EXACT -> value == filter
		STARTS_WITH -> value.startsWith(filter)
	}
}

enum class EspRenderMode {
	GLOW,
	BOX,
}

enum class EspCommissionCondition(
	val displayName: String,
	val tabNames: List<String>,
) {
	NONE("None", emptyList()),
	GOBLIN_SLAYER("Goblin Slayer", listOf("Goblin Slayer")),
	GLACITE_WALKER_SLAYER("Glacite Walker Slayer", listOf("Glacite Walker Slayer")),
	GOBLIN_RAID("Goblin Raid (Event)", listOf("Goblin Raid")),
}

enum class EspRuleTemplate(
	val displayName: String,
	val description: String,
) {
	GOBLINS("Goblins", "Every kind"),
	PESTS("Pests", "Every kind"),
	TITANIUM("Titanium", "Dwarven Mines ore"),
	PLAYERS("Players", "Players and NPCs"),
	;

	fun create(): EspRule = when (this) {
		GOBLINS -> EspRule.newRule(EspTargetKind.HYPIXEL_MOB).also {
			it.filterValue = EspHypixelMobGroup.GOBLIN.id
			it.islands = mutableListOf(IslandType.DWARVEN_MINES.name, IslandType.CRYSTAL_HOLLOWS.name)
			it.labelEnabled = true
			it.colorHex = "#FFAA00"
		}
		PESTS -> EspRule.newRule(EspTargetKind.HYPIXEL_MOB).also {
			it.filterValue = EspHypixelMobGroup.PESTS.id
			it.islands = mutableListOf(IslandType.GARDEN.name)
			it.maxDistance = EspRule.ENTITY_MAX_DISTANCE
			it.tracerEnabled = true
			it.labelEnabled = true
			it.colorHex = "#7CFF6B"
		}
		TITANIUM -> EspRule.newRule(EspTargetKind.BLOCK).also {
			it.name = EspRule.TITANIUM_NAME
			it.filterValue = "minecraft:polished_diorite"
			it.islands = mutableListOf(IslandType.DWARVEN_MINES.name)
			it.colorHex = "#D7E3FF"
		}
		PLAYERS -> EspRule.newRule(EspTargetKind.PLAYER).also {
			it.renderMode = EspRenderMode.GLOW
			it.colorHex = "#FF5555"
		}
	}
}

/** A named folder of ESP rules; switching it off pauses its rules without touching their own switches. */
class EspCategory {
	@JvmField var name: String = ""
	@JvmField var enabled: Boolean = true
	@JvmField var collapsed: Boolean = false

	fun copy(): EspCategory = EspCategory().also {
		it.name = name
		it.enabled = enabled
		it.collapsed = collapsed
	}

	companion object {
		const val MAX_CATEGORIES = 16
		const val MAX_NAME_LENGTH = 32

		fun named(name: String): EspCategory = EspCategory().also { it.name = name }

		fun find(categories: List<EspCategory>, name: String): EspCategory? =
			if (name.isBlank()) null else categories.firstOrNull { it.name.equals(name, ignoreCase = true) }

		/** A rule outside any category, or in an unknown one, only depends on its own switch. */
		fun allowsRule(categories: List<EspCategory>?, rule: EspRule): Boolean = find(categories.orEmpty(), rule.category)?.enabled ?: true

		/**
		 * Cleans the category list and points every rule at an existing category, adding missing ones while there is room.
		 * Mutates the rules' category names to the canonical spelling.
		 */
		fun normalize(source: List<EspCategory>?, rules: List<EspRule>): MutableList<EspCategory> {
			val categories = mutableListOf<EspCategory>()
			source.orEmpty().forEach { raw ->
				val name = EspRule.cleanText(raw?.name, MAX_NAME_LENGTH)
				if (name.isBlank() || categories.size >= MAX_CATEGORIES || find(categories, name) != null) return@forEach
				categories += raw.copy().also { it.name = name }
			}
			rules.forEach { rule ->
				if (rule.category.isBlank()) return@forEach
				val existing = find(categories, rule.category)
					?: if (categories.size < MAX_CATEGORIES) named(rule.category).also(categories::add) else null
				rule.category = existing?.name.orEmpty()
			}
			return categories
		}

		/** Rules in list order: uncategorized first, then each category in order; the order inside a group is kept. */
		fun ordered(rules: List<EspRule>, categories: List<EspCategory>): MutableList<EspRule> =
			rules.sortedBy { rule -> find(categories, rule.category)?.let { categories.indexOf(it) + 1 } ?: 0 }.toMutableList()
	}
}

class EspRule {
	@JvmField var id: String = UUID.randomUUID().toString()
	/** The player's own name for the rule; blank while it goes by its target, see [shownName]. */
	@JvmField var name: String = ""
	/** The name that came with the target; while [name] is still this one, another target replaces it, see [retarget]. */
	@JvmField var targetLabel: String = ""
	@JvmField var enabled: Boolean = true
	@JvmField var category: String = ""
	@JvmField var targetKind: EspTargetKind? = EspTargetKind.MOB
	@JvmField var filterValue: String = ""
	@JvmField var nameMatchMode: EspNameMatchMode? = EspNameMatchMode.CONTAINS
	@JvmField var caseSensitive: Boolean = false
	@JvmField var associateNearbyLabels: Boolean = true
	@JvmField var islands: MutableList<String> = mutableListOf()
	@JvmField var commissions: MutableList<String> = mutableListOf()
	@JvmField var zoneSpecific: Boolean = false
	@JvmField var goblinRaidRequired: Boolean = false
	@JvmField var raffleRequired: Boolean = false
	@JvmField var commissionCondition: EspCommissionCondition? = EspCommissionCondition.NONE
	@JvmField var maxDistance: Int = ENTITY_DEFAULT_DISTANCE
	@JvmField var maxResults: Int = ENTITY_DEFAULT_RESULTS
	@JvmField var renderMode: EspRenderMode? = EspRenderMode.BOX
	@JvmField var fillEnabled: Boolean = true
	@JvmField var tracerEnabled: Boolean = false
	@JvmField var labelEnabled: Boolean = false
	/** Adds the distance, and the health where the client knows it, to the label. */
	@JvmField var labelDetailsEnabled: Boolean = false
	@JvmField var nearestOnly: Boolean = false
	@JvmField var arrowEnabled: Boolean = false
	@JvmField var titleEnabled: Boolean = false
	@JvmField var colorHex: String = "#36C5F0"
	@JvmField var soundEnabled: Boolean = false
	@JvmField var soundId: String = SoundCatalog.defaultSoundId
	@JvmField var soundVolume: Float = 1.0f
	@JvmField var soundPitch: Float = 1.0f

	fun kind(): EspTargetKind = targetKind?.canonical() ?: EspTargetKind.MOB

	fun matchMode(): EspNameMatchMode = nameMatchMode ?: EspNameMatchMode.CONTAINS

	fun mode(): EspRenderMode = if (kind() == EspTargetKind.BLOCK) EspRenderMode.BOX else renderMode ?: EspRenderMode.BOX

	fun condition(): EspCommissionCondition = commissionCondition ?: EspCommissionCondition.NONE

	fun copy(): EspRule = EspRule().also {
		it.id = id
		it.name = name
		it.targetLabel = targetLabel.orEmpty()
		it.enabled = enabled
		it.category = category
		it.targetKind = kind()
		it.filterValue = filterValue
		it.nameMatchMode = matchMode()
		it.caseSensitive = caseSensitive
		it.associateNearbyLabels = associateNearbyLabels
		it.islands = islands?.toMutableList() ?: mutableListOf()
		it.commissions = commissions?.toMutableList() ?: mutableListOf()
		it.zoneSpecific = zoneSpecific
		it.goblinRaidRequired = goblinRaidRequired
		it.raffleRequired = raffleRequired
		it.commissionCondition = condition()
		it.maxDistance = maxDistance
		it.maxResults = maxResults
		it.renderMode = mode()
		it.fillEnabled = fillEnabled
		it.tracerEnabled = tracerEnabled
		it.labelEnabled = labelEnabled
		it.labelDetailsEnabled = labelDetailsEnabled
		it.nearestOnly = nearestOnly
		it.arrowEnabled = arrowEnabled
		it.titleEnabled = titleEnabled
		it.colorHex = colorHex
		it.soundEnabled = soundEnabled
		it.soundId = soundId
		it.soundVolume = soundVolume
		it.soundPitch = soundPitch
	}

	fun appliesTo(island: IslandType): Boolean {
		if (islands.isEmpty()) return true
		return island.name in islands && island in selectableIslands
	}

	/** What the rule is called everywhere: its own name, or what it looks for. */
	fun shownName(): String = name.ifBlank { targetName() }

	/** The target as a name, e.g. "Goblins" or "Polished Diorite"; "New rule" while there is none. Pure: no registry. */
	fun targetName(): String {
		val kind = kind()
		if (requiresFilter(kind) && filterValue.isBlank()) return UNNAMED
		return when (kind) {
			EspTargetKind.HYPIXEL_MOB -> EspHypixelMobGroup.fromId(filterValue)?.pluralName ?: UNNAMED
			EspTargetKind.PLAYER -> "Players"
			EspTargetKind.NAME -> filterValue
			EspTargetKind.SKIN -> "Skin ${filterValue.take(SKIN_NAME_CHARS)}"
			EspTargetKind.LOOKS_LIKE -> EspLook.parse(filterValue)?.summary()?.replaceFirstChar(Char::uppercaseChar) ?: UNNAMED
			else -> if (filterValue.isBlank()) "Every mob" else readableId(filterValue)
		}
	}

	/**
	 * Looks for what [target] looks for from now on, and keeps everything else. The player's own name stays; a name that
	 * came with the old target goes with it.
	 */
	fun retarget(target: EspRule) {
		if (name.isBlank() || name == TITANIUM_NAME || name == targetLabel) name = target.name
		targetLabel = target.targetLabel
		if ((kind() == EspTargetKind.BLOCK) != (target.kind() == EspTargetKind.BLOCK)) {
			maxDistance = target.maxDistance
			maxResults = target.maxResults
			renderMode = target.mode()
		}
		targetKind = target.kind()
		filterValue = target.filterValue
		nameMatchMode = target.matchMode()
		caseSensitive = target.caseSensitive
	}

	fun validationError(): String? {
		if (name.length > MAX_NAME_LENGTH) return "Rule name is too long."
		if (requiresFilter(kind()) && filterValue.isBlank()) return when (kind()) {
			EspTargetKind.NAME -> "Enter a name to match."
			EspTargetKind.LOOKS_LIKE -> "Pick something nearby to look for."
			else -> "Enter an ID to match."
		}
		if (kind() == EspTargetKind.SKIN && filterValue.isNotBlank() && !EspSkins.isTextureId(filterValue)) return "Pick a skin nearby or paste its texture ID."
		if (kind() == EspTargetKind.LOOKS_LIKE && !isValidRegistryFilter(kind(), filterValue)) return "Pick something nearby to look for."
		if (kind() != EspTargetKind.NAME && filterValue.isNotBlank() && !isValidRegistryFilter(kind(), filterValue)) {
			return "Unknown ID: $filterValue"
		}
		val distanceLimit = if (kind() == EspTargetKind.BLOCK) BLOCK_MAX_DISTANCE else ENTITY_MAX_DISTANCE
		val resultLimit = if (kind() == EspTargetKind.BLOCK) BLOCK_MAX_RESULTS else ENTITY_MAX_RESULTS
		if (maxDistance !in 1..distanceLimit) return "Distance must be between 1 and $distanceLimit."
		if (maxResults !in 1..resultLimit) return "Limit must be between 1 and $resultLimit."
		return null
	}

	companion object {
		const val MAX_RULES = 64
		const val UNNAMED = "New rule"
		/** The one template whose target has another name than players use: polished diorite. */
		const val TITANIUM_NAME = "Titanium"
		const val MAX_CONDITIONS = 32
		const val MAX_ACTIVE_BLOCK_RULES = 16
		const val MAX_NAME_LENGTH = 48
		private const val SKIN_NAME_CHARS = 8
		const val ENTITY_DEFAULT_DISTANCE = 64
		const val ENTITY_DEFAULT_RESULTS = 50
		const val ENTITY_MAX_DISTANCE = 256
		const val ENTITY_MAX_RESULTS = 250
		const val BLOCK_DEFAULT_DISTANCE = 32
		const val BLOCK_DEFAULT_RESULTS = 200
		const val BLOCK_MAX_DISTANCE = 64
		const val BLOCK_MAX_RESULTS = 1000

		private val CONDITION_QUOTE_PATTERN = Regex("[\u2018\u2019\u02BC\u00B4`]")
		private val WHITESPACE_PATTERN = Regex("\\s+")
		/** The names older versions gave to a new or a broken rule; they said nothing the target does not say. */
		private val DEFAULT_NAMES: Set<String> = EspTargetKind.entries.mapTo(hashSetOf("New ESP Rule", "Invalid ESP Rule", "New Blank Rule")) { "New ${it.displayName} Rule" }
		private val FORMATTING_CODE_PATTERN = Regex("§[0-9A-FK-ORa-fk-or]")

		val selectableIslands: Set<IslandType> = IslandType.entries
			.filterTo(linkedSetOf()) { it !in setOf(IslandType.NONE, IslandType.ANY, IslandType.UNKNOWN) }
		val selectableDwarvenZones = listOf(
			"Aristocrat Passage", "Barracks of Heroes", "C&C Minecarts Co.", "Cliffside Veins", "Divan's Gateway",
			"Dwarven Tavern", "Dwarven Village", "Far Reserve", "Forge Basin", "Gates to the Mines", "Goblin Burrows",
			"Grand Library", "Great Ice Wall", "Hanging Court", "Lava Springs", "Miner's Guild", "Palace Bridge",
			"Rampart's Quarry", "Royal Mines", "Royal Palace", "Royal Quarters", "The Forge", "The Lift", "The Mist", "Upper Mines",
		)
		val selectableCommissions = listOf(
			"Goblin Slayer", "Goblin Raid Slayer", "Glacite Walker Slayer", "Golden Goblin Slayer",
			"Star Sentry Puncher", "Treasure Hoarder Puncher",
		)

		fun dwarvenZoneFromCommission(commission: String): String? = selectableDwarvenZones
			.sortedByDescending(String::length)
			.firstOrNull { normalizeConditionText(commission).startsWith(normalizeConditionText(it), ignoreCase = true) }

		fun normalizeConditionText(value: String): String = value
			.replace(CONDITION_QUOTE_PATTERN, "'")
			.replace(WHITESPACE_PATTERN, " ")
			.trim()

		fun normalizeRules(source: List<EspRule>?): MutableList<EspRule> {
			val seenIds = hashSetOf<String>()
			return source.orEmpty().take(MAX_RULES).map { sourceRule ->
				val rule = sourceRule.copy()
				rule.id = normalizedId(rule.id.orEmpty(), seenIds)
				rule.name = cleanText(rule.name, MAX_NAME_LENGTH).takeUnless(DEFAULT_NAMES::contains).orEmpty()
				rule.targetLabel = cleanText(rule.targetLabel, MAX_NAME_LENGTH)
				rule.category = cleanText(rule.category, EspCategory.MAX_NAME_LENGTH)
				rule.targetKind = rule.kind()
				rule.nameMatchMode = rule.matchMode()
				rule.filterValue = normalizeFilter(rule.kind(), rule.filterValue)
				rule.islands = rule.islands.orEmpty().asSequence()
					.map { it.trim().uppercase(Locale.ROOT) }
					.filter { name -> selectableIslands.any { it.name == name } }
					.distinct()
					.toMutableList()
				rule.commissions = rule.commissions.orEmpty().asSequence()
					.map { cleanText(it, 64) }
					.filter(String::isNotBlank)
					.distinct()
					.take(MAX_CONDITIONS)
					.toMutableList()
				val oldZoneCommissions = rule.commissions.filter { dwarvenZoneFromCommission(it) != null }
				if (oldZoneCommissions.isNotEmpty()) {
					rule.zoneSpecific = true
					rule.commissions.removeAll(oldZoneCommissions.toSet())
				}
				when (rule.condition()) {
					EspCommissionCondition.GOBLIN_SLAYER -> if ("Goblin Slayer" !in rule.commissions) rule.commissions += "Goblin Slayer"
					EspCommissionCondition.GLACITE_WALKER_SLAYER -> if ("Glacite Walker Slayer" !in rule.commissions) rule.commissions += "Glacite Walker Slayer"
					EspCommissionCondition.GOBLIN_RAID -> rule.goblinRaidRequired = true
					EspCommissionCondition.NONE -> Unit
				}
				rule.commissionCondition = EspCommissionCondition.NONE
				val block = rule.kind() == EspTargetKind.BLOCK
				rule.maxDistance = rule.maxDistance.coerceIn(1, if (block) BLOCK_MAX_DISTANCE else ENTITY_MAX_DISTANCE)
				rule.maxResults = rule.maxResults.coerceIn(1, if (block) BLOCK_MAX_RESULTS else ENTITY_MAX_RESULTS)
				rule.renderMode = if (block) EspRenderMode.BOX else rule.mode()
				rule.colorHex = ClientColor.normalize(rule.colorHex, "#36C5F0")
				rule.soundId = SoundCatalog.normalizeSoundId(rule.soundId)
				rule.soundVolume = rule.soundVolume.takeIf(Float::isFinite)?.coerceIn(0.0f, 2.0f) ?: 1.0f
				rule.soundPitch = rule.soundPitch.takeIf(Float::isFinite)?.coerceIn(0.1f, 2.0f) ?: 1.0f
				if (rule.validationError() != null) rule.enabled = false
				rule
			}.toMutableList()
		}

		fun newRule(kind: EspTargetKind = EspTargetKind.MOB): EspRule = EspRule().also {
			it.targetKind = kind
			if (kind == EspTargetKind.BLOCK) {
				it.maxDistance = BLOCK_DEFAULT_DISTANCE
				it.maxResults = BLOCK_DEFAULT_RESULTS
				it.renderMode = EspRenderMode.BOX
			}
		}

		fun duplicate(rule: EspRule): EspRule = rule.copy().also {
			it.id = UUID.randomUUID().toString()
			if (rule.name.isBlank()) return@also
			it.name = cleanText("${rule.name} Copy", MAX_NAME_LENGTH)
			if (rule.name == rule.targetLabel) it.targetLabel = it.name
		}

		/** Target kinds whose filter is mandatory; MOB treats a blank filter as "every mob". */
		fun requiresFilter(kind: EspTargetKind): Boolean = kind.canonical() !in setOf(EspTargetKind.MOB, EspTargetKind.PLAYER)

		fun acceptsFilter(kind: EspTargetKind): Boolean = kind.canonical() != EspTargetKind.PLAYER

		fun isValidRegistryFilter(kind: EspTargetKind, raw: String): Boolean {
			if (kind == EspTargetKind.HYPIXEL_MOB) return EspHypixelMobGroup.fromId(raw) != null
			if (kind == EspTargetKind.SKIN) return EspSkins.isTextureId(raw)
			if (kind == EspTargetKind.LOOKS_LIKE) return EspLook.parse(raw)?.let(EspLooks::isKnown) == true
			val id = Identifier.tryParse(normalizeRegistryText(raw)) ?: return false
			return when (kind.canonical()) {
				EspTargetKind.MOB -> BuiltInRegistries.ENTITY_TYPE.containsKey(id)
				EspTargetKind.DROPPED_ITEM -> BuiltInRegistries.ITEM.containsKey(id)
				EspTargetKind.BLOCK -> BuiltInRegistries.BLOCK.containsKey(id)
				EspTargetKind.DISPLAY -> BuiltInRegistries.BLOCK.containsKey(id) || BuiltInRegistries.ITEM.containsKey(id)
				else -> true
			}
		}

		fun normalizeFilter(kind: EspTargetKind, raw: String): String = when (kind) {
			EspTargetKind.NAME -> cleanText(raw, 128)
			EspTargetKind.HYPIXEL_MOB -> EspHypixelMobGroup.fromId(cleanText(raw, 128))?.id
				?: cleanText(raw, 128).lowercase(Locale.ROOT)
			EspTargetKind.SKIN -> EspSkins.normalizeTexture(cleanText(raw, 128))
			// One character more than allowed, so that a text that is too long stays invalid instead of losing its end.
			EspTargetKind.LOOKS_LIKE -> cleanText(raw, EspLook.MAX_TEXT_LENGTH + 1).let { EspLook.parse(it)?.format() ?: it }
			else -> normalizeRegistryText(cleanText(raw, 128))
		}

		fun normalizeRegistryText(raw: String): String {
			val candidate = raw.trim().lowercase(Locale.ROOT)
			if (candidate.isBlank()) return ""
			return if (':' in candidate) candidate else "minecraft:$candidate"
		}

		/** An ID as a name: `minecraft:polished_diorite` is "Polished Diorite". */
		fun readableId(id: String): String = id.substringAfter(':').substringAfterLast('/')
			.split('_')
			.filter(String::isNotEmpty)
			.joinToString(" ") { part -> part.replaceFirstChar(Char::uppercaseChar) }

		fun cleanText(raw: String?, limit: Int): String = raw.orEmpty()
			.filterNot(Char::isISOControl)
			.replace(FORMATTING_CODE_PATTERN, "")
			.replace(WHITESPACE_PATTERN, " ")
			.trim()
			.take(limit)

		private fun normalizedId(raw: String, seenIds: MutableSet<String>): String {
			val parsed = runCatching { UUID.fromString(raw).toString() }.getOrNull()
			val value = parsed?.takeIf(seenIds::add) ?: generateSequence { UUID.randomUUID().toString() }.first(seenIds::add)
			return value
		}
	}
}
