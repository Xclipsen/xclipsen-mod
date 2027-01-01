package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.autominer.AutoMinerAbilityTiming
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max

object PickaxeAbilityCooldownFeature {
	const val DEFAULT_ALERT_TEXT = "%ability% is ready!"

	@Volatile
	private var currentStatus: AbilityStatus? = null

	@Volatile
	private var currentAlertText: String = ""

	@Volatile
	private var alertVisibleUntil: Long = 0L

	private var trackedStatus: TrackedAbilityStatus? = null
	private var tickCounter = 0
	private var pendingReadyAlertAbility: String? = null
	// The tab list keeps saying "Available" for a few seconds after a use; the chat message is the first sign of it.
	private var usedAbilityName: String? = null
	private var usedAbilityUntilMs = 0L

	/**
	 * Set by a bot that reads [currentStatus] (the Auto Miner's ability use): the tab list is tracked then also with the
	 * module switched off. The module's own alert and HUD stay off with it.
	 */
	@Volatile
	var automationTracking = false

	/** Count of "You used your <Ability> Pickaxe Ability!" lines (client thread): a bot's click counts as used by it. */
	@Volatile
	var usedLines = 0
		private set

	/** Seconds and time of the last "This ability is on cooldown for Ns." (chat or action bar), 0 before the first. */
	@Volatile
	var cooldownLineSeconds = 0.0
		private set

	@Volatile
	var cooldownLineAtMs = 0L
		private set

	fun onTick(client: Minecraft) {
		if (++tickCounter < UPDATE_INTERVAL_TICKS) {
			return
		}
		tickCounter = 0

		val config = XclipsenIrcBridgeClient.instance?.config()
		val moduleEnabled = config?.pickaxeAbilityCooldownModuleEnabled == true
		if (config == null || (!moduleEnabled && !automationTracking)) {
			trackedStatus = null
			currentStatus = null
			clearAlert()
			pendingReadyAlertAbility = null
			return
		}

		if (client.level == null || client.player == null || !LocationTracker.isOnHypixelSkyBlock) {
			trackedStatus = null
			currentStatus = null
			clearAlert()
			pendingReadyAlertAbility = null
			return
		}

		val now = System.currentTimeMillis()
		val nextStatus = updateTrackedStatus(readStatus(client), now)?.let { applyRecentUse(it, now) }
		if (moduleEnabled) handleReadyAlert(client, config, nextStatus)
		currentStatus = nextStatus
	}

	fun onWorldChange() {
		tickCounter = 0
		usedAbilityName = null
		trackedStatus = null
		currentStatus = null
		clearAlert()
		pendingReadyAlertAbility = null
	}

	fun currentStatus(): AbilityStatus? {
		val now = System.currentTimeMillis()
		val tracked = trackedStatus
		val status = if (tracked != null) tracked.toDisplayStatus(now) else currentStatus
		return status?.let { applyRecentUse(it, now) }
	}

	/** Milliseconds until the ability is ready (0 once it is), or null without a countdown to go by. */
	fun readyInMs(now: Long = System.currentTimeMillis()): Long? {
		val status = currentStatus() ?: return null
		if (status.ready) return 0L
		val readyAt = trackedStatus?.readyAtMs ?: return null
		return (readyAt - now).coerceAtLeast(1L)
	}

	/** A pickaxe ability line Hypixel sends ([parseLine]). */
	sealed interface AbilityLine {
		/** "You used your <Ability> Pickaxe Ability!" */
		data class Used(val ability: String) : AbilityLine

		/** "<Ability> is now available!": the server's own word that the cooldown is over. */
		data class Available(val ability: String) : AbilityLine

		/** "This ability is on cooldown for Ns." after a use too early; also in the action bar. */
		data class OnCooldown(val seconds: Double) : AbilityLine
	}

	/**
	 * The ability line in [raw] (legacy colour codes allowed), or null. The used and available lines are whole chat
	 * lines; the cooldown line may sit among other action-bar text ([overlay]).
	 */
	internal fun parseLine(raw: String, overlay: Boolean = false): AbilityLine? {
		val text = stripFormatting(raw).take(MAX_MESSAGE_LENGTH)
		COOLDOWN_LINE_PATTERN.find(text)?.let { match ->
			return match.groupValues[1].toDoubleOrNull()?.let { AbilityLine.OnCooldown(it) }
		}
		if (overlay) return null
		USED_ABILITY_PATTERN.matchEntire(text)?.let { match ->
			return abilityName(match.groupValues[1])?.let { AbilityLine.Used(it) }
		}
		AVAILABLE_PATTERN.matchEntire(text)?.let { match ->
			return abilityName(match.groupValues[1])?.let { AbilityLine.Available(it) }
		}
		return null
	}

	private fun abilityName(text: String): String? = ABILITY_NAMES.firstOrNull { it.equals(text.trim(), ignoreCase = true) }

	/**
	 * "You used your Pickobulus Pickaxe Ability!" ends the ready state right away; "Pickobulus is now available!" makes
	 * it ready at once (the tab list's countdown shows whole seconds and runs up to a second early, so its predicted
	 * ready is not [AbilityStatus.confirmed]); "This ability is on cooldown for Ns." shortly after that predicted ready puts
	 * the countdown back to N s.
	 */
	fun onIncomingGameMessage(message: Component, overlay: Boolean) {
		val line = parseLine(message.string, overlay) ?: return
		Minecraft.getInstance().execute {
			val now = System.currentTimeMillis()
			when (line) {
				is AbilityLine.Used -> {
					MiningSpreadFeature.onAbilityUsed(line.ability)
					usedLines++
					if (XclipsenIrcBridgeClient.instance?.config()?.pickaxeAbilityCooldownModuleEnabled != true && !automationTracking) return@execute
					usedAbilityName = line.ability
					usedAbilityUntilMs = now + USED_ABILITY_GRACE_MS
					clearAlert()
					PickobulusHelperFeature.onAbilityUsed(line.ability)
				}
				is AbilityLine.Available -> {
					// Keeps the tab's text, so a tab list still showing the last second does not undo it.
					val tracked = trackedStatus
					val readyAt = tracked?.readyAtMs
					if (tracked != null && readyAt != null && tracked.name.equals(line.ability, ignoreCase = true)) {
						trackedStatus = tracked.copy(readyAtMs = minOf(readyAt, now), confirmed = true)
					}
				}
				is AbilityLine.OnCooldown -> {
					cooldownLineSeconds = line.seconds
					cooldownLineAtMs = now
					// Other items share the line: only a short answer right after the countdown's own early end counts.
					val tracked = trackedStatus
					val readyAt = tracked?.readyAtMs
					if (tracked != null && readyAt != null && !tracked.confirmed && readyAt <= now && now - readyAt <= COOLDOWN_CORRECTION_WINDOW_MS &&
						line.seconds <= MAX_COOLDOWN_CORRECTION_S
					) {
						trackedStatus = tracked.copy(readyAtMs = now + (line.seconds * 1000.0).toLong())
					}
				}
			}
		}
	}

	/** Shows a just-used ability as on cooldown until the tab list catches up with its real timer. */
	private fun applyRecentUse(status: AbilityStatus, now: Long): AbilityStatus {
		val used = usedAbilityName ?: return status
		if (now >= usedAbilityUntilMs || !status.name.equals(used, ignoreCase = true)) {
			if (now >= usedAbilityUntilMs) usedAbilityName = null
			return status
		}
		if (!status.ready) {
			usedAbilityName = null
			return status
		}
		return AbilityStatus(status.name, "Used", ready = false)
	}

	fun shouldRender(config: BridgeConfig): Boolean {
		val status = currentStatus() ?: return false
		return !status.ready || config.pickaxeAbilityCooldownShowReady
	}

	fun statusLine(): String {
		val ability = currentStatus()?.let { "${it.name}: ${it.stateText}" } ?: "No mining ability detected"
		return "$ability, ${MineshaftAbilityBlock.statusLine()}"
	}

	fun exampleStatus(): AbilityStatus = AbilityStatus("Pickobulus", "12s", ready = false)

	fun playAlertPreview(config: BridgeConfig) {
		playAlertSound(config)
		val previewText = renderAlertText(config.pickaxeAbilityCooldownAlertText, exampleStatus())
		if (previewText.isNotBlank()) {
			showAlert(previewText)
		}
	}

	private fun readStatus(client: Minecraft): ServerAbilityStatus? {
		val playerList = client.connection?.onlinePlayers ?: return null
		for (entry in playerList) {
			val raw = entry.tabListDisplayName?.string ?: continue
			val line = stripFormatting(raw)
			if (line.isBlank()) {
				continue
			}

			for (abilityName in ABILITY_NAMES) {
				val prefix = "$abilityName: "
				if (!line.startsWith(prefix, ignoreCase = true)) {
					continue
				}

				val stateText = line.substring(prefix.length).trim()
				if (!STATE_PATTERN.matches(stateText)) {
					continue
				}

				val normalizedState = normalizeState(stateText)
				return ServerAbilityStatus(
					name = abilityName,
					stateText = normalizedState,
					ready = isReadyState(stateText),
					remainingMs = parseRemainingMs(normalizedState),
				)
			}
		}

		return null
	}

	private fun updateTrackedStatus(serverStatus: ServerAbilityStatus?, now: Long): AbilityStatus? {
		if (serverStatus == null) {
			trackedStatus = null
			return null
		}

		val currentTracked = trackedStatus
		trackedStatus = when {
			currentTracked == null || !currentTracked.name.equals(serverStatus.name, ignoreCase = true) ->
				createTrackedStatus(serverStatus, now)
			serverStatus.ready ->
				TrackedAbilityStatus(serverStatus.name, serverStatus.stateText, null)
			// The chat said available while the tab list still counts its last seconds down.
			currentTracked.confirmed && (serverStatus.remainingMs ?: Long.MAX_VALUE) <= CONFIRMED_TAB_LAG_MS -> currentTracked
			currentTracked.serverStateText != serverStatus.stateText ->
				createTrackedStatus(serverStatus, now)
			else -> currentTracked
		}

		return trackedStatus?.toDisplayStatus(now)
	}

	private fun createTrackedStatus(serverStatus: ServerAbilityStatus, now: Long): TrackedAbilityStatus {
		return if (serverStatus.ready) {
			TrackedAbilityStatus(serverStatus.name, serverStatus.stateText, null)
		} else {
			TrackedAbilityStatus(
				name = serverStatus.name,
				serverStateText = serverStatus.stateText,
				readyAtMs = serverStatus.remainingMs?.let { now + it },
			)
		}
	}

	private fun handleReadyAlert(client: Minecraft, config: BridgeConfig, nextStatus: AbilityStatus?) {
		when {
			nextStatus == null -> return
			!nextStatus.ready -> {
				pendingReadyAlertAbility = nextStatus.name
			}
			// The countdown ends up to a second early; the alert waits for Hypixel's word or until it must be true.
			!AutoMinerAbilityTiming.mayUse(nextStatus.ready, nextStatus.confirmed, nextStatus.readySinceMs, System.currentTimeMillis()) -> return
			pendingReadyAlertAbility.equals(nextStatus.name, ignoreCase = true) -> {
				pendingReadyAlertAbility = null
				if (config.pickaxeAbilityCooldownAlertEnabled) {
					triggerReadyAlert(client, config, nextStatus)
				}
			}
		}
	}

	private fun triggerReadyAlert(client: Minecraft, config: BridgeConfig, status: AbilityStatus) {
		playAlertSound(config)
		val renderedText = renderAlertText(config.pickaxeAbilityCooldownAlertText, status)
		if (renderedText.isNotBlank()) {
			showAlert(renderedText)
		}
	}

	private fun showAlert(text: String) {
		currentAlertText = text
		alertVisibleUntil = System.currentTimeMillis() + ALERT_VISIBLE_MS
	}

	private fun clearAlert() {
		currentAlertText = ""
		alertVisibleUntil = 0L
	}

	private fun playAlertSound(config: BridgeConfig) {
		SoundCatalog.playMaster(
			config.pickaxeAbilityCooldownAlertSoundId,
			config.pickaxeAbilityCooldownAlertSoundPitch.coerceIn(0.1f, 2.0f),
			config.pickaxeAbilityCooldownAlertSoundVolume.coerceIn(0.0f, 2.0f),
		)
	}

	private fun renderAlertText(template: String, status: AbilityStatus): String {
		return translateAmpersandFormatting(
			TextFormatter.apply(
			template,
			"%ability%", status.name,
			"%status%", status.stateText,
			).trim(),
		)
	}

	private fun translateAmpersandFormatting(input: String): String {
		if (!input.contains('&')) {
			return input
		}

		val builder = StringBuilder(input.length)
		var index = 0
		while (index < input.length) {
			val current = input[index]
			if (current == '&' && index + 1 < input.length && FORMATTING_CODE_PATTERN.matches(input[index + 1].toString())) {
				builder.append('§').append(input[index + 1].lowercaseChar())
				index += 2
				continue
			}
			builder.append(current)
			index++
		}
		return builder.toString()
	}

	fun shouldDrawAlert(config: BridgeConfig): Boolean {
		return config.pickaxeAbilityCooldownModuleEnabled &&
			config.pickaxeAbilityCooldownAlertEnabled &&
			currentAlertText.isNotBlank() &&
			System.currentTimeMillis() <= alertVisibleUntil
	}

	fun currentAlertText(): String = currentAlertText

	private fun normalizeState(stateText: String): String {
		val normalized = stateText.trim()
		return when {
			normalized.equals("available", ignoreCase = true) -> "Available"
			normalized.equals("ready", ignoreCase = true) -> "Ready"
			else -> normalized
		}
	}

	private fun isReadyState(stateText: String): Boolean {
		return stateText.equals("available", ignoreCase = true) || stateText.equals("ready", ignoreCase = true)
	}

	private fun stripFormatting(input: String): String {
		var result = input
		if (result.contains('§')) {
			val builder = StringBuilder(result.length)
			var skip = false
			for (character in result) {
				if (skip) {
					skip = false
					continue
				}
				if (character == '§') {
					skip = true
					continue
				}
				builder.append(character)
			}
			result = builder.toString()
		}

		result = AMPERSAND_PATTERN.replace(result, "")
		return result.replace('\r', ' ').replace('\n', ' ').replace(WHITESPACE_PATTERN, " ").trim()
	}

	data class AbilityStatus(
		val name: String,
		val stateText: String,
		val ready: Boolean,
		/** Ready by the server's word (the tab list's "Available" or the chat line), not only by the countdown. */
		val confirmed: Boolean = true,
		/** When a predicted ready began (the countdown's end), 0 when [confirmed]. */
		val readySinceMs: Long = 0L,
	)

	private data class ServerAbilityStatus(
		val name: String,
		val stateText: String,
		val ready: Boolean,
		val remainingMs: Long?,
	)

	private data class TrackedAbilityStatus(
		val name: String,
		val serverStateText: String,
		val readyAtMs: Long?,
		/** The chat's "is now available!" came before the tab list caught up. */
		val confirmed: Boolean = false,
	) {
		fun toDisplayStatus(now: Long): AbilityStatus {
			if (readyAtMs == null) {
				return AbilityStatus(name, serverStateText, ready = true)
			}

			val remainingMs = readyAtMs - now
			return if (remainingMs <= 0L) {
				AbilityStatus(name, "Ready", ready = true, confirmed = confirmed, readySinceMs = if (confirmed) 0L else readyAtMs)
			} else {
				AbilityStatus(name, formatRemainingMs(remainingMs), ready = false)
			}
		}
	}

	private fun parseRemainingMs(stateText: String): Long? {
		if (isReadyState(stateText)) {
			return 0L
		}

		var totalMs = 0L
		for (part in stateText.split(' ')) {
			if (part.isBlank()) {
				continue
			}

			when {
				part.endsWith("h", ignoreCase = true) -> {
					val hours = part.dropLast(1).toLongOrNull() ?: return null
					totalMs += hours * 3_600_000L
				}
				part.endsWith("m", ignoreCase = true) -> {
					val minutes = part.dropLast(1).toLongOrNull() ?: return null
					totalMs += minutes * 60_000L
				}
				part.endsWith("s", ignoreCase = true) -> {
					val seconds = part.dropLast(1).toDoubleOrNull() ?: return null
					totalMs += (seconds * 1000.0).toLong()
				}
				else -> return null
			}
		}

		return totalMs.takeIf { it >= 0L }
	}

	private fun formatRemainingMs(remainingMs: Long): String {
		val safeRemainingMs = remainingMs.coerceAtLeast(0L)
		val hours = safeRemainingMs / 3_600_000L
		val minutes = (safeRemainingMs % 3_600_000L) / 60_000L
		val secondsRemainderMs = safeRemainingMs % 60_000L
		if (hours > 0L) {
			val seconds = ceil((secondsRemainderMs / 1000.0)).toLong().coerceAtMost(59L)
			return buildString {
				append(hours).append('h')
				if (minutes > 0L || seconds > 0L) append(' ').append(minutes).append('m')
				if (seconds > 0L) append(' ').append(seconds).append('s')
			}
		}
		if (minutes > 0L) {
			val seconds = ceil((secondsRemainderMs / 1000.0)).toLong().coerceAtMost(59L)
			return if (seconds > 0L) "${minutes}m ${seconds}s" else "${minutes}m"
		}

		val seconds = safeRemainingMs / 1000.0
		return if (seconds >= 10.0) {
			"${ceil(seconds).toInt()}s"
		} else {
			String.format(Locale.ROOT, "%.1fs", ceil(seconds * 10.0) / 10.0)
		}
	}

	private const val UPDATE_INTERVAL_TICKS = 5
	private const val USED_ABILITY_GRACE_MS = 5_000L
	/** An "on cooldown" line corrects the countdown only this soon after its predicted ready, and only this short. */
	private const val COOLDOWN_CORRECTION_WINDOW_MS = 5_000L
	private const val MAX_COOLDOWN_CORRECTION_S = 5.0
	/** A tab countdown this short still lags behind the chat's "is now available!". */
	private const val CONFIRMED_TAB_LAG_MS = 2_000L
	private const val MAX_MESSAGE_LENGTH = 256
	private val USED_ABILITY_PATTERN = Regex("(?i)You used your (.+?) Pickaxe Ability!")
	private val AVAILABLE_PATTERN = Regex("(?i)(.{3,40}?) is now available!")
	private val COOLDOWN_LINE_PATTERN = Regex("(?i)This ability is on cooldown for (\\d{1,4}(?:\\.\\d{1,2})?)s\\.?")
	private val AMPERSAND_PATTERN = Regex("(?i)&[0-9A-FK-OR]")
	private val FORMATTING_CODE_PATTERN = Regex("(?i)[0-9A-FK-OR]")
	private val WHITESPACE_PATTERN = Regex("\\s+")
	private val STATE_PATTERN = Regex("(?i)^(available|ready|\\d+h(?: \\d+m)?(?: \\d+(?:\\.\\d+)?s)?|\\d+m(?: \\d+(?:\\.\\d+)?s)?|\\d+(?:\\.\\d+)?s)$")
	private val ABILITY_NAMES = listOf(
		"Pickobulus",
		"Mining Speed Boost",
		"Vein Seeker",
		"Maniac Miner",
		"Front Loaded",
		"Gemstone Infusion",
		"Tunnel Vision",
		"Sheer Force",
		"Tactical Destruction",
	)

	private const val ALERT_VISIBLE_MS = 2_800L
}

object PickaxeAbilityCooldownHudElement : XclipsenHudElement(
	id = "pickaxe_ability_cooldown",
	displayName = "Pickaxe Ability Cooldown",
) {
	override fun isEnabled(config: BridgeConfig): Boolean = config.pickaxeAbilityCooldownModuleEnabled

	override fun shouldDraw(config: BridgeConfig): Boolean = isEnabled(config) && PickaxeAbilityCooldownFeature.shouldRender(config)

	override fun defaultX(context: GuiGraphicsExtractor): Float = 20f

	override fun defaultY(context: GuiGraphicsExtractor): Float = 80f

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> {
		val status = if (example) PickaxeAbilityCooldownFeature.exampleStatus() else PickaxeAbilityCooldownFeature.currentStatus()
			?: return 96f to 26f
		val client = Minecraft.getInstance()
		val textRenderer = client.font
		val config = XclipsenIrcBridgeClient.instance?.config() ?: BridgeConfig()
		val value = status.stateText
		val hasPrediction = config.pickobulusHelperModuleEnabled && status.name.equals("Pickobulus", ignoreCase = true)
		val predictedCount = when {
			!hasPrediction -> 0
			example -> EXAMPLE_PREDICTED_BLOCKS
			else -> PickobulusHelperFeature.predictedBlockCount()
		}
		if (
			textRenderer !== cachedFont ||
			status.name != cachedName ||
			value != cachedValue ||
			hasPrediction != cachedHasPrediction ||
			predictedCount != cachedPredictedCount
		) {
			updateLayout(textRenderer, status.name, value, hasPrediction, predictedCount)
		}
		val title = cachedTitle
		val predicted = cachedPredicted
		val valueColor = if (status.ready) READY_TEXT else COOLDOWN_TEXT

		context.text(textRenderer, title, PADDING_X, PADDING_Y, LABEL_TEXT, true)
		context.text(textRenderer, value, PADDING_X, PADDING_Y + textRenderer.lineHeight + LINE_GAP, valueColor, true)
		if (predicted != null) {
			context.text(textRenderer, predicted, PADDING_X, PADDING_Y + (2 * (textRenderer.lineHeight + LINE_GAP)), PREDICTED_TEXT, true)
		}

		return cachedSize
	}

	private fun updateLayout(textRenderer: Font, name: String, value: String, hasPrediction: Boolean, predictedCount: Int) {
		val title = name.uppercase(Locale.ROOT)
		val predicted = if (hasPrediction) "Predicted: $predictedCount" else null
		val contentWidth = listOfNotNull(title, value, predicted).maxOf(textRenderer::width)
		val boxWidth = max(MIN_WIDTH, contentWidth + (PADDING_X * 2))
		val lineCount = if (predicted == null) 2 else 3
		val boxHeight = PADDING_Y + (lineCount * textRenderer.lineHeight) + ((lineCount - 1) * LINE_GAP) + PADDING_Y
		cachedFont = textRenderer
		cachedName = name
		cachedValue = value
		cachedHasPrediction = hasPrediction
		cachedPredictedCount = predictedCount
		cachedTitle = title
		cachedPredicted = predicted
		cachedSize = boxWidth.toFloat() to boxHeight.toFloat()
	}

	// Layout inputs and results, recomputed only when the drawn strings change.
	private var cachedFont: Font? = null
	private var cachedName: String? = null
	private var cachedValue: String? = null
	private var cachedHasPrediction = false
	private var cachedPredictedCount = 0
	private var cachedTitle = ""
	private var cachedPredicted: String? = null
	private var cachedSize: Tuple<Float, Float> = 0f to 0f

	private const val PADDING_X = 6
	private const val PADDING_Y = 5
	private const val LINE_GAP = 2
	private const val MIN_WIDTH = 90
	private const val EXAMPLE_PREDICTED_BLOCKS = 38
	private const val LABEL_TEXT = 0xFFE8E8E8.toInt()
	private const val READY_TEXT = 0xFF8CF5A9.toInt()
	private const val COOLDOWN_TEXT = 0xFFFFC76B.toInt()
	private const val PREDICTED_TEXT = 0xFF55FFFF.toInt()
}

object PickaxeAbilityReadyAlertHudElement : XclipsenHudElement(
	id = "pickaxe_ability_ready_alert",
	displayName = "Pickaxe Ready Alert",
) {
	override fun isEnabled(config: BridgeConfig): Boolean =
		config.pickaxeAbilityCooldownModuleEnabled && config.pickaxeAbilityCooldownAlertEnabled

	override fun shouldDraw(config: BridgeConfig): Boolean =
		isEnabled(config) && PickaxeAbilityCooldownFeature.shouldDrawAlert(config)

	override fun defaultX(context: GuiGraphicsExtractor): Float {
		return ((context.guiWidth() - DEFAULT_WIDTH) / 2f).coerceAtLeast(4f)
	}

	override fun defaultY(context: GuiGraphicsExtractor): Float {
		return (context.guiHeight() * 0.24f).coerceAtLeast(24f)
	}

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> {
		val client = Minecraft.getInstance()
		val textRenderer = client.font
		val text = if (example) "Pickobulus is ready!" else PickaxeAbilityCooldownFeature.currentAlertText()
		val width = max(DEFAULT_WIDTH, textRenderer.width(text) + (PADDING_X * 2))
		val height = PADDING_Y + textRenderer.lineHeight + PADDING_Y

		context.text(textRenderer, text, (width - textRenderer.width(text)) / 2, PADDING_Y, TEXT_COLOR, true)
		return width.toFloat() to height.toFloat()
	}

	private const val DEFAULT_WIDTH = 180
	private const val PADDING_X = 8
	private const val PADDING_Y = 6
	private const val TEXT_COLOR = 0xFFFFFFFF.toInt()
}
