package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.SoundCatalog
import de.xclipsen.ircbridge.automation.safety.BotChat
import de.xclipsen.ircbridge.automation.safety.BotFailsafe
import de.xclipsen.ircbridge.automation.safety.BotFailsafeAlert
import java.util.Locale

/**
 * Runtime options of the Auto Miner. The Auto Miner module's settings (BridgeConfig) are copied in here whenever the
 * config is loaded or saved ([apply]); the bot only reads these values. The pure conversions and normalisations below
 * are shared with `BridgeConfigManager.normalized()` and unit-tested.
 */
object AutoMinerOptions {
	@Volatile
	var moduleEnabled = false

	/** The Preset ([PRESETS]): Custom uses the manual settings below, Mineshaft and Commissions override them. */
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

	/** 0..1, how far a pick may stray from the best block. */
	@Volatile
	var variation = DEFAULT_VARIATION_PERCENT / 100.0

	/** Factor on the camera turn speed, 0.5..1.5. */
	@Volatile
	var lookSpeed = 1.0

	@Volatile
	var idleTimeoutSeconds = DEFAULT_IDLE_TIMEOUT_SECONDS

	@Volatile
	var useAbility = true

	/** Commissions preset, Glacite Tunnels only: walk to the next spot of the commission's ore ([de.xclipsen.ircbridge.autominer.walk.CommissionWalker]). */
	@Volatile
	var walkToOre = true
	/** Claim finished commissions with the Royal Pigeon from the hotbar ([AutoMinerClaimTrip]). */
	@Volatile
	var pigeonClaim = true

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

	@Volatile
	var maxRuntimeMinutes = 0

	@Volatile
	var forcedRotation = true
	/** Blocks around the player that another player must not enter; 0 = off. */
	@Volatile
	var playerRadius = BotFailsafe.DEFAULT_NEARBY_PLAYER_RADIUS
	@Volatile
	var staffChat = true
	@Volatile
	var nameMention = true
	@Volatile
	var chatWords: List<String> = emptyList()
	@Volatile
	var lowHealth = true

	@Volatile
	var failsafeAlert = true
	@Volatile
	internal var failsafeSound = BotFailsafeAlert.Sound(DEFAULT_FAILSAFE_SOUND_ID, 1.0f, 1.0f)

	@Volatile
	var statusHud = true

	const val MODE_BEST = "best"
	const val MODE_FASTEST = "fastest"
	val MODES = listOf(MODE_BEST, MODE_FASTEST)

	const val PRESET_CUSTOM = "custom"
	const val PRESET_MINESHAFT = "mineshaft"
	const val PRESET_COMMISSIONS = "commissions"
	val PRESETS = listOf(PRESET_CUSTOM, PRESET_MINESHAFT, PRESET_COMMISSIONS)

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
		moduleEnabled = config.autoMinerModuleEnabled
		preset = normalizePreset(config.autoMinerPreset)
		fastest = normalizeMode(config.autoMinerMode) == MODE_FASTEST
		families = AutoMinerTargets.families(AutoMinerTargets.normalize(config.autoMinerTargets))
		blockIds = parseBlockIds(config.autoMinerBlockIds).toSet()
		variation = config.autoMinerVariationPercent.coerceIn(0, MAX_VARIATION_PERCENT) / 100.0
		lookSpeed = config.autoMinerLookSpeedPercent.coerceIn(MIN_LOOK_SPEED_PERCENT, MAX_LOOK_SPEED_PERCENT) / 100.0
		idleTimeoutSeconds = config.autoMinerIdleTimeoutSeconds.coerceIn(MIN_IDLE_TIMEOUT_SECONDS, MAX_IDLE_TIMEOUT_SECONDS)
		useAbility = config.autoMinerUseAbility
		walkToOre = config.autoMinerWalkToOre
		pigeonClaim = config.autoMinerPigeonClaim
		gourmandFastest = normalizeMode(config.autoMinerGourmandMode) == MODE_FASTEST
		gourmandAlert = config.autoMinerGourmandAlertEnabled
		gourmandSound = sound(config.autoMinerGourmandAlertSoundId, config.autoMinerGourmandAlertSoundVolume, config.autoMinerGourmandAlertSoundPitch)
		mineshaftHunting = config.autoMinerMineshaftHunting
		wishedShaft = normalizeWishedShaft(config.autoMinerWishedShaft).ifEmpty { null }
		portalSound = sound(config.autoMinerPortalAlertSoundId, config.autoMinerPortalAlertSoundVolume, config.autoMinerPortalAlertSoundPitch)
		maxRuntimeMinutes = config.autoMinerMaxRuntimeMinutes.coerceIn(0, MAX_RUNTIME_LIMIT_MINUTES)
		forcedRotation = config.autoMinerFailsafeRotation
		playerRadius = if (config.autoMinerFailsafePlayerNearby) {
			config.autoMinerFailsafePlayerRadius.coerceIn(MIN_PLAYER_RADIUS, MAX_PLAYER_RADIUS).toDouble()
		} else {
			0.0
		}
		staffChat = config.autoMinerFailsafeStaffChat
		nameMention = config.autoMinerFailsafeNameMention
		chatWords = parseChatWords(config.autoMinerFailsafeChatWords)
		lowHealth = config.autoMinerFailsafeLowHealth
		failsafeAlert = config.autoMinerFailsafeAlertEnabled
		failsafeSound = sound(config.autoMinerFailsafeAlertSoundId, config.autoMinerFailsafeAlertSoundVolume, config.autoMinerFailsafeAlertSoundPitch)
		statusHud = config.autoMinerStatusHudEnabled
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
		value.autoMinerGourmandAlertSoundVolume = value.autoMinerGourmandAlertSoundVolume.takeIf(Float::isFinite)?.coerceIn(0.0f, 2.0f) ?: 1.0f
		value.autoMinerGourmandAlertSoundPitch = value.autoMinerGourmandAlertSoundPitch.takeIf(Float::isFinite)?.coerceIn(0.1f, 2.0f) ?: 1.0f
		value.autoMinerPortalAlertSoundId = SoundCatalog.normalizeSoundId(value.autoMinerPortalAlertSoundId)
		value.autoMinerPortalAlertSoundVolume = value.autoMinerPortalAlertSoundVolume.takeIf(Float::isFinite)?.coerceIn(0.0f, 2.0f)
			?: DEFAULT_PORTAL_SOUND_VOLUME
		value.autoMinerPortalAlertSoundPitch = value.autoMinerPortalAlertSoundPitch.takeIf(Float::isFinite)?.coerceIn(0.1f, 2.0f) ?: 1.0f
		value.autoMinerFailsafeAlertSoundId = SoundCatalog.normalizeSoundId(value.autoMinerFailsafeAlertSoundId)
		value.autoMinerFailsafeAlertSoundVolume = value.autoMinerFailsafeAlertSoundVolume.takeIf(Float::isFinite)?.coerceIn(0.0f, 2.0f) ?: 1.0f
		value.autoMinerFailsafeAlertSoundPitch = value.autoMinerFailsafeAlertSoundPitch.takeIf(Float::isFinite)?.coerceIn(0.1f, 2.0f) ?: 1.0f
	}

	/** "best" or "fastest" (any case); anything else is "best". */
	fun normalizeMode(value: String?): String = value?.trim()?.lowercase(Locale.ROOT)?.takeIf { it in MODES } ?: MODE_BEST

	fun modeLabel(mode: String): String = if (mode == MODE_FASTEST) "Fastest" else "Best"

	/** One of [PRESETS] (any case); anything else is Custom, so existing configs keep their manual settings. */
	fun normalizePreset(value: String?): String = value?.trim()?.lowercase(Locale.ROOT)?.takeIf { it in PRESETS } ?: PRESET_CUSTOM

	fun presetLabel(preset: String): String = when (preset) {
		PRESET_MINESHAFT -> "Mineshaft"
		PRESET_COMMISSIONS -> "Commissions"
		else -> "Custom"
	}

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

	private fun sound(id: String, volume: Float, pitch: Float): BotFailsafeAlert.Sound =
		BotFailsafeAlert.Sound(id, volume.takeIf(Float::isFinite)?.coerceIn(0.0f, 2.0f) ?: 1.0f, pitch.takeIf(Float::isFinite)?.coerceIn(0.1f, 2.0f) ?: 1.0f)

	/** The configured failsafe sound for the bot's [BotFailsafeAlert], or null while Failsafe Alert is off. */
	internal fun failsafeAlertSound(): BotFailsafeAlert.Sound? = if (failsafeAlert) failsafeSound else null
}
