package de.xclipsen.ircbridge

import com.google.gson.Gson
import java.util.EnumMap
import java.util.Locale
import java.util.UUID

/**
 * What the Profiles screen edits: the profiles, which one is active, and which profile each macro starts with. An island
 * and a macro belong to one profile at most, so giving one to a profile takes it from the other. Pure.
 */
internal class ProfileEdits(config: BridgeConfig) {
	val profiles: MutableList<ActivityProfile> = config.activityProfiles.mapTo(ArrayList(), ActivityProfile::copy)
	var activeId: String = config.activeActivityProfileId.takeIf { id -> profiles.any { it.id == id } }.orEmpty()
	private val macros = EnumMap<MacroStart, String>(MacroStart::class.java).also { map -> MacroStart.entries.associateWithTo(map) { it.profileId(config) } }

	private class Content(val profiles: List<ActivityProfile>, val activeId: String, val macros: Map<MacroStart, String>)

	/** Everything that can be undone as one text. */
	fun state(): String = GSON.toJson(Content(profiles, activeId, macros))

	/** Brings everything back to [state]; a profile that is the same in it keeps its object. */
	fun restore(state: String) {
		val content = GSON.fromJson(state, Content::class.java)
		val before = profiles.associateBy(ActivityProfile::id)
		val next = content.profiles.map { profile -> before[profile.id]?.takeIf { GSON.toJson(it) == GSON.toJson(profile) } ?: profile }
		profiles.clear()
		profiles += next
		activeId = content.activeId
		MacroStart.entries.forEach { macros[it] = content.macros[it].orEmpty() }
	}

	/** An island or a macro made the profile [id] the active one. */
	fun follow(id: String) {
		activeId = id.takeIf { profiles.any { it.id == id } }.orEmpty()
	}

	/** Writes copies into [config]. What is not finished, e.g. a key without a command, is left to its normalization. */
	fun writeTo(config: BridgeConfig) {
		config.activityProfiles = profiles.mapTo(ArrayList(), ActivityProfile::copy)
		config.activeActivityProfileId = activeId
		macros.forEach { (macro, id) -> macro.setProfileId(config, id) }
	}

	fun create(): ActivityProfile {
		var number = profiles.size + 1
		while (nameTaken("Profile $number")) number++
		return ActivityProfile().also {
			it.id = UUID.randomUUID().toString()
			it.name = "Profile $number"
			profiles += it
			if (activeId.isEmpty()) activeId = it.id
		}
	}

	/** A copy right after [source], without its islands and macros: those stay with the original. */
	fun duplicate(source: ActivityProfile): ActivityProfile = source.copy().also {
		it.id = UUID.randomUUID().toString()
		it.name = copyName(source.name)
		it.autoIslands = mutableListOf()
		profiles.add(indexOf(source) + 1, it)
	}

	fun delete(profile: ActivityProfile) {
		profiles.removeAt(indexOf(profile))
		if (activeId == profile.id) activeId = ""
		macros.entries.forEach { if (it.value == profile.id) it.setValue("") }
	}

	/** Moves [profile] to [index] among the others. */
	fun move(profile: ActivityProfile, index: Int) {
		profiles.removeAt(indexOf(profile))
		profiles.add(index.coerceIn(0, profiles.size), profile)
	}

	fun indexOf(profile: ActivityProfile?): Int = profiles.indexOfFirst { it === profile }

	fun setActive(profile: ActivityProfile, on: Boolean) {
		if (on) activeId = profile.id else if (activeId == profile.id) activeId = ""
	}

	fun islandOwner(island: String): ActivityProfile? = profiles.firstOrNull { island in it.autoIslands }

	/** Gives [island] to [profile], in the order of [order], or takes it away. */
	fun setIsland(profile: ActivityProfile, island: String, on: Boolean, order: List<String>) {
		if (on) profiles.forEach { it.autoIslands.remove(island) } else profile.autoIslands.remove(island)
		if (!on) return
		profile.autoIslands += island
		profile.autoIslands.sortBy(order::indexOf)
	}

	fun macroOwner(macro: MacroStart): ActivityProfile? = macros[macro]?.let { id -> profiles.firstOrNull { it.id == id } }

	fun setMacro(profile: ActivityProfile, macro: MacroStart, on: Boolean) {
		if (on) macros[macro] = profile.id else if (macros[macro] == profile.id) macros[macro] = ""
	}

	fun setLoadoutKey(profile: ActivityProfile, slot: Int, key: String) {
		profile.loadoutBindings.removeIf { it.loadoutSlot == slot }
		if (key.isBlank()) return
		profile.loadoutBindings += ProfileLoadoutBinding().also {
			it.loadoutSlot = slot
			it.key = key
		}
		profile.loadoutBindings.sortBy(ProfileLoadoutBinding::loadoutSlot)
	}

	fun setActionKey(profile: ActivityProfile, action: ProfileAction, key: String) {
		profile.actionBindings.removeIf { it.action == action.name }
		if (key.isBlank()) return
		profile.actionBindings += ProfileActionBinding().also {
			it.action = action.name
			it.key = key
		}
		profile.actionBindings.sortBy { ProfileAction.from(it.action)?.ordinal ?: 0 }
	}

	/** Brings the key of loadout [slot] to [to], where it replaces that slot's key; with [copy] [from] keeps it. */
	fun giveLoadoutKey(slot: Int, from: ActivityProfile, to: ActivityProfile, copy: Boolean) {
		setLoadoutKey(to, slot, loadoutKey(from, slot))
		if (!copy) setLoadoutKey(from, slot, "")
	}

	/** Brings [binding] to the end of [to]'s commands; false when those are full. With [copy] [from] keeps it. */
	fun giveCommand(binding: ProfileCommandBinding, from: ActivityProfile, to: ActivityProfile, copy: Boolean): Boolean {
		if (to.commandBindings.size >= ProfilesFeature.MAX_COMMAND_BINDINGS) return false
		to.commandBindings += binding.copy()
		if (!copy) from.commandBindings.removeIf { it === binding }
		return true
	}

	fun nameTaken(name: String, except: ActivityProfile? = null): Boolean {
		val lower = name.lowercase(Locale.ROOT)
		return profiles.any { it !== except && it.name.lowercase(Locale.ROOT) == lower }
	}

	private fun copyName(source: String): String {
		val base = source.ifBlank { "Profile" }
		var number = 1
		while (true) {
			val suffix = if (number == 1) " Copy" else " Copy $number"
			val room = ProfilesFeature.takeCodePoints(base, ProfilesFeature.MAX_PROFILE_NAME_LENGTH - suffix.length).trimEnd()
			val candidate = ProfilesFeature.normalizeProfileName(room + suffix)
			if (!nameTaken(candidate)) return candidate
			number++
		}
	}

	companion object {
		private val GSON = Gson()

		/** [state] with the profile [id] as the active one, or none if it does not have that profile. */
		fun withActive(state: String, id: String): String {
			val content = GSON.fromJson(state, Content::class.java)
			return GSON.toJson(Content(content.profiles, id.takeIf { content.profiles.any { it.id == id } }.orEmpty(), content.macros))
		}

		fun loadoutKey(profile: ActivityProfile, slot: Int): String = profile.loadoutBindings.firstOrNull { it.loadoutSlot == slot }?.key.orEmpty()

		fun actionKey(profile: ActivityProfile, action: ProfileAction): String = profile.actionBindings.firstOrNull { it.action == action.name }?.key.orEmpty()
	}
}
