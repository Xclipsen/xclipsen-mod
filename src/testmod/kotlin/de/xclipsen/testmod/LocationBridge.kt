package de.xclipsen.testmod

/**
 * Hand-off from the integrated server to the client for the main mod's location override.
 * Server code only calls [publish]; the client entrypoint installs the [listener], so the
 * dedicated-server code path never touches client classes.
 */
object LocationBridge {
	/** Names of the main mod's IslandType, for the worlds with their own simulation; a travel island names its own. */
	object Island {
		const val GALATEA = "GALATEA"
		const val HUB = "HUB"
		const val DWARVEN_MINES = "DWARVEN_MINES"
		const val MINESHAFT = "MINESHAFT"
	}

	/**
	 * What the client is told: island (a name of the main mod's IslandType), server name, tab-list area ("Area: ..."),
	 * sidebar zone ("⏣ ...") and the sidebar Cold ("Cold: -N❄", 0 = no line).
	 */
	data class Location(val island: String, val serverName: String, val area: String = "", val zone: String = "", val cold: Int = 0)

	@Volatile
	var listener: ((Location?) -> Unit)? = null

	/** Pins the client location to [island] and [serverName]; null clears it. Callable from any thread. */
	fun publish(island: String?, serverName: String) {
		publish(island?.let { Location(it, serverName) })
	}

	/** Pins the client location, area and zone included; null clears it. Callable from any thread. */
	fun publish(location: Location?) {
		listener?.invoke(location)
	}
}
