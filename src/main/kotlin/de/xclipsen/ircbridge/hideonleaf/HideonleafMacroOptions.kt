package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.SoundCatalog

/**
 * Runtime options of the Hideonleaf macro. The Hideonleaf Macro module's settings (BridgeConfig) are copied in here
 * whenever the config is loaded or saved; the bot and its helpers only read these values, so they never touch the
 * config directly and tests can set them.
 */
object HideonleafMacroOptions {
	/** The Hideonleaf Macro module toggle: the macro only starts, and keeps running, while it is on. */
	@Volatile
	var moduleEnabled = false

	/** Start anywhere in SkyBlock: the macro warps to Galatea before it starts hunting. */
	@Volatile
	var autoWarpToGalatea = true

	/** Switch lobbies when no Hideonleaf is up; off waits in the current lobby for respawns. */
	@Volatile
	var lobbyHopping = true

	/**
	 * 0..1: how far target and route choices may stray from the optimum. 0 always takes the best choice, the default
	 * 0.5 is a medium amount (near-best targets now and then, slightly varied routes), 1 the most.
	 */
	@Volatile
	var variation = DEFAULT_VARIATION

	/** Factor on the look (camera turn) speed, 0.5..1.5; 1 is the normal speed. */
	@Volatile
	var lookSpeed = DEFAULT_LOOK_SPEED

	/** Occasional glances around while waiting or scouting. */
	@Volatile
	var lookAround = true

	/** Also click shulker bullets that fly at other players, not only the ones aimed at us. */
	@Volatile
	var interceptBullets = true

	/**
	 * Hold the use key on an incoming bullet instead of single clicks: vanilla uses the held item at once and again every
	 * 4 ticks while it stays down, so a use that comes too early is followed by another one.
	 */
	@Volatile
	var holdClick = false

	/**
	 * With [holdClick]: ms after the shulker throws the bullet before the hold may start. Held right from the throw, the
	 * first use would hit the bullet still at the shell and send it through the shulker.
	 */
	@Volatile
	var holdDelayMs = DEFAULT_HOLD_DELAY_MS

	/** Stop the macro after this many minutes; 0 runs until it is stopped. */
	@Volatile
	var maxRuntimeMinutes = 0

	/** Play the failsafe sound ([playFailsafeAlert]) when a failsafe stops the macro. */
	@Volatile
	var failsafeAlert = true

	@Volatile
	var failsafeSoundId = DEFAULT_FAILSAFE_SOUND_ID

	/** 0..2, like every configurable alert sound. */
	@Volatile
	var failsafeSoundVolume = 1.0f

	/** 0.1..2, like every configurable alert sound. */
	@Volatile
	var failsafeSoundPitch = 1.0f

	const val DEFAULT_VARIATION = 0.5f
	const val DEFAULT_LOOK_SPEED = 1.0f
	const val DEFAULT_HOLD_DELAY_MS = 250
	const val MAX_HOLD_DELAY_MS = 1000
	const val DEFAULT_FAILSAFE_SOUND_ID = "minecraft:block.anvil.land"

	/** Ranges of the module's sliders, which the config stores as whole percent and minutes. */
	const val MAX_VARIATION_PERCENT = 100
	const val MIN_LOOK_SPEED_PERCENT = 50
	const val MAX_LOOK_SPEED_PERCENT = 150
	const val MAX_RUNTIME_LIMIT_MINUTES = 240

	/** Copies the Hideonleaf Macro module's settings in, converting the slider units the config stores. */
	fun apply(config: BridgeConfig) {
		moduleEnabled = config.hideonleafMacroEnabled
		autoWarpToGalatea = config.hideonleafMacroAutoWarpToGalatea
		lobbyHopping = config.hideonleafMacroLobbyHopping
		variation = variationFromPercent(config.hideonleafMacroVariationPercent)
		lookSpeed = lookSpeedFromPercent(config.hideonleafMacroLookSpeedPercent)
		lookAround = config.hideonleafMacroLookAround
		interceptBullets = config.hideonleafMacroInterceptBullets
		holdClick = config.hideonleafMacroHoldClick
		holdDelayMs = config.hideonleafMacroHoldDelayMs.coerceIn(0, MAX_HOLD_DELAY_MS)
		maxRuntimeMinutes = config.hideonleafMacroMaxRuntimeMinutes.coerceIn(0, MAX_RUNTIME_LIMIT_MINUTES)
		failsafeAlert = config.hideonleafMacroFailsafeAlertEnabled
		failsafeSoundId = config.hideonleafMacroFailsafeAlertSoundId
		failsafeSoundVolume = config.hideonleafMacroFailsafeAlertSoundVolume.takeIf(Float::isFinite)?.coerceIn(0.0f, 2.0f) ?: 1.0f
		failsafeSoundPitch = config.hideonleafMacroFailsafeAlertSoundPitch.takeIf(Float::isFinite)?.coerceIn(0.1f, 2.0f) ?: 1.0f
	}

	/** Variation slider percent (0..100) to the 0..1 amount the macro uses. */
	fun variationFromPercent(percent: Int): Float = percent.coerceIn(0, MAX_VARIATION_PERCENT) / 100f

	/** Look Speed slider percent (50..150) to the factor the macro multiplies its turn speed with. */
	fun lookSpeedFromPercent(percent: Int): Float =
		percent.coerceIn(MIN_LOOK_SPEED_PERCENT, MAX_LOOK_SPEED_PERCENT) / 100f

	/** [holdDelayMs] in client ticks (50 ms each), rounded up. */
	fun holdDelayTicks(): Int = (holdDelayMs + 49) / 50

	/** Plays the configured failsafe sound unless Failsafe Alert is off. Call it on the client thread. */
	fun playFailsafeAlert() {
		if (!failsafeAlert) return
		SoundCatalog.playMaster(failsafeSoundId, failsafeSoundPitch, failsafeSoundVolume)
	}
}
