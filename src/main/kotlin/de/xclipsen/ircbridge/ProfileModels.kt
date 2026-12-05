package de.xclipsen.ircbridge

class ActivityProfile() {
	@JvmField var id: String = ""
	@JvmField var name: String = ""
	@JvmField var commandBindings: MutableList<ProfileCommandBinding> = mutableListOf()
	@JvmField var loadoutBindings: MutableList<ProfileLoadoutBinding> = mutableListOf()
	/** [IslandType] names; entering one of these islands makes this profile the active one. */
	@JvmField var autoIslands: MutableList<String> = mutableListOf()

	fun copy(): ActivityProfile = ActivityProfile().also {
		it.id = id
		it.name = name
		it.commandBindings = commandBindings.map(ProfileCommandBinding::copy).toMutableList()
		it.loadoutBindings = loadoutBindings.map(ProfileLoadoutBinding::copy).toMutableList()
		it.autoIslands = autoIslands.toMutableList()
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
