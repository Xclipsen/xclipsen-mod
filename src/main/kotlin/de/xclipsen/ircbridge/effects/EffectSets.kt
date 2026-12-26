package de.xclipsen.ircbridge.effects

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.ProfilesFeature
import java.util.Locale
import java.util.UUID

/** Named sound and particle levels a Profile can choose. They hold only what differs from Default, the config's `effectLevels`. */
class EffectSet {
	@JvmField var id: String = ""
	@JvmField var name: String = ""
	@JvmField var levels: EffectLevels = EffectLevels()

	fun copy(): EffectSet = EffectSet().also {
		it.id = id
		it.name = name
		it.levels = levels.copy()
	}
}

/** Which levels apply: those of the active profile's set first, then Default. */
object EffectSets {
	const val MAX_SETS = 32
	const val DEFAULT_NAME = "Default"

	/** The active profile's set; null without one, or while the Profiles module is off. */
	fun active(config: BridgeConfig): EffectSet? {
		if (!config.profilesModuleEnabled) return null
		val id = ProfilesFeature.activeProfile(config)?.effectSetId.orEmpty()
		return if (id.isEmpty()) null else config.effectSets.firstOrNull { it.id == id }
	}

	internal fun layers(config: BridgeConfig): List<EffectLevels> = listOfNotNull(active(config)?.levels, config.effectLevels)

	/** Repairs loaded or edited sets: every set has an id and a name of its own. */
	@Suppress("USELESS_ELVIS", "UNNECESSARY_SAFE_CALL") // Gson leaves null in fields the file sets to null.
	fun normalized(sets: List<EffectSet?>?): MutableList<EffectSet> {
		val result = ArrayList<EffectSet>()
		val ids = HashSet<String>()
		for (raw in sets.orEmpty()) {
			val set = raw ?: continue
			if (result.size >= MAX_SETS) break
			val id = set.id.orEmpty().trim()
			result += EffectSet().also {
				it.id = if (id.isNotEmpty() && ids.add(id)) id else UUID.randomUUID().toString().also(ids::add)
				it.name = freeName(ProfilesFeature.normalizeProfileName(set.name).ifEmpty { "Set" }, result)
				it.levels = EffectLevels.normalized(set.levels)
			}
		}
		return result
	}

	/** [name], or with a number behind it when Default or one of [sets] has that name. */
	fun freeName(name: String, sets: List<EffectSet>): String {
		val taken = sets.mapTo(hashSetOf(DEFAULT_NAME.lowercase(Locale.ROOT))) { it.name.lowercase(Locale.ROOT) }
		return generateSequence(1) { it + 1 }
			.map { if (it == 1) name else "$name $it" }
			.first { it.lowercase(Locale.ROOT) !in taken }
	}
}
