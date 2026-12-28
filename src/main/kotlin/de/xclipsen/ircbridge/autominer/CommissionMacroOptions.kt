package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.automation.safety.BotFailsafeAlert

/**
 * Runtime options of the Commission Macro ([CommissionMacro]). Its module settings (BridgeConfig) are copied in here
 * whenever the config is loaded or saved ([apply]); the macro and the mining engine only read these values. The
 * engine's part ([engine]) has the Auto Miner's ranges; [normalize] runs in `BridgeConfigManager.normalized()`.
 */
object CommissionMacroOptions {
	/** What the shared mining engine reads while the Commission Macro runs: look, picks, Max Runtime, failsafes, HUD. */
	val engine = MinerSettings(
		"Commission Macro",
		MinerFields(
			moduleEnabled = BridgeConfig::commissionMacroModuleEnabled,
			variationPercent = BridgeConfig::commissionMacroVariationPercent,
			lookSpeedPercent = BridgeConfig::commissionMacroLookSpeedPercent,
			idleTimeoutSeconds = BridgeConfig::commissionMacroIdleTimeoutSeconds,
			maxRuntimeMinutes = BridgeConfig::commissionMacroMaxRuntimeMinutes,
			failsafeRotation = BridgeConfig::commissionMacroFailsafeRotation,
			failsafeStaffChat = BridgeConfig::commissionMacroFailsafeStaffChat,
			failsafeNameMention = BridgeConfig::commissionMacroFailsafeNameMention,
			failsafeChatWords = BridgeConfig::commissionMacroFailsafeChatWords,
			failsafeLowHealth = BridgeConfig::commissionMacroFailsafeLowHealth,
			failsafeAlert = BridgeConfig::commissionMacroFailsafeAlertEnabled,
			failsafeSound = SoundFields(
				BridgeConfig::commissionMacroFailsafeAlertSoundId, BridgeConfig::commissionMacroFailsafeAlertSoundVolume, BridgeConfig::commissionMacroFailsafeAlertSoundPitch,
			),
			statusHud = BridgeConfig::commissionMacroStatusHudEnabled,
		),
	)

	val moduleEnabled: Boolean get() = engine.moduleEnabled

	/** Claim finished commissions with the Royal Pigeon from the hotbar ([AutoMinerClaimTrip]). */
	@Volatile
	var pigeonClaim = true

	/** Pickobulus on the commission's ore, as the throw rules allow ([AutoMinerCommissions.pickobulusWaste], `PickobulusPolicy`). */
	@Volatile
	var useAbility = true

	/** A Mineshaft portal ends the run (on) or only gets a chat line (off); the sound plays either way. */
	@Volatile
	var stopAtMineshaft = true

	internal val mineshaftSoundFields = SoundFields(
		BridgeConfig::commissionMacroMineshaftSoundId, BridgeConfig::commissionMacroMineshaftSoundVolume, BridgeConfig::commissionMacroMineshaftSoundPitch,
		volumeFallback = AutoMinerOptions.DEFAULT_PORTAL_SOUND_VOLUME,
	)
	@Volatile
	internal var mineshaftSound = BotFailsafeAlert.Sound(AutoMinerOptions.DEFAULT_PORTAL_SOUND_ID, AutoMinerOptions.DEFAULT_PORTAL_SOUND_VOLUME, 1.0f)

	/** AOTV Travel: the walk may etherwarp (sneak + right click) and use the plain transmission (right click); off, it walks. */
	@Volatile
	var etherwarp = true

	fun apply(config: BridgeConfig) {
		engine.apply(config)
		pigeonClaim = config.commissionMacroPigeonClaim
		useAbility = config.commissionMacroUseAbility
		stopAtMineshaft = config.commissionMacroStopAtMineshaft
		mineshaftSound = mineshaftSoundFields.read(config)
		etherwarp = config.commissionMacroEtherwarp
	}

	/** Brings the Commission Macro's stored settings into range (config load and the ClickGUI's save). */
	fun normalize(value: BridgeConfig) {
		engine.normalize(value)
		mineshaftSoundFields.normalize(value)
	}
}
