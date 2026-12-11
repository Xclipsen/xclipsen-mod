package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.EspRule
import de.xclipsen.ircbridge.SoundCatalog
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.automation.safety.BotFailsafeAlert
import de.xclipsen.ircbridge.slayer.SlayerTiers

/**
 * Limits, defaults and normalization of the Spot Farming settings (all shared in config.json, none account-scoped).
 * The bot reads the live config every tick, so a saved change applies at once.
 */
object SpotFarmOptions {
	const val DEFAULT_FAILSAFE_SOUND_ID = "minecraft:block.anvil.land"
	const val DEFAULT_MIN_CPS = 8
	const val DEFAULT_MAX_CPS = 12
	const val DEFAULT_ATTACK_RANGE = 3.0
	const val MIN_ATTACK_RANGE = 1.5
	const val MAX_ATTACK_RANGE = 8.0
	/** A left click hits entities up to this far (the vanilla entity interaction range); the setting is capped there. */
	const val MELEE_REACH = 3.0
	const val MIN_LOOK_SPEED_PERCENT = 50
	const val MAX_LOOK_SPEED_PERCENT = 150
	const val MAX_VARIATION_PERCENT = 100
	const val MAX_BREAK_EVERY_MINUTES = 180
	const val MAX_BREAK_SECONDS = 600
	const val MAX_RUNTIME_MINUTES = 480
	const val MAX_KILL_LIMIT = 10_000
	const val MIN_PLAYER_NEARBY_SECONDS = 5
	const val MAX_PLAYER_NEARBY_SECONDS = 300
	const val MAX_REQUIRED_ITEM_LENGTH = 64
	const val MAX_CROWD_PLAYERS = 20
	const val MAX_CROWD_MINUTES = 30
	/** Inside the area, a target closer than this is walked to (unless on another level or behind an obstacle). */
	const val DEFAULT_TELEPORT_MIN_DISTANCE = 10
	const val MIN_TELEPORT_MIN_DISTANCE = 4
	const val MAX_TELEPORT_MIN_DISTANCE = 40
	/** Mana the travel layer keeps for right-click-ability weapons (its plan request's manaReserve). */
	const val MAX_MANA_RESERVE = 5_000
	const val MANA_RESERVE_STEP = 50
	/** Minimum Purse of the Revenant slayer: up to this many coins, in steps of [MIN_PURSE_STEP]. */
	const val MAX_SLAYER_MIN_PURSE = 50_000_000
	const val MIN_PURSE_STEP = 100_000

	/** Clamps every Spot Farming field of [config] in place (called by the config manager's normalization). */
	fun normalize(config: BridgeConfig) {
		clampValues(config)
		config.spotFarmFailsafeAlertSoundId = SoundCatalog.normalizeSoundId(config.spotFarmFailsafeAlertSoundId)
	}

	/** [normalize] without the sound id (which needs the game's sound registry), so it is unit tested. */
	internal fun clampValues(config: BridgeConfig) {
		config.spotFarmRules = SpotFarmMobRule.normalize(config.spotFarmRules)
		config.spotFarmSpots = SpotFarmSpot.normalize(config.spotFarmSpots)
		config.spotFarmSelectedSpotId = config.spotFarmSelectedSpotId.orEmpty().takeIf { id -> config.spotFarmSpots.any { it.id == id } }.orEmpty()
		config.spotFarmCrowdPlayers = config.spotFarmCrowdPlayers.coerceIn(1, MAX_CROWD_PLAYERS)
		config.spotFarmCrowdMinutes = config.spotFarmCrowdMinutes.coerceIn(1, MAX_CROWD_MINUTES)
		config.spotFarmWeaponSlot = config.spotFarmWeaponSlot.coerceIn(1, 9)
		config.spotFarmAttackMode = config.spotFarmAttackMode ?: SpotFarmAttackMode.LEFT_CLICK
		config.spotFarmRequiredItem = EspRule.cleanText(config.spotFarmRequiredItem, MAX_REQUIRED_ITEM_LENGTH)
		val cps = SpotFarmClicks.range(config.spotFarmMinCps, config.spotFarmMaxCps)
		config.spotFarmMinCps = cps.first
		config.spotFarmMaxCps = cps.last
		config.spotFarmAttackRange = attackRangeOf(config.spotFarmAttackRange)
		config.spotFarmLookSpeedPercent = config.spotFarmLookSpeedPercent.coerceIn(MIN_LOOK_SPEED_PERCENT, MAX_LOOK_SPEED_PERCENT)
		config.spotFarmVariationPercent = config.spotFarmVariationPercent.coerceIn(0, MAX_VARIATION_PERCENT)
		config.spotFarmTeleportMinDistance = config.spotFarmTeleportMinDistance.coerceIn(MIN_TELEPORT_MIN_DISTANCE, MAX_TELEPORT_MIN_DISTANCE)
		config.spotFarmManaReserve = config.spotFarmManaReserve.coerceIn(0, MAX_MANA_RESERVE)
		val every = ordered(config.spotFarmBreakEveryMinMinutes, config.spotFarmBreakEveryMaxMinutes, 1, MAX_BREAK_EVERY_MINUTES)
		config.spotFarmBreakEveryMinMinutes = every.first
		config.spotFarmBreakEveryMaxMinutes = every.last
		val length = ordered(config.spotFarmBreakMinSeconds, config.spotFarmBreakMaxSeconds, 1, MAX_BREAK_SECONDS)
		config.spotFarmBreakMinSeconds = length.first
		config.spotFarmBreakMaxSeconds = length.last
		config.spotFarmMaxRuntimeMinutes = config.spotFarmMaxRuntimeMinutes.coerceIn(0, MAX_RUNTIME_MINUTES)
		config.spotFarmKillLimit = config.spotFarmKillLimit.coerceIn(0, MAX_KILL_LIMIT)
		config.spotFarmPlayerNearbySeconds = config.spotFarmPlayerNearbySeconds.coerceIn(MIN_PLAYER_NEARBY_SECONDS, MAX_PLAYER_NEARBY_SECONDS)
		config.spotFarmSlayerTier = config.spotFarmSlayerTier.coerceIn(SlayerTiers.MIN, SlayerTiers.MAX)
		config.spotFarmMinibossWeaponSlot = config.spotFarmMinibossWeaponSlot.coerceIn(0, 9)
		config.spotFarmSlayerMinPurse = config.spotFarmSlayerMinPurse.coerceIn(0, MAX_SLAYER_MIN_PURSE)
		config.spotFarmFailsafeAlertSoundVolume = config.spotFarmFailsafeAlertSoundVolume.takeIf(Float::isFinite)?.coerceIn(0.0f, 2.0f) ?: 1.0f
		config.spotFarmFailsafeAlertSoundPitch = config.spotFarmFailsafeAlertSoundPitch.takeIf(Float::isFinite)?.coerceIn(0.1f, 2.0f) ?: 1.0f
	}

	/** The attack range as stored, within [MIN_ATTACK_RANGE]..[MAX_ATTACK_RANGE] (the default when not finite). */
	fun attackRangeOf(blocks: Double): Double =
		blocks.takeIf(Double::isFinite)?.coerceIn(MIN_ATTACK_RANGE, MAX_ATTACK_RANGE) ?: DEFAULT_ATTACK_RANGE

	/** How far the bot attacks with [mode]: a left click never beyond [MELEE_REACH]. */
	fun effectiveRange(rangeSetting: Double, mode: SpotFarmAttackMode): Double {
		val range = attackRangeOf(rangeSetting)
		return if (mode == SpotFarmAttackMode.LEFT_CLICK) minOf(range, MELEE_REACH) else range
	}

	/** Look Speed percent (50..150) to the [de.xclipsen.ircbridge.automation.HumanRotation.speedFactor]. */
	fun lookSpeedFactor(percent: Int): Double = percent.coerceIn(MIN_LOOK_SPEED_PERCENT, MAX_LOOK_SPEED_PERCENT) / 100.0

	/** Variation percent (0..100) to the 0..1 amount of [de.xclipsen.ircbridge.hideonleaf.HideonleafVariation]. */
	fun variation(percent: Int): Double = percent.coerceIn(0, MAX_VARIATION_PERCENT) / 100.0

	/**
	 * The spot the bot farms when started on [island]: that island's active spot, else (Auto Warp) the selected spot,
	 * else the only active spot there is. Null when none fits.
	 */
	fun spotFor(config: BridgeConfig, island: de.xclipsen.ircbridge.IslandType?): SpotFarmSpot? {
		island?.let { SpotFarmSpot.activeOn(config.spotFarmSpots, it) }?.let { return it }
		if (!config.spotFarmAutoWarp) return null
		config.spotFarmSpots.firstOrNull { it.id == config.spotFarmSelectedSpotId }?.let { return it }
		return config.spotFarmSpots.filter { it.active }.singleOrNull()
	}

	/** The configured failsafe sound for the bot's [BotFailsafeAlert] (read when it plays), or null while Failsafe Alert is off. */
	internal fun failsafeAlertSound(): BotFailsafeAlert.Sound? = XclipsenIrcBridgeClient.instance?.config()?.let { failsafeAlertSound(it) }

	/** [config]'s failsafe sound, or null while its Failsafe Alert is off. */
	internal fun failsafeAlertSound(config: BridgeConfig): BotFailsafeAlert.Sound? =
		if (config.spotFarmFailsafeAlertEnabled) {
			BotFailsafeAlert.Sound(config.spotFarmFailsafeAlertSoundId, config.spotFarmFailsafeAlertSoundVolume, config.spotFarmFailsafeAlertSoundPitch)
		} else {
			null
		}

	private fun ordered(first: Int, second: Int, min: Int, max: Int): IntRange {
		val a = first.coerceIn(min, max)
		val b = second.coerceIn(min, max)
		return minOf(a, b)..maxOf(a, b)
	}
}
