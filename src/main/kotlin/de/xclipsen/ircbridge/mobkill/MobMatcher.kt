package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.MobNametag
import java.util.Locale

/**
 * What is known about one entity: its own names with the texts of the labels above it ([names], cleaned), its type and the ids of the
 * armor it wears.
 */
data class MobFacts(
	val names: List<String>,
	val typeId: String,
	val armorIds: List<String>,
	val body: Body = Body.MOB,
) {
	enum class Body {
		MOB,

		/** Shaped like a player but none: an NPC, or a mob such as the Fledgling. */
		PLAYER_SHAPED,

		/** Only an armor stand that wears a head, such as the Splatter. */
		ARMOR_STAND,
		REAL_PLAYER,
	}

	val nametags: List<MobNametag> by lazy(LazyThreadSafetyMode.NONE) { names.mapNotNull(MobNametag::parse) }

	/** The nametag with the health, which only mobs show, or else the first. */
	val nametag: MobNametag? get() = nametags.firstOrNull { it.health != null } ?: nametags.firstOrNull()

	val displayName: String get() = nametag?.name ?: typeId.substringAfter(':')

	/** Its label names the player who called it ("Spawned by: Steve"), such as a slayer boss. */
	val summoner: String? get() = names.firstNotNullOfOrNull { SPAWNED_BY.find(it)?.groupValues?.get(1) }

	private companion object {
		val SPAWNED_BY = Regex("""Spawned by:\s*(\w{1,16})""", RegexOption.IGNORE_CASE)
	}
}

/** Which rule an entity matches. Pure. */
object MobMatcher {
	/** The enabled rule of the highest priority that [facts] match (the first of equal ones), or null. */
	fun match(rules: List<MobKillingRule>, facts: MobFacts): MobKillingRule? =
		rules.filter { it.enabled && mismatch(it, facts) == null }.maxByOrNull { it.priority }

	/** Why [facts] do not match [rule], or null when they do. */
	fun mismatch(rule: MobKillingRule, facts: MobFacts): String? = when {
		!rule.hasFilter() -> "the entry names no mob"
		facts.body == MobFacts.Body.REAL_PLAYER -> "a player"
		// NPCs and decoration show no health.
		facts.body != MobFacts.Body.MOB && facts.nametag?.health == null -> "no mob: its name shows no health"
		rule.entityTypeId.isNotBlank() && rule.entityTypeId != facts.typeId -> "${facts.typeId} is not ${rule.entityTypeId}"
		rule.name.isNotBlank() && !matchesName(rule, facts) -> "'${facts.displayName}' is not '${rule.name}'"
		else -> armorMismatch(rule, facts.armorIds)
	}

	private fun matchesName(rule: MobKillingRule, facts: MobFacts): Boolean {
		val wanted = rule.name.trim().lowercase(Locale.ROOT)
		return facts.nametags.any { rule.matchMode().matches(it.name.lowercase(Locale.ROOT), wanted) }
	}

	private fun armorMismatch(rule: MobKillingRule, armorIds: List<String>): String? {
		val filter = rule.armorFilter()
		val fits = when (filter) {
			MobArmor.ANY -> true
			MobArmor.NONE -> armorIds.isEmpty()
			MobArmor.ITEM_ID -> rule.armorItemFilter.isNotBlank() && armorIds.any { it.contains(rule.armorItemFilter.trim(), ignoreCase = true) }
			else -> armorIds.any { it.substringAfter(':').startsWith(filter.materialPrefix.orEmpty()) }
		}
		return if (fits) null else "its armor (${armorIds.joinToString().ifEmpty { "none" }}) does not fit"
	}
}
