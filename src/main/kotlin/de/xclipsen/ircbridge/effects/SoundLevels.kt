package de.xclipsen.ircbridge.effects

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * The compiled sound levels of [layers] (first wins). In a layer a matching pitch range beats the sound's own level, and
 * that beats its group's. The rule of a sound is worked out once, on its first use.
 */
internal class SoundLevels(layers: List<EffectLevels>) {
	private val layers = layers.filter { !it.sounds.isEmpty() || it.soundPitches.isNotEmpty() }.map(EffectLevels::copy)
	private val rules = ConcurrentHashMap<String, Rule>()

	val isEmpty: Boolean get() = layers.isEmpty()

	fun percent(id: String, pitch: Float): Int = if (isEmpty) EffectLevels.NORMAL else rules.computeIfAbsent(id, ::ruleOf).percent(pitch)

	private fun ruleOf(id: String): Rule {
		val group = SoundGroups.groupOf(id)
		val ranges = ArrayList<SoundPitchLevel>()
		for (layer in layers) {
			layer.soundPitches.filterTo(ranges) { it.sound == id }
			val own = layer.sounds.entries[id] ?: layer.sounds.groups[group] ?: continue
			return Rule(ranges, own)
		}
		return Rule(ranges, EffectLevels.NORMAL)
	}

	private class Rule(private val ranges: List<SoundPitchLevel>, private val percent: Int) {
		fun percent(pitch: Float): Int = ranges.firstOrNull { pitch in it }?.percent ?: percent
	}

	companion object {
		val NONE = SoundLevels(emptyList())
	}
}

/**
 * Sorts sounds into groups by their id: `entity.enderman.*`, `block.note_block.*` and `item.armor.*` are one group each,
 * any other sound belongs to its first part (`music`, `ambient`, `ui`, ...). A group id keeps the namespace.
 */
internal object SoundGroups {
	private val NESTED_ROOTS = setOf("entity", "block", "item")
	private const val OTHER = "other"

	fun groupOf(id: String): String {
		val namespace = id.substringBefore(':', DEFAULT_NAMESPACE)
		return "$namespace:${groupPath(id.substringAfter(':'))}"
	}

	private fun groupPath(path: String): String {
		val parts = path.split('.', '/')
		return when {
			parts.size < 2 -> OTHER
			parts.size > 2 && parts[0] in NESTED_ROOTS -> "${parts[0]}.${parts[1]}"
			else -> parts[0]
		}
	}

	/** `minecraft:entity.enderman` is "Enderman"; other namespaces are named, e.g. "Hypixel: Ui". */
	fun groupTitle(group: String): String {
		val title = words(group.substringAfter(':').substringAfterLast('.'))
		return if (group.startsWith("$DEFAULT_NAMESPACE:")) title else "${words(group.substringBefore(':'))}: $title"
	}

	/** What the group's sounds belong to, e.g. "Entity" or "Block"; "Other" for the rest. */
	fun kind(group: String): String = group.substringAfter(':').substringBefore('.', "").let { if (it in NESTED_ROOTS) words(it) else "General" }

	/** The sound's name inside its group: `minecraft:entity.enderman.teleport` is "Teleport". */
	fun soundTitle(id: String): String {
		val path = id.substringAfter(':')
		val group = groupPath(path)
		return words(if (group == OTHER) path else path.substring(group.length + 1))
	}

	/** The sound's name on its own: "Enderman Teleport". */
	fun fullTitle(id: String): String {
		val group = groupOf(id)
		return if (group.endsWith(":$OTHER")) soundTitle(id) else "${groupTitle(group)} ${soundTitle(id)}"
	}

	fun words(text: String): String = text.split('.', '_', '/', '-', ' ')
		.filter(String::isNotEmpty)
		.joinToString(" ") { it.replaceFirstChar { first -> first.titlecase(Locale.ROOT) } }

	private const val DEFAULT_NAMESPACE = "minecraft"
}
