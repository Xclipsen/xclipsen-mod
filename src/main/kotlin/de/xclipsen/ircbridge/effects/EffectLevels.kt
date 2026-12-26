package de.xclipsen.ircbridge.effects

import net.minecraft.resources.Identifier

/**
 * The player's levels in percent (0 = off, 100 = as Minecraft plays it, 200 = double). Only what the player changed is
 * stored; everything else follows its group and then the 100 %. Persisted in the shared config.
 */
class EffectLevels {
	@JvmField var sounds: LevelMap = LevelMap()
	/** Own levels of a pitch range of one sound; the first matching range wins. */
	@JvmField var soundPitches: MutableList<SoundPitchLevel> = mutableListOf()
	@JvmField var particles: LevelMap = LevelMap()

	fun copy(): EffectLevels = EffectLevels().also {
		it.sounds = sounds.copy()
		it.soundPitches = soundPitches.map(SoundPitchLevel::copy).toMutableList()
		it.particles = particles.copy()
	}

	fun isEmpty(): Boolean = sounds.isEmpty() && soundPitches.isEmpty() && particles.isEmpty()

	companion object {
		const val NORMAL = 100
		const val MAX = 200
		const val STEP = 5
		private const val MAX_PITCHES = 256

		/** Repairs a loaded or edited value: unknown shapes become empty, percents and pitches are clamped. */
		@Suppress("USELESS_ELVIS", "UNNECESSARY_SAFE_CALL") // Gson leaves null in fields the file sets to null.
		fun normalized(levels: EffectLevels?): EffectLevels {
			val value = levels ?: return EffectLevels()
			value.sounds = LevelMap.normalized(value.sounds)
			value.soundPitches = (value.soundPitches ?: mutableListOf())
				.filter { it != null && SoundPitchLevel.isId(it.sound) }
				.take(MAX_PITCHES)
				.onEach(SoundPitchLevel::normalize)
				.toMutableList()
			value.particles = LevelMap.normalized(value.particles)
			return value
		}
	}
}

/** Levels of one kind of effect: per [entries] id (e.g. `minecraft:entity.enderman.teleport`) and per [groups] id. */
class LevelMap {
	@JvmField var entries: MutableMap<String, Int> = mutableMapOf()
	@JvmField var groups: MutableMap<String, Int> = mutableMapOf()

	fun copy(): LevelMap = LevelMap().also {
		it.entries = entries.toMutableMap()
		it.groups = groups.toMutableMap()
	}

	fun isEmpty(): Boolean = entries.isEmpty() && groups.isEmpty()

	companion object {
		private const val MAX_ENTRIES = 4096
		private const val MAX_ID_LENGTH = 256

		@Suppress("USELESS_ELVIS") // Gson leaves null in fields the file sets to null.
		fun normalized(levels: LevelMap?): LevelMap = LevelMap().also {
			it.entries = clean(levels?.entries)
			it.groups = clean(levels?.groups)
		}

		private fun clean(source: Map<String, Int?>?): MutableMap<String, Int> {
			val result = LinkedHashMap<String, Int>()
			for ((id, percent) in source.orEmpty()) {
				if (percent == null || id.isBlank() || id.length > MAX_ID_LENGTH || result.size >= MAX_ENTRIES) continue
				result[id] = percent.coerceIn(0, EffectLevels.MAX)
			}
			return result
		}
	}
}

/** The level of [sound] while its pitch lies in [from]..[to]; a range up to [MAX_PITCH] also has every pitch above. */
class SoundPitchLevel {
	@JvmField var sound: String = ""
	@JvmField var from: Float = MIN_PITCH
	@JvmField var to: Float = MAX_PITCH
	@JvmField var percent: Int = EffectLevels.NORMAL

	fun copy(): SoundPitchLevel = SoundPitchLevel().also {
		it.sound = sound
		it.from = from
		it.to = to
		it.percent = percent
	}

	/** Whether [pitch] is in the range, whose ends count to the two decimals they are shown with. */
	operator fun contains(pitch: Float): Boolean = pitch.coerceAtMost(MAX_PITCH).let { it >= from - ROUNDING && it <= to + ROUNDING }

	fun normalize() {
		val a = from.takeIf(Float::isFinite)?.coerceIn(MIN_PITCH, MAX_PITCH) ?: MIN_PITCH
		val b = to.takeIf(Float::isFinite)?.coerceIn(MIN_PITCH, MAX_PITCH) ?: MAX_PITCH
		from = minOf(a, b)
		to = maxOf(a, b)
		percent = percent.coerceIn(0, EffectLevels.MAX)
	}

	companion object {
		const val MIN_PITCH = 0.0f
		/** Minecraft plays nothing higher than 2.0, but Hypixel sends pitches up to 4.05 to tell sounds apart. */
		const val MAX_PITCH = 4.1f
		const val PITCH_STEP = 0.01
		private const val ROUNDING = 0.005f
		/** How far a range around a heard pitch reaches; the server sends pitches in steps of 1/63. */
		private const val HEARD_MARGIN = 0.02f

		/** A new range around the heard [pitch], starting at [percent]. */
		fun around(sound: String, pitch: Float, percent: Int): SoundPitchLevel = SoundPitchLevel().also {
			it.sound = sound
			it.from = roundPitch(pitch - HEARD_MARGIN)
			it.to = roundPitch(pitch + HEARD_MARGIN)
			it.percent = percent
			it.normalize()
		}

		fun roundPitch(pitch: Float): Float = Math.round(pitch * 100f) / 100f

		internal fun isId(value: String?): Boolean = !value.isNullOrBlank() && Identifier.tryParse(value) != null
	}
}

/**
 * Which level applies. [layers] are asked in order; the first one that says anything about the entry or its group wins,
 * and within a layer the entry's own level beats its group's.
 */
internal object LevelRules {
	fun entry(layers: List<LevelMap>, id: String, group: String): Int =
		layers.firstNotNullOfOrNull { it.entries[id] ?: it.groups[group] } ?: EffectLevels.NORMAL

	fun group(layers: List<LevelMap>, group: String): Int = layers.firstNotNullOfOrNull { it.groups[group] } ?: EffectLevels.NORMAL

	/** What the entry gets once its own level in the first layer is gone. */
	fun inheritedEntry(layers: List<LevelMap>, id: String, group: String): Int =
		layers.first().groups[group] ?: entry(layers.drop(1), id, group)

	/** Sets the entry's own level in the first layer; the inherited one is not stored, so the entry follows again. */
	fun setEntry(layers: List<LevelMap>, id: String, group: String, percent: Int) =
		store(layers.first().entries, id, percent, inheritedEntry(layers, id, group))

	/**
	 * Sets the group's level in the first layer. Over another layer it is always stored, because it also beats the levels
	 * that layer has for single entries of the group.
	 */
	fun setGroup(layers: List<LevelMap>, group: String, percent: Int) =
		store(layers.first().groups, group, percent, inherited = if (layers.size == 1) EffectLevels.NORMAL else null)

	private fun store(target: MutableMap<String, Int>, key: String, percent: Int, inherited: Int?) {
		if (percent == inherited) target.remove(key) else target[key] = percent.coerceIn(0, EffectLevels.MAX)
	}
}
