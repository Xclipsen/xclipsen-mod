package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.SoundCatalog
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
	val engine = MinerSettings("Auto Miner")

	val moduleEnabled: Boolean get() = engine.moduleEnabled

	/** The Preset ([PRESETS]): Custom uses the manual settings below, Mineshaft overrides them. */
	@Volatile
	var preset = PRESET_CUSTOM

	/** BEST (Next Block Advisor goal: powder or commissions) or FASTEST (blocks per minute). */
	@Volatile
	var fastest = false

	/** The families of the "Targets" choices ([AutoMinerTargets]). */
	@Volatile
	var families: Set<String> = AutoMinerTargets.families(AutoMinerTargets.DEFAULT_KEYS)

	/** "Custom Blocks": block IDs mined wherever they stand. */
	@Volatile
	var blockIds: Set<String> = emptySet()

	@Volatile
	var useAbility = true

	/** Mode during the Mithril Gourmand: FASTEST by default (Tasty Mithril drops per Mithril block). */
	@Volatile
	var gourmandFastest = true

	@Volatile
	var gourmandAlert = true
	@Volatile
	internal var gourmandSound = BotFailsafeAlert.Sound(DEFAULT_GOURMAND_SOUND_ID, 1.0f, 1.0f)

	@Volatile
	var mineshaftHunting = false

	/** The wished shaft type for Mineshaft hunting, or null for none. */
	@Volatile
	var wishedShaft: String? = null

	@Volatile
	internal var portalSound = BotFailsafeAlert.Sound(DEFAULT_PORTAL_SOUND_ID, DEFAULT_PORTAL_SOUND_VOLUME, 1.0f)

	const val MODE_BEST = "best"
	const val MODE_FASTEST = "fastest"
	val MODES = listOf(MODE_BEST, MODE_FASTEST)

	const val PRESET_CUSTOM = "custom"
	const val PRESET_MINESHAFT = "mineshaft"
	/** The old Commissions preset, now the Commission Macro module: a stored one falls back to Custom ([normalizePreset]). */
	const val LEGACY_PRESET_COMMISSIONS = "commissions"
	val PRESETS = listOf(PRESET_CUSTOM, PRESET_MINESHAFT)

	const val DEFAULT_VARIATION_PERCENT = 30
	const val MAX_VARIATION_PERCENT = 100
	const val MIN_LOOK_SPEED_PERCENT = 50
	const val MAX_LOOK_SPEED_PERCENT = 150
	const val DEFAULT_IDLE_TIMEOUT_SECONDS = 30
	const val MIN_IDLE_TIMEOUT_SECONDS = 10
	const val MAX_IDLE_TIMEOUT_SECONDS = 120
	const val MAX_RUNTIME_LIMIT_MINUTES = 240
	const val MIN_PLAYER_RADIUS = 4
	const val MAX_PLAYER_RADIUS = 32
	const val MAX_BLOCK_IDS = 64
	private const val MAX_BLOCK_ID_LENGTH = 128
	const val DEFAULT_GOURMAND_SOUND_ID = "minecraft:block.note_block.bell"
	const val DEFAULT_PORTAL_SOUND_ID = "minecraft:block.bell.use"
	const val DEFAULT_PORTAL_SOUND_VOLUME = 2.0f
	const val DEFAULT_FAILSAFE_SOUND_ID = "minecraft:block.anvil.land"
	private val BLOCK_ID = Regex("[a-z0-9_.-]+(:[a-z0-9_./-]+)?")

	fun apply(config: BridgeConfig) {
		engine.apply(
			MinerSettings.Stored(
				moduleEnabled = config.autoMinerModuleEnabled,
				variationPercent = config.autoMinerVariationPercent,
				lookSpeedPercent = config.autoMinerLookSpeedPercent,
				idleTimeoutSeconds = config.autoMinerIdleTimeoutSeconds,
				maxRuntimeMinutes = config.autoMinerMaxRuntimeMinutes,
				forcedRotation = config.autoMinerFailsafeRotation,
				playerNearby = config.autoMinerFailsafePlayerNearby,
				playerRadius = config.autoMinerFailsafePlayerRadius,
				staffChat = config.autoMinerFailsafeStaffChat,
				nameMention = config.autoMinerFailsafeNameMention,
				chatWords = config.autoMinerFailsafeChatWords,
				lowHealth = config.autoMinerFailsafeLowHealth,
				failsafeAlert = config.autoMinerFailsafeAlertEnabled,
				failsafeSoundId = config.autoMinerFailsafeAlertSoundId,
				failsafeSoundVolume = config.autoMinerFailsafeAlertSoundVolume,
				failsafeSoundPitch = config.autoMinerFailsafeAlertSoundPitch,
				statusHud = config.autoMinerStatusHudEnabled,
			),
		)
		preset = normalizePreset(config.autoMinerPreset)
		fastest = normalizeMode(config.autoMinerMode) == MODE_FASTEST
		families = AutoMinerTargets.families(AutoMinerTargets.normalize(config.autoMinerTargets))
		blockIds = parseBlockIds(config.autoMinerBlockIds).toSet()
		useAbility = config.autoMinerUseAbility
		gourmandFastest = normalizeMode(config.autoMinerGourmandMode) == MODE_FASTEST
		gourmandAlert = config.autoMinerGourmandAlertEnabled
		gourmandSound = sound(config.autoMinerGourmandAlertSoundId, config.autoMinerGourmandAlertSoundVolume, config.autoMinerGourmandAlertSoundPitch)
		mineshaftHunting = config.autoMinerMineshaftHunting
		wishedShaft = normalizeWishedShaft(config.autoMinerWishedShaft).ifEmpty { null }
		portalSound = sound(config.autoMinerPortalAlertSoundId, config.autoMinerPortalAlertSoundVolume, config.autoMinerPortalAlertSoundPitch)
	}

	/** Brings the Auto Miner's stored settings into range (config load and the ClickGUI's save). */
	fun normalize(value: BridgeConfig) {
		value.autoMinerPreset = normalizePreset(value.autoMinerPreset)
		value.autoMinerMode = normalizeMode(value.autoMinerMode)
		value.autoMinerGourmandMode = normalizeMode(value.autoMinerGourmandMode)
		value.autoMinerTargets = AutoMinerTargets.normalize(value.autoMinerTargets)
		value.autoMinerBlockIds = normalizeBlockIds(value.autoMinerBlockIds)
		value.autoMinerVariationPercent = value.autoMinerVariationPercent.coerceIn(0, MAX_VARIATION_PERCENT)
		value.autoMinerLookSpeedPercent = value.autoMinerLookSpeedPercent
			.coerceIn(MIN_LOOK_SPEED_PERCENT, MAX_LOOK_SPEED_PERCENT)
		value.autoMinerIdleTimeoutSeconds = value.autoMinerIdleTimeoutSeconds
			.coerceIn(MIN_IDLE_TIMEOUT_SECONDS, MAX_IDLE_TIMEOUT_SECONDS)
		value.autoMinerWishedShaft = normalizeWishedShaft(value.autoMinerWishedShaft)
		value.autoMinerMaxRuntimeMinutes = value.autoMinerMaxRuntimeMinutes.coerceIn(0, MAX_RUNTIME_LIMIT_MINUTES)
		value.autoMinerFailsafePlayerRadius = value.autoMinerFailsafePlayerRadius
			.coerceIn(MIN_PLAYER_RADIUS, MAX_PLAYER_RADIUS)
		value.autoMinerFailsafeChatWords = normalizeChatWords(value.autoMinerFailsafeChatWords)
		value.autoMinerGourmandAlertSoundId = SoundCatalog.normalizeSoundId(value.autoMinerGourmandAlertSoundId)
		value.autoMinerGourmandAlertSoundVolume = soundVolume(value.autoMinerGourmandAlertSoundVolume)
		value.autoMinerGourmandAlertSoundPitch = soundPitch(value.autoMinerGourmandAlertSoundPitch)
		value.autoMinerPortalAlertSoundId = SoundCatalog.normalizeSoundId(value.autoMinerPortalAlertSoundId)
		value.autoMinerPortalAlertSoundVolume = soundVolume(value.autoMinerPortalAlertSoundVolume, DEFAULT_PORTAL_SOUND_VOLUME)
		value.autoMinerPortalAlertSoundPitch = soundPitch(value.autoMinerPortalAlertSoundPitch)
		value.autoMinerFailsafeAlertSoundId = SoundCatalog.normalizeSoundId(value.autoMinerFailsafeAlertSoundId)
		value.autoMinerFailsafeAlertSoundVolume = soundVolume(value.autoMinerFailsafeAlertSoundVolume)
		value.autoMinerFailsafeAlertSoundPitch = soundPitch(value.autoMinerFailsafeAlertSoundPitch)
	}

	/** "best" or "fastest" (any case); anything else is "best". */
	fun normalizeMode(value: String?): String = value?.trim()?.lowercase(Locale.ROOT)?.takeIf { it in MODES } ?: MODE_BEST

	fun modeLabel(mode: String): String = if (mode == MODE_FASTEST) "Fastest" else "Best"

	/**
	 * One of [PRESETS] (any case); anything else is Custom, so existing configs keep their manual settings. The old
	 * Commissions preset ([LEGACY_PRESET_COMMISSIONS]) is Custom too: that work is the Commission Macro's now.
	 */
	fun normalizePreset(value: String?): String = value?.trim()?.lowercase(Locale.ROOT)?.takeIf { it in PRESETS } ?: PRESET_CUSTOM

	fun presetLabel(preset: String): String = if (preset == PRESET_MINESHAFT) "Mineshaft" else "Custom"

	/** The settings [AutoMinerPlan] resolves a plan from. */
	internal fun planSettings(): AutoMinerPlan.Settings = AutoMinerPlan.Settings(
		preset = preset, fastest = fastest, families = families, blockIds = blockIds, useAbility = useAbility,
		mineshaftHunting = mineshaftHunting, wishedShaft = wishedShaft, gourmandFastest = gourmandFastest,
	)

	/** Mineshaft hunting is chosen: the Mineshaft preset, or Mineshaft Hunting under Custom. */
	val huntsMineshafts: Boolean
		get() = preset == PRESET_MINESHAFT || (preset == PRESET_CUSTOM && mineshaftHunting)

	/** The wished shaft types ("" = none first): the ore types, then the gemstones, as `AutoMinerScoring` knows them. */
	val SHAFT_CHOICES: List<String> = listOf("") + de.xclipsen.ircbridge.AutoMinerScoring.SHAFT_ORES.sorted() +
		de.xclipsen.ircbridge.AutoMinerScoring.GEMSTONE_COLORS.keys.sorted()

	/** A known wished shaft type in lower case, or "" for none or an unknown one. */
	fun normalizeWishedShaft(value: String?): String = value?.trim()?.lowercase(Locale.ROOT)?.takeIf { it in SHAFT_CHOICES } ?: ""

	fun shaftLabel(value: String): String = if (value.isEmpty()) "None" else value.replaceFirstChar { it.titlecase(Locale.ROOT) }

	/**
	 * Block IDs of the "Custom Blocks" text (commas or spaces between them): lower case, a bare path gets `minecraft:`,
	 * malformed or overlong ones dropped, each once, at most [MAX_BLOCK_IDS].
	 */
	fun parseBlockIds(text: String?): List<String> = text.orEmpty()
		.split(',', ' ', ';', '\n')
		.asSequence()
		.map { it.trim().lowercase(Locale.ROOT) }
		.filter { it.isNotEmpty() && it.length <= MAX_BLOCK_ID_LENGTH && BLOCK_ID.matches(it) }
		.map { if (':' in it) it else "minecraft:$it" }
		.distinct()
		.take(MAX_BLOCK_IDS)
		.toList()

	/** The stored form of the "Custom Blocks" text: [parseBlockIds] joined with ", ". */
	fun normalizeBlockIds(text: String?): String = parseBlockIds(text).joinToString(", ")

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
