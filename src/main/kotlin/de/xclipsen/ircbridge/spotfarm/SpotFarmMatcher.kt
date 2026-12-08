package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.EspHypixelMobGroup
import de.xclipsen.ircbridge.EspNameMatchMode
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.MobNametag
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.Locale

/**
 * What the bot knows about one entity, gathered on a tick interval: its own names plus the label texts above it
 * ([names], cleaned), its entity type id and the registry ids of the armor it wears (empty slots left out).
 */
data class SpotFarmMobFacts(
	val names: List<String>,
	val typeId: String,
	val armorIds: List<String>,
	val living: Boolean = true,
	val armorStand: Boolean = false,
	/** A player with a version-4 UUID: a real player, never a target. */
	val realPlayer: Boolean = false,
	/** A player entity that is no real player: an NPC or a player-shaped mob such as a Goblin. */
	val playerShaped: Boolean = false,
) {
	/** The parsed nametags of [names] (those that parse). */
	val nametags: List<MobNametag> by lazy(LazyThreadSafetyMode.NONE) { names.mapNotNull(MobNametag::parse) }

	/** The most informative nametag: one with health (a Hypixel mob label), else the first. */
	val bestNametag: MobNametag? get() = nametags.firstOrNull { it.health != null } ?: nametags.firstOrNull()
}

/** Which [SpotFarmMobRule] an entity matches. Pure: the bot feeds it [SpotFarmMobFacts]. */
object SpotFarmMatcher {
	/** The enabled rule with the highest priority that [facts] match (list order on ties), or null. */
	fun match(rules: List<SpotFarmMobRule>, facts: SpotFarmMobFacts): SpotFarmMobRule? {
		var best: SpotFarmMobRule? = null
		for (rule in rules) {
			if (!rule.enabled || mismatch(rule, facts) != null) continue
			if (best == null || rule.priority > best.priority) best = rule
		}
		return best
	}

	/** Why [facts] do not match [rule], or null when they do (disabled rules still answer, for the status command). */
	fun mismatch(rule: SpotFarmMobRule, facts: SpotFarmMobFacts): String? {
		if (!facts.living || facts.armorStand) return "not a living mob"
		if (facts.realPlayer) return "a real player"
		val wantsPlayers = rule.entityTypeId == PLAYER_TYPE || rule.group() == EspHypixelMobGroup.GOBLIN
		if (facts.playerShaped && !wantsPlayers) return "an NPC or player-shaped entity"
		if (!rule.hasFilter()) return "rule has no name, group, type or armor filter"
		if (rule.entityTypeId.isNotBlank() && rule.entityTypeId != facts.typeId) return "type ${facts.typeId} is not ${rule.entityTypeId}"
		if (rule.nameFilter.isNotBlank() && !matchesName(rule.matchMode(), rule.nameFilter, facts)) {
			return "name ${quotedNames(facts)} does not ${modeVerb(rule.matchMode())} '${rule.nameFilter}'"
		}
		val group = rule.group()
		if (group != null && facts.nametags.none { group.matchedName(it.name) != null }) {
			return "name ${quotedNames(facts)} is no ${group.displayName}"
		}
		return armorMismatch(rule, facts.armorIds)
	}

	/** Whether any parsed name of [facts] matches [filter] in [mode], ignoring case. */
	fun matchesName(mode: EspNameMatchMode, filter: String, facts: SpotFarmMobFacts): Boolean {
		val wanted = filter.trim().lowercase(Locale.ROOT)
		if (wanted.isEmpty()) return true
		return facts.nametags.any { mode.matches(it.name.lowercase(Locale.ROOT), wanted) }
	}

	/** Why [armorIds] fail the rule's armor filter, or null. */
	fun armorMismatch(rule: SpotFarmMobRule, armorIds: List<String>): String? {
		val filter = rule.armorFilter()
		val needed = rule.minArmorPieces.coerceIn(1, 4)
		return when (filter) {
			SpotFarmArmor.ANY -> null
			SpotFarmArmor.NONE -> if (armorIds.isEmpty()) null else "wears armor (${armorIds.joinToString()})"
			SpotFarmArmor.ITEM_ID -> {
				val part = rule.armorItemFilter.trim().lowercase(Locale.ROOT)
				val count = if (part.isEmpty()) 0 else armorIds.count { it.lowercase(Locale.ROOT).contains(part) }
				if (count >= needed) null else "$count of $needed armor pieces contain '$part'"
			}
			else -> {
				val prefix = filter.materialPrefix.orEmpty()
				val count = armorIds.count { it.substringAfter(':').startsWith(prefix) }
				if (count >= needed) null else "$count of $needed ${filter.label.lowercase(Locale.ROOT)} armor pieces"
			}
		}
	}

	/** A short name for logs and the HUD: the nametag's bare name, else the entity type path. */
	fun displayName(facts: SpotFarmMobFacts): String = facts.bestNametag?.name ?: facts.typeId.substringAfter(':')

	private fun quotedNames(facts: SpotFarmMobFacts): String =
		facts.nametags.map { it.name }.distinct().take(3).joinToString("/", "'", "'").ifEmpty { "(none)" }

	private fun modeVerb(mode: EspNameMatchMode): String = when (mode) {
		EspNameMatchMode.CONTAINS -> "contain"
		EspNameMatchMode.EXACT -> "equal"
		EspNameMatchMode.STARTS_WITH -> "start with"
	}

	const val PLAYER_TYPE = "minecraft:player"
}

/**
 * Ready-made setups, one data definition each, used by the sub-screen buttons and `/xclipsen spotfarm preset <id>`:
 * Hub Graveyard Ghouls (the two Ghoul rules) and the Hub Crypt test template (the Ghoul rules plus the spot "Hub Crypt"
 * with the crypt boxes, made the active Hub spot). Pure, except [apply], which saves the live config.
 */
object SpotFarmPresets {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/spotfarm")
	private const val MAX_ID_LENGTH = 32

	/**
	 * Applies the preset [id] (`graveyard` or `crypt`) to the live config and saves it: its rules and spot as
	 * [SpotFarmSpotEditor.applyPreset] adds them, and the Spot Farming module switched on, so [SpotFarmBot.start] works
	 * right after it in the same tick. Null when applied ([report] gets the summary), else why not. The
	 * `/xclipsen spotfarm preset` command and the simulation both call it. Client thread.
	 */
	@JvmOverloads
	fun apply(id: String, report: (String) -> Unit = {}): String? {
		val preset = Preset.fromId(id)
			?: return "unknown preset ${id.take(MAX_ID_LENGTH)}; use ${Preset.entries.joinToString(" or ") { it.id }}"
		val mod = XclipsenIrcBridgeClient.instance ?: return "the mod is not initialized"
		val candidate = mod.config().copy()
		val summary = try {
			SpotFarmSpotEditor.applyPreset(candidate, preset)
		} catch (failure: SpotFarmSpotEditor.EditError) {
			return failure.message.orEmpty()
		}
		val switchedOn = !candidate.spotFarmEnabled
		candidate.spotFarmEnabled = true
		try {
			mod.saveAndApplyConfig(candidate)
		} catch (exception: IOException) {
			LOGGER.warn("Could not save the {} preset", preset.label, exception)
			return "could not save the config"
		}
		SpotFarmRenderer.invalidate()
		report(if (switchedOn) "$summary; Spot Farming is now on" else summary)
		return null
	}

	/** A spot template: name, island and named boxes (inclusive block corners). */
	class SpotTemplate(val name: String, val island: IslandType, val boxes: List<SpotFarmBoxCorners>)

	enum class Preset(val id: String, val label: String) {
		GRAVEYARD("graveyard", "Hub Graveyard Ghouls"),
		CRYPT("crypt", "Hub Crypt"),
		;

		companion object {
			fun fromId(raw: String): Preset? = entries.firstOrNull { it.id.equals(raw.trim(), ignoreCase = true) }
		}
	}

	/** The Ghoul rules: Golden Ghoul (zombie, golden armor, higher priority) and Crypt Ghoul (zombie, chainmail). */
	fun ghoulRules(): List<SpotFarmMobRule> = listOf(
		rule("Golden Ghoul", "Golden Ghoul", "minecraft:zombie", SpotFarmArmor.GOLDEN, priority = 8),
		rule("Crypt Ghoul", "Crypt Ghoul", "minecraft:zombie", SpotFarmArmor.CHAINMAIL, priority = 5),
	)

	/** The rules of [preset]. */
	fun rules(preset: Preset): List<SpotFarmMobRule> = ghoulRules()

	/** The spot of [preset], or null for a rules-only preset. */
	fun spot(preset: Preset): SpotTemplate? = when (preset) {
		Preset.GRAVEYARD -> null
		Preset.CRYPT -> SpotTemplate(
			"Hub Crypt",
			IslandType.HUB,
			listOf(
				SpotFarmBoxCorners.of(-120, 39, -100, -78, 48, -74, "crypt east"),
				SpotFarmBoxCorners.of(-138, 42, -149, -107, 48, -119, "crypt west"),
				SpotFarmBoxCorners.of(-138, 47, -135, -50, 56, -86, "crypt tunnels"),
			),
		)
	}

	/**
	 * [current] plus the rules of [preset] that have no equal rule yet (same name filter, entity type and armor),
	 * capped at [SpotFarmMobRule.MAX_RULES]. Existing rules stay as the player edited them.
	 */
	fun appliedRules(current: List<SpotFarmMobRule>, preset: Preset): MutableList<SpotFarmMobRule> {
		val result = current.map(SpotFarmMobRule::copy).toMutableList()
		for (rule in rules(preset)) {
			if (result.any { equalRule(it, rule) } || result.size >= SpotFarmMobRule.MAX_RULES) continue
			result += rule
		}
		return result
	}

	/**
	 * [current] with the spot of [preset] (if any) created or reset to the template (a spot of the same name on the same
	 * island keeps its id), made the active spot of its island. Unchanged for a rules-only preset.
	 */
	fun appliedSpots(current: List<SpotFarmSpot>, preset: Preset): MutableList<SpotFarmSpot> {
		val result = current.map(SpotFarmSpot::copy).toMutableList()
		val template = spot(preset) ?: return result
		val existing = result.firstOrNull { it.island == template.island.name && it.name.equals(template.name, ignoreCase = true) }
		val spot = existing ?: SpotFarmSpot().also {
			if (result.size >= SpotFarmSpot.MAX_SPOTS) return result
			result += it
		}
		spot.name = template.name
		spot.island = template.island.name
		spot.boxes = template.boxes.map(SpotFarmBoxCorners::copy).toMutableList()
		spot.selectedBox = 0
		SpotFarmSpot.activate(result, spot)
		return result
	}

	/** Whether two rules farm the same mobs (name filter ignoring case, entity type, armor and its item part). */
	fun equalRule(a: SpotFarmMobRule, b: SpotFarmMobRule): Boolean =
		a.nameFilter.trim().equals(b.nameFilter.trim(), ignoreCase = true) &&
			a.entityTypeId == b.entityTypeId &&
			a.hypixelMobGroup == b.hypixelMobGroup &&
			a.armorFilter() == b.armorFilter() &&
			a.armorItemFilter.equals(b.armorItemFilter, ignoreCase = true)

	private fun rule(label: String, name: String, type: String, armor: SpotFarmArmor, priority: Int): SpotFarmMobRule =
		SpotFarmMobRule().also {
			it.label = label
			it.nameFilter = name
			it.nameMatchMode = EspNameMatchMode.CONTAINS
			it.entityTypeId = type
			it.armor = armor
			it.minArmorPieces = 1
			it.priority = priority
		}
}
