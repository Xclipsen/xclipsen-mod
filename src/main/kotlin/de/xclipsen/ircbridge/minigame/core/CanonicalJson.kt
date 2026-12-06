package de.xclipsen.ircbridge.minigame.core

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import java.math.BigDecimal

/**
 * Canonical JSON identical to the backend's `canonicalJson`: object keys sorted by UTF-16 code units,
 * no whitespace, integers only, strings escaped like JavaScript's JSON.stringify.
 */
object CanonicalJson {
	fun stringify(element: JsonElement?): String = StringBuilder().also { write(element, it) }.toString()

	fun equal(left: JsonElement?, right: JsonElement?): Boolean = stringify(left) == stringify(right)

	private fun write(element: JsonElement?, out: StringBuilder) {
		when {
			element == null || element is JsonNull -> out.append("null")
			element is JsonArray -> {
				out.append('[')
				element.forEachIndexed { index, item ->
					if (index > 0) out.append(',')
					write(item, out)
				}
				out.append(']')
			}
			element is JsonObject -> {
				out.append('{')
				element.keySet().sorted().forEachIndexed { index, key ->
					if (index > 0) out.append(',')
					writeString(key, out)
					out.append(':')
					write(element.get(key), out)
				}
				out.append('}')
			}
			element is JsonPrimitive && element.isBoolean -> out.append(if (element.asBoolean) "true" else "false")
			element is JsonPrimitive && element.isString -> writeString(element.asString, out)
			element is JsonPrimitive && element.isNumber -> out.append(integerText(element))
			else -> throw IllegalArgumentException("Unsupported JSON element: $element")
		}
	}

	private fun integerText(primitive: JsonPrimitive): String {
		val decimal = BigDecimal(primitive.asString)
		require(decimal.stripTrailingZeros().scale() <= 0) { "Canonical JSON only supports integers, got $decimal" }
		return decimal.toBigIntegerExact().toString()
	}

	private fun writeString(value: String, out: StringBuilder) {
		out.append('"')
		for (index in value.indices) {
			val character = value[index]
			when {
				character == '"' -> out.append("\\\"")
				character == '\\' -> out.append("\\\\")
				character == '\b' -> out.append("\\b")
				character == '\u000C' -> out.append("\\f")
				character == '\n' -> out.append("\\n")
				character == '\r' -> out.append("\\r")
				character == '\t' -> out.append("\\t")
				character < ' ' || isLoneSurrogate(value, index) -> out.append("\\u").append(String.format(java.util.Locale.ROOT, "%04x", character.code))
				else -> out.append(character)
			}
		}
		out.append('"')
	}

	// JSON.stringify escapes lone surrogates and writes paired ones as-is.
	private fun isLoneSurrogate(value: String, index: Int): Boolean {
		val character = value[index]
		return when {
			character.isHighSurrogate() -> index + 1 >= value.length || !value[index + 1].isLowSurrogate()
			character.isLowSurrogate() -> index == 0 || !value[index - 1].isHighSurrogate()
			else -> false
		}
	}
}

/** Small builders so rules can produce views tersely. */
fun jsonObjectOf(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject().apply {
	for ((key, value) in pairs) add(key, toJsonElement(value))
}

fun jsonArrayOf(values: Iterable<Any?>): JsonArray = JsonArray().apply { values.forEach { add(toJsonElement(it)) } }

fun toJsonElement(value: Any?): JsonElement = when (value) {
	null -> JsonNull.INSTANCE
	is JsonElement -> value
	is Boolean -> JsonPrimitive(value)
	is Int -> JsonPrimitive(value)
	is Long -> JsonPrimitive(value)
	is String -> JsonPrimitive(value)
	is IntArray -> jsonArrayOf(value.asIterable())
	is BooleanArray -> jsonArrayOf(value.asIterable())
	is Iterable<*> -> jsonArrayOf(value)
	is Array<*> -> jsonArrayOf(value.asIterable())
	is Map<*, *> -> JsonObject().apply { value.forEach { (key, item) -> add(key.toString(), toJsonElement(item)) } }
	else -> throw IllegalArgumentException("Unsupported view value ${value::class.java.name}")
}

/** Reads an int member that must be a JSON integer; null when missing or of another type. */
fun JsonObject.intOrNull(name: String): Int? {
	val element = get(name) ?: return null
	if (!element.isJsonPrimitive || !element.asJsonPrimitive.isNumber) return null
	val decimal = runCatching { BigDecimal(element.asString) }.getOrNull() ?: return null
	if (decimal.stripTrailingZeros().scale() > 0) return null
	return runCatching { decimal.intValueExact() }.getOrNull()
}

fun JsonObject.stringOrNull(name: String): String? =
	get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

fun JsonObject.booleanOrNull(name: String): Boolean? =
	get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

/** True when this object has exactly [keys] as members. */
fun JsonObject.hasExactKeys(vararg keys: String): Boolean = size() == keys.size && keys.all(::has)
