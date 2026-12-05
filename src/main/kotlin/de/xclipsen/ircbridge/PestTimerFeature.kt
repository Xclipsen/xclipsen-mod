package de.xclipsen.ircbridge

import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.TextColor

/**
 * SkyHanni-style pest cooldown alert for the own Garden: pings a few seconds before pests can spawn again.
 * The cooldown comes from the user's custom value after each observed spawn, or from the tab list Pests widget.
 */
object PestTimerFeature {
	const val MIN_WARN_SECONDS = 1
	const val MAX_WARN_SECONDS = 30
	/** Hypixel's base pest cooldown is five minutes; every percentage reduction stacks additively on it. */
	const val MAX_COOLDOWN_SECONDS = 300
	/** Lowest reachable cooldown without Finnegan: -55% from gear plus up to -5 s from the Moth shard (2m10s). */
	const val MIN_COOLDOWN_SECONDS = 130
	/** Finnegan's Pest Eradicator perk removes 20% of the five minute base, i.e. always 60 s. */
	const val FINNEGAN_REDUCTION_SECONDS = 60
	const val COOLDOWN_STEP_SECONDS = 5
	/** The slider keeps one fixed scale for both modes so toggling Finnegan visibly moves the knob by 60 s. */
	const val SLIDER_MIN_SECONDS = MIN_COOLDOWN_SECONDS - FINNEGAN_REDUCTION_SECONDS
	const val SLIDER_MAX_SECONDS = MAX_COOLDOWN_SECONDS
	private const val TAB_SCAN_INTERVAL_TICKS = 20
	private const val REPEAT_INTERVAL_TICKS = 20
	private const val MAX_SERVER_MESSAGE_LENGTH = 160
	/** Tab estimates within this distance of the running countdown are treated as the same cooldown. */
	private const val TAB_DRIFT_TOLERANCE_MS = 2_500L
	/** A warning that was missed by more than this (lag, joining late) is skipped instead of firing late. */
	private const val LATE_WARNING_TOLERANCE_MS = 2_000L
	private const val SAME_CYCLE_WINDOW_MS = 30_000L
	/** Spawn gaps longer than this are treated as AFK time and left out of the average. */
	private const val MAX_AVERAGE_INTERVAL_MS = 10 * 60_000L
	private const val MAX_AVERAGE_SAMPLES = 20
	/** Vanilla title timings in ticks; the countdown is refreshed every second, so it stays up without flickering. */
	private const val TITLE_FADE_IN_TICKS = 0
	private const val COUNTDOWN_TITLE_STAY_TICKS = 30
	private const val SPAWN_TITLE_STAY_TICKS = 50
	private const val TITLE_FADE_OUT_TICKS = 10

	/** Red marks the swap deadline and gold the spawn itself, like Hypixel's urgent and pest messages. */
	private val swapTitle: Component = Component.literal("PEST SWAP").withStyle(ChatFormatting.RED, ChatFormatting.BOLD)
	private val spawnTitle: Component = Component.literal("PESTS!").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD)

	// Hypixel puts a pest glyph between the count and "Pest", so allow a few non-word characters there.
	private val spawnPattern = Regex("^[A-Z]+! (?<count>A|\\d{1,2})\\W{0,4}Pests? (?:has appeared|have spawned) in (?<location>Plot - [^!]{1,24}|The Barn)!$")
	private val equippedPattern = Regex("^You equipped .{1,48}!$")
	private val offlineSpawnPattern = Regex("^[A-Z]+! While you were offline,\\W{0,4}Pests? spawned in Plots? [^!]{1,80}!$")
	private val tabCooldownPattern = Regex("^Cooldown: (?:(?<minutes>\\d{1,2})m)? ?(?:(?<seconds>\\d{1,2})s)?$")
	private val tabReadyPattern = Regex("^Cooldown: (?:READY|MAX PESTS)$")

	private var lastSpawnAtMs = 0L
	private var tabCooldownEndMs = 0L
	private var tabReady = false
	private var tabMaxPests = false
	private val spawnIntervalsMs = ArrayDeque<Long>()
	private var warnedEndMs = 0L
	private var repeating = false
	/** Cooldown end of the warning whose countdown title is on screen; 0 while no countdown runs. */
	private var countdownEndMs = 0L
	private var countdownShownSeconds = -1L
	private var ticks = 0
	private var lastEvent = "none"

	fun minCooldownSeconds(finnegan: Boolean): Int = if (finnegan) MIN_COOLDOWN_SECONDS - FINNEGAN_REDUCTION_SECONDS else MIN_COOLDOWN_SECONDS

	fun maxCooldownSeconds(finnegan: Boolean): Int = if (finnegan) MAX_COOLDOWN_SECONDS - FINNEGAN_REDUCTION_SECONDS else MAX_COOLDOWN_SECONDS

	fun normalizeCooldownSeconds(value: Int, finnegan: Boolean): Int {
		val min = minCooldownSeconds(finnegan)
		val stepped = (value.coerceIn(min, maxCooldownSeconds(finnegan)) / COOLDOWN_STEP_SECONDS) * COOLDOWN_STEP_SECONDS
		return stepped.coerceAtLeast(min)
	}

	/** Toggling Finnegan shifts the cooldown by the perk's fixed 60 s so the slider keeps matching the same gear. */
	fun cooldownAfterFinneganToggle(value: Int, finnegan: Boolean): Int =
		normalizeCooldownSeconds(if (finnegan) value - FINNEGAN_REDUCTION_SECONDS else value + FINNEGAN_REDUCTION_SECONDS, finnegan)

	fun onIncomingGameMessage(message: Component, overlay: Boolean) {
		if (overlay) return
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (!config.pestTimerModuleEnabled || !LocationTracker.isOnOwnGarden) return
		// Hypixel embeds legacy section-sign colors in the text, e.g. "§6§lYUCK! §25 §2 Pest §7have spawned in ...".
		val text = plainText(message.string).take(MAX_SERVER_MESSAGE_LENGTH)
		// "You equipped Spawning!": a loadout swap done by keybind or another mod, without the Loadouts menu staying open.
		if (equippedPattern.matches(text)) {
			Minecraft.getInstance().execute {
				if (repeating) stopRepeating("loadout-equipped")
				stopCountdown()
			}
			return
		}
		val liveSpawn = spawnPattern.matchEntire(text)
		if (liveSpawn == null && !offlineSpawnPattern.matches(text)) return
		Minecraft.getInstance().execute {
			val now = System.currentTimeMillis()
			val interval = now - lastSpawnAtMs
			if (lastSpawnAtMs > 0L && interval in 1..MAX_AVERAGE_INTERVAL_MS) {
				spawnIntervalsMs.addLast(interval)
				while (spawnIntervalsMs.size > MAX_AVERAGE_SAMPLES) spawnIntervalsMs.removeFirst()
			}
			lastSpawnAtMs = now
			tabCooldownEndMs = 0L
			tabReady = false
			tabMaxPests = false
			warnedEndMs = 0L
			if (repeating) stopRepeating("pest-spawned")
			stopCountdown()
			lastEvent = "pest-spawned"
			if (liveSpawn != null && config.pestTimerSpawnAlertEnabled) {
				playSound(config)
				if (config.pestTimerTitleEnabled) {
					showTitle(Minecraft.getInstance(), spawnTitle, spawnSubtitle(liveSpawn), SPAWN_TITLE_STAY_TICKS)
				}
			}
		}
	}

	fun onTick(client: Minecraft) {
		val config = XclipsenIrcBridgeClient.instance?.config()
		if (config == null || !config.pestTimerModuleEnabled || !LocationTracker.isOnOwnGarden) {
			if (repeating) stopRepeating(if (config?.pestTimerModuleEnabled == true) "left-garden" else "disabled")
			stopCountdown()
			return
		}
		ticks++
		if (ticks % TAB_SCAN_INTERVAL_TICKS == 0) readTabCooldown(client)
		if (countdownEndMs > 0L) tickCountdown(client, config)

		if (repeating) {
			if (ProfilesFeature.isLoadoutsMenuOpen(client)) {
				stopRepeating("loadouts-opened")
			} else if (ticks % REPEAT_INTERVAL_TICKS == 0) {
				playSound(config)
			}
			return
		}

		val endMs = cooldownEndMs(config)
		// Every real cooldown lasts at least 75 s, so an end time this close to the warned one is the same cycle.
		if (endMs <= 0L || (warnedEndMs > 0L && kotlin.math.abs(endMs - warnedEndMs) < SAME_CYCLE_WINDOW_MS)) return
		val remainingMs = endMs - System.currentTimeMillis()
		if (remainingMs > config.pestTimerWarnSeconds * 1_000L) return
		warnedEndMs = endMs
		if (remainingMs < -LATE_WARNING_TOLERANCE_MS) {
			lastEvent = "warning-skipped-late"
			return
		}
		playSound(config)
		val seconds = (remainingMs / 1_000L).coerceAtLeast(0L)
		client.player?.sendSystemMessage(Component.literal("Xclipsen Pest Timer: Pests can spawn in ${seconds}s."))
		if (config.pestTimerRepeatUntilLoadout) {
			repeating = true
			lastEvent = "warned-repeating"
		} else {
			lastEvent = "warned"
		}
		if (config.pestTimerTitleEnabled) {
			countdownEndMs = endMs
			countdownShownSeconds = -1L
			tickCountdown(client, config)
		}
	}

	fun onConfigChanged(config: BridgeConfig) {
		if (repeating && (!config.pestTimerModuleEnabled || !config.pestTimerRepeatUntilLoadout)) stopRepeating("config-changed")
		if (!config.pestTimerModuleEnabled || !config.pestTimerTitleEnabled) stopCountdown()
	}

	fun onWorldChange() {
		repeating = false
		stopCountdown()
		tabCooldownEndMs = 0L
		tabReady = false
		tabMaxPests = false
		ticks = 0
		lastEvent = "world-change"
	}

	fun playPreview(config: BridgeConfig) = playSound(config)

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config()
		val now = System.currentTimeMillis()
		val endMs = config?.let(::cooldownEndMs) ?: 0L
		return "enabled=${config?.pestTimerModuleEnabled == true}, ownGarden=${LocationTracker.isOnOwnGarden}, " +
			"custom=${config?.pestTimerCustomCooldownEnabled == true}/${config?.pestTimerCustomCooldownSeconds}s, finnegan=${config?.pestTimerFinneganEnabled == true}, " +
			"warn=${config?.pestTimerWarnSeconds}s, " +
			"lastSpawn=${if (lastSpawnAtMs > 0L) "${(now - lastSpawnAtMs) / 1_000L}s ago" else "none"}, " +
			"tab=${if (tabReady) "ready" else if (tabCooldownEndMs > 0L) "${(tabCooldownEndMs - now) / 1_000L}s" else "unknown"}, " +
			"remaining=${if (endMs > 0L) "${(endMs - now) / 1_000L}s" else "unknown"}, repeating=$repeating, " +
			"titles=${config?.pestTimerTitleEnabled == true}, spawnAlert=${config?.pestTimerSpawnAlertEnabled == true}, " +
			"countdown=${if (countdownEndMs > 0L) "${countdownShownSeconds}s" else "off"}, lastEvent=$lastEvent"
	}

	/** Shows the PEST SWAP countdown until it ends, or while repeating, until the Loadouts menu opens or pests spawn. */
	private fun tickCountdown(client: Minecraft, config: BridgeConfig) {
		if (!config.pestTimerTitleEnabled || ProfilesFeature.isLoadoutsMenuOpen(client)) {
			stopCountdown()
			return
		}
		val remainingSeconds = ((countdownEndMs - System.currentTimeMillis() + 999L) / 1_000L).coerceAtLeast(0L)
		if (remainingSeconds > 0L) {
			if (remainingSeconds != countdownShownSeconds) {
				countdownShownSeconds = remainingSeconds
				showTitle(client, swapTitle, "Pests can spawn in ${remainingSeconds}s", COUNTDOWN_TITLE_STAY_TICKS)
			}
			return
		}
		if (countdownShownSeconds != 0L || (repeating && ticks % REPEAT_INTERVAL_TICKS == 0)) {
			countdownShownSeconds = 0L
			showTitle(client, swapTitle, "Pests can spawn now!", COUNTDOWN_TITLE_STAY_TICKS)
		}
		if (!repeating) stopCountdown()
	}

	private fun stopCountdown() {
		countdownEndMs = 0L
		countdownShownSeconds = -1L
	}

	private fun showTitle(client: Minecraft, title: Component, subtitle: String, stayTicks: Int) {
		val gui = client.gui.hud
		gui.setTimes(TITLE_FADE_IN_TICKS, stayTicks, TITLE_FADE_OUT_TICKS)
		gui.setSubtitle(Component.literal(subtitle).withStyle(ChatFormatting.YELLOW))
		gui.setTitle(title)
	}

	private fun spawnSubtitle(match: MatchResult): String {
		val rawCount = match.groups["count"]?.value.orEmpty()
		val count = if (rawCount == "A") 1 else rawCount.toIntOrNull() ?: 1
		val location = match.groups["location"]?.value.orEmpty()
		return "$count ${if (count == 1) "Pest" else "Pests"} in $location"
	}

	/** Custom cooldowns start at the last observed spawn; otherwise the tab widget is the only source. */
	private fun cooldownEndMs(config: BridgeConfig): Long {
		if (tabMaxPests) return 0L
		if (tabReady) return 0L
		if (config.pestTimerCustomCooldownEnabled && lastSpawnAtMs > 0L) {
			return lastSpawnAtMs + config.pestTimerCustomCooldownSeconds * 1_000L
		}
		return tabCooldownEndMs
	}

	private fun readTabCooldown(client: Minecraft) {
		val entries = client.connection?.listedOnlinePlayers ?: return
		for (entry in entries) {
			val line = entry.tabListDisplayName?.string?.let(::plainText) ?: continue
			if (!line.startsWith("Cooldown:")) continue
			if (tabReadyPattern.matches(line)) {
				tabReady = true
				tabMaxPests = line.endsWith("MAX PESTS")
				tabCooldownEndMs = 0L
				return
			}
			val match = tabCooldownPattern.matchEntire(line) ?: continue
			val minutes = match.groups["minutes"]?.value?.toIntOrNull() ?: 0
			val seconds = match.groups["seconds"]?.value?.toIntOrNull() ?: 0
			if (minutes == 0 && seconds == 0) continue
			val estimate = System.currentTimeMillis() + (minutes * 60L + seconds) * 1_000L
			tabReady = false
			tabMaxPests = false
			// The widget only updates every few seconds; keep the running countdown unless the estimate really moved.
			if (tabCooldownEndMs <= 0L || kotlin.math.abs(estimate - tabCooldownEndMs) > TAB_DRIFT_TOLERANCE_MS) {
				tabCooldownEndMs = estimate
			}
			return
		}
	}

	fun isHudVisible(config: BridgeConfig): Boolean =
		config.pestTimerModuleEnabled && config.pestTimerHudEnabled && LocationTracker.isOnOwnGarden

	/** SkyHanni-style lines: yellow labels with aqua values, red for missing data and green once pests can spawn. */
	fun hudLines(config: BridgeConfig, example: Boolean): List<Pair<String, HudValue>> {
		if (example) {
			return listOf(
				"Last pest spawned: " to HudValue("43s ago", HudTone.VALUE),
				"Pest Cooldown: " to HudValue("1m 26s", HudTone.VALUE),
				"Average time to spawn: " to HudValue("1m 58s", HudTone.VALUE),
			)
		}
		val now = System.currentTimeMillis()
		val lastSpawn = if (lastSpawnAtMs > 0L) HudValue("${formatDuration(now - lastSpawnAtMs)} ago", HudTone.VALUE) else HudValue("No pest spawned since joining.", HudTone.MISSING)
		val endMs = cooldownEndMs(config)
		val cooldown = when {
			tabMaxPests -> HudValue("Max Pests!", HudTone.MISSING)
			tabReady -> HudValue("Ready!", HudTone.READY)
			endMs <= 0L -> HudValue("Unknown", HudTone.MISSING)
			endMs <= now -> HudValue("Ready!", HudTone.READY)
			else -> HudValue(formatDuration(endMs - now), HudTone.VALUE)
		}
		return buildList {
			add(if (lastSpawnAtMs > 0L) "Last pest spawned: " to lastSpawn else "" to lastSpawn)
			add("Pest Cooldown: " to cooldown)
			if (spawnIntervalsMs.isNotEmpty()) add("Average time to spawn: " to HudValue(formatDuration(spawnIntervalsMs.average().toLong()), HudTone.VALUE))
		}
	}

	private fun formatDuration(ms: Long): String {
		val totalSeconds = (ms / 1_000L).coerceAtLeast(0L)
		val minutes = totalSeconds / 60L
		val seconds = totalSeconds % 60L
		return when {
			minutes == 0L -> "${seconds}s"
			seconds == 0L -> "${minutes}m"
			else -> "${minutes}m ${seconds}s"
		}
	}

	enum class HudTone(val color: Int) {
		VALUE(TextColor.fromLegacyFormat(ChatFormatting.AQUA)?.value ?: 0x55FFFF),
		READY(TextColor.fromLegacyFormat(ChatFormatting.GREEN)?.value ?: 0x55FF55),
		MISSING(TextColor.fromLegacyFormat(ChatFormatting.RED)?.value ?: 0xFF5555),
	}

	data class HudValue(val text: String, val tone: HudTone)

	private fun plainText(raw: String): String = ChatFormatting.stripFormatting(raw).orEmpty().filterNot(Char::isISOControl).trim()

	private fun stopRepeating(reason: String) {
		repeating = false
		lastEvent = "repeat-stopped:$reason"
	}

	private fun playSound(config: BridgeConfig) {
		SoundCatalog.playMaster(
			config.pestTimerSoundId,
			config.pestTimerSoundPitch.coerceIn(0.1f, 2.0f),
			config.pestTimerSoundVolume.coerceIn(0.0f, 2.0f),
		)
	}
}

/** Movable plain-text Pest Timer readout for the own Garden. */
object PestTimerHudElement : XclipsenHudElement(
	id = "pest_timer",
	displayName = "Pest Timer",
) {
	/** Labels use Minecraft's yellow like SkyHanni's pest timer, so the readout looks the same as the user knows it. */
	private val LABEL_COLOR = ClientColor.argb(TextColor.fromLegacyFormat(ChatFormatting.YELLOW)?.value ?: 0xFFFF55, 255)

	override fun isEnabled(config: BridgeConfig): Boolean = config.pestTimerModuleEnabled && config.pestTimerHudEnabled

	override fun shouldDraw(config: BridgeConfig): Boolean = PestTimerFeature.isHudVisible(config)

	override fun defaultX(context: GuiGraphicsExtractor): Float = 383f

	override fun defaultY(context: GuiGraphicsExtractor): Float = 93f

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: BridgeConfig()
		val font = Minecraft.getInstance().font
		var width = 0
		var y = 0
		for ((label, value) in PestTimerFeature.hudLines(config, example)) {
			if (label.isNotEmpty()) context.text(font, label, 0, y, LABEL_COLOR, true)
			val valueX = font.width(label)
			context.text(font, value.text, valueX, y, ClientColor.argb(value.tone.color, 255), true)
			width = maxOf(width, valueX + font.width(value.text))
			y += font.lineHeight + 1
		}
		return width.toFloat() to (y - 1).coerceAtLeast(font.lineHeight).toFloat()
	}
}
