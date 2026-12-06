package de.xclipsen.ircbridge.minigame.ui

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot

/**
 * Lenient readers for engine views (docs/minigames.md, section 5). Views come from the backend, so every reader
 * tolerates missing keys and wrong types and returns null instead of throwing. Use them inside a [ViewCache]
 * parser, never per frame.
 */
object ViewJson {
	/** An int array; null entries and non-integers become [missing]. */
	fun ints(view: JsonObject, name: String, missing: Int = -1): IntArray? = ints(view.get(name), missing)

	fun ints(element: JsonElement?, missing: Int = -1): IntArray? {
		val array = element?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
		return IntArray(array.size()) { index -> intOf(array.get(index)) ?: missing }
	}

	fun int(view: JsonObject, name: String): Int? = intOf(view.get(name))

	fun bool(view: JsonObject, name: String): Boolean? =
		view.get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

	fun string(view: JsonObject, name: String): String? =
		view.get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

	/** A string array; non-strings become empty strings. */
	fun strings(view: JsonObject, name: String): Array<String>? {
		val array = array(view, name) ?: return null
		return Array(array.size()) { index ->
			array.get(index).takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.orEmpty()
		}
	}

	fun booleans(view: JsonObject, name: String): BooleanArray? {
		val array = array(view, name) ?: return null
		return BooleanArray(array.size()) { index ->
			array.get(index).let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean }
		}
	}

	fun array(view: JsonObject, name: String): JsonArray? = view.get(name)?.takeIf { it.isJsonArray }?.asJsonArray

	fun obj(view: JsonObject, name: String): JsonObject? = view.get(name)?.takeIf { it.isJsonObject }?.asJsonObject

	fun intOf(element: JsonElement?): Int? {
		if (element == null || !element.isJsonPrimitive || !element.asJsonPrimitive.isNumber) return null
		val value = element.asDouble
		return if (value % 1.0 == 0.0 && value >= Int.MIN_VALUE && value <= Int.MAX_VALUE) value.toInt() else null
	}
}

/**
 * Parses a snapshot's view once and reuses the result until the next snapshot. Controllers publish a new
 * [MatchSnapshot] instance for every change, so identity is the cheapest correct cache key.
 */
class ViewCache<T : Any>(private val parse: (MatchSnapshot) -> T) {
	private var source: MatchSnapshot? = null
	private var value: T? = null

	fun get(snapshot: MatchSnapshot): T {
		val cached = value
		if (cached != null && snapshot === source) return cached
		return parse(snapshot).also {
			value = it
			source = snapshot
		}
	}
}
