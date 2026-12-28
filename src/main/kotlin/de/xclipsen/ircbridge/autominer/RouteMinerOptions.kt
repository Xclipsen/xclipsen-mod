package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.automation.safety.BotFailsafeAlert

/**
 * Runtime options of the Route Miner ([RouteMiner]), copied in from its module settings (BridgeConfig) whenever the config is
 * loaded or saved ([apply]); [normalize] runs in `BridgeConfigManager.normalized()`.
 */
object RouteMinerOptions {
	/** What the shared mining engine reads while the Route Miner runs: look, picks, Max Runtime, failsafes, HUD. */
	val engine = MinerSettings(
		"Route Miner",
		MinerFields(
			moduleEnabled = BridgeConfig::routeMinerModuleEnabled,
			variationPercent = BridgeConfig::routeMinerVariationPercent,
			lookSpeedPercent = BridgeConfig::routeMinerLookSpeedPercent,
			idleTimeoutSeconds = BridgeConfig::routeMinerIdleTimeoutSeconds,
			maxRuntimeMinutes = BridgeConfig::routeMinerMaxRuntimeMinutes,
			failsafeRotation = BridgeConfig::routeMinerFailsafeRotation,
			failsafeStaffChat = BridgeConfig::routeMinerFailsafeStaffChat,
			failsafeNameMention = BridgeConfig::routeMinerFailsafeNameMention,
			failsafeChatWords = BridgeConfig::routeMinerFailsafeChatWords,
			failsafeLowHealth = BridgeConfig::routeMinerFailsafeLowHealth,
			failsafeAlert = BridgeConfig::routeMinerFailsafeAlertEnabled,
			failsafeSound = SoundFields(
				BridgeConfig::routeMinerFailsafeAlertSoundId, BridgeConfig::routeMinerFailsafeAlertSoundVolume, BridgeConfig::routeMinerFailsafeAlertSoundPitch,
			),
			statusHud = BridgeConfig::routeMinerStatusHudEnabled,
		),
	)

	/** The ticked ores: each gets about the same time of a round. */
	@Volatile
	internal var ores: List<RouteOre> = RouteOre.DEFAULT

	@Volatile
	var useAbility = true

	/** The walk may use the AOTV: etherwarps along long ways, its plain teleport along straight ones. */
	@Volatile
	var aotvTravel = true

	/** The sound at a Mineshaft portal; the chat line comes either way, and the run goes on. */
	@Volatile
	var mineshaftAlert = true

	internal val mineshaftSoundFields = SoundFields(
		BridgeConfig::routeMinerMineshaftSoundId, BridgeConfig::routeMinerMineshaftSoundVolume, BridgeConfig::routeMinerMineshaftSoundPitch,
		volumeFallback = AutoMinerOptions.DEFAULT_PORTAL_SOUND_VOLUME,
	)

	@Volatile
	internal var mineshaftSound = BotFailsafeAlert.Sound(AutoMinerOptions.DEFAULT_PORTAL_SOUND_ID, AutoMinerOptions.DEFAULT_PORTAL_SOUND_VOLUME, 1.0f)

	fun apply(config: BridgeConfig) {
		engine.apply(config)
		ores = RouteOre.of(config.routeMinerOres)
		useAbility = config.routeMinerUseAbility
		aotvTravel = config.routeMinerAotvTravel
		mineshaftAlert = config.routeMinerMineshaftAlertEnabled
		mineshaftSound = mineshaftSoundFields.read(config)
	}

	/** Brings the stored settings into range (config load and the ClickGUI's save). */
	fun normalize(value: BridgeConfig) {
		engine.normalize(value)
		// Gson delivers null for a null in the file.
		val ores: Collection<String?> = (value.routeMinerOres as Collection<String?>?) ?: RouteOre.DEFAULT.map { it.id }
		value.routeMinerOres = RouteOre.of(ores.filterNotNull()).mapTo(LinkedHashSet()) { it.id }
		value.routeMinerBuiltRoute = (value.routeMinerBuiltRoute as String?).orEmpty().takeIf { it.length <= MiningRoute.MAX_STAMP_LENGTH }.orEmpty()
		mineshaftSoundFields.normalize(value)
	}
}
