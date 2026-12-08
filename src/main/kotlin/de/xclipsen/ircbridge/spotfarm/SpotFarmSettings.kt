package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.BridgeConfig
import java.util.Locale
import kotlin.math.roundToInt

private const val TENTHS = 10.0
private const val HUNDREDTHS = 100.0

/**
 * The sliders of the Spot Farming settings panel: label, range and step of the stored field, when the slider can be
 * changed and how its value reads. Values are whole numbers of the slider's unit (the attack range in tenths of a
 * block, volume and pitch in hundredths) on multiples of [step], so dragging and the arrow keys land on the same values;
 * the ends of the range are always reachable. Paired minimum and maximum sliders push each other. Pure: the ClickGUI
 * draws them with its shared slider renderer and saves through the config manager, whose normalization clamps again.
 */
enum class SpotFarmSlider(val label: String, val min: Int, val max: Int, val step: Int) {
	WEAPON_SLOT("Weapon Slot", 1, 9, 1),
	MIN_CPS("Min CPS", SpotFarmClicks.MIN_CPS, SpotFarmClicks.MAX_CPS, 1),
	MAX_CPS("Max CPS", SpotFarmClicks.MIN_CPS, SpotFarmClicks.MAX_CPS, 1),
	ATTACK_RANGE("Attack Range", (SpotFarmOptions.MIN_ATTACK_RANGE * TENTHS).roundToInt(), (SpotFarmOptions.MAX_ATTACK_RANGE * TENTHS).roundToInt(), 1),
	TELEPORT_MIN_DISTANCE("Min Teleport Distance", SpotFarmOptions.MIN_TELEPORT_MIN_DISTANCE, SpotFarmOptions.MAX_TELEPORT_MIN_DISTANCE, 1),
	MANA_RESERVE("Mana Reserve", 0, SpotFarmOptions.MAX_MANA_RESERVE, SpotFarmOptions.MANA_RESERVE_STEP),
	LOOK_SPEED("Look Speed", SpotFarmOptions.MIN_LOOK_SPEED_PERCENT, SpotFarmOptions.MAX_LOOK_SPEED_PERCENT, 5),
	VARIATION("Variation", 0, SpotFarmOptions.MAX_VARIATION_PERCENT, 5),
	BREAK_EVERY_MIN("Break Interval Min", 1, SpotFarmOptions.MAX_BREAK_EVERY_MINUTES, 1),
	BREAK_EVERY_MAX("Break Interval Max", 1, SpotFarmOptions.MAX_BREAK_EVERY_MINUTES, 1),
	BREAK_MIN("Break Length Min", 1, SpotFarmOptions.MAX_BREAK_SECONDS, 5),
	BREAK_MAX("Break Length Max", 1, SpotFarmOptions.MAX_BREAK_SECONDS, 5),
	CROWD_PLAYERS("Crowd Size", 1, SpotFarmOptions.MAX_CROWD_PLAYERS, 1),
	CROWD_MINUTES("Crowd Time", 1, SpotFarmOptions.MAX_CROWD_MINUTES, 1),
	MAX_RUNTIME("Max Runtime", 0, SpotFarmOptions.MAX_RUNTIME_MINUTES, 5),
	KILL_LIMIT("Kill Limit", 0, SpotFarmOptions.MAX_KILL_LIMIT, 10),
	NEARBY_SECONDS("Nearby For", SpotFarmOptions.MIN_PLAYER_NEARBY_SECONDS, SpotFarmOptions.MAX_PLAYER_NEARBY_SECONDS, 5),
	ALERT_VOLUME("Volume", 0, 200, 5),
	ALERT_PITCH("Pitch", 10, 200, 5),
	;

	/** The current value of [config] in this slider's unit. */
	fun get(config: BridgeConfig): Int = when (this) {
		WEAPON_SLOT -> config.spotFarmWeaponSlot
		MIN_CPS -> config.spotFarmMinCps
		MAX_CPS -> config.spotFarmMaxCps
		ATTACK_RANGE -> (SpotFarmOptions.attackRangeOf(config.spotFarmAttackRange) * TENTHS).roundToInt()
		TELEPORT_MIN_DISTANCE -> config.spotFarmTeleportMinDistance
		MANA_RESERVE -> config.spotFarmManaReserve
		LOOK_SPEED -> config.spotFarmLookSpeedPercent
		VARIATION -> config.spotFarmVariationPercent
		BREAK_EVERY_MIN -> config.spotFarmBreakEveryMinMinutes
		BREAK_EVERY_MAX -> config.spotFarmBreakEveryMaxMinutes
		BREAK_MIN -> config.spotFarmBreakMinSeconds
		BREAK_MAX -> config.spotFarmBreakMaxSeconds
		CROWD_PLAYERS -> config.spotFarmCrowdPlayers
		CROWD_MINUTES -> config.spotFarmCrowdMinutes
		MAX_RUNTIME -> config.spotFarmMaxRuntimeMinutes
		KILL_LIMIT -> config.spotFarmKillLimit
		NEARBY_SECONDS -> config.spotFarmPlayerNearbySeconds
		ALERT_VOLUME -> hundredths(config.spotFarmFailsafeAlertSoundVolume)
		ALERT_PITCH -> hundredths(config.spotFarmFailsafeAlertSoundPitch)
	}.coerceIn(min, max)

	/** Stores [value] (snapped to the step) in [config]; a minimum above its maximum pushes the maximum up, and back. */
	fun set(config: BridgeConfig, value: Int) {
		val v = snap(value)
		when (this) {
			WEAPON_SLOT -> config.spotFarmWeaponSlot = v
			MIN_CPS -> {
				config.spotFarmMinCps = v
				if (config.spotFarmMaxCps < v) config.spotFarmMaxCps = v
			}
			MAX_CPS -> {
				config.spotFarmMaxCps = v
				if (config.spotFarmMinCps > v) config.spotFarmMinCps = v
			}
			ATTACK_RANGE -> config.spotFarmAttackRange = v / TENTHS
			TELEPORT_MIN_DISTANCE -> config.spotFarmTeleportMinDistance = v
			MANA_RESERVE -> config.spotFarmManaReserve = v
			LOOK_SPEED -> config.spotFarmLookSpeedPercent = v
			VARIATION -> config.spotFarmVariationPercent = v
			BREAK_EVERY_MIN -> {
				config.spotFarmBreakEveryMinMinutes = v
				if (config.spotFarmBreakEveryMaxMinutes < v) config.spotFarmBreakEveryMaxMinutes = v
			}
			BREAK_EVERY_MAX -> {
				config.spotFarmBreakEveryMaxMinutes = v
				if (config.spotFarmBreakEveryMinMinutes > v) config.spotFarmBreakEveryMinMinutes = v
			}
			BREAK_MIN -> {
				config.spotFarmBreakMinSeconds = v
				if (config.spotFarmBreakMaxSeconds < v) config.spotFarmBreakMaxSeconds = v
			}
			BREAK_MAX -> {
				config.spotFarmBreakMaxSeconds = v
				if (config.spotFarmBreakMinSeconds > v) config.spotFarmBreakMinSeconds = v
			}
			CROWD_PLAYERS -> config.spotFarmCrowdPlayers = v
			CROWD_MINUTES -> config.spotFarmCrowdMinutes = v
			MAX_RUNTIME -> config.spotFarmMaxRuntimeMinutes = v
			KILL_LIMIT -> config.spotFarmKillLimit = v
			NEARBY_SECONDS -> config.spotFarmPlayerNearbySeconds = v
			ALERT_VOLUME -> config.spotFarmFailsafeAlertSoundVolume = (v / HUNDREDTHS).toFloat()
			ALERT_PITCH -> config.spotFarmFailsafeAlertSoundPitch = (v / HUNDREDTHS).toFloat()
		}
	}

	/** One arrow-key step up (+1) or down (-1) from the current value. */
	fun step(config: BridgeConfig, direction: Int) = set(config, get(config) + direction * step)

	/** The value at [progress] (0..1) along the slider bar. */
	fun valueAt(progress: Float): Int = snap((min + (max - min) * progress.coerceIn(0.0f, 1.0f)).roundToInt())

	/** [value] on the nearest multiple of [step], within the range. */
	fun snap(value: Int): Int = ((value.toDouble() / step).roundToInt() * step).coerceIn(min, max)

	/** Whether the slider can be changed: the options it belongs to are on. */
	fun enabled(config: BridgeConfig): Boolean = when (this) {
		TELEPORT_MIN_DISTANCE, MANA_RESERVE -> config.spotFarmTeleports
		BREAK_EVERY_MIN, BREAK_EVERY_MAX, BREAK_MIN, BREAK_MAX -> config.spotFarmBreaksEnabled
		CROWD_PLAYERS, CROWD_MINUTES -> config.spotFarmLobbyHop
		NEARBY_SECONDS -> config.spotFarmPlayerNearbyStop
		ALERT_VOLUME, ALERT_PITCH -> config.spotFarmFailsafeAlertEnabled
		else -> true
	}

	/** How [value] reads next to the label; a left click caps the attack range at the melee reach, which it shows. */
	fun text(config: BridgeConfig, value: Int): String = when (this) {
		WEAPON_SLOT -> "Slot $value"
		MIN_CPS, MAX_CPS -> "$value CPS"
		ATTACK_RANGE -> {
			val blocks = value / TENTHS
			val leftClick = (config.spotFarmAttackMode ?: SpotFarmAttackMode.LEFT_CLICK) == SpotFarmAttackMode.LEFT_CLICK
			if (leftClick && blocks > SpotFarmOptions.MELEE_REACH) {
				String.format(Locale.ROOT, "%.1f (melee %.1f)", blocks, SpotFarmOptions.MELEE_REACH)
			} else {
				String.format(Locale.ROOT, "%.1f blocks", blocks)
			}
		}
		TELEPORT_MIN_DISTANCE -> "$value blocks"
		MANA_RESERVE -> if (value == 0) "None" else "$value mana"
		LOOK_SPEED, VARIATION -> "$value %"
		BREAK_EVERY_MIN, BREAK_EVERY_MAX, CROWD_MINUTES -> "$value min"
		BREAK_MIN, BREAK_MAX, NEARBY_SECONDS -> "$value s"
		CROWD_PLAYERS -> if (value == 1) "1 player" else "$value players"
		MAX_RUNTIME -> if (value == 0) "Off" else "$value min"
		KILL_LIMIT -> if (value == 0) "Off" else "$value kills"
		ALERT_VOLUME, ALERT_PITCH -> String.format(Locale.ROOT, "%.2f", value / HUNDREDTHS)
	}

	private fun hundredths(value: Float): Int = if (value.isFinite()) (value * HUNDREDTHS).roundToInt() else HUNDREDTHS.toInt()
}
