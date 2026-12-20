package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.automation.safety.BotFailsafe
import de.xclipsen.ircbridge.automation.safety.BotFailsafeAlert

/**
 * The settings the shared mining engine ([AutoMinerBot]) reads from the module that runs it: how it looks and picks,
 * when it gives up, its Max Runtime, failsafes and status HUD. Each module keeps its own copy ([AutoMinerOptions.engine],
 * [CommissionMacroOptions.engine]), filled from its own config fields by [apply]; the engine only reads the one of the
 * module that started the run. The ranges are the Auto Miner's ([AutoMinerOptions]).
 */
class MinerSettings internal constructor(
	/** The module's name: chat prefix, HUD title, failsafe and log label. */
	val label: String,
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
	internal var failsafeSound = BotFailsafeAlert.Sound(AutoMinerOptions.DEFAULT_FAILSAFE_SOUND_ID, 1.0f, 1.0f)

	@Volatile
	var statusHud = true

	/** The stored fields of one module, as its config has them; ranges are applied here. */
	internal class Stored(
		val moduleEnabled: Boolean,
		val variationPercent: Int,
		val lookSpeedPercent: Int,
		val idleTimeoutSeconds: Int,
		val maxRuntimeMinutes: Int,
		val forcedRotation: Boolean,
		val playerNearby: Boolean,
		val playerRadius: Int,
		val staffChat: Boolean,
		val nameMention: Boolean,
		val chatWords: String,
		val lowHealth: Boolean,
		val failsafeAlert: Boolean,
		val failsafeSoundId: String,
		val failsafeSoundVolume: Float,
		val failsafeSoundPitch: Float,
		val statusHud: Boolean,
	)

	internal fun apply(stored: Stored) {
		moduleEnabled = stored.moduleEnabled
		variation = stored.variationPercent.coerceIn(0, AutoMinerOptions.MAX_VARIATION_PERCENT) / 100.0
		lookSpeed = stored.lookSpeedPercent.coerceIn(AutoMinerOptions.MIN_LOOK_SPEED_PERCENT, AutoMinerOptions.MAX_LOOK_SPEED_PERCENT) / 100.0
		idleTimeoutSeconds = stored.idleTimeoutSeconds.coerceIn(AutoMinerOptions.MIN_IDLE_TIMEOUT_SECONDS, AutoMinerOptions.MAX_IDLE_TIMEOUT_SECONDS)
		maxRuntimeMinutes = stored.maxRuntimeMinutes.coerceIn(0, AutoMinerOptions.MAX_RUNTIME_LIMIT_MINUTES)
		forcedRotation = stored.forcedRotation
		playerRadius = if (stored.playerNearby) {
			stored.playerRadius.coerceIn(AutoMinerOptions.MIN_PLAYER_RADIUS, AutoMinerOptions.MAX_PLAYER_RADIUS).toDouble()
		} else {
			0.0
		}
		staffChat = stored.staffChat
		nameMention = stored.nameMention
		chatWords = AutoMinerOptions.parseChatWords(stored.chatWords)
		lowHealth = stored.lowHealth
		failsafeAlert = stored.failsafeAlert
		failsafeSound = AutoMinerOptions.sound(stored.failsafeSoundId, stored.failsafeSoundVolume, stored.failsafeSoundPitch)
		statusHud = stored.statusHud
	}

	/** The configured failsafe sound for the engine's [BotFailsafeAlert], or null while Failsafe Alert is off. */
	internal fun failsafeAlertSound(): BotFailsafeAlert.Sound? = if (failsafeAlert) failsafeSound else null
}
