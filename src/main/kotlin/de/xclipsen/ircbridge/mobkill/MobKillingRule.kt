package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.EspNameMatchMode
import de.xclipsen.ircbridge.EspRule
import de.xclipsen.ircbridge.mobkill.crux.CruxMobs
import java.util.UUID

/** Which armor a mob must wear: any, none, a material (by vanilla item id) or an item id part. */
enum class MobArmor(val label: String, val materialPrefix: String?) {
	ANY("Any", null),
	NONE("None", null),
	LEATHER("Leather", "leather_"),
	CHAINMAIL("Chainmail", "chainmail_"),
	IRON("Iron", "iron_"),
	GOLDEN("Golden", "golden_"),
	DIAMOND("Diamond", "diamond_"),
	NETHERITE("Netherite", "netherite_"),
	ITEM_ID("Item ID", null),
}

/**
 * One kind of mob to kill. A mob matches when every part that is set matches: the name (its nametag or the label above it, without
 * formatting, level, symbols and health; upper and lower case count the same), the entity type and the armor. A blank name or type
 * means any, but a rule needs one of the three ([hasFilter]). The higher [priority] is killed first, whatever the way.
 */
class MobKillingRule {
	@JvmField var id: String = UUID.randomUUID().toString()
	@JvmField var enabled: Boolean = true
	@JvmField var name: String = ""
	@JvmField var nameMatchMode: EspNameMatchMode? = EspNameMatchMode.CONTAINS
	@JvmField var entityTypeId: String = ""
	@JvmField var armor: MobArmor? = MobArmor.ANY
	@JvmField var armorItemFilter: String = ""
	@JvmField var priority: Int = DEFAULT_PRIORITY
	/** Hotbar slot 1..9 of this mob's own weapon, or 0 for the module's. */
	@JvmField var weaponSlot: Int = 0

	fun matchMode(): EspNameMatchMode = nameMatchMode ?: EspNameMatchMode.CONTAINS

	fun armorFilter(): MobArmor = armor ?: MobArmor.ANY

	/** Whether the rule asks for anything; one that does not would kill everything. */
	fun hasFilter(): Boolean = name.isNotBlank() || entityTypeId.isNotBlank() || armorFilter() != MobArmor.ANY

	/** Whether it asks for the Puffs of the Rift. */
	fun isPuffs(): Boolean = name.trim().equals(CruxMobs.PUFF, ignoreCase = true)

	/** How lists and messages name the mob. */
	fun label(): String = name.ifBlank { entityTypeId.substringAfter(':').replace('_', ' ') }.ifBlank { "Any mob" }

	/** A copy; text fields Gson left null become empty. */
	fun copy(): MobKillingRule = MobKillingRule().also {
		it.id = id.orEmpty()
		it.enabled = enabled
		it.name = name.orEmpty()
		it.nameMatchMode = matchMode()
		it.entityTypeId = entityTypeId.orEmpty()
		it.armor = armorFilter()
		it.armorItemFilter = armorItemFilter.orEmpty()
		it.priority = priority
		it.weaponSlot = weaponSlot
	}

	/** Whether both ask for the same mobs. */
	fun sameMobs(other: MobKillingRule): Boolean =
		name.trim().equals(other.name.trim(), ignoreCase = true) && matchMode() == other.matchMode() && entityTypeId == other.entityTypeId &&
			armorFilter() == other.armorFilter() && armorItemFilter.equals(other.armorItemFilter, ignoreCase = true)

	companion object {
		const val MAX_RULES = 32
		const val MAX_TEXT_LENGTH = 64
		const val MIN_PRIORITY = 0
		const val MAX_PRIORITY = 10
		const val DEFAULT_PRIORITY = 5

		fun named(name: String, priority: Int = DEFAULT_PRIORITY): MobKillingRule = MobKillingRule().also {
			it.name = name
			it.priority = priority
		}

		/** Cleaned copies of [source]: unique ids, bounded texts and numbers, a registry-style entity type, at most [MAX_RULES]. */
		fun normalize(source: List<MobKillingRule?>?): MutableList<MobKillingRule> {
			val seen = hashSetOf<String>()
			return source.orEmpty().filterNotNull().take(MAX_RULES).map { raw ->
				raw.copy().also { rule ->
					val parsed = runCatching { UUID.fromString(rule.id).toString() }.getOrNull()
					rule.id = parsed?.takeIf(seen::add) ?: generateSequence { UUID.randomUUID().toString() }.first(seen::add)
					rule.name = EspRule.cleanText(rule.name, MAX_TEXT_LENGTH)
					rule.entityTypeId = EspRule.normalizeRegistryText(EspRule.cleanText(rule.entityTypeId, MAX_TEXT_LENGTH))
					rule.armorItemFilter = EspRule.cleanText(rule.armorItemFilter, MAX_TEXT_LENGTH)
					rule.priority = rule.priority.coerceIn(MIN_PRIORITY, MAX_PRIORITY)
					rule.weaponSlot = rule.weaponSlot.coerceIn(0, 9)
				}
			}.toMutableList()
		}
	}
}

/** Ready-made lists of mobs, added to the player's own. */
enum class MobTemplate(
	val label: String,
	private val build: () -> List<MobKillingRule>,
	/** It also turns the Revenant slayer on ([MobSlayer]), which knows its boss and minibosses itself. */
	val withSlayer: Boolean = false,
) {
	/** The Crypts below the Hub's Graveyard. */
	HUB_GHOULS("Hub Ghouls", { listOf(MobKillingRule.named("Crypt Ghoul"), MobKillingRule.named("Golden Ghoul", priority = 6)) }),

	/** Quests of the Revenant Horror, with the zombies above for them. */
	ZOMBIE_SLAYER("Zombie Slayer", { HUB_GHOULS.build() }, withSlayer = true),

	/** Stillgore Château. The Splatters come last: they do nothing until they are hit, and then cost hearts. */
	RIFT_VAMPIRES(
		"Rift Vampires",
		{ listOf(MobKillingRule.named("Thrall"), MobKillingRule.named("Fledgling"), MobKillingRule.named("Splatter", priority = 3)) },
	),

	/** The mobs of the Rift that cannot be hurt for a while and need a fight of their own ([de.xclipsen.ircbridge.mobkill.crux.CruxMobs]). */
	RIFT_CRUXES(
		"Rift Cruxes",
		{ listOf(CruxMobs.SHY, CruxMobs.SHADOW, CruxMobs.VOLT, CruxMobs.SCRIBE, CruxMobs.FROZILLE).map(::exactly) },
	),

	/** The Mountaintop: no fight like the others, but laps, and then a shot ([de.xclipsen.ircbridge.mobkill.crux.PuffFarm]). */
	RIFT_PUFFS("Puff", { listOf(exactly(CruxMobs.PUFF)) }),
	;

	/** Adds those of its mobs that [rules] does not have yet; how many. */
	fun addTo(rules: MutableList<MobKillingRule>): Int {
		val missing = build().filter { new -> rules.none(new::sameMobs) }.take((MobKillingRule.MAX_RULES - rules.size).coerceAtLeast(0))
		rules += missing
		return missing.size
	}

	private companion object {
		/** Names like "Shadow" are part of others'. */
		fun exactly(name: String): MobKillingRule = MobKillingRule.named(name).also { it.nameMatchMode = EspNameMatchMode.EXACT }
	}
}
