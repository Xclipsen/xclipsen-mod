package de.xclipsen.testmod

/**
 * Hand-off from the integrated server to the client for the main mod's location override.
 * Server code only calls [publish]; the client entrypoint installs the [listener], so the
 * dedicated-server code path never touches client classes.
 */
object LocationBridge {
	enum class Island { GALATEA, HUB }

	@Volatile
	var listener: ((Island?, String) -> Unit)? = null

	/** Pins the client location to [island] and [serverName]; null clears it. Callable from any thread. */
	fun publish(island: Island?, serverName: String) {
		listener?.invoke(island, serverName)
	}
}
