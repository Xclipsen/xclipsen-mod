package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.automation.safety.BotChat
import de.xclipsen.ircbridge.automation.safety.BotFailsafeAlert
import java.util.Locale

/**
 * Runtime options of the Auto Miner. The Auto Miner module's settings (BridgeConfig) are copied in here whenever the
 * config is loaded or saved ([apply]); the bot only reads these values. The pure conversions and normalisations below
 * are shared with `BridgeConfigManager.normalized()` and the Commission Macro ([CommissionMacroOptions]) and unit-tested.
 */
object AutoMinerOptions {
	/** What the shared mining engine reads while the Auto Miner runs: look, picks, Max Runtime, failsafes, HUD. */
	val engine = MinerSettings(
		"Auto Miner",
		MinerFields(
			moduleEnabled = BridgeConfig::autoMinerModuleEnabled,
			variationPercent = BridgeConfig::autoMinerVariationPercent,
			lookSpeedPercent = BridgeConfig::autoMinerLookSpeedPercent,
			idleTimeoutSeconds = BridgeConfig::autoMinerIdleTimeoutSeconds,
			maxRuntimeMinutes = BridgeConfig::autoMinerMaxRuntimeMinutes,
			failsafeRotation = BridgeConfig::autoMinerFailsafeRotation,
			failsafeStaffChat = BridgeConfig::autoMinerFailsafeStaffChat,
			failsafeNameMention = BridgeConfig::autoMinerFailsafeNameMention,
			failsafeChatWords = BridgeConfig::autoMinerFailsafeChatWords,
			failsafeLowHealth = BridgeConfig::autoMinerFailsafeLowHealth,
			failsafeAlert = BridgeConfig::autoMinerFailsafeAlertEnabled,
			failsafeSound = SoundFields(
				BridgeConfig::autoMinerFailsafeAlertSoundId, BridgeConfig::autoMinerFailsafeAlertSoundVolume, BridgeConfig::autoMinerFailsafeAlertSoundPitch,
			),
			statusHud = BridgeConfig::autoMinerStatusHudEnabled,
		),
	)

	val moduleEnabled: Boolean get() = engine.moduleEnabled

	/** BEST (Next Block Advisor goal: powder or commissions) or FASTEST (blocks per minute), within the vein. */
	@Volatile
	var fastest = false

	@Volatile
	var useAbility = true

	/** Mode during the Mithril Gourmand: FASTEST by default (Tasty Mithril drops per Mithril block). */
	@Volatile
	var gourmandFastest = true

	@Volatile
	var gourmandAlert = true
	internal val gourmandSoundFields =
		SoundFields(BridgeConfig::autoMinerGourmandAlertSoundId, BridgeConfig::autoMinerGourmandAlertSoundVolume, BridgeConfig::autoMinerGourmandAlertSoundPitch)
	@Volatile
	internal var gourmandSound = BotFailsafeAlert.Sound(DEFAULT_GOURMAND_SOUND_ID, 1.0f, 1.0f)

	/** In the Glacite Tunnels the Auto Miner hunts Mineshafts instead of working its vein ([AutoMinerPlan.resolve]). */
	@Volatile
	var mineshaftHunting = false

	/** The wished shaft type for Mineshaft hunting, or null for none. */
	@Volatile
	var wishedShaft: String? = null

	/** On the way back to its vein (from the Base Camp or a Mineshaft portal) the walk may warp with the AOTV. */
	@Volatile
	var warpsBack = true

	internal val portalSoundFields = SoundFields(
		BridgeConfig::autoMinerPortalAlertSoundId, BridgeConfig::autoMinerPortalAlertSoundVolume, BridgeConfig::autoMinerPortalAlertSoundPitch,
		volumeFallback = DEFAULT_PORTAL_SOUND_VOLUME,
	)
	@Volatile
	internal var portalSound = BotFailsafeAlert.Sound(DEFAULT_PORTAL_SOUND_ID, DEFAULT_PORTAL_SOUND_VOLUME, 1.0f)

	const val MODE_BEST = "best"
	const val MODE_FASTEST = "fastest"
	val MODES = listOf(MODE_BEST, MODE_FASTEST)

	/** The old Preset's Commissions value, now the Commission Macro module (its migration reads it). */
	const val LEGACY_PRESET_COMMISSIONS = "commissions"
	/** The old Preset's Mineshaft value, now Mineshaft Hunting (its migration reads it). */
	const val LEGACY_PRESET_MINESHAFT = "mineshaft"

	const val DEFAULT_VARIATION_PERCENT = 30
	const val MAX_VARIATION_PERCENT = 100
	const val MIN_LOOK_SPEED_PERCENT = 50
	const val MAX_LOOK_SPEED_PERCENT = 150
	const val DEFAULT_IDLE_TIMEOUT_SECONDS = 30
	const val MIN_IDLE_TIMEOUT_SECONDS = 10
	const val MAX_IDLE_TIMEOUT_SECONDS = 120
	const val MAX_RUNTIME_LIMIT_MINUTES = 240
	const val DEFAULT_GOURMAND_SOUND_ID = "minecraft:block.note_block.bell"
	const val DEFAULT_PORTAL_SOUND_ID = "minecraft:block.bell.use"
	const val DEFAULT_PORTAL_SOUND_VOLUME = 2.0f
	const val DEFAULT_FAILSAFE_SOUND_ID = "minecraft:block.anvil.land"

	fun apply(config: BridgeConfig) {
		engine.apply(config)
		fastest = normalizeMode(config.autoMinerMode) == MODE_FASTEST
		useAbility = config.autoMinerUseAbility
		gourmandFastest = normalizeMode(config.autoMinerGourmandMode) == MODE_FASTEST
		gourmandAlert = config.autoMinerGourmandAlertEnabled
		gourmandSound = gourmandSoundFields.read(config)
		mineshaftHunting = config.autoMinerMineshaftHunting
		wishedShaft = normalizeWishedShaft(config.autoMinerWishedShaft).ifEmpty { null }
		warpsBack = config.autoMinerWarpsBack
		portalSound = portalSoundFields.read(config)
	}

	/** Brings the Auto Miner's stored settings into range (config load and the ClickGUI's save). */
	fun normalize(value: BridgeConfig) {
		engine.normalize(value)
		value.autoMinerMode = normalizeMode(value.autoMinerMode)
		value.autoMinerGourmandMode = normalizeMode(value.autoMinerGourmandMode)
		value.autoMinerWishedShaft = normalizeWishedShaft(value.autoMinerWishedShaft)
		gourmandSoundFields.normalize(value)
		portalSoundFields.normalize(value)
	}

	/** "best" or "fastest" (any case); anything else is "best". */
	fun normalizeMode(value: String?): String = value?.trim()?.lowercase(Locale.ROOT)?.takeIf { it in MODES } ?: MODE_BEST

	fun modeLabel(mode: String): String = if (mode == MODE_FASTEST) "Fastest" else "Best"

	/** The settings [AutoMinerPlan] resolves a plan from. */
	internal fun planSettings(): AutoMinerPlan.Settings = AutoMinerPlan.Settings(
		fastest = fastest, useAbility = useAbility, mineshaftHunting = mineshaftHunting, wishedShaft = wishedShaft,
		gourmandFastest = gourmandFastest,
	)

	/** The wished shaft types ("" = none first): the ore types, then the gemstones, as `AutoMinerScoring` knows them. */
	val SHAFT_CHOICES: List<String> = listOf("") + de.xclipsen.ircbridge.AutoMinerScoring.SHAFT_ORES.sorted() +
		de.xclipsen.ircbridge.AutoMinerScoring.GEMSTONE_COLORS.keys.sorted()

	/** A known wished shaft type in lower case, or "" for none or an unknown one. */
	fun normalizeWishedShaft(value: String?): String = value?.trim()?.lowercase(Locale.ROOT)?.takeIf { it in SHAFT_CHOICES } ?: ""

	fun shaftLabel(value: String): String = if (value.isEmpty()) "None" else value.replaceFirstChar { it.titlecase(Locale.ROOT) }

	/** The "Chat Words" text: comma-separated words or phrases, as [BotChat.normalizeWords] limits them. */
	fun parseChatWords(text: String?): List<String> = BotChat.normalizeWords(text.orEmpty().split(','))

	fun normalizeChatWords(text: String?): String = parseChatWords(text).joinToString(", ")

	internal fun sound(id: String, volume: Float, pitch: Float): BotFailsafeAlert.Sound =
		BotFailsafeAlert.Sound(id, soundVolume(volume), soundPitch(pitch))

	/** A stored sound volume in `0.0..2.0`; not a number: [fallback]. */
	fun soundVolume(value: Float, fallback: Float = 1.0f): Float = value.takeIf(Float::isFinite)?.coerceIn(0.0f, 2.0f) ?: fallback

	/** A stored sound pitch in `0.1..2.0`; not a number: 1. */
	fun soundPitch(value: Float): Float = value.takeIf(Float::isFinite)?.coerceIn(0.1f, 2.0f) ?: 1.0f
}
