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
	 * Hold the use key for the whole engagement instead of single clicks: vanilla uses the held item at once and again
	 * every 4 ticks while it stays down, so no bullet slips through between two clicks. It starts once the first bullet
	 * is [holdDistance] from the shulker ([HideonleafBulletHold]).
	 */
	@Volatile
	var holdClick = false

	/**
	 * With [holdClick]: blocks from the shulker centre the engagement's first bullet must have flown before the hold
	 * starts. Held right from the throw, the first use would hit the bullet still at the shell and send it through.
	 */
	@Volatile
	var holdDistance = DEFAULT_HOLD_DISTANCE

	/**
	 * Horizontal blocks from the shulker the fight is fought from: escape landings and walks aim for it, and the fight
	 * steps back to it from closer. Farther keeps the bullet out of click reach while it is still at the shell (a use
	 * then, e.g. a held one arriving with ping right after a re-throw, sends it through the shulker); each rally takes
	 * a little longer.
	 */
	@Volatile
	var fightDistance = DEFAULT_FIGHT_DISTANCE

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
	const val DEFAULT_HOLD_DISTANCE = 1.5
	const val MIN_HOLD_DISTANCE = 0.5
	const val MAX_HOLD_DISTANCE = 4.0
	const val DEFAULT_FIGHT_DISTANCE = 6.5
	const val MIN_FIGHT_DISTANCE = 4.0
	const val MAX_FIGHT_DISTANCE = 9.0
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
		holdDistance = holdDistanceOf(config.hideonleafMacroHoldDistance)
		fightDistance = fightDistanceOf(config.hideonleafMacroFightDistance)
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

	/** Hold Distance as stored in the config, within [MIN_HOLD_DISTANCE]..[MAX_HOLD_DISTANCE] (the default when not finite). */
	fun holdDistanceOf(blocks: Double): Double =
		blocks.takeIf(Double::isFinite)?.coerceIn(MIN_HOLD_DISTANCE, MAX_HOLD_DISTANCE) ?: DEFAULT_HOLD_DISTANCE

	/** Fight Distance as stored in the config, within [MIN_FIGHT_DISTANCE]..[MAX_FIGHT_DISTANCE] (the default when not finite). */
	fun fightDistanceOf(blocks: Double): Double =
		blocks.takeIf(Double::isFinite)?.coerceIn(MIN_FIGHT_DISTANCE, MAX_FIGHT_DISTANCE) ?: DEFAULT_FIGHT_DISTANCE

	/** Plays the configured failsafe sound unless Failsafe Alert is off. Call it on the client thread. */
	fun playFailsafeAlert() {
		if (!failsafeAlert) return
		SoundCatalog.playMaster(failsafeSoundId, failsafeSoundPitch, failsafeSoundVolume)
	}
}
