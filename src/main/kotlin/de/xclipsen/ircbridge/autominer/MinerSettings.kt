package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.SoundCatalog
import de.xclipsen.ircbridge.automation.safety.BotFailsafeAlert
import kotlin.reflect.KMutableProperty1

/** The config fields of a sound (its id, volume and pitch); a volume that is no number becomes [volumeFallback]. */
internal class SoundFields(
	val id: KMutableProperty1<BridgeConfig, String>,
	val volume: KMutableProperty1<BridgeConfig, Float>,
	val pitch: KMutableProperty1<BridgeConfig, Float>,
	private val volumeFallback: Float = 1.0f,
) {
	fun read(config: BridgeConfig): BotFailsafeAlert.Sound = AutoMinerOptions.sound(id.get(config), volume.get(config), pitch.get(config))

	fun normalize(config: BridgeConfig) {
		id.set(config, SoundCatalog.normalizeSoundId(id.get(config)))
		volume.set(config, AutoMinerOptions.soundVolume(volume.get(config), volumeFallback))
		pitch.set(config, AutoMinerOptions.soundPitch(pitch.get(config)))
	}
}

/** The config fields every mining module has of its own, for its [MinerSettings] and its rows in the ClickGUI. */
internal class MinerFields(
	val moduleEnabled: KMutableProperty1<BridgeConfig, Boolean>,
	val variationPercent: KMutableProperty1<BridgeConfig, Int>,
	val lookSpeedPercent: KMutableProperty1<BridgeConfig, Int>,
	val idleTimeoutSeconds: KMutableProperty1<BridgeConfig, Int>,
	val maxRuntimeMinutes: KMutableProperty1<BridgeConfig, Int>,
	val failsafeRotation: KMutableProperty1<BridgeConfig, Boolean>,
	val failsafeStaffChat: KMutableProperty1<BridgeConfig, Boolean>,
	val failsafeNameMention: KMutableProperty1<BridgeConfig, Boolean>,
	val failsafeChatWords: KMutableProperty1<BridgeConfig, String>,
	val failsafeLowHealth: KMutableProperty1<BridgeConfig, Boolean>,
	val failsafeAlert: KMutableProperty1<BridgeConfig, Boolean>,
	val failsafeSound: SoundFields,
	val statusHud: KMutableProperty1<BridgeConfig, Boolean>,
)

/**
 * The settings the shared mining engine ([AutoMinerBot]) reads from the module that runs it: how it looks and picks,
 * when it gives up, its Max Runtime, failsafes and status HUD. Each module keeps its own copy ([AutoMinerOptions.engine],
 * [CommissionMacroOptions.engine], [RouteMinerOptions.engine]), filled from its own config [fields] by [apply]; the engine
 * only reads the one of the module that started the run. The ranges are the Auto Miner's ([AutoMinerOptions]).
 */
class MinerSettings internal constructor(
	/** The module's name: chat prefix, HUD title, failsafe and log label. */
	val label: String,
	/** Where the module's config has these settings, for the ClickGUI as well. */
	internal val fields: MinerFields,
) {
	@Volatile
	var moduleEnabled = false

	/** 0..1, how far a pick may stray from the best block. */
	@Volatile
	var variation = AutoMinerOptions.DEFAULT_VARIATION_PERCENT / 100.0

	/** Factor on the camera turn speed, 0.5..1.5. */
	@Volatile
	var lookSpeed = 1.0

	@Volatile
	var idleTimeoutSeconds = AutoMinerOptions.DEFAULT_IDLE_TIMEOUT_SECONDS

	@Volatile
	var maxRuntimeMinutes = 0

	@Volatile
	var forcedRotation = true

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
	internal var failsafeSound = BotFailsafeAlert.Sound(AutoMinerOptions.DEFAULT_FAILSAFE_SOUND_ID, 1.0f, 1.0f)

	@Volatile
	var statusHud = true

	internal fun apply(config: BridgeConfig) {
		moduleEnabled = fields.moduleEnabled.get(config)
		variation = fields.variationPercent.get(config).coerceIn(0, AutoMinerOptions.MAX_VARIATION_PERCENT) / 100.0
		lookSpeed = fields.lookSpeedPercent.get(config).coerceIn(AutoMinerOptions.MIN_LOOK_SPEED_PERCENT, AutoMinerOptions.MAX_LOOK_SPEED_PERCENT) / 100.0
		idleTimeoutSeconds = fields.idleTimeoutSeconds.get(config).coerceIn(AutoMinerOptions.MIN_IDLE_TIMEOUT_SECONDS, AutoMinerOptions.MAX_IDLE_TIMEOUT_SECONDS)
		maxRuntimeMinutes = fields.maxRuntimeMinutes.get(config).coerceIn(0, AutoMinerOptions.MAX_RUNTIME_LIMIT_MINUTES)
		forcedRotation = fields.failsafeRotation.get(config)
		staffChat = fields.failsafeStaffChat.get(config)
		nameMention = fields.failsafeNameMention.get(config)
		chatWords = AutoMinerOptions.parseChatWords(fields.failsafeChatWords.get(config))
		lowHealth = fields.failsafeLowHealth.get(config)
		failsafeAlert = fields.failsafeAlert.get(config)
		failsafeSound = fields.failsafeSound.read(config)
		statusHud = fields.statusHud.get(config)
	}

	/** Brings the stored fields into range (config load and the ClickGUI's save). */
	internal fun normalize(config: BridgeConfig) {
		fields.variationPercent.set(config, fields.variationPercent.get(config).coerceIn(0, AutoMinerOptions.MAX_VARIATION_PERCENT))
		fields.lookSpeedPercent.set(
			config, fields.lookSpeedPercent.get(config).coerceIn(AutoMinerOptions.MIN_LOOK_SPEED_PERCENT, AutoMinerOptions.MAX_LOOK_SPEED_PERCENT),
		)
		fields.idleTimeoutSeconds.set(
			config, fields.idleTimeoutSeconds.get(config).coerceIn(AutoMinerOptions.MIN_IDLE_TIMEOUT_SECONDS, AutoMinerOptions.MAX_IDLE_TIMEOUT_SECONDS),
		)
		fields.maxRuntimeMinutes.set(config, fields.maxRuntimeMinutes.get(config).coerceIn(0, AutoMinerOptions.MAX_RUNTIME_LIMIT_MINUTES))
		fields.failsafeChatWords.set(config, AutoMinerOptions.normalizeChatWords(fields.failsafeChatWords.get(config)))
		fields.failsafeSound.normalize(config)
	}

	/** The configured failsafe sound for the engine's [BotFailsafeAlert], or null while Failsafe Alert is off. */
	internal fun failsafeAlertSound(): BotFailsafeAlert.Sound? = if (failsafeAlert) failsafeSound else null
}
