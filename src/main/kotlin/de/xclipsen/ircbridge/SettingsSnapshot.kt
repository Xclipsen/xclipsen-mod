package de.xclipsen.ircbridge

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import java.security.MessageDigest

/**
 * The part of the config files that the mod backend keeps as a backup ([PlayerSync]), and the way back. Left out are the
 * installation settings (server addresses, the IRC token), names of other players, and what changes by itself, e.g.
 * where the menu was last. Pure.
 */
internal object SettingsSnapshot {
	enum class Kind(val id: String) { SETTINGS("settings"), ACCOUNT("account") }

	private val LEFT_OUT = BridgeConfigManager.INFRASTRUCTURE_FIELDS + BridgeConfigManager.ACCOUNT_FIELDS +
		setOf("schemaVersion", BridgeConfigManager.DEV_BACKEND_DEFAULT_FIELD, "backendSyncEnabled", "mineshaftAutoWarpInviteNames", "uiLastCategory", "uiLastSection")
	private val PROGRESS = setOf(
		"visitorLogbookProgress", "visitorSpokenTo", "slayerRngMeterState", "dailiesProgress", "travelWarpsLocked", "fairySoulProgress", MINIGAMES,
	)
	private const val MINIGAMES = "minigameProgress"
	private const val OPPONENTS = "recentOpponents"

	/** What the backup of [kind] holds of [source], a config file or a backup. */
	fun of(kind: Kind, source: JsonObject): JsonObject = JsonObject().also { result ->
		for ((field, value) in source.entrySet()) {
			if (if (kind == Kind.SETTINGS) field in LEFT_OUT else field !in PROGRESS) continue
			val kept = value.deepCopy()
			if (field == MINIGAMES && kept is JsonObject) kept.remove(OPPONENTS)
			result.add(field, kept)
		}
	}

	/** [current], a config file, with everything [data] holds; the rest stays. */
	fun restore(kind: Kind, current: JsonObject, data: JsonObject): JsonObject = current.deepCopy().also { result ->
		for ((field, value) in of(kind, data).entrySet()) {
			val opponents = (result.get(field) as? JsonObject)?.get(OPPONENTS)
			result.add(field, value)
			if (field == MINIGAMES && opponents != null && value is JsonObject) value.add(OPPONENTS, opponents)
		}
	}

	/** The same settings have the same hash, whatever order the fields have and however a number is written. */
	fun hash(data: JsonObject): String =
		MessageDigest.getInstance("SHA-256").digest(canonical(data).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

	/** In a few words what taking over [data] changes in [current]: how many fields, and the lists the player knows. */
	fun changes(current: JsonObject, data: JsonObject): String {
		val changed = data.entrySet().filter { (field, value) -> canonical(current.get(field)) != canonical(value) }.map { it.key }
		if (changed.isEmpty()) return "It is the same as what you have now."
		val lists = LISTS.filterKeys { it in changed }.map { (field, label) -> "$label ${size(current.get(field))} now, ${size(data.get(field))} in the backup" }
		val others = changed.size - lists.size
		return (lists + listOfNotNull("$others other ${if (others == 1) "value" else "values"}".takeIf { others > 0 })).joinToString(" · ", prefix = "Changes: ")
	}

	private val LISTS = linkedMapOf(
		"waypointGroups" to "waypoint groups", "espRules" to "ESP rules", "activityProfiles" to "profiles", "effectSets" to "effect sets", "hudElements" to "moved HUD elements",
	)

	private fun size(value: JsonElement?): Int = when (value) {
		is JsonArray -> value.size()
		is JsonObject -> value.size()
		else -> 0
	}

	private fun canonical(value: JsonElement?): String = when {
		value is JsonObject -> value.entrySet().sortedBy { it.key }.joinToString(",", "{", "}") { JsonPrimitive(it.key).toString() + ":" + canonical(it.value) }
		value is JsonArray -> value.joinToString(",", "[", "]") { canonical(it) }
		value is JsonPrimitive && value.isNumber -> runCatching { value.asBigDecimal.stripTrailingZeros().toPlainString() }.getOrDefault(value.asString)
		else -> value?.toString() ?: "null"
	}
}
