package de.xclipsen.ircbridge.hideonleaf

/**
 * Runtime options of the Hideonleaf macro. The Hideonleaf Macro module's settings (BridgeConfig) are copied in here
 * whenever the config is loaded or saved; the bot and its helpers only read these values, so they never touch the
 * config directly and tests can set them.
 */
object HideonleafMacroOptions {
	/** Start anywhere in SkyBlock: the macro warps to Galatea before it starts hunting. */
	@Volatile
	var autoWarpToGalatea = true

	/**
	 * 0..1: how far target and route choices may stray from the optimum. 0 always takes the best choice, the default
	 * 0.5 is a medium amount (near-best targets now and then, slightly varied routes), 1 the most.
	 */
	@Volatile
	var variation = DEFAULT_VARIATION

	const val DEFAULT_VARIATION = 0.5f
}
