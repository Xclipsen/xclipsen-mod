package de.xclipsen.ircbridge.spotfarm

import java.util.Locale

/** Which hotbar slot and click the bot attacks a mob with, and the required-item check of the weapon slot. Pure. */
object SpotFarmWeapon {
	/** A hotbar [slot] (0..8) and the click [mode]. */
	data class Choice(val slot: Int, val mode: SpotFarmAttackMode)

	/** The weapon for a mob of [rule]: its override when set, else the global slot (1..9) and mode. */
	fun choice(rule: SpotFarmMobRule?, globalSlot: Int, globalMode: SpotFarmAttackMode): Choice =
		if (rule != null && rule.weaponOverride) {
			Choice(rule.weaponSlot.coerceIn(1, 9) - 1, rule.attack())
		} else {
			Choice(globalSlot.coerceIn(1, 9) - 1, globalMode)
		}

	/**
	 * The hotbar slots (0..8) a run fights with, each once: the global slot (1..9), the enabled rules' overrides, then the
	 * slayer's Miniboss Weapon ([minibossSlot] 1..9, 0 for none).
	 */
	fun slots(rules: List<SpotFarmMobRule>, globalSlot: Int, minibossSlot: Int = 0): IntArray {
		val slots = LinkedHashSet<Int>()
		slots += globalSlot.coerceIn(1, 9) - 1
		for (rule in rules) if (rule.enabled && rule.weaponOverride) slots += rule.weaponSlot.coerceIn(1, 9) - 1
		if (minibossSlot in 1..9) slots += minibossSlot - 1
		return slots.toIntArray()
	}

	/**
	 * Whether an item fits [required] (blank: anything, an empty hand too): its SkyBlock id or registry id equals it
	 * (case-insensitive, `minecraft:` optional), or its display name contains it.
	 */
	fun matches(required: String, skyblockId: String, registryId: String, displayName: String): Boolean {
		val wanted = required.trim().lowercase(Locale.ROOT)
		if (wanted.isEmpty()) return true
		if (skyblockId.isNotEmpty() && skyblockId.lowercase(Locale.ROOT) == wanted) return true
		if (registryId.isNotEmpty()) {
			val registry = registryId.lowercase(Locale.ROOT)
			if (registry == wanted || registry.substringAfter(':') == wanted.substringAfter(':')) return true
		}
		return displayName.isNotEmpty() && displayName.lowercase(Locale.ROOT).contains(wanted)
	}
}
