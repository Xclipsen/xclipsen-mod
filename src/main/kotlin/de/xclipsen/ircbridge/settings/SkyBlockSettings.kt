package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.ChimeraBookDropEffectsFeature
import de.xclipsen.ircbridge.ConfigSection
import de.xclipsen.ircbridge.DailiesCatalog
import de.xclipsen.ircbridge.EspBoxStyle
import de.xclipsen.ircbridge.FireFreezeFeature
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.SlayerFeature
import de.xclipsen.ircbridge.XclipsenSoundPickerRenderer
import de.xclipsen.ircbridge.fairysouls.AutoFairySoulsBot
import de.xclipsen.ircbridge.fairysouls.FairySouls
import de.xclipsen.ircbridge.mobkill.MobKillingBot
import de.xclipsen.ircbridge.slayer.MaddoxFlow
import de.xclipsen.ircbridge.slayer.SlayerTiers
import net.minecraft.client.Minecraft
import java.util.Locale

/** Settings of the SkyBlock category modules. */
internal object SkyBlockSettings {
	private const val MAX_MAGIC_FIND = 900
	private const val MAGIC_FIND_STEP = 25
	private const val MIN_CIRCLE_WIDTH = 1.0
	private const val MAX_CIRCLE_WIDTH = 8.0
	private const val CIRCLE_WIDTH_STEP = 0.1
	private const val HOTBAR_SLOTS = 9
	private const val MIN_HEAL_PERCENT = 10
	private const val MAX_HEAL_PERCENT = 90
	private const val HEAL_PERCENT_STEP = 5
	private const val PURSE_STEP = 100_000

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

	private val svenSolver = moduleSettings(ConfigSection.SVEN_SOLVER) {
		group {
			toggle(
				"Highlight",
				{ it.svenSolverHighlightEnabled },
				{ config, value -> config.svenSolverHighlightEnabled = value },
				description = "Draws a glowing outline around the target.",
			)
			toggle(
				"Box",
				{ it.svenSolverBoxEnabled },
				{ config, value -> config.svenSolverBoxEnabled = value },
				description = "Draws a box around the target, seen through walls.",
			)
			dropdown(
				"Style",
				EspBoxStyle.entries,
				EspBoxStyle::displayName,
				{ EspBoxStyle.from(it.svenSolverBoxStyle) },
				{ config, value -> config.svenSolverBoxStyle = value.serializedName },
				description = "Box: a translucent box. Wireframe: its outline. Both: box and outline.",
				enabledWhen = { it.svenSolverBoxEnabled },
			)
			toggle(
				"Tracer",
				{ it.svenSolverTracerEnabled },
				{ config, value -> config.svenSolverTracerEnabled = value },
				description = "Draws a line from the crosshair to the target.",
			)
			color(
				"Color",
				{ it.svenSolverColorHex },
				{ config, value -> config.svenSolverColorHex = value },
				description = "Color of the outline, box and tracer.",
			)
			toggle(
				"Only Target Glows",
				{ it.svenSolverOnlyTargetGlows },
				{ config, value -> config.svenSolverOnlyTargetGlows = value },
				description = "Hypixel lets your boss and all its wolves glow. On: while the target is known, the others stop glowing.",
			)
		}
		group("Fight Log") {
			toggle(
				"Write Fight Log",
				{ it.svenSolverFightLogEnabled },
				{ config, value -> config.svenSolverFightLogEnabled = value },
				description = "Writes one text file per Sven fight to config/Xclipsen/sven-log, only on this computer. Keeps the last 20.",
			)
		}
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
			macroStartSetup(
				{ it.autoExperimentsStartProfileId }, { config, value -> config.autoExperimentsStartProfileId = value },
				{ it.autoExperimentsStartLoadoutSlot }, { config, value -> config.autoExperimentsStartLoadoutSlot = value },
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

	private fun slotLabel(slot: Int, none: String): String = if (slot == 0) none else "Slot $slot"

	private val mobKillingHeals: ConfigCondition = { it.mobKillingHealSlot > 0 }
	private val mobKillingSlayer: ConfigCondition = { it.mobKillingSlayerEnabled }

	private fun purseLabel(coins: Int): String = when {
		coins == 0 -> "None"
		coins < 1_000_000 -> "${coins / 1_000}k coins"
		else -> String.format(Locale.ROOT, "%.1fM coins", coins / 1_000_000.0)
	}

	private val mobKilling = moduleSettings(ConfigSection.MOB_KILLING) {
		group("Mobs") {
			button("Open Mob List", description = "The mobs the bot kills: type a name, or pick from the ones around you. Also /xclipsen mobkilling.") { context ->
				context.saveAndOpen { parent -> context.mod.openMobKillingScreen(parent) }
			}
			intSlider(
				"Weapon", 1, HOTBAR_SLOTS, 1,
				{ it.mobKillingWeaponSlot }, { config, value -> config.mobKillingWeaponSlot = value },
				{ slotLabel(it, "") },
				description = "The hotbar slot of the weapon it hits with (left click). A mob in the list can have its own.",
			)
			toggle(
				"Wither Impact",
				{ it.mobKillingWitherImpact }, { config, value -> config.mobKillingWitherImpact = value },
				description = "With a Hyperion that has all three Wither Scrolls as the weapon, the bot right-clicks into the mobs: it teleports up to 10 blocks and hits " +
					"all around. Without the mana for it, it hits with the left click. Not in the Rift.",
			)
			intSlider(
				"Blowgun", 0, HOTBAR_SLOTS, 1,
				{ it.mobKillingBlowgunSlot }, { config, value -> config.mobKillingBlowgunSlot = value },
				{ slotLabel(it, "None") },
				description = "The hotbar slot of a Berberis Blowgun, only for the Puffs on the Rift's Mountaintop: it shoots one once enough of them hang together. Without it the " +
					"weapon takes those that hang low enough.",
				enabledWhen = { config -> config.mobKillingRules.any { it.enabled && it.isPuffs() } },
			)
			macroToggleKey { MobKillingBot.toggleKey }
			macroStartSetup(
				{ it.mobKillingStartProfileId }, { config, value -> config.mobKillingStartProfileId = value },
				{ it.mobKillingStartLoadoutSlot }, { config, value -> config.mobKillingStartLoadoutSlot = value },
			)
			toggle(
				"HUD",
				{ it.mobKillingHudEnabled }, { config, value -> config.mobKillingHudEnabled = value },
				description = "Shows what the bot is doing, the kills, coins (Motes in the Rift), drops and their value, each per hour too.",
			)
		}
		group("Slayer") {
			toggle(
				"Revenant Slayer",
				{ it.mobKillingSlayerEnabled }, { config, value -> config.mobKillingSlayerEnabled = value },
				description = "Runs Revenant Horror quests while it kills the zombies of your list: your own boss first, then your own minibosses. When a quest is over and " +
					"Auto-Slayer starts no new one, it calls Maddox on your Abiphone and clicks through his menus. Not in the Rift.",
			)
			intSlider(
				"Quest Tier", SlayerTiers.MIN, SlayerTiers.MAX, 1,
				{ it.mobKillingSlayerTier }, { config, value -> config.mobKillingSlayerTier = value },
				{ "Tier ${SlayerTiers.roman(it)}" },
				description = "The tier of the first quest; after a quest the same tier comes again. The boss of tier V takes no damage from abilities: the bot only left-clicks it.",
				enabledWhen = mobKillingSlayer,
			)
			intSlider(
				"Boss Weapon", 0, HOTBAR_SLOTS, 1,
				{ it.mobKillingBossWeaponSlot }, { config, value -> config.mobKillingBossWeaponSlot = value },
				{ slotLabel(it, "Weapon") },
				description = "The hotbar slot of the weapon for your own boss, such as a melee weapon for tier V.",
				enabledWhen = mobKillingSlayer,
			)
			intSlider(
				"Miniboss Weapon", 0, HOTBAR_SLOTS, 1,
				{ it.mobKillingMinibossWeaponSlot }, { config, value -> config.mobKillingMinibossWeaponSlot = value },
				{ slotLabel(it, "Weapon") },
				description = "The hotbar slot of the weapon for the minibosses, such as a Reaper Falchion: the bot left-clicks them with it.",
				enabledWhen = mobKillingSlayer,
			)
			intSlider(
				"Minimum Purse", 0, MaddoxFlow.MOST_MIN_PURSE, PURSE_STEP,
				{ it.mobKillingSlayerMinPurse }, { config, value -> config.mobKillingSlayerMinPurse = value },
				::purseLabel,
				description = "No new quest when its cost would leave fewer coins than this in the purse.",
				enabledWhen = mobKillingSlayer,
			)
		}
		group("Healing") {
			intSlider(
				"Heal Item", 0, HOTBAR_SLOTS, 1,
				{ it.mobKillingHealSlot }, { config, value -> config.mobKillingHealSlot = value },
				{ slotLabel(it, "None") },
				description = "The hotbar slot of a healing item it right-clicks, such as a Healing Melon or a wand. Without mana for it the bot keeps away from the mobs " +
					"until there is some; in the Rift it stops with the alarm when the item is used up.",
			)
			intSlider(
				"Heal Below", MIN_HEAL_PERCENT, MAX_HEAL_PERCENT, HEAL_PERCENT_STEP,
				{ it.mobKillingHealBelowPercent }, { config, value -> config.mobKillingHealBelowPercent = value },
				{ "$it %" },
				description = "Heals once the health is below this share of the full health.",
				enabledWhen = mobKillingHeals,
			)
			toggle(
				"Warp With Heal Mana",
				{ it.mobKillingWarpWithHealMana }, { config, value -> config.mobKillingWarpWithHealMana = value },
				description = "In the Rift the bot always keeps the mana for one heal, so it warps with the Aspect of the Leech only when you have more than both cost. " +
					"On: at 90 % health or more a warp may take that mana too.",
				enabledWhen = mobKillingHeals,
			)
		}
		group("Safety") {
			toggle(
				"Random Breaks",
				{ it.mobKillingBreaksEnabled }, { config, value -> config.mobKillingBreaksEnabled = value },
				description = "Stands still for 1 to 3 minutes every 20 to 40 minutes. Never in the Rift, where the time runs out.",
			)
			sound(
				"Alarm Sound",
				{ it.mobKillingAlarmSoundId }, { config, value -> config.mobKillingAlarmSoundId = value },
				{ it.mobKillingAlarmSoundVolume }, { config, value -> config.mobKillingAlarmSoundVolume = value },
				{ it.mobKillingAlarmSoundPitch }, { config, value -> config.mobKillingAlarmSoundPitch = value },
				description = "Plays when the bot had to stop: a teleport or turn it did not make, a changed hotbar item, a death, staff or your name in chat, no heal item left.",
			)
		}
	}

	private val allSoulIslands: ConfigCondition = { it.autoFairySoulsAllIslands }

	private fun SettingGroupBuilder.soulIslandToggle(island: IslandType) = toggle(
		island.displayName, { island.name !in it.autoFairySoulsIslandsOff },
		{ config, value -> if (value) config.autoFairySoulsIslandsOff.remove(island.name) else config.autoFairySoulsIslandsOff.add(island.name) },
		enabledWhen = allSoulIslands,
	)

	private val autoFairySouls = moduleSettings(ConfigSection.AUTO_FAIRY_SOULS) {
		group("Macro") {
			macroToggleKey { AutoFairySoulsBot.toggleKey }
			macroStartSetup(
				{ it.autoFairySoulsStartProfileId }, { config, value -> config.autoFairySoulsStartProfileId = value },
				{ it.autoFairySoulsStartLoadoutSlot }, { config, value -> config.autoFairySoulsStartLoadoutSlot = value },
			)
			toggle(
				"Show Left Out Souls",
				{ it.autoFairySoulsShowLeftOut }, { config, value -> config.autoFairySoulsShowLeftOut = value },
				description = "After a run, boxes with the reason on the souls it could not get, until you find them or start it again.",
			)
			toggle(
				"HUD",
				{ it.autoFairySoulsHudEnabled }, { config, value -> config.autoFairySoulsHudEnabled = value },
				description = "Shows what the bot is doing, the island, the soul it goes to and how many of the island are found.",
			)
		}
		group("Islands") {
			toggle(
				"All Islands",
				{ it.autoFairySoulsAllIslands }, { config, value -> config.autoFairySoulsAllIslands = value },
				description = "Goes on with the next island by /warp or portal and exchanges the souls at Tia the Fairy at the end. Off: it stops after the island you are on.",
			)
			// Also those no `/warp` or portal may lead to: the bot says why it leaves them out.
			FairySouls.islands.forEach { soulIslandToggle(it) }
		}
		group("Safety") {
			toggle(
				"Random Breaks",
				{ it.autoFairySoulsBreaksEnabled }, { config, value -> config.autoFairySoulsBreaksEnabled = value },
				description = "Stands still for 1 to 3 minutes every 20 to 40 minutes, between two souls.",
			)
			sound(
				"Alarm Sound",
				{ it.autoFairySoulsAlarmSoundId }, { config, value -> config.autoFairySoulsAlarmSoundId = value },
				{ it.autoFairySoulsAlarmSoundVolume }, { config, value -> config.autoFairySoulsAlarmSoundVolume = value },
				{ it.autoFairySoulsAlarmSoundPitch }, { config, value -> config.autoFairySoulsAlarmSoundPitch = value },
				description = "Plays when the bot had to stop: a teleport or turn it did not make, a fall or lava it does not get out of, staff or your name in chat.",
			)
		}
	}

	val modules: List<ModuleSettings> = listOf(auctionHouse, slayer, svenSolver, dailies, mobKilling, autoFairySouls, chimeraDrop, fireFreeze, experiments)
}
