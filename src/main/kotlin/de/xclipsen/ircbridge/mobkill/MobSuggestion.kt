package de.xclipsen.ircbridge.mobkill

/** A kind of mob around the player that the list can get with one click: how many there are, how far the nearest is, and its entry. */
data class MobSuggestion(val label: String, val count: Int, val distance: Double, val rule: MobKillingRule) {
	companion object {
		const val MAX = 16

		/**
		 * The kinds among [mobs] (each with its distance), the nearest first. A mob that shows its health goes by its name; one without a
		 * label by its type and what it wears, as those are all that tells it apart. Townspeople, decoration and players are none.
		 */
		fun of(mobs: List<Pair<MobFacts, Double>>): List<MobSuggestion> = mobs
			.mapNotNull { (facts, distance) -> entryOf(facts)?.let { it to distance } }
			.groupBy { (entry, _) -> entry.first }
			.map { (label, found) -> MobSuggestion(label, found.size, found.minOf { it.second }, found.first().first.second) }
			.sortedBy { it.distance }
			.take(MAX)

		private fun entryOf(facts: MobFacts): Pair<String, MobKillingRule>? {
			facts.nametags.firstOrNull { it.health != null }?.let { return it.name to MobKillingRule.named(it.name) }
			if (facts.body != MobFacts.Body.MOB || facts.names.isNotEmpty()) return null
			val armor = MobArmor.entries.firstOrNull { armor ->
				armor.materialPrefix != null && facts.armorIds.any { it.substringAfter(':').startsWith(armor.materialPrefix) }
			} ?: MobArmor.ANY
			val rule = MobKillingRule().also {
				it.entityTypeId = facts.typeId
				it.armor = armor
			}
			return rule.label() + (if (armor == MobArmor.ANY) "" else " in ${armor.label.lowercase()} armor") to rule
		}
	}
}
