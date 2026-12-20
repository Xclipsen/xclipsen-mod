package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.SoundCatalog
import de.xclipsen.ircbridge.automation.safety.BotFailsafeAlert

/**
 * Runtime options of the Commission Macro ([CommissionMacro]). Its module settings (BridgeConfig) are copied in here
 * whenever the config is loaded or saved ([apply]); the macro and the mining engine only read these values. The
 * engine's part ([engine]) has the Auto Miner's ranges; [normalize] runs in `BridgeConfigManager.normalized()`.
 */
object CommissionMacroOptions {
	/** What the shared mining engine reads while the Commission Macro runs: look, picks, Max Runtime, failsafes, HUD. */
	val engine = MinerSettings("Commission Macro")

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

	@Volatile
	internal var mineshaftSound = BotFailsafeAlert.Sound(AutoMinerOptions.DEFAULT_PORTAL_SOUND_ID, AutoMinerOptions.DEFAULT_PORTAL_SOUND_VOLUME, 1.0f)

	/** AOTV Travel: the walk may etherwarp (sneak + right click) and use the plain transmission (right click); off, it walks. */
	@Volatile
	var etherwarp = true

	fun apply(config: BridgeConfig) {
		engine.apply(
			MinerSettings.Stored(
				moduleEnabled = config.commissionMacroModuleEnabled,
				variationPercent = config.commissionMacroVariationPercent,
				lookSpeedPercent = config.commissionMacroLookSpeedPercent,
				idleTimeoutSeconds = config.commissionMacroIdleTimeoutSeconds,
				maxRuntimeMinutes = config.commissionMacroMaxRuntimeMinutes,
				forcedRotation = config.commissionMacroFailsafeRotation,
				playerNearby = config.commissionMacroFailsafePlayerNearby,
				playerRadius = config.commissionMacroFailsafePlayerRadius,
				staffChat = config.commissionMacroFailsafeStaffChat,
				nameMention = config.commissionMacroFailsafeNameMention,
				chatWords = config.commissionMacroFailsafeChatWords,
				lowHealth = config.commissionMacroFailsafeLowHealth,
				failsafeAlert = config.commissionMacroFailsafeAlertEnabled,
				failsafeSoundId = config.commissionMacroFailsafeAlertSoundId,
				failsafeSoundVolume = config.commissionMacroFailsafeAlertSoundVolume,
				failsafeSoundPitch = config.commissionMacroFailsafeAlertSoundPitch,
				statusHud = config.commissionMacroStatusHudEnabled,
			),
		)
		pigeonClaim = config.commissionMacroPigeonClaim
		useAbility = config.commissionMacroUseAbility
		stopAtMineshaft = config.commissionMacroStopAtMineshaft
		mineshaftSound = AutoMinerOptions.sound(
			config.commissionMacroMineshaftSoundId, config.commissionMacroMineshaftSoundVolume, config.commissionMacroMineshaftSoundPitch,
		)
		etherwarp = config.commissionMacroEtherwarp
	}

	/** Brings the Commission Macro's stored settings into range (config load and the ClickGUI's save). */
	fun normalize(value: BridgeConfig) {
		value.commissionMacroVariationPercent = value.commissionMacroVariationPercent.coerceIn(0, AutoMinerOptions.MAX_VARIATION_PERCENT)
		value.commissionMacroLookSpeedPercent = value.commissionMacroLookSpeedPercent
			.coerceIn(AutoMinerOptions.MIN_LOOK_SPEED_PERCENT, AutoMinerOptions.MAX_LOOK_SPEED_PERCENT)
		value.commissionMacroIdleTimeoutSeconds = value.commissionMacroIdleTimeoutSeconds
			.coerceIn(AutoMinerOptions.MIN_IDLE_TIMEOUT_SECONDS, AutoMinerOptions.MAX_IDLE_TIMEOUT_SECONDS)
		value.commissionMacroMaxRuntimeMinutes = value.commissionMacroMaxRuntimeMinutes.coerceIn(0, AutoMinerOptions.MAX_RUNTIME_LIMIT_MINUTES)
		value.commissionMacroFailsafePlayerRadius = value.commissionMacroFailsafePlayerRadius
			.coerceIn(AutoMinerOptions.MIN_PLAYER_RADIUS, AutoMinerOptions.MAX_PLAYER_RADIUS)
		value.commissionMacroFailsafeChatWords = AutoMinerOptions.normalizeChatWords(value.commissionMacroFailsafeChatWords)
		value.commissionMacroMineshaftSoundId = SoundCatalog.normalizeSoundId(value.commissionMacroMineshaftSoundId)
		value.commissionMacroMineshaftSoundVolume = AutoMinerOptions.soundVolume(value.commissionMacroMineshaftSoundVolume, AutoMinerOptions.DEFAULT_PORTAL_SOUND_VOLUME)
		value.commissionMacroMineshaftSoundPitch = AutoMinerOptions.soundPitch(value.commissionMacroMineshaftSoundPitch)
		value.commissionMacroFailsafeAlertSoundId = SoundCatalog.normalizeSoundId(value.commissionMacroFailsafeAlertSoundId)
		value.commissionMacroFailsafeAlertSoundVolume = AutoMinerOptions.soundVolume(value.commissionMacroFailsafeAlertSoundVolume)
		value.commissionMacroFailsafeAlertSoundPitch = AutoMinerOptions.soundPitch(value.commissionMacroFailsafeAlertSoundPitch)
	}
}
