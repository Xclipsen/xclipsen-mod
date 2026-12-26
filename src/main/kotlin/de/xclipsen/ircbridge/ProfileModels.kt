package de.xclipsen.ircbridge

class ActivityProfile() {
	@JvmField var id: String = ""
	@JvmField var name: String = ""
	@JvmField var commandBindings: MutableList<ProfileCommandBinding> = mutableListOf()
	@JvmField var loadoutBindings: MutableList<ProfileLoadoutBinding> = mutableListOf()
	@JvmField var actionBindings: MutableList<ProfileActionBinding> = mutableListOf()
	/** [IslandType] names; entering one of these islands makes this profile the active one. */
	@JvmField var autoIslands: MutableList<String> = mutableListOf()
	/** The [de.xclipsen.ircbridge.effects.EffectSet] that applies while this profile is active; blank for Default. */
	@JvmField var effectSetId: String = ""

	fun copy(): ActivityProfile = ActivityProfile().also {
		it.id = id
		it.name = name
		it.commandBindings = commandBindings.map(ProfileCommandBinding::copy).toMutableList()
		it.loadoutBindings = loadoutBindings.map(ProfileLoadoutBinding::copy).toMutableList()
		it.actionBindings = actionBindings.map(ProfileActionBinding::copy).toMutableList()
		it.autoIslands = autoIslands.toMutableList()
		it.effectSetId = effectSetId
	}
}

class ProfileCommandBinding() {
	@JvmField var key: String = ""
	@JvmField var command: String = ""

	fun copy(): ProfileCommandBinding = ProfileCommandBinding().also {
		it.key = key
		it.command = command
	}
}

class ProfileLoadoutBinding() {
	@JvmField var loadoutSlot: Int = 1
	@JvmField var key: String = ""

	fun copy(): ProfileLoadoutBinding = ProfileLoadoutBinding().also {
		it.loadoutSlot = loadoutSlot
		it.key = key
	}
}

/** Mod actions a profile key can trigger with no menu open; persisted by [name]. */
enum class ProfileAction(val displayName: String) {
	ETHERWARP_WAYPOINT("Etherwarp waypoint"),
	;

	companion object {
		fun from(value: String?): ProfileAction? = entries.firstOrNull { it.name == value }
	}
}

class ProfileActionBinding() {
	@JvmField var action: String = ""
	@JvmField var key: String = ""

	fun copy(): ProfileActionBinding = ProfileActionBinding().also {
		it.action = action
		it.key = key
	}
}
