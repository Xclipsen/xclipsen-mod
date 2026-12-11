package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.automation.safety.BotFailsafeAlert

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

	/**
	 * Dev and simulation only, no setting: the walk profile of the macro's routes. It stays careful until the Galatea
	 * sim shows the follow profile with no falls and at least as many kills per hour (decision 25 in
	 * docs/spot-farming.md); the simulation sets it with `-Dxclipsen.autotest.walkProfile`.
	 */
	@Volatile
	internal var devWalkProfile = de.xclipsen.ircbridge.automation.travel.WalkProfile.CAREFUL

	/** Occasional glances around while waiting or scouting. */
	@Volatile
	var lookAround = true

	/** Also click shulker bullets that fly at other players, not only the ones aimed at us. */
	@Volatile
	var interceptBullets = true

	/**
	 * Blocks (horizontal) from the shulker the fight is fought from, and the least it keeps: escapes land there (any stand
	 * up to 4 blocks when nothing is free at it), the fight walks in to it, also while bullets come, and steps back to it
	 * from any closer stand. Hypixel deflects a bullet only with a left click now, and it no longer sends a bullet clicked
	 * at the shell through the shulker, so the bot stands close and spams left clicks ([HideonleafBulletAttack]). Default 3
	 * (la, 2026-12-08): bullets first seen within 2.8 blocks hit 7 of 8 times, from 3 blocks 1 of 17.
	 */
	@Volatile
	var clickDistance = DEFAULT_CLICK_DISTANCE

	/**
	 * While a bullet comes at us, the camera follows the bullet itself so the left click lands on it. Off (the default,
	 * la 2026-12-08: the bullets need not be followed), the camera stays on the shulker and the clicks hit the shulker.
	 */
	@Volatile
	var followBullet = false

	/** Stop the macro after this many minutes; 0 runs until it is stopped. */
	@Volatile
	var maxRuntimeMinutes = 0

	/** Play the failsafe sound ([failsafeAlertSound]) when a failsafe stops the macro. */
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
	const val DEFAULT_CLICK_DISTANCE = 3.0
	const val MIN_CLICK_DISTANCE = 1.5
	const val MAX_CLICK_DISTANCE = 4.0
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
		followBullet = config.hideonleafMacroFollowBullet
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

	/** The configured failsafe sound for the bot's [BotFailsafeAlert], or null while Failsafe Alert is off. */
	internal fun failsafeAlertSound(): BotFailsafeAlert.Sound? =
		if (failsafeAlert) BotFailsafeAlert.Sound(failsafeSoundId, failsafeSoundVolume, failsafeSoundPitch) else null
}
