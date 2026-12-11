package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.ChimeraBookDropEffectsFeature
import de.xclipsen.ircbridge.ConfigSection
import de.xclipsen.ircbridge.DailiesCatalog
import de.xclipsen.ircbridge.FireFreezeFeature
import de.xclipsen.ircbridge.SlayerFeature
import de.xclipsen.ircbridge.XclipsenSoundPickerRenderer
import de.xclipsen.ircbridge.slayer.SlayerTiers
import de.xclipsen.ircbridge.spotfarm.SpotFarmAttackMode
import de.xclipsen.ircbridge.spotfarm.SpotFarmClicks
import de.xclipsen.ircbridge.spotfarm.SpotFarmOptions
import net.minecraft.client.Minecraft
import java.util.Locale
import kotlin.math.round

/** Settings of the SkyBlock category modules. */
internal object SkyBlockSettings {
	private const val MAX_MAGIC_FIND = 900
	private const val MAGIC_FIND_STEP = 25
	private const val MIN_CIRCLE_WIDTH = 1.0
	private const val MAX_CIRCLE_WIDTH = 8.0
	private const val CIRCLE_WIDTH_STEP = 0.1

	/** Like the classic ClickGUI's `text.trim().toInt()`: no separators. */
	private fun parseTrimmedInt(raw: String): Long? = raw.trim().toIntOrNull()?.toLong()

	private val announcerEnabled: ConfigCondition = { it.slayerSpawnAnnouncerEnabled }
	private val refreezeAlertEnabled: ConfigCondition = { it.fireFreezeRefreezeAlertEnabled }
	private val dailiesReminders: ConfigCondition = { it.dailiesReminderEnabled }
	private val dailiesHud: ConfigCondition = { it.dailiesHudEnabled }

	private val slayer = moduleSettings(ConfigSection.SLAYER) {
		group("Blaze") {
			toggle("Phase Display", { it.slayerBlazePhaseDisplayEnabled }, { config, value -> config.slayerBlazePhaseDisplayEnabled = value })
			toggle("Colored Mobs", { it.slayerBlazeColoredMobsEnabled }, { config, value -> config.slayerBlazeColoredMobsEnabled = value })
		}
		group("RNG Meter") {
			toggle("RNG Meter Display", { it.slayerRngMeterDisplayEnabled }, { config, value -> config.slayerRngMeterDisplayEnabled = value })
			toggle("Optimal Removal Hint", { it.slayerRngMeterOptimalRemovalEnabled }, { config, value -> config.slayerRngMeterOptimalRemovalEnabled = value })
			toggle("Compact Mode", { it.slayerRngMeterCompactMode }, { config, value -> config.slayerRngMeterCompactMode = value })
			toggle("Use Magic Find", { it.slayerRngMeterUseMagicFind }, { config, value -> config.slayerRngMeterUseMagicFind = value })
			intSlider(
				"Magic Find", 0, MAX_MAGIC_FIND, MAGIC_FIND_STEP,
				{ it.slayerRngMeterMagicFind.coerceIn(0, MAX_MAGIC_FIND) }, { config, value -> config.slayerRngMeterMagicFind = value },
			)
		}
		group("Announcer") {
			toggle("Spawn Announcer", { it.slayerSpawnAnnouncerEnabled }, { config, value -> config.slayerSpawnAnnouncerEnabled = value })
			text(
				"Announcer Text",
				{ it.slayerSpawnAnnouncerText },
				{ config, value -> config.slayerSpawnAnnouncerText = value.trim() },
				placeholder = SlayerFeature.DEFAULT_ANNOUNCER_TEXT,
				enabledWhen = announcerEnabled,
			)
			sound(
				"Announcer Sound",
				{ it.slayerSpawnAnnouncerSoundId }, { config, value -> config.slayerSpawnAnnouncerSoundId = value },
				{ it.slayerSpawnAnnouncerSoundVolume }, { config, value -> config.slayerSpawnAnnouncerSoundVolume = value },
				{ it.slayerSpawnAnnouncerSoundPitch }, { config, value -> config.slayerSpawnAnnouncerSoundPitch = value },
				enabledWhen = announcerEnabled,
			)
			button("Preview Announcer", enabledWhen = announcerEnabled) { context -> SlayerFeature.playPreview(context.config) }
		}
		normalize { config ->
			config.slayerRngMeterMagicFind = config.slayerRngMeterMagicFind.coerceIn(0, MAX_MAGIC_FIND)
			config.slayerSpawnAnnouncerText = config.slayerSpawnAnnouncerText.trim().ifBlank { SlayerFeature.DEFAULT_ANNOUNCER_TEXT }
		}
	}

	/** Steps of the Spot Farming sliders: percent, seconds and minutes in fives, the attack range in tenths of a block. */
	private const val SPOT_FARM_STEP = 5
	private const val SPOT_FARM_RANGE_STEP = 0.1
	private const val SPOT_FARM_KILL_LIMIT_STEP = 10

	private val spotFarmTeleports: ConfigCondition = { it.spotFarmTeleports }
	private val spotFarmBreaks: ConfigCondition = { it.spotFarmBreaksEnabled }
	private val spotFarmLobbyHop: ConfigCondition = { it.spotFarmLobbyHop }
	private val spotFarmNearbyStop: ConfigCondition = { it.spotFarmPlayerNearbyStop }
	private val spotFarmFailsafeAlert: ConfigCondition = { it.spotFarmFailsafeAlertEnabled }
	private val spotFarmSlayer: ConfigCondition = { it.spotFarmSlayerEnabled }

	private fun spotFarmAttackMode(config: BridgeConfig): SpotFarmAttackMode = config.spotFarmAttackMode ?: SpotFarmAttackMode.LEFT_CLICK

	/** The Attack Range label: a left click never hits beyond the melee reach, which the label then names. */
	private fun spotFarmRangeText(config: BridgeConfig, blocks: Double): String =
		if (spotFarmAttackMode(config) == SpotFarmAttackMode.LEFT_CLICK && round(blocks * 10.0) > round(SpotFarmOptions.MELEE_REACH * 10.0)) {
			String.format(Locale.ROOT, "%.1f (melee %.1f)", blocks, SpotFarmOptions.MELEE_REACH)
		} else {
			String.format(Locale.ROOT, "%.1f blocks", blocks)
		}

	private fun spotFarmPurseText(coins: Int): String = when {
		coins <= 0 -> "None"
		coins >= 1_000_000 -> String.format(Locale.ROOT, "%.1fM coins", coins / 1_000_000.0)
		else -> "${coins / 1_000}k coins"
	}

	private val spotFarming = moduleSettings(ConfigSection.SPOT_FARMING) {
		group("Farming") {
			button("Open editor", description = "The mob rules and spots: name, type, armor and group filters, presets, the Custom ESP import, spot boxes and the freecam picker.") { context ->
				context.saveAndOpen { parent -> context.mod.openSpotFarmEditorScreen(parent) }
			}
			toggle("Auto Warp to Spot Island", { it.spotFarmAutoWarp }, { config, value -> config.spotFarmAutoWarp = value })
			toggle("Return to Spot", { it.spotFarmReturnToSpot }, { config, value -> config.spotFarmReturnToSpot = value })
			toggle(
				"Patrol When Idle", { it.spotFarmPatrolWhenIdle }, { config, value -> config.spotFarmPatrolWhenIdle = value },
				description = "Without a target, walk between the places where mobs recently spawned or died and look around; off stands and waits.",
			)
			toggle("Teleport Shortcuts", { it.spotFarmTeleports }, { config, value -> config.spotFarmTeleports = value })
			intSlider(
				"Teleport From", SpotFarmOptions.MIN_TELEPORT_MIN_DISTANCE, SpotFarmOptions.MAX_TELEPORT_MIN_DISTANCE, 1,
				{ it.spotFarmTeleportMinDistance.coerceIn(SpotFarmOptions.MIN_TELEPORT_MIN_DISTANCE, SpotFarmOptions.MAX_TELEPORT_MIN_DISTANCE) },
				{ config, value -> config.spotFarmTeleportMinDistance = value },
				{ blocks -> "$blocks blocks" },
				description = "Inside the area, a closer target is walked to unless it is on another level or behind an obstacle.",
				enabledWhen = spotFarmTeleports,
			)
			intSlider(
				"Mana Reserve", 0, SpotFarmOptions.MAX_MANA_RESERVE, SpotFarmOptions.MANA_RESERVE_STEP,
				{ it.spotFarmManaReserve.coerceIn(0, SpotFarmOptions.MAX_MANA_RESERVE) }, { config, value -> config.spotFarmManaReserve = value },
				{ mana -> if (mana == 0) "None" else "$mana mana" },
				description = "Mana the teleports leave for a right-click ability weapon.",
				enabledWhen = spotFarmTeleports,
			)
			toggle("Profit HUD", { it.spotFarmHudEnabled }, { config, value -> config.spotFarmHudEnabled = value })
			toggle(
				"Sell Offer Prices",
				{ it.spotFarmSellOfferPrices },
				{ config, value -> config.spotFarmSellOfferPrices = value },
				enabledWhen = { it.spotFarmHudEnabled },
			)
			toggle("Show Area, Target, Path", { it.spotFarmRenderEnabled }, { config, value -> config.spotFarmRenderEnabled = value })
		}
		group("Combat") {
			intSlider(
				"Weapon Slot", 1, 9, 1,
				{ it.spotFarmWeaponSlot.coerceIn(1, 9) }, { config, value -> config.spotFarmWeaponSlot = value },
				{ slot -> "Slot $slot" },
			)
			dropdown("Click", SpotFarmAttackMode.entries, SpotFarmAttackMode::label, ::spotFarmAttackMode, { config, value -> config.spotFarmAttackMode = value })
			text(
				"Required Item",
				{ it.spotFarmRequiredItem },
				{ config, value -> config.spotFarmRequiredItem = value },
				placeholder = "any item",
				maxLength = SpotFarmOptions.MAX_REQUIRED_ITEM_LENGTH,
				description = "The weapon slot must hold this item: its SkyBlock or item ID, or part of its name. Empty allows any item.",
			)
			intSlider(
				"Min CPS", SpotFarmClicks.MIN_CPS, SpotFarmClicks.MAX_CPS, 1,
				{ it.spotFarmMinCps.coerceIn(SpotFarmClicks.MIN_CPS, SpotFarmClicks.MAX_CPS) },
				{ config, value ->
					config.spotFarmMinCps = value
					if (config.spotFarmMaxCps < value) config.spotFarmMaxCps = value
				},
				{ cps -> "$cps CPS" },
			)
			intSlider(
				"Max CPS", SpotFarmClicks.MIN_CPS, SpotFarmClicks.MAX_CPS, 1,
				{ it.spotFarmMaxCps.coerceIn(SpotFarmClicks.MIN_CPS, SpotFarmClicks.MAX_CPS) },
				{ config, value ->
					config.spotFarmMaxCps = value
					if (config.spotFarmMinCps > value) config.spotFarmMinCps = value
				},
				{ cps -> "$cps CPS" },
			)
			slider(
				"Attack Range", SpotFarmOptions.MIN_ATTACK_RANGE, SpotFarmOptions.MAX_ATTACK_RANGE, SPOT_FARM_RANGE_STEP,
				{ SpotFarmOptions.attackRangeOf(it.spotFarmAttackRange) },
				// Stored to one decimal: the stepped value would otherwise land in the config as 3.1000000000000005.
				{ config, value -> config.spotFarmAttackRange = round(value * 10.0) / 10.0 },
				formatKey = { spotFarmAttackMode(it).ordinal.toLong() },
				formatIn = ::spotFarmRangeText,
			)
			toggle("Skip Others' Mobs", { it.spotFarmSkipContested }, { config, value -> config.spotFarmSkipContested = value })
			// The Revenant slayer's options close the Combat tab: a fifth tab would cut the tab labels short.
			toggle(
				"Revenant Slayer", { it.spotFarmSlayerEnabled }, { config, value -> config.spotFarmSlayerEnabled = value },
				description = "Runs Revenant Horror quests while farming: your own boss and minibosses first, chased up to 64 blocks from the spot, " +
					"then back; T5 TNT and Thermonuclear dodged. The next quest comes from Auto-Slayer or a call to Maddox (Abiphone).",
			)
			intSlider(
				"Quest Tier", SlayerTiers.MIN, SlayerTiers.MAX, 1,
				{ it.spotFarmSlayerTier.coerceIn(SlayerTiers.MIN, SlayerTiers.MAX) }, { config, value -> config.spotFarmSlayerTier = value },
				{ tier -> "Tier ${SlayerTiers.roman(tier)}" },
				description = "The tier of a fresh Revenant quest; after a quest the bot starts the tier that just ended.",
				enabledWhen = spotFarmSlayer,
			)
			intSlider(
				"Miniboss Weapon", 0, 9, 1,
				{ it.spotFarmMinibossWeaponSlot.coerceIn(0, 9) }, { config, value -> config.spotFarmMinibossWeaponSlot = value },
				{ slot -> if (slot == 0) "Weapon Slot" else "Slot $slot" },
				description = "Hotbar slot for Revenant minibosses. The boss gets whichever of this and the weapon slot deals more damage per hit.",
				enabledWhen = spotFarmSlayer,
			)
			intSlider(
				"Minimum Purse", 0, SpotFarmOptions.MAX_SLAYER_MIN_PURSE, SpotFarmOptions.MIN_PURSE_STEP,
				{ it.spotFarmSlayerMinPurse.coerceIn(0, SpotFarmOptions.MAX_SLAYER_MIN_PURSE) }, { config, value -> config.spotFarmSlayerMinPurse = value },
				::spotFarmPurseText,
				description = "Coins the purse keeps: no new quest when its cost would take the purse below this.",
				enabledWhen = spotFarmSlayer,
			)
		}
		group("Behaviour") {
			intSlider(
				"Look Speed", SpotFarmOptions.MIN_LOOK_SPEED_PERCENT, SpotFarmOptions.MAX_LOOK_SPEED_PERCENT, SPOT_FARM_STEP,
				{ it.spotFarmLookSpeedPercent.coerceIn(SpotFarmOptions.MIN_LOOK_SPEED_PERCENT, SpotFarmOptions.MAX_LOOK_SPEED_PERCENT) },
				{ config, value -> config.spotFarmLookSpeedPercent = value },
				{ percent -> "$percent %" },
			)
			intSlider(
				"Variation", 0, SpotFarmOptions.MAX_VARIATION_PERCENT, SPOT_FARM_STEP,
				{ it.spotFarmVariationPercent.coerceIn(0, SpotFarmOptions.MAX_VARIATION_PERCENT) }, { config, value -> config.spotFarmVariationPercent = value },
				{ percent -> "$percent %" },
			)
			toggle("Random Breaks", { it.spotFarmBreaksEnabled }, { config, value -> config.spotFarmBreaksEnabled = value })
			intSlider(
				"Break Interval Min", 1, SpotFarmOptions.MAX_BREAK_EVERY_MINUTES, 1,
				{ it.spotFarmBreakEveryMinMinutes.coerceIn(1, SpotFarmOptions.MAX_BREAK_EVERY_MINUTES) },
				{ config, value ->
					config.spotFarmBreakEveryMinMinutes = value
					if (config.spotFarmBreakEveryMaxMinutes < value) config.spotFarmBreakEveryMaxMinutes = value
				},
				{ minutes -> "$minutes min" },
				enabledWhen = spotFarmBreaks,
			)
			intSlider(
				"Break Interval Max", 1, SpotFarmOptions.MAX_BREAK_EVERY_MINUTES, 1,
				{ it.spotFarmBreakEveryMaxMinutes.coerceIn(1, SpotFarmOptions.MAX_BREAK_EVERY_MINUTES) },
				{ config, value ->
					config.spotFarmBreakEveryMaxMinutes = value
					if (config.spotFarmBreakEveryMinMinutes > value) config.spotFarmBreakEveryMinMinutes = value
				},
				{ minutes -> "$minutes min" },
				enabledWhen = spotFarmBreaks,
			)
			intSlider(
				"Break Length Min", 1, SpotFarmOptions.MAX_BREAK_SECONDS, SPOT_FARM_STEP,
				{ it.spotFarmBreakMinSeconds.coerceIn(1, SpotFarmOptions.MAX_BREAK_SECONDS) },
				{ config, value ->
					config.spotFarmBreakMinSeconds = value
					if (config.spotFarmBreakMaxSeconds < value) config.spotFarmBreakMaxSeconds = value
				},
				{ seconds -> "$seconds s" },
				enabledWhen = spotFarmBreaks,
			)
			intSlider(
				"Break Length Max", 1, SpotFarmOptions.MAX_BREAK_SECONDS, SPOT_FARM_STEP,
				{ it.spotFarmBreakMaxSeconds.coerceIn(1, SpotFarmOptions.MAX_BREAK_SECONDS) },
				{ config, value ->
					config.spotFarmBreakMaxSeconds = value
					if (config.spotFarmBreakMinSeconds > value) config.spotFarmBreakMinSeconds = value
				},
				{ seconds -> "$seconds s" },
				enabledWhen = spotFarmBreaks,
			)
		}
		group("Safety") {
			intSlider(
				"Max Runtime", 0, SpotFarmOptions.MAX_RUNTIME_MINUTES, SPOT_FARM_STEP,
				{ it.spotFarmMaxRuntimeMinutes.coerceIn(0, SpotFarmOptions.MAX_RUNTIME_MINUTES) }, { config, value -> config.spotFarmMaxRuntimeMinutes = value },
				{ minutes -> if (minutes == 0) "Off" else "$minutes min" },
			)
			intSlider(
				"Kill Limit", 0, SpotFarmOptions.MAX_KILL_LIMIT, SPOT_FARM_KILL_LIMIT_STEP,
				{ it.spotFarmKillLimit.coerceIn(0, SpotFarmOptions.MAX_KILL_LIMIT) }, { config, value -> config.spotFarmKillLimit = value },
				{ kills -> if (kills == 0) "Off" else "$kills kills" },
			)
			toggle("Lobby Hop When Crowded", { it.spotFarmLobbyHop }, { config, value -> config.spotFarmLobbyHop = value })
			intSlider(
				"Crowd Size", 1, SpotFarmOptions.MAX_CROWD_PLAYERS, 1,
				{ it.spotFarmCrowdPlayers.coerceIn(1, SpotFarmOptions.MAX_CROWD_PLAYERS) }, { config, value -> config.spotFarmCrowdPlayers = value },
				{ players -> if (players == 1) "1 player" else "$players players" },
				enabledWhen = spotFarmLobbyHop,
			)
			intSlider(
				"Crowd Time", 1, SpotFarmOptions.MAX_CROWD_MINUTES, 1,
				{ it.spotFarmCrowdMinutes.coerceIn(1, SpotFarmOptions.MAX_CROWD_MINUTES) }, { config, value -> config.spotFarmCrowdMinutes = value },
				{ minutes -> "$minutes min" },
				enabledWhen = spotFarmLobbyHop,
			)
			toggle("Stop on Nearby Player", { it.spotFarmPlayerNearbyStop }, { config, value -> config.spotFarmPlayerNearbyStop = value })
			intSlider(
				"Nearby For", SpotFarmOptions.MIN_PLAYER_NEARBY_SECONDS, SpotFarmOptions.MAX_PLAYER_NEARBY_SECONDS, SPOT_FARM_STEP,
				{ it.spotFarmPlayerNearbySeconds.coerceIn(SpotFarmOptions.MIN_PLAYER_NEARBY_SECONDS, SpotFarmOptions.MAX_PLAYER_NEARBY_SECONDS) },
				{ config, value -> config.spotFarmPlayerNearbySeconds = value },
				{ seconds -> "$seconds s" },
				enabledWhen = spotFarmNearbyStop,
			)
			toggle("Failsafe Alert", { it.spotFarmFailsafeAlertEnabled }, { config, value -> config.spotFarmFailsafeAlertEnabled = value })
			sound(
				"Alert Sound",
				{ it.spotFarmFailsafeAlertSoundId }, { config, value -> config.spotFarmFailsafeAlertSoundId = value },
				{ it.spotFarmFailsafeAlertSoundVolume }, { config, value -> config.spotFarmFailsafeAlertSoundVolume = value },
				{ it.spotFarmFailsafeAlertSoundPitch }, { config, value -> config.spotFarmFailsafeAlertSoundPitch = value },
				enabledWhen = spotFarmFailsafeAlert,
			)
			button("Play Sound", enabledWhen = spotFarmFailsafeAlert) { context ->
				val config = context.config
				XclipsenSoundPickerRenderer.preview(config.spotFarmFailsafeAlertSoundId, config.spotFarmFailsafeAlertSoundVolume, config.spotFarmFailsafeAlertSoundPitch)
			}
		}
		// The same clamping as the config manager's: ranges, the ordered min/max pairs, rules, spots and the sound id.
		normalize(SpotFarmOptions::normalize)
	}

	private val fireFreeze = moduleSettings(ConfigSection.FIRE_FREEZE) {
		group("Display") {
			toggle("Mob Timer", { it.fireFreezeMobTimerEnabled }, { config, value -> config.fireFreezeMobTimerEnabled = value })
			toggle("Freeze Timer", { it.fireFreezeFreezeTimerEnabled }, { config, value -> config.fireFreezeFreezeTimerEnabled = value })
			toggle("Strong Mobs Only", { it.fireFreezeStrongMobsOnly }, { config, value -> config.fireFreezeStrongMobsOnly = value })
			toggle("Box Frozen Mobs", { it.fireFreezeBoxFrozenMobsEnabled }, { config, value -> config.fireFreezeBoxFrozenMobsEnabled = value })
		}
		group("Circle") {
			toggle("Custom Circle", { it.fireFreezeCustomCircleEnabled }, { config, value -> config.fireFreezeCustomCircleEnabled = value })
			color("Circle Color", { it.fireFreezeCircleColorHex }, { config, value -> config.fireFreezeCircleColorHex = value })
			slider(
				"Radius Thickness", MIN_CIRCLE_WIDTH, MAX_CIRCLE_WIDTH, CIRCLE_WIDTH_STEP,
				{ it.fireFreezeCircleLineWidth.toDouble() }, { config, value -> config.fireFreezeCircleLineWidth = value.toFloat() },
			)
		}
		group("Alert") {
			toggle("Refreeze Alert", { it.fireFreezeRefreezeAlertEnabled }, { config, value -> config.fireFreezeRefreezeAlertEnabled = value })
			sound(
				"Alert Sound",
				{ it.fireFreezeRefreezeAlertSoundId }, { config, value -> config.fireFreezeRefreezeAlertSoundId = value },
				{ it.fireFreezeRefreezeAlertSoundVolume }, { config, value -> config.fireFreezeRefreezeAlertSoundVolume = value },
				{ it.fireFreezeRefreezeAlertSoundPitch }, { config, value -> config.fireFreezeRefreezeAlertSoundPitch = value },
				enabledWhen = refreezeAlertEnabled,
			)
			button("Preview Alert", enabledWhen = refreezeAlertEnabled) { context -> FireFreezeFeature.playAlertPreview(context.config) }
		}
		normalize { config ->
			config.fireFreezeCircleLineWidth = config.fireFreezeCircleLineWidth.coerceIn(MIN_CIRCLE_WIDTH.toFloat(), MAX_CIRCLE_WIDTH.toFloat())
		}
	}

	private val dailies = moduleSettings(ConfigSection.DAILIES) {
		group("Tasks") {
			button("Open Dailies", description = "Pick the dailies you do, see what is open and edit cooldowns.") { context ->
				when {
					!context.config.dailiesModuleEnabled -> context.showStatus("Enable the Dailies module first.")
					Minecraft.getInstance().player == null -> context.showStatus("Join a world to open the Dailies.")
					// saveAndOpen adopts the live Dailies state before saving, so nothing edited in the Dailies screen is reverted.
					else -> context.saveAndOpen { parent -> context.mod.openDailiesScreen(parent) }
				}
			}
		}
		group("Reminders") {
			toggle("Ready reminders", { it.dailiesReminderEnabled }, { config, value -> config.dailiesReminderEnabled = value })
			toggle("Reminder title", { it.dailiesReminderTitleEnabled }, { config, value -> config.dailiesReminderTitleEnabled = value }, enabledWhen = dailiesReminders)
			sound(
				"Reminder sound",
				{ it.dailiesReminderSoundId }, { config, value -> config.dailiesReminderSoundId = value },
				{ it.dailiesReminderSoundVolume }, { config, value -> config.dailiesReminderSoundVolume = value },
				{ it.dailiesReminderSoundPitch }, { config, value -> config.dailiesReminderSoundPitch = value },
				enabledWhen = dailiesReminders,
			)
			button("Test Sound", enabledWhen = dailiesReminders) { context ->
				val config = context.config
				XclipsenSoundPickerRenderer.preview(config.dailiesReminderSoundId, config.dailiesReminderSoundVolume, config.dailiesReminderSoundPitch)
			}
		}
		group("HUD") {
			toggle("HUD", { it.dailiesHudEnabled }, { config, value -> config.dailiesHudEnabled = value })
			intSlider(
				"HUD lines", DailiesCatalog.MIN_HUD_LINES, DailiesCatalog.MAX_HUD_LINES, 1,
				{ it.dailiesHudMaxLines.coerceIn(DailiesCatalog.MIN_HUD_LINES, DailiesCatalog.MAX_HUD_LINES) },
				{ config, value -> config.dailiesHudMaxLines = value },
				enabledWhen = dailiesHud,
			)
			toggle("Hide HUD when all done", { it.dailiesHudHideWhenDone }, { config, value -> config.dailiesHudHideWhenDone = value }, enabledWhen = dailiesHud)
			toggle("Show running cooldowns", { it.dailiesHudShowTimers }, { config, value -> config.dailiesHudShowTimers = value }, enabledWhen = dailiesHud)
		}
		normalize { config ->
			config.dailiesReminderSoundVolume = config.dailiesReminderSoundVolume.coerceIn(SoundSetting.MIN_VOLUME.toFloat(), SoundSetting.MAX_VOLUME.toFloat())
			config.dailiesReminderSoundPitch = config.dailiesReminderSoundPitch.coerceIn(SoundSetting.MIN_PITCH.toFloat(), SoundSetting.MAX_PITCH.toFloat())
			config.dailiesHudMaxLines = config.dailiesHudMaxLines.coerceIn(DailiesCatalog.MIN_HUD_LINES, DailiesCatalog.MAX_HUD_LINES)
		}
	}

	private val experiments = moduleSettings(ConfigSection.EXPERIMENTS) {
		group("Solvers") {
			toggle("Keep Items Visible", { it.autoExperimentsAutoPairs }, { config, value -> config.autoExperimentsAutoPairs = value })
			toggle("Auto Superpairs", { it.autoExperimentsAutoSuperpairs }, { config, value -> config.autoExperimentsAutoSuperpairs = value })
			toggle("Avoid XP Pairs", { it.autoExperimentsAvoidXpPairs }, { config, value -> config.autoExperimentsAvoidXpPairs = value })
			toggle("Auto Close", { it.autoExperimentsAutoClose }, { config, value -> config.autoExperimentsAutoClose = value })
			toggle("Get Max XP", { it.autoExperimentsGetMaxXp }, { config, value -> config.autoExperimentsGetMaxXp = value })
			toggle("Profit Tracker HUD", { it.autoExperimentsProfitTrackerEnabled }, { config, value -> config.autoExperimentsProfitTrackerEnabled = value })
		}
		group("Macro") {
			toggle("Macro: Guardian Pet", { it.autoExperimentsUseGuardianPet }, { config, value -> config.autoExperimentsUseGuardianPet = value })
			toggle("Macro: Buy Bonus Charges", { it.autoExperimentsBuyRenewals }, { config, value -> config.autoExperimentsBuyRenewals = value })
			number(
				"Serum Count", 0L, 3L,
				{ it.autoExperimentsSerumCount.toLong() }, { config, value -> config.autoExperimentsSerumCount = value.toInt() },
				placeholder = "0",
				invalidMessage = "Auto Experiments serum count must be a number.",
				rangeMessage = "Auto Experiments serum count must be between 0 and 3.",
				parse = ::parseTrimmedInt,
			)
			number(
				"Bonus Charges per Day (0-3)", 0L, 3L,
				{ it.autoExperimentsRenewalCount.toLong() }, { config, value -> config.autoExperimentsRenewalCount = value.toInt() },
				placeholder = "1",
				invalidMessage = "Auto Experiments bonus charges per day must be a number.",
				rangeMessage = "Auto Experiments bonus charges per day must be between 0 and 3.",
				parse = ::parseTrimmedInt,
				enabledWhen = { it.autoExperimentsBuyRenewals },
			)
		}
		group("Timing") {
			number(
				"Click Delay (ms)", 50L, Int.MAX_VALUE.toLong(),
				{ it.autoExperimentsClickDelayMs.toLong() }, { config, value -> config.autoExperimentsClickDelayMs = value.toInt() },
				placeholder = "200",
				invalidMessage = "Auto Experiments click delay must be a number.",
				rangeMessage = "Auto Experiments click delay must be at least 50 ms.",
				parse = ::parseTrimmedInt,
			)
			number(
				"Delay Variety (ms)", 0L, Int.MAX_VALUE.toLong(),
				{ it.autoExperimentsDelayVarietyMs.toLong() }, { config, value -> config.autoExperimentsDelayVarietyMs = value.toInt() },
				placeholder = "50",
				invalidMessage = "Auto Experiments delay variety must be a number.",
				rangeMessage = "Auto Experiments delay variety must be at least 0 ms.",
				parse = ::parseTrimmedInt,
			)
		}
	}

	private val auctionHouse = moduleSettings(ConfigSection.AUCTION_HOUSE) {
		group {
			toggle("Auto Copy Underbid", { it.auctionHouseAutoCopyUnderbidEnabled }, { config, value -> config.auctionHouseAutoCopyUnderbidEnabled = value })
			toggle("High Class Dice Sell Tracker", { it.highClassDiceTrackerEnabled }, { config, value -> config.highClassDiceTrackerEnabled = value })
		}
	}

	private val chimeraDrop = moduleSettings(ConfigSection.CHIMERA_DROP) {
		group {
			sound(
				"Sound",
				{ it.chimeraBookDropEffectsSoundId }, { config, value -> config.chimeraBookDropEffectsSoundId = value },
				{ it.chimeraBookDropEffectsSoundVolume }, { config, value -> config.chimeraBookDropEffectsSoundVolume = value },
				{ it.chimeraBookDropEffectsSoundPitch }, { config, value -> config.chimeraBookDropEffectsSoundPitch = value },
			)
			button("Test Effect") { context ->
				context.showStatus(
					if (ChimeraBookDropEffectsFeature.runTest(context.config)) "Triggered Chimera book effect test." else "Developer mode and the module must be enabled.",
				)
			}
		}
	}

	val modules: List<ModuleSettings> = listOf(auctionHouse, slayer, spotFarming, dailies, chimeraDrop, fireFreeze, experiments)
}
