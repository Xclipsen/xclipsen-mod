package de.xclipsen.ircbridge

import java.security.MessageDigest
import java.util.EnumMap
import java.util.HexFormat
import java.util.Locale

/**
 * What an entity looks like: its [type] and the items or blocks it shows. This is the filter of the Custom ESP kind
 * "Looks like", for things without a name. [format] gives the one canonical text a rule stores, e.g.
 * `minecraft:armor_stand;head=minecraft:player_head|texture=<hash>;hand=minecraft:stick|data=f1`. Pure: reading an
 * entity is [EspLooks].
 */
data class EspLook(val type: String, val parts: Map<Part, Shown> = emptyMap()) {
	/** Where a thing is shown, in the order of the text; what comes first says more about the entity. */
	enum class Part(val key: String) {
		ITEM("item"),
		BLOCK("block"),
		HEAD("head"),
		HAND("hand"),
		OFF_HAND("offhand"),
		CHEST("chest"),
		LEGS("legs"),
		FEET("feet"),
		;

		companion object {
			fun fromKey(key: String): Part? = entries.firstOrNull { it.key == key }
		}
	}

	/**
	 * One shown item or block. Beside the [id]: the head [texture], the [model] (only when it is not the item's own), the
	 * custom model [data] as [EspLook.modelData] writes it, and the dyed [color] (`rrggbb`).
	 */
	data class Shown(
		val id: String,
		val texture: String? = null,
		val model: String? = null,
		val data: String? = null,
		val color: String? = null,
	) {
		internal fun format(): String = buildString {
			append(id)
			texture?.let { append("|texture=").append(it) }
			model?.let { append("|model=").append(it) }
			data?.let { append("|data=").append(it) }
			color?.let { append("|color=").append(it) }
		}
	}

	/** How much the look says: 4 a head texture, 3 a model of its own, 2 a plain item, 1 only the type, 0 nothing. */
	val score: Int
		get() = when {
			parts.values.any { it.texture != null } -> 4
			parts.values.any { it.model != null || it.data != null } -> 3
			parts.isNotEmpty() -> 2
			type !in TYPES_WITHOUT_LOOK -> 1
			else -> 0
		}

	/** False for a bare armor stand, display and the like: a rule from it would match all of them. */
	val isIdentifying: Boolean get() = score > 0

	/** Whether [seen] has the same type and shows everything this look names. What it shows besides does not matter. */
	fun matches(seen: EspLook): Boolean = type == seen.type && parts.all { (part, shown) -> seen.parts[part] == shown }

	/** The canonical text. Parts that do not fit into [MAX_TEXT_LENGTH] are left out, the least telling ones first. */
	fun format(): String {
		val text = StringBuilder(type)
		for (part in Part.entries) {
			val shown = parts[part] ?: continue
			val entry = ";${part.key}=${shown.format()}"
			if (text.length + entry.length <= MAX_TEXT_LENGTH) text.append(entry)
		}
		return text.toString()
	}

	/** A short text for lists, e.g. `armor stand: player head, stick`. */
	fun summary(): String {
		val shown = Part.entries.mapNotNull { parts[it]?.id?.let(::readable) }.distinct()
		return if (shown.isEmpty()) readable(type) else "${readable(type)}: ${shown.joinToString()}"
	}

	companion object {
		const val MAX_TEXT_LENGTH = 1024
		private const val MAX_ID_LENGTH = 128
		private const val MAX_VALUE_LENGTH = 80
		private const val DIGEST_LENGTH = 24
		private val ID = Regex("[a-z0-9_.-]+:[a-z0-9_./-]+")
		private val VALUE = Regex("#[0-9a-f]{$DIGEST_LENGTH}|[a-z0-9_.:/,-]+")
		private val COLOR = Regex("[0-9a-f]{6}")

		/** Types that look like nothing on their own or like anything; only what they show identifies them. */
		private val TYPES_WITHOUT_LOOK = setOf(
			"armor_stand", "item_display", "block_display", "text_display", "interaction", "marker", "player", "mannequin",
			"item", "falling_block", "item_frame", "glow_item_frame", "area_effect_cloud",
		).mapTo(hashSetOf()) { "minecraft:$it" }

		/** Reads [raw] in any part order; null when it is no look, or one that would match every armor stand or display. */
		fun parse(raw: String): EspLook? {
			val text = raw.trim().lowercase(Locale.ROOT)
			if (text.isEmpty() || text.length > MAX_TEXT_LENGTH) return null
			val sections = text.split(';')
			val type = id(sections.first()) ?: return null
			val parts = EnumMap<Part, Shown>(Part::class.java)
			for (section in sections.drop(1)) {
				val part = Part.fromKey(section.substringBefore('=', "").trim()) ?: return null
				val shown = parseShown(section.substringAfter('=')) ?: return null
				if (parts.put(part, shown) != null) return null
			}
			return EspLook(type, parts).takeIf(EspLook::isIdentifying)
		}

		private fun parseShown(raw: String): Shown? {
			val fields = raw.split('|')
			val id = id(fields.first()) ?: return null
			val values = HashMap<String, String>()
			for (field in fields.drop(1)) {
				val value = field.substringAfter('=', "").trim()
				val key = field.substringBefore('=').trim()
				val valid = when (key) {
					"texture" -> EspSkins.isTextureId(value)
					"model", "data" -> value.length <= MAX_VALUE_LENGTH && VALUE.matches(value)
					"color" -> COLOR.matches(value)
					else -> false
				}
				if (!valid || values.put(key, value) != null) return null
			}
			return Shown(id, values["texture"], values["model"], values["data"], values["color"])
		}

		private fun id(raw: String): String? =
			EspRule.normalizeRegistryText(raw).takeIf { it.length <= MAX_ID_LENGTH && ID.matches(it) }

		/** [value] itself when it fits into the text, else a digest of it: it only has to compare equal. */
		fun value(value: String): String {
			if (value.length <= MAX_VALUE_LENGTH && !value.startsWith("#") && VALUE.matches(value)) return value
			val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
			return "#" + HexFormat.of().formatHex(digest).take(DIGEST_LENGTH)
		}

		/** The custom model data of an item as one value, null when it holds nothing. */
		fun modelData(floats: List<Float>, flags: List<Boolean>, strings: List<String>, colors: List<Int>): String? {
			if (floats.isEmpty() && flags.isEmpty() && strings.isEmpty() && colors.isEmpty()) return null
			val entries = floats.map { number -> "f" + if (number == number.toInt().toFloat()) number.toInt().toString() else number.toString().lowercase(Locale.ROOT) } +
				flags.map { "b$it" } +
				// The length keeps a comma inside a string apart from the next entry.
				strings.map { "s${it.length}:$it" } +
				colors.map { "c$it" }
			return value(entries.joinToString(","))
		}

		private fun readable(id: String): String = id.substringAfter(':').substringAfterLast('/').replace('_', ' ')
	}
}
