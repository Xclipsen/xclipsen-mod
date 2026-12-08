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
	 * Blocks (horizontal) from the shulker the fight is fought from: the fight walks in to it and steps back to it from
	 * closer. Hypixel deflects a bullet only with a left click now, and it no longer sends a bullet clicked at the shell
	 * through the shulker, so the bot stands close and spams left clicks ([HideonleafBulletAttack]).
	 */
	@Volatile
	var clickDistance = DEFAULT_CLICK_DISTANCE

	/**
	 * While a bullet comes at us, the camera follows the bullet itself so the left click lands on it; off, the camera stays
	 * on the shulker and the clicks hit the shulker (counts only if Hypixel takes any swing as a deflect).
	 */
	@Volatile
	var aimAtBullet = true

	/**
	 * Escape landings and walks aim this far out: [LANDING_MARGIN] beyond [clickDistance] (5.5 at the default, the
	 * landing distance the escape search was tuned and tested at before 1.4.5); the fight then walks in the rest.
	 */
	val landingDistance: Double
		get() = clickDistance + LANDING_MARGIN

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
	const val DEFAULT_CLICK_DISTANCE = 2.0
	const val MIN_CLICK_DISTANCE = 1.5
	const val MAX_CLICK_DISTANCE = 4.0
	const val LANDING_MARGIN = 3.5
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
		clickDistance = clickDistanceOf(config.hideonleafMacroClickDistance)
		aimAtBullet = config.hideonleafMacroAimAtBullet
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

	/** Click Distance as stored in the config, within [MIN_CLICK_DISTANCE]..[MAX_CLICK_DISTANCE] (the default when not finite). */
	fun clickDistanceOf(blocks: Double): Double =
		blocks.takeIf(Double::isFinite)?.coerceIn(MIN_CLICK_DISTANCE, MAX_CLICK_DISTANCE) ?: DEFAULT_CLICK_DISTANCE

	/** Plays the configured failsafe sound unless Failsafe Alert is off. Call it on the client thread. */
	fun playFailsafeAlert() {
		if (!failsafeAlert) return
		SoundCatalog.playMaster(failsafeSoundId, failsafeSoundPitch, failsafeSoundVolume)
	}
}
