package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.ConfigSection
import de.xclipsen.ircbridge.EspBoxStyle
import de.xclipsen.ircbridge.MineshaftAutoWarpFeature
import de.xclipsen.ircbridge.PickaxeAbilityCooldownFeature
import de.xclipsen.ircbridge.divan.DivanEndMode
import de.xclipsen.ircbridge.divan.DivanTools

/** Settings of the Mining category modules migrated to the declarative model. */
internal object MiningSettings {
	private val alertEnabled: ConfigCondition = { it.pickaxeAbilityCooldownAlertEnabled }

	private val pickaxeCooldown = moduleSettings(ConfigSection.PICKAXE_COOLDOWN) {
		group("General") {
			toggle("Show When Ready", { it.pickaxeAbilityCooldownShowReady }, { config, value -> config.pickaxeAbilityCooldownShowReady = value })
			toggle("Pickobulus Helper", { it.pickobulusHelperModuleEnabled }, { config, value -> config.pickobulusHelperModuleEnabled = value })
			toggle(
				"Block Abilities in Mineshaft",
				{ it.pickaxeAbilityBlockInMineshaftEnabled },
				{ config, value -> config.pickaxeAbilityBlockInMineshaftEnabled = value },
				description = "Right clicks with a drill or pickaxe only work on corpses.",
			)
		}
		group("Alert") {
			toggle("Enable Alert", { it.pickaxeAbilityCooldownAlertEnabled }, { config, value -> config.pickaxeAbilityCooldownAlertEnabled = value })
			text(
				"Alert Text",
				{ it.pickaxeAbilityCooldownAlertText },
				{ config, value -> config.pickaxeAbilityCooldownAlertText = value.trim() },
				placeholder = PickaxeAbilityCooldownFeature.DEFAULT_ALERT_TEXT,
				description = "%ability% is replaced by the ability name.",
				enabledWhen = alertEnabled,
			)
			sound(
				"Alert Sound",
				{ it.pickaxeAbilityCooldownAlertSoundId }, { config, value -> config.pickaxeAbilityCooldownAlertSoundId = value },
				{ it.pickaxeAbilityCooldownAlertSoundVolume }, { config, value -> config.pickaxeAbilityCooldownAlertSoundVolume = value },
				{ it.pickaxeAbilityCooldownAlertSoundPitch }, { config, value -> config.pickaxeAbilityCooldownAlertSoundPitch = value },
				enabledWhen = alertEnabled,
			)
			button("Preview Alert", enabledWhen = alertEnabled) { context -> PickaxeAbilityCooldownFeature.playAlertPreview(context.config) }
		}
		normalize { config ->
			config.pickaxeAbilityCooldownAlertText = config.pickaxeAbilityCooldownAlertText.trim().ifBlank { PickaxeAbilityCooldownFeature.DEFAULT_ALERT_TEXT }
		}
	}

	/** The Next Block Advisor's goal: true follows the commissions, false Mithril Powder. */
	private val ADVISOR_GOALS = listOf(true, false)

	private val commissionsHud: ConfigCondition = { it.commissionsHudEnabled }
	private val commissionsHighlight: ConfigCondition = { it.commissionsHighlightEnabled }
	private val miningSpreadAdvisor: ConfigCondition = { it.miningSpreadAdvisorEnabled }

	private val commissions = moduleSettings(ConfigSection.COMMISSIONS) {
		group("General") {
			toggle("Commissions HUD", { it.commissionsHudEnabled }, { config, value -> config.commissionsHudEnabled = value })
			toggle("Show Blocks Left", { it.commissionsHudShowLeft }, { config, value -> config.commissionsHudShowLeft = value }, enabledWhen = commissionsHud)
			toggle("Hide Finished Commissions", { it.commissionsHudHideDone }, { config, value -> config.commissionsHudHideDone = value }, enabledWhen = commissionsHud)
			toggle("Auto Claim (in /commissions)", { it.commissionsAutoClaimEnabled }, { config, value -> config.commissionsAutoClaimEnabled = value })
		}
		group("Highlight") {
			toggle("Highlight Commission Blocks", { it.commissionsHighlightEnabled }, { config, value -> config.commissionsHighlightEnabled = value })
			toggle("Highlight Mithril", { it.commissionsHighlightMithril }, { config, value -> config.commissionsHighlightMithril = value }, enabledWhen = commissionsHighlight)
			toggle("Highlight Titanium", { it.commissionsHighlightTitanium }, { config, value -> config.commissionsHighlightTitanium = value }, enabledWhen = commissionsHighlight)
			toggle("Visible Faces Only", { it.commissionsFaceOverlay }, { config, value -> config.commissionsFaceOverlay = value }, enabledWhen = commissionsHighlight)
		}
		group("Mineshaft") {
			toggle(
				"Highlight Mineshaft Portals",
				{ it.commissionsHighlightMineshaftPortals },
				{ config, value -> config.commissionsHighlightMineshaftPortals = value },
				description = "Box and tracer on every Mineshaft Portal in the Glacite Tunnels, with or without a commission.",
			)
		}
		group("Advisor") {
			dropdown(
				"Advisor Goal",
				ADVISOR_GOALS,
				{ followCommissions -> if (followCommissions) "Commissions" else "Powder" },
				{ it.commissionsAdvisorEnabled },
				{ config, value -> config.commissionsAdvisorEnabled = value },
				description = "The Next Block Advisor's goal: finish the commissions that count here as fast as possible, or Mithril Powder.",
			)
			toggle("Wait For Titanium Clusters", { it.commissionsTitaniumWait }, { config, value -> config.commissionsTitaniumWait = value }, enabledWhen = { it.commissionsAdvisorEnabled })
		}
	}

	private val miningSpread = moduleSettings(ConfigSection.MINING_SPREAD) {
		group("Spread") {
			toggle("Record Spreads", { it.miningSpreadRecordEnabled }, { config, value -> config.miningSpreadRecordEnabled = value })
			toggle("Show Last Spread", { it.miningSpreadShowLastEnabled }, { config, value -> config.miningSpreadShowLastEnabled = value })
			toggle("Likely Blocks Preview", { it.miningSpreadPreviewEnabled }, { config, value -> config.miningSpreadPreviewEnabled = value })
		}
		group("Advisor") {
			toggle("Next Block Advisor", { it.miningSpreadAdvisorEnabled }, { config, value -> config.miningSpreadAdvisorEnabled = value })
			toggle("Advisor Tracer", { it.miningSpreadAdvisorTracer }, { config, value -> config.miningSpreadAdvisorTracer = value }, enabledWhen = miningSpreadAdvisor)
			toggle("Show Follow-up (Then)", { it.miningSpreadAdvisorFollowUp }, { config, value -> config.miningSpreadAdvisorFollowUp = value }, enabledWhen = miningSpreadAdvisor)
			toggle("Advisor: Visible Faces Only", { it.miningSpreadAdvisorFaceOverlay }, { config, value -> config.miningSpreadAdvisorFaceOverlay = value }, enabledWhen = miningSpreadAdvisor)
		}
	}

	private val corpseEsp = moduleSettings(ConfigSection.CORPSE_ESP) {
		group {
			toggle("Lapis ESP", { it.corpseEspLapisEnabled }, { config, value -> config.corpseEspLapisEnabled = value })
			toggle("Tungsten ESP", { it.corpseEspTungstenEnabled }, { config, value -> config.corpseEspTungstenEnabled = value })
			toggle("Umber ESP", { it.corpseEspUmberEnabled }, { config, value -> config.corpseEspUmberEnabled = value })
			toggle("Vanguard ESP", { it.corpseEspVanguardEnabled }, { config, value -> config.corpseEspVanguardEnabled = value })
		}
	}

	private val chScanner = moduleSettings(ConfigSection.CH_SCANNER) {
		group("Targets") {
			toggle(
				"Crystal Places",
				{ it.chScannerCrystalsEnabled },
				{ config, value -> config.chScannerCrystalsEnabled = value },
				description = "King, Queen, City, Temple, Bal and the Mines of Divan with its gold height and how much of the hardstone under its gold is broken.",
			)
			toggle(
				"Mob and NPC Spots",
				{ it.chScannerMobSpotsEnabled },
				{ config, value -> config.chScannerMobSpotsEnabled = value },
				description = "Corleone Dock and Hole, Key Guardian Spiral and Tower, Xalx, Pete and Odawa.",
			)
			toggle(
				"Grottos and Dragon",
				{ it.chScannerGrottosEnabled },
				{ config, value -> config.chScannerGrottosEnabled = value },
				description = "Fairy Grottos with their magenta glass count, and the Golden Dragon nest with its eggs.",
			)
			toggle(
				"Worm Fishing",
				{ it.chScannerWormFishingEnabled },
				{ config, value -> config.chScannerWormFishingEnabled = value },
				description = "Open lava above y 63 in the Precursor Remnants and east of the Goblin Holdout.",
			)
		}
		group("Display") {
			dropdown(
				"Style",
				EspBoxStyle.entries,
				EspBoxStyle::displayName,
				{ EspBoxStyle.from(it.chScannerBoxStyle) },
				{ config, value -> config.chScannerBoxStyle = value.serializedName },
				description = "Box: a translucent box. Wireframe: its outline. Both: box and outline.",
			)
			toggle(
				"Tracer",
				{ it.chScannerTracerEnabled },
				{ config, value -> config.chScannerTracerEnabled = value },
				description = "Draws a line from the crosshair to every found place.",
			)
			toggle(
				"Chat Message",
				{ it.chScannerChatEnabled },
				{ config, value -> config.chScannerChatEnabled = value },
				description = "Posts each newly found place with its coordinates in chat.",
			)
			toggle(
				"Title",
				{ it.chScannerTitleEnabled },
				{ config, value -> config.chScannerTitleEnabled = value },
				description = "Shows each newly found place as a title on screen.",
			)
		}
	}

	private val divanBackpackMode: ConfigCondition = { DivanEndMode.from(it.divanMacroEndMode) == DivanEndMode.BACKPACK }

	private val divanTreasureMacro = moduleSettings(ConfigSection.DIVAN_TREASURE_MACRO) {
		group("Start") {
			macroStartSetup(
				{ it.divanMacroStartProfileId }, { config, value -> config.divanMacroStartProfileId = value },
				{ it.divanMacroStartLoadoutSlot }, { config, value -> config.divanMacroStartLoadoutSlot = value },
			)
		}
		group("All Tools") {
			dropdown(
				"When All Tools Are Found",
				DivanEndMode.entries,
				DivanEndMode::displayName,
				{ DivanEndMode.from(it.divanMacroEndMode) },
				{ config, value -> config.divanMacroEndMode = value.serializedName },
				description = "Once the four Scavenged tools are in your inventory: Keepers hands each to its Keeper and stops; " +
					"Backpack stores them (and any duplicates) with /bp and digs on; Stop stops with an All Tools title.",
			)
			intSlider(
				"Backpack From", DivanTools.MIN_BACKPACK, DivanTools.MAX_BACKPACK, 1,
				{ it.divanMacroBackpackFrom }, { config, value -> config.divanMacroBackpackFrom = value },
				description = "The first /bp slot the tools go into; a full backpack moves on to the next one up to Backpack To.",
				enabledWhen = divanBackpackMode,
			)
			intSlider(
				"Backpack To", DivanTools.MIN_BACKPACK, DivanTools.MAX_BACKPACK, 1,
				{ it.divanMacroBackpackTo }, { config, value -> config.divanMacroBackpackTo = value },
				description = "The last /bp slot tried; when every backpack of the range is full, the macro stops with the alarm.",
				enabledWhen = divanBackpackMode,
			)
		}
		group("Safety") {
			intSlider(
				"Max Runtime", 0, DivanTools.MAX_RUNTIME_MINUTES, MACRO_MINUTE_STEP,
				{ it.divanMacroMaxRuntimeMinutes }, { config, value -> config.divanMacroMaxRuntimeMinutes = value },
				{ minutes -> if (minutes == 0) "Off" else "$minutes min" },
				description = "Stops the macro after this long; Off runs it until you stop it.",
			)
			sound(
				"Alarm Sound",
				{ it.divanMacroAlarmSoundId }, { config, value -> config.divanMacroAlarmSoundId = value },
				{ it.divanMacroAlarmSoundVolume }, { config, value -> config.divanMacroAlarmSoundVolume = value },
				{ it.divanMacroAlarmSoundPitch }, { config, value -> config.divanMacroAlarmSoundPitch = value },
				description = "Plays when a failsafe stops the macro (a teleport or turn it did not make, damage, a changed hotbar, staff or your name in chat, a full inventory).",
			)
		}
		group("Display") {
			toggle(
				"Treasure Display",
				{ it.divanTreasureDisplayEnabled },
				{ config, value -> config.divanTreasureDisplayEnabled = value },
				description = "Marks the solved treasure spot with a box and a Treasure label while you hold the Metal Detector in the Mines of Divan, also without the macro.",
			)
			toggle(
				"Tracer",
				{ it.divanTreasureTracerEnabled },
				{ config, value -> config.divanTreasureTracerEnabled = value },
				description = "Draws a line from the crosshair to the solved treasure spot.",
				enabledWhen = { it.divanTreasureDisplayEnabled },
			)
		}
	}

	private val mineshaftAutoWarp = moduleSettings(ConfigSection.MINESHAFT_AUTOWARP) {
		group {
			text(
				"Corpse Rule",
				{ it.mineshaftAutoWarpCorpseRule },
				{ config, value -> config.mineshaftAutoWarpCorpseRule = value.trim() },
				placeholder = "lapis 2; vanguard 1",
				validate = MineshaftAutoWarpFeature::validateCorpseRule,
				description = "Warps when the shaft has these corpses: lapis, umber, tungsten, vanguard or total with a count. " +
					"Commas join requirements, ; separates alternatives.",
			)
			number(
				"Warp Delay (ms)", MIN_WARP_DELAY_MS, MAX_WARP_DELAY_MS,
				{ it.mineshaftAutoWarpDelayMs }, { config, value -> config.mineshaftAutoWarpDelayMs = value },
				placeholder = "3500",
				invalidMessage = "Mineshaft AutoWarp delay must be a number.",
				rangeMessage = "Mineshaft AutoWarp delay must be between 500 and 30000 ms.",
				parse = ::parseTrimmedLong,
			)
			number(
				"Warp Window (ms)", MIN_WARP_WINDOW_MS, MAX_WARP_WINDOW_MS,
				{ it.mineshaftAutoWarpWindowMs }, { config, value -> config.mineshaftAutoWarpWindowMs = value },
				placeholder = "55000",
				invalidMessage = "Mineshaft AutoWarp window must be a number.",
				rangeMessage = "Mineshaft AutoWarp window must be between 5000 and 60000 ms.",
				parse = ::parseTrimmedLong,
			)
		}
		group("Invites") {
			text(
				"Invite Players",
				{ it.mineshaftAutoWarpInviteNames },
				{ config, value -> config.mineshaftAutoWarpInviteNames = value.trim() },
				placeholder = "Friend1, Friend2",
				maxLength = MAX_INVITE_TEXT_LENGTH,
				validate = MineshaftAutoWarpFeature::validateInviteNames,
				description = "In your own shaft whose corpses match the rule, invites these players (up to 8, separated by commas) " +
					"when they are not in your party and warps each one in as they join, until the shaft is full or caves in.",
			)
			intSlider(
				"Invite Timeout", MIN_INVITE_TIMEOUT_S, MAX_INVITE_TIMEOUT_S, 5,
				{ it.mineshaftAutoWarpInviteTimeoutSeconds }, { config, value -> config.mineshaftAutoWarpInviteTimeoutSeconds = value },
				format = { "${it}s" },
				description = "Gives up on an invited player who has not joined after this long; the others are still warped.",
				enabledWhen = { it.mineshaftAutoWarpInviteNames.isNotBlank() },
			)
		}
		normalize { config ->
			config.mineshaftAutoWarpCorpseRule = config.mineshaftAutoWarpCorpseRule.trim()
			config.mineshaftAutoWarpInviteNames = config.mineshaftAutoWarpInviteNames.trim()
		}
	}

	val modules: List<ModuleSettings> = listOf(pickaxeCooldown, commissions, miningSpread, corpseEsp, chScanner, divanTreasureMacro, mineshaftAutoWarp)

	/** Like the classic ClickGUI's `text.trim().toLong()`: no separators. */
	private fun parseTrimmedLong(raw: String): Long? = raw.trim().toLongOrNull()

	/** Minute steps of the Max Runtime slider; finer steps would be lost to the slider's pixel resolution. */
	private const val MACRO_MINUTE_STEP = 5
	private const val MIN_WARP_DELAY_MS = 500L
	private const val MAX_WARP_DELAY_MS = 30_000L
	private const val MIN_WARP_WINDOW_MS = 5_000L
	private const val MAX_WARP_WINDOW_MS = 60_000L
	private const val MIN_INVITE_TIMEOUT_S = 10
	private const val MAX_INVITE_TIMEOUT_S = 60
	private const val MAX_INVITE_TEXT_LENGTH = 200
}
