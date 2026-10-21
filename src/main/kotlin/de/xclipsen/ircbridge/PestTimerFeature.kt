package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component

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
	private const val TAB_SCAN_INTERVAL_TICKS = 20
	private const val REPEAT_INTERVAL_TICKS = 20
	private const val MAX_SERVER_MESSAGE_LENGTH = 160
	/** Tab estimates within this distance of the running countdown are treated as the same cooldown. */
	private const val TAB_DRIFT_TOLERANCE_MS = 2_500L
	/** A warning that was missed by more than this (lag, joining late) is skipped instead of firing late. */
	private const val LATE_WARNING_TOLERANCE_MS = 2_000L
	private const val SAME_CYCLE_WINDOW_MS = 30_000L

	// Hypixel puts a pest glyph between the count and "Pest", so allow a few non-word characters there.
	private val spawnPattern = Regex("^[A-Z]+! (?:A|\\d{1,2})\\W{0,4}Pests? (?:has appeared|have spawned) in (?:Plot - [^!]{1,24}|The Barn)!$")
	private val offlineSpawnPattern = Regex("^[A-Z]+! While you were offline,\\W{0,4}Pests? spawned in Plots? [^!]{1,80}!$")
	private val tabCooldownPattern = Regex("^Cooldown: (?:(?<minutes>\\d{1,2})m)? ?(?:(?<seconds>\\d{1,2})s)?$")
	private val tabReadyPattern = Regex("^Cooldown: (?:READY|MAX PESTS)$")

	private var lastSpawnAtMs = 0L
	private var tabCooldownEndMs = 0L
	private var tabReady = false
	private var warnedEndMs = 0L
	private var repeating = false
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
		val text = message.string.filterNot(Char::isISOControl).trim().take(MAX_SERVER_MESSAGE_LENGTH)
		if (!spawnPattern.matches(text) && !offlineSpawnPattern.matches(text)) return
		Minecraft.getInstance().execute {
			lastSpawnAtMs = System.currentTimeMillis()
			tabCooldownEndMs = 0L
			tabReady = false
			warnedEndMs = 0L
			if (repeating) stopRepeating("pest-spawned")
			lastEvent = "pest-spawned"
		}
	}

	fun onTick(client: Minecraft) {
		val config = XclipsenIrcBridgeClient.instance?.config()
		if (config == null || !config.pestTimerModuleEnabled || !LocationTracker.isOnOwnGarden) {
			if (repeating) stopRepeating(if (config?.pestTimerModuleEnabled == true) "left-garden" else "disabled")
			return
		}
		ticks++
		if (ticks % TAB_SCAN_INTERVAL_TICKS == 0) readTabCooldown(client)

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
	}

	fun onConfigChanged(config: BridgeConfig) {
		if (repeating && (!config.pestTimerModuleEnabled || !config.pestTimerRepeatUntilLoadout)) stopRepeating("config-changed")
	}

	fun onWorldChange() {
		repeating = false
		tabCooldownEndMs = 0L
		tabReady = false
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
			"remaining=${if (endMs > 0L) "${(endMs - now) / 1_000L}s" else "unknown"}, repeating=$repeating, lastEvent=$lastEvent"
	}

	/** Custom cooldowns start at the last observed spawn; otherwise the tab widget is the only source. */
	private fun cooldownEndMs(config: BridgeConfig): Long {
		if (tabReady) return 0L
		if (config.pestTimerCustomCooldownEnabled && lastSpawnAtMs > 0L) {
			return lastSpawnAtMs + config.pestTimerCustomCooldownSeconds * 1_000L
		}
		return tabCooldownEndMs
	}

	private fun readTabCooldown(client: Minecraft) {
		val entries = client.connection?.listedOnlinePlayers ?: return
		for (entry in entries) {
			val line = entry.tabListDisplayName?.string?.filterNot(Char::isISOControl)?.trim() ?: continue
			if (!line.startsWith("Cooldown:")) continue
			if (tabReadyPattern.matches(line)) {
				tabReady = true
				tabCooldownEndMs = 0L
				return
			}
			val match = tabCooldownPattern.matchEntire(line) ?: continue
			val minutes = match.groups["minutes"]?.value?.toIntOrNull() ?: 0
			val seconds = match.groups["seconds"]?.value?.toIntOrNull() ?: 0
			if (minutes == 0 && seconds == 0) continue
			val estimate = System.currentTimeMillis() + (minutes * 60L + seconds) * 1_000L
			tabReady = false
			// The widget only updates every few seconds; keep the running countdown unless the estimate really moved.
			if (tabCooldownEndMs <= 0L || kotlin.math.abs(estimate - tabCooldownEndMs) > TAB_DRIFT_TOLERANCE_MS) {
				tabCooldownEndMs = estimate
			}
			return
		}
	}

	private fun stopRepeating(reason: String) {
		repeating = false
		lastEvent = "repeat-stopped:$reason"
	}

	private fun playSound(config: BridgeConfig) {
		Minecraft.getInstance().soundManager.play(
			SoundCatalog.masterSound(
				config.pestTimerSoundId,
				config.pestTimerSoundPitch.coerceIn(0.1f, 2.0f),
				config.pestTimerSoundVolume.coerceIn(0.0f, 2.0f),
			),
		)
	}
}
