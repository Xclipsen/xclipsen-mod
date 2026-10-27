package de.xclipsen.ircbridge

import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import org.lwjgl.glfw.GLFW
import java.util.Locale

/**
 * The ClickGUI module registry: every module and option is declared here once. Adding a module means adding one entry
 * (plus its config field in [BridgeConfig]); the screen derives layout, drawing, and input from these descriptors.
 */
object ClickGuiModules {
	fun create(): List<ClickGuiModule> {
		val mobEntries by lazy {
			MobModelCatalog.ids().map { ClickGuiListEntry(it, MobModelCatalog.displayName(it)) }
		}
		return listOf(
			// Mining
			module(
				"commissions", "Commissions",
				"Mining island commission HUD with remaining Mithril/Titanium, block highlights for active commissions, Next Block Advisor goal, and auto-claim in /commissions.",
				ClickGuiCategory.MINING, { it.commissionsModuleEnabled }, { c, v -> c.commissionsModuleEnabled = v },
				toggle("Commissions HUD", { it.commissionsHudEnabled }, { c, v -> c.commissionsHudEnabled = v }),
				toggle("Show Blocks Left", { it.commissionsHudShowLeft }, { c, v -> c.commissionsHudShowLeft = v }, { it.commissionsHudEnabled }),
				toggle("Hide Finished Commissions", { it.commissionsHudHideDone }, { c, v -> c.commissionsHudHideDone = v }, { it.commissionsHudEnabled }),
				toggle("Highlight Commission Blocks", { it.commissionsHighlightEnabled }, { c, v -> c.commissionsHighlightEnabled = v }),
				toggle("Highlight Mithril", { it.commissionsHighlightMithril }, { c, v -> c.commissionsHighlightMithril = v }, { it.commissionsHighlightEnabled }),
				toggle("Highlight Titanium", { it.commissionsHighlightTitanium }, { c, v -> c.commissionsHighlightTitanium = v }, { it.commissionsHighlightEnabled }),
				toggle("Visible Faces Only", { it.commissionsFaceOverlay }, { c, v -> c.commissionsFaceOverlay = v }, { it.commissionsHighlightEnabled }),
				// The Next Block Advisor's goal: finish the commissions that count here as fast as possible, or Mithril Powder.
				ClickGuiOption.Choice(
					"Advisor Goal", 2, { if (it == 0) "Commissions" else "Powder" },
					{ if (it.commissionsAdvisorEnabled) 0 else 1 }, { c, v -> c.commissionsAdvisorEnabled = v == 0 },
				),
				toggle("Wait For Titanium Clusters", { it.commissionsTitaniumWait }, { c, v -> c.commissionsTitaniumWait = v }, { it.commissionsAdvisorEnabled }),
				toggle("Auto Claim (in /commissions)", { it.commissionsAutoClaimEnabled }, { c, v -> c.commissionsAutoClaimEnabled = v }),
				hudLink("commissions"),
			),
			module(
				"mining_spread", "Mining Spread",
				"Records Mining Spread breaks on the mining islands, marks the last spread, previews likely blocks, and advises the next ore block. /xclipsen miningspread stats.",
				ClickGuiCategory.MINING, { it.miningSpreadModuleEnabled }, { c, v -> c.miningSpreadModuleEnabled = v },
				toggle("Record Spreads", { it.miningSpreadRecordEnabled }, { c, v -> c.miningSpreadRecordEnabled = v }),
				toggle("Show Last Spread", { it.miningSpreadShowLastEnabled }, { c, v -> c.miningSpreadShowLastEnabled = v }),
				toggle("Likely Blocks Preview", { it.miningSpreadPreviewEnabled }, { c, v -> c.miningSpreadPreviewEnabled = v }),
				toggle("Next Block Advisor", { it.miningSpreadAdvisorEnabled }, { c, v -> c.miningSpreadAdvisorEnabled = v }),
				toggle("Advisor Tracer", { it.miningSpreadAdvisorTracer }, { c, v -> c.miningSpreadAdvisorTracer = v }, { it.miningSpreadAdvisorEnabled }),
				toggle("Show Follow-up (Then)", { it.miningSpreadAdvisorFollowUp }, { c, v -> c.miningSpreadAdvisorFollowUp = v }, { it.miningSpreadAdvisorEnabled }),
				toggle("Advisor: Visible Faces Only", { it.miningSpreadAdvisorFaceOverlay }, { c, v -> c.miningSpreadAdvisorFaceOverlay = v }, { it.miningSpreadAdvisorEnabled }),
			),
			module(
				"pickaxe_cooldown", "Pickaxe Cooldown",
				"Mining ability cooldown HUD with ready alert (title and sound) and the Pickobulus Helper for surface blocks.",
				ClickGuiCategory.MINING, { it.pickaxeAbilityCooldownModuleEnabled }, { c, v -> c.pickaxeAbilityCooldownModuleEnabled = v },
				toggle("Show When Ready", { it.pickaxeAbilityCooldownShowReady }, { c, v -> c.pickaxeAbilityCooldownShowReady = v }),
				toggle("Pickobulus Helper", { it.pickobulusHelperModuleEnabled }, { c, v -> c.pickobulusHelperModuleEnabled = v }),
				ClickGuiOption.Group(
					"Ready Alert",
					listOf(
						toggle("Enable Alert", { it.pickaxeAbilityCooldownAlertEnabled }, { c, v -> c.pickaxeAbilityCooldownAlertEnabled = v }),
						ClickGuiOption.Text(
							"Alert Text", PickaxeAbilityCooldownFeature.DEFAULT_ALERT_TEXT, { it.pickaxeAbilityCooldownAlertText },
							{ c, raw ->
								c.pickaxeAbilityCooldownAlertText = raw.trim().ifBlank { PickaxeAbilityCooldownFeature.DEFAULT_ALERT_TEXT }
								null
							},
							enabledWhen = { it.pickaxeAbilityCooldownAlertEnabled },
						),
						sound(
							"Alert Sound",
							{ it.pickaxeAbilityCooldownAlertSoundId }, { c, v -> c.pickaxeAbilityCooldownAlertSoundId = v },
							{ it.pickaxeAbilityCooldownAlertSoundVolume }, { c, v -> c.pickaxeAbilityCooldownAlertSoundVolume = v },
							{ it.pickaxeAbilityCooldownAlertSoundPitch }, { c, v -> c.pickaxeAbilityCooldownAlertSoundPitch = v },
							preview = { c, _ -> PickaxeAbilityCooldownFeature.playAlertPreview(c) },
							enabledWhen = { it.pickaxeAbilityCooldownAlertEnabled },
						),
					),
					expandedByDefault = false,
				),
				hudLink("pickaxe_ability_cooldown", "pickaxe_ability_ready_alert"),
			),
			module(
				"corpse_esp", "Corpse ESP",
				"Highlights Glacite Mineshaft corpses (Lapis, Tungsten, Umber, Vanguard) by armor-stand helmet.",
				ClickGuiCategory.MINING, { it.corpseEspModuleEnabled }, { c, v -> c.corpseEspModuleEnabled = v },
				toggle("Lapis ESP", { it.corpseEspLapisEnabled }, { c, v -> c.corpseEspLapisEnabled = v }),
				toggle("Tungsten ESP", { it.corpseEspTungstenEnabled }, { c, v -> c.corpseEspTungstenEnabled = v }),
				toggle("Umber ESP", { it.corpseEspUmberEnabled }, { c, v -> c.corpseEspUmberEnabled = v }),
				toggle("Vanguard ESP", { it.corpseEspVanguardEnabled }, { c, v -> c.corpseEspVanguardEnabled = v }),
			),
			module(
				"mineshaft_autowarp", "Mineshaft AutoWarp",
				"Requests party lead and party-warps when a Glacite Mineshaft has the configured corpse counts.",
				ClickGuiCategory.MINING, { it.mineshaftAutoWarpModuleEnabled }, { c, v -> c.mineshaftAutoWarpModuleEnabled = v },
				ClickGuiOption.Text(
					"Corpse Rule", "lapis 2; vanguard 1", { it.mineshaftAutoWarpCorpseRule },
					{ c, raw ->
						val rule = raw.trim()
						MineshaftAutoWarpFeature.validateCorpseRule(rule) ?: run {
							c.mineshaftAutoWarpCorpseRule = rule
							null
						}
					},
				),
				ClickGuiOption.Text(
					"Warp Delay (ms)", "3500", { it.mineshaftAutoWarpDelayMs.toString() },
					{ c, raw ->
						val value = raw.trim().toLongOrNull()
						when {
							value == null -> "Mineshaft AutoWarp delay must be a number."
							value < 500L -> "Mineshaft AutoWarp delay must be at least 500 ms."
							else -> {
								c.mineshaftAutoWarpDelayMs = value
								null
							}
						}
					},
				),
				ClickGuiOption.Text(
					"Warp Window (ms)", "55000", { it.mineshaftAutoWarpWindowMs.toString() },
					{ c, raw ->
						val value = raw.trim().toLongOrNull()
						when {
							value == null -> "Mineshaft AutoWarp window must be a number."
							value !in 5_000L..60_000L -> "Mineshaft AutoWarp window must be between 5000 and 60000 ms."
							else -> {
								c.mineshaftAutoWarpWindowMs = value
								null
							}
						}
					},
				),
			),

			// Garden
			module(
				"pest_timer", "Pest Timer",
				"Garden pest cooldown HUD, PEST SWAP title countdown before pests can spawn, spawn alert with sound, Finnegan perk, and repeat until the Loadouts menu.",
				ClickGuiCategory.GARDEN, { it.pestTimerModuleEnabled }, { c, v -> c.pestTimerModuleEnabled = v },
				intSlider("Warn Before (s)", PestTimerFeature.MIN_WARN_SECONDS, PestTimerFeature.MAX_WARN_SECONDS, 1, { it.pestTimerWarnSeconds }, { c, v -> c.pestTimerWarnSeconds = v }),
				toggle("Custom Cooldown", { it.pestTimerCustomCooldownEnabled }, { c, v -> c.pestTimerCustomCooldownEnabled = v }),
				toggle(
					"Finnegan Perk (-60s)",
					{ it.pestTimerFinneganEnabled },
					{ c, v ->
						c.pestTimerFinneganEnabled = v
						c.pestTimerCustomCooldownSeconds = PestTimerFeature.cooldownAfterFinneganToggle(c.pestTimerCustomCooldownSeconds, v)
					},
					{ it.pestTimerCustomCooldownEnabled },
				),
				intSlider(
					"Cooldown (s)", PestTimerFeature.SLIDER_MIN_SECONDS, PestTimerFeature.SLIDER_MAX_SECONDS, PestTimerFeature.COOLDOWN_STEP_SECONDS,
					{ it.pestTimerCustomCooldownSeconds },
					{ c, v -> c.pestTimerCustomCooldownSeconds = PestTimerFeature.normalizeCooldownSeconds(v, c.pestTimerFinneganEnabled) },
					{ it.pestTimerCustomCooldownEnabled },
				),
				toggle("Repeat Until Loadouts", { it.pestTimerRepeatUntilLoadout }, { c, v -> c.pestTimerRepeatUntilLoadout = v }),
				toggle("Show HUD", { it.pestTimerHudEnabled }, { c, v -> c.pestTimerHudEnabled = v }),
				toggle("Title Alerts", { it.pestTimerTitleEnabled }, { c, v -> c.pestTimerTitleEnabled = v }),
				toggle("Spawn Alert", { it.pestTimerSpawnAlertEnabled }, { c, v -> c.pestTimerSpawnAlertEnabled = v }),
				sound(
					"Alert Sound",
					{ it.pestTimerSoundId }, { c, v -> c.pestTimerSoundId = v },
					{ it.pestTimerSoundVolume }, { c, v -> c.pestTimerSoundVolume = v },
					{ it.pestTimerSoundPitch }, { c, v -> c.pestTimerSoundPitch = v },
					preview = { c, actions ->
						PestTimerFeature.playPreview(c)
						actions.status("Played the pest timer sound.", ClickGuiSeverity.INFO)
					},
				),
				hudLink("pest_timer"),
			),
			module(
				"mousemat", "Mousemat",
				"Locks the camera after a Squeaky Mousemat snap in your Garden and after warping back; unlocks on jumping, Plot or Barn teleports, or a hotbar change.",
				ClickGuiCategory.GARDEN, { it.mousematModuleEnabled }, { c, v -> c.mousematModuleEnabled = v },
				toggle("Auto Lock", { it.mousematAutoLockEnabled }, { c, v -> c.mousematAutoLockEnabled = v }),
				toggle("Unlock on Hotbar Change", { it.mousematUnlockOnHotbarChange }, { c, v -> c.mousematUnlockOnHotbarChange = v }, { it.mousematAutoLockEnabled }),
				hudLink("mousemat_lock"),
			),
			module(
				"auto_set_spawn", "Auto Set Spawn",
				"Runs /setspawn in your Garden before leaving the island and on server restart notices, so /warp garden returns you there.",
				ClickGuiCategory.GARDEN, { it.autoSetSpawnModuleEnabled }, { c, v -> c.autoSetSpawnModuleEnabled = v },
			),
			module(
				"visitor_helper", "Visitor Helper",
				"Syncs Garden visitors from the Logbook and guides to missing Visitor NPCs with ESP and tracers on every NPC island.",
				ClickGuiCategory.GARDEN, { it.visitorHelperModuleEnabled }, { c, v -> c.visitorHelperModuleEnabled = v },
				toggle("ESP", { it.visitorHelperEspEnabled }, { c, v -> c.visitorHelperEspEnabled = v }),
				toggle("Tracer", { it.visitorHelperTracerEnabled }, { c, v -> c.visitorHelperTracerEnabled = v }),
				toggle("Only Nearest Tracer", { it.visitorHelperNearestTracerOnly }, { c, v -> c.visitorHelperNearestTracerOnly = v }, { it.visitorHelperTracerEnabled }),
				toggle("Logbook Checkmarks", { it.visitorHelperLogbookChecksEnabled }, { c, v -> c.visitorHelperLogbookChecksEnabled = v }),
				toggle("Include Unread Visitors", { it.visitorHelperIncludeUnknown }, { c, v -> c.visitorHelperIncludeUnknown = v }),
			),

			// Galatea & Safari
			module(
				"hideonleaf_helper", "Hideonleaf Helper",
				"Shulker glow and tracer line, lost fight alert, Shard Tracker HUD, and shared fight data for Hideonleaf on Galatea.",
				ClickGuiCategory.GALATEA, { it.hideonleafHelperEnabled }, { c, v -> c.hideonleafHelperEnabled = v },
				toggle("Shulker Glow", { it.shulkerGlowEnabled }, { c, v -> c.shulkerGlowEnabled = v }),
				color("Shulker Color", { it.shulkerGlowColorHex }, { c, v -> c.shulkerGlowColorHex = v }),
				color("Projectile Color", { it.shulkerProjectileGlowColorHex }, { c, v -> c.shulkerProjectileGlowColorHex = v }),
				color("Line Color", { it.shulkerTracerLineColorHex }, { c, v -> c.shulkerTracerLineColorHex = v }),
				ClickGuiOption.Choice(
					"Shulker Line", SHULKER_LINE_MODES.size, { SHULKER_LINE_MODES[it] },
					{ it.shulkerTracerLineMode.coerceIn(0, SHULKER_LINE_MODES.lastIndex) },
					{ c, v ->
						c.shulkerTracerLineMode = v
						c.shulkerTracerLineEnabled = v > 0
					},
				),
				ClickGuiOption.Slider("Line Width", 1.0f, 8.0f, 0.1f, { it.shulkerTracerLineWidth }, { c, v -> c.shulkerTracerLineWidth = v }, ::oneDecimal),
				toggle("Lost Fight Alert", { it.hideonleafLostFightAlertEnabled }, { c, v -> c.hideonleafLostFightAlertEnabled = v }),
				toggle("Share Data", { it.hideonleafShareDataEnabled }, { c, v -> c.hideonleafShareDataEnabled = v }),
				toggle("Shard Tracker", { it.shardTrackerEnabled }, { c, v -> c.shardTrackerEnabled = v }),
				sound(
					"Lost Fight Sound",
					{ it.hideonleafLostFightAlertSoundId }, { c, v -> c.hideonleafLostFightAlertSoundId = v },
					{ it.hideonleafLostFightAlertSoundVolume }, { c, v -> c.hideonleafLostFightAlertSoundVolume = v },
					{ it.hideonleafLostFightAlertSoundPitch }, { c, v -> c.hideonleafLostFightAlertSoundPitch = v },
					preview = { c, actions -> actions.mod.playHideonleafLostFightSound(c) },
					enabledWhen = { it.hideonleafLostFightAlertEnabled },
				),
				ClickGuiOption.Button(
					"Reset Total",
					{ _, actions ->
						HideonleafShardTracker.resetTotal()
						actions.status("Hideonleaf total data reset.", ClickGuiSeverity.SUCCESS)
					},
					confirm = true,
					confirmMessage = "Click again to reset Hideonleaf total data.",
					danger = true,
				),
				hudLink("hideonleaf_lost_fight_alert", "hideonleaf_shard_tracker"),
			),
			module(
				"purple_terracotta", "Purple Terracotta",
				"Outlines purple terracotta blocks through walls.",
				ClickGuiCategory.GALATEA, { it.purpleTerracottaHighlightModuleEnabled }, { c, v -> c.purpleTerracottaHighlightModuleEnabled = v },
				color("Outline Color", { it.purpleTerracottaHighlightColorHex }, { c, v -> c.purpleTerracottaHighlightColorHex = v }),
			),
			module(
				"floor_drop_esp", "Floor Drop ESP",
				"Highlights floor drops (three grouped string displays) on Galatea, Torrhus Canyon, and the Safari.",
				ClickGuiCategory.GALATEA, { it.floorDropEspModuleEnabled }, { c, v -> c.floorDropEspModuleEnabled = v },
				toggle("Tracer to Nearest", { it.floorDropEspTracerEnabled }, { c, v -> c.floorDropEspTracerEnabled = v }),
			),
			module(
				"duplico_esp", "Duplico ESP",
				"Highlights disguised Duplicos in the Safari using the Safari ESP mode.",
				ClickGuiCategory.GALATEA, { it.duplicoEspModuleEnabled }, { c, v -> c.duplicoEspModuleEnabled = v },
			),
			module(
				"hideyho_esp", "Hideyho ESP",
				"Highlights named Hideyho player entities in the Safari using the Safari ESP mode.",
				ClickGuiCategory.GALATEA, { it.hideyhoEspModuleEnabled }, { c, v -> c.hideyhoEspModuleEnabled = v },
			),
			module(
				"safari_esp", "Safari ESP",
				"Shared ESP mode (box and tracer, or glow) for Duplico ESP and Hideyho ESP.",
				ClickGuiCategory.GALATEA, null, null,
				ClickGuiOption.Choice(
					"ESP Mode", SafariEspMode.modeCount, SafariEspMode::displayName,
					{ SafariEspMode.normalize(it.safariEspMode) }, { c, v -> c.safariEspMode = v },
				),
			),

			// Dungeons
			module(
				"m5", "M5",
				"Master Mode Floor 5: Livid finder with tracer, Ice Spray timer, and Rag Axe alert.",
				ClickGuiCategory.DUNGEONS, { it.m5ModuleEnabled }, { c, v -> c.m5ModuleEnabled = v },
				toggle("Livid Finder", { it.m5LividFinderEnabled }, { c, v -> c.m5LividFinderEnabled = v }),
				toggle("Tracer", { it.m5TracerEnabled }, { c, v -> c.m5TracerEnabled = v }),
				toggle("Ice Spray Timer", { it.m5IceSprayTimerEnabled }, { c, v -> c.m5IceSprayTimerEnabled = v }),
				toggle("Rag Axe Alert", { it.m5RagAxeAlertEnabled }, { c, v -> c.m5RagAxeAlertEnabled = v }),
				hudLink("m5_ice_spray_timer", "m5_alert"),
			),
			module(
				"dungeon_autokick", "Dungeon AutoKick",
				"Party Finder stats and requirement-based autokick (PB, secrets, Magical Power) using the Xclipsen backend.",
				ClickGuiCategory.DUNGEONS, { it.dungeonAutoKickModuleEnabled }, { c, v -> c.dungeonAutoKickModuleEnabled = v },
				toggle("Stats Display", { it.dungeonAutoKickStatsDisplayEnabled }, { c, v -> c.dungeonAutoKickStatsDisplayEnabled = v }),
				toggle("Send Kick Line", { it.dungeonAutoKickSendKickLineEnabled }, { c, v -> c.dungeonAutoKickSendKickLineEnabled = v }),
				toggle("Auto Kick", { it.dungeonAutoKickAutoKickEnabled }, { c, v -> c.dungeonAutoKickAutoKickEnabled = v }),
				ClickGuiOption.Choice(
					"Floor", DUNGEON_FLOORS.size, { DUNGEON_FLOORS[it] },
					{ DUNGEON_FLOORS.indexOf(currentFloor(it)) },
					{ c, v ->
						val floor = DUNGEON_FLOORS[v]
						c.dungeonAutoKickMasterMode = floor.startsWith("M")
						c.dungeonAutoKickFloor = floor.substring(1)
					},
					dropdown = true,
					currentLabel = ::currentFloor,
				),
				ClickGuiOption.Text(
					"Max S+ PB (s or m:ss)", "400", { it.dungeonAutoKickMaxPbSeconds.toString() },
					{ c, raw ->
						val value = parseDurationSeconds(raw)
						when {
							value == null -> "Dungeon AutoKick PB must be seconds or m:ss."
							value !in 60..900 -> "Dungeon AutoKick PB must be between 60 and 900 seconds."
							else -> {
								c.dungeonAutoKickMaxPbSeconds = value
								null
							}
						}
					},
				),
				ClickGuiOption.Text(
					"Min Secrets (k)", "0", { it.dungeonAutoKickMinSecretsThousands.toString() },
					{ c, raw ->
						val value = raw.trim().toIntOrNull()
						when {
							value == null -> "Dungeon AutoKick secrets must be a number."
							value !in 0..200 -> "Dungeon AutoKick secrets must be between 0 and 200k."
							else -> {
								c.dungeonAutoKickMinSecretsThousands = value
								null
							}
						}
					},
				),
				ClickGuiOption.Text(
					"Min Magical Power", "1300", { it.dungeonAutoKickMinMagicalPower.toString() },
					{ c, raw ->
						val value = raw.trim().toIntOrNull()
						when {
							value == null -> "Dungeon AutoKick MP must be a number."
							value !in 0..2500 -> "Dungeon AutoKick MP must be between 0 and 2500."
							else -> {
								c.dungeonAutoKickMinMagicalPower = value
								null
							}
						}
					},
				),
				toggle("Kick API Off", { it.dungeonAutoKickApiOffKickEnabled }, { c, v -> c.dungeonAutoKickApiOffKickEnabled = v }),
				toggle("Inform Kicked", { it.dungeonAutoKickInformKickedEnabled }, { c, v -> c.dungeonAutoKickInformKickedEnabled = v }),
				toggle("Kick Cache", { it.dungeonAutoKickCacheEnabled }, { c, v -> c.dungeonAutoKickCacheEnabled = v }),
				ClickGuiOption.Button(
					"Clear Kick Cache",
					{ _, actions ->
						DungeonAutoKickFeature.clearKickCache()
						actions.status("Dungeon AutoKick cache cleared.", ClickGuiSeverity.SUCCESS)
					},
				),
				ClickGuiOption.Group(
					"Party Finder",
					listOf(
						toggle("PF GUI Stats", { it.partyFinderGuiStatsEnabled }, { c, v -> c.partyFinderGuiStatsEnabled = v }),
						toggle("PF Highlights", { it.partyFinderHighlightsEnabled }, { c, v -> c.partyFinderHighlightsEnabled = v }),
						toggle("PF Member Count", { it.partyFinderMemberCountEnabled }, { c, v -> c.partyFinderMemberCountEnabled = v }),
						toggle("PF Right Click", { it.partyFinderRightClickEnabled }, { c, v -> c.partyFinderRightClickEnabled = v }),
					),
				),
			),
			module(
				"door", "Door",
				"Turns the disappearing blocks behind Mort into local barrier blocks using relative offsets.",
				ClickGuiCategory.DUNGEONS, { it.dungeonDoorModuleEnabled }, { c, v -> c.dungeonDoorModuleEnabled = v },
				toggle("Mort Door Barrier", { it.dungeonDoorEnabled }, { c, v -> c.dungeonDoorEnabled = v }),
				toggle("Debug", { it.dungeonDoorDebugEnabled }, { c, v -> c.dungeonDoorDebugEnabled = v }),
				ClickGuiOption.Choice(
					"Mode", MortDoorBarrierFeature.modeCount, MortDoorBarrierFeature::displayName,
					{ it.dungeonDoorMode.coerceIn(0, MortDoorBarrierFeature.modeCount - 1) }, { c, v -> c.dungeonDoorMode = v },
				),
			),
			module(
				"red_vignette", "Red Vignette",
				"Client-side click fix for the dungeon red vignette, matching Devonian.",
				ClickGuiCategory.DUNGEONS, { it.dungeonRedVignetteModuleEnabled }, { c, v -> c.dungeonRedVignetteModuleEnabled = v },
				toggle("Fix Red Vignette", { it.dungeonRedVignetteEnabled }, { c, v -> c.dungeonRedVignetteEnabled = v }),
			),

			// Slayer
			module(
				"slayer", "Slayer",
				"Blaze boss phase display and colored mobs, RNG Meter HUD with Magic Find, and the Autopet spawn announcer.",
				ClickGuiCategory.SLAYER, { it.slayerModuleEnabled }, { c, v -> c.slayerModuleEnabled = v },
				ClickGuiOption.Group(
					"Blaze",
					listOf(
						toggle("Phase Display", { it.slayerBlazePhaseDisplayEnabled }, { c, v -> c.slayerBlazePhaseDisplayEnabled = v }),
						toggle("Colored Mobs", { it.slayerBlazeColoredMobsEnabled }, { c, v -> c.slayerBlazeColoredMobsEnabled = v }),
					),
				),
				ClickGuiOption.Group(
					"RNG Meter",
					listOf(
						toggle("RNG Meter Display", { it.slayerRngMeterDisplayEnabled }, { c, v -> c.slayerRngMeterDisplayEnabled = v }),
						toggle("Optimal Removal Hint", { it.slayerRngMeterOptimalRemovalEnabled }, { c, v -> c.slayerRngMeterOptimalRemovalEnabled = v }),
						toggle("Compact Mode", { it.slayerRngMeterCompactMode }, { c, v -> c.slayerRngMeterCompactMode = v }),
						toggle("Use Magic Find", { it.slayerRngMeterUseMagicFind }, { c, v -> c.slayerRngMeterUseMagicFind = v }),
						intSlider("Magic Find", 0, 900, 25, { it.slayerRngMeterMagicFind.coerceIn(0, 900) }, { c, v -> c.slayerRngMeterMagicFind = v }),
					),
				),
				ClickGuiOption.Group(
					"Spawn Announcer",
					listOf(
						toggle("Spawn Announcer", { it.slayerSpawnAnnouncerEnabled }, { c, v -> c.slayerSpawnAnnouncerEnabled = v }),
						ClickGuiOption.Text(
							"Announcer Text", SlayerFeature.DEFAULT_ANNOUNCER_TEXT, { it.slayerSpawnAnnouncerText },
							{ c, raw ->
								c.slayerSpawnAnnouncerText = raw.trim().ifBlank { SlayerFeature.DEFAULT_ANNOUNCER_TEXT }
								null
							},
							enabledWhen = { it.slayerSpawnAnnouncerEnabled },
						),
						sound(
							"Announcer Sound",
							{ it.slayerSpawnAnnouncerSoundId }, { c, v -> c.slayerSpawnAnnouncerSoundId = v },
							{ it.slayerSpawnAnnouncerSoundVolume }, { c, v -> c.slayerSpawnAnnouncerSoundVolume = v },
							{ it.slayerSpawnAnnouncerSoundPitch }, { c, v -> c.slayerSpawnAnnouncerSoundPitch = v },
							preview = { c, _ -> SlayerFeature.playPreview(c) },
							enabledWhen = { it.slayerSpawnAnnouncerEnabled },
						),
					),
				),
				hudLink("slayer_spawn_announcer", "slayer_rng_meter"),
			),
			module(
				"fire_freeze", "Fire Freeze",
				"Fire Freeze Staff timers, freeze circle, frozen mob boxes, and refreeze alert with sound.",
				ClickGuiCategory.SLAYER, { it.fireFreezeModuleEnabled }, { c, v -> c.fireFreezeModuleEnabled = v },
				toggle("Mob Timer", { it.fireFreezeMobTimerEnabled }, { c, v -> c.fireFreezeMobTimerEnabled = v }),
				toggle("Freeze Timer", { it.fireFreezeFreezeTimerEnabled }, { c, v -> c.fireFreezeFreezeTimerEnabled = v }),
				toggle("Strong Mobs Only", { it.fireFreezeStrongMobsOnly }, { c, v -> c.fireFreezeStrongMobsOnly = v }),
				toggle("Box Frozen Mobs", { it.fireFreezeBoxFrozenMobsEnabled }, { c, v -> c.fireFreezeBoxFrozenMobsEnabled = v }),
				toggle("Custom Circle", { it.fireFreezeCustomCircleEnabled }, { c, v -> c.fireFreezeCustomCircleEnabled = v }),
				color("Circle Color", { it.fireFreezeCircleColorHex }, { c, v -> c.fireFreezeCircleColorHex = v }),
				ClickGuiOption.Slider("Radius Thickness", 1.0f, 8.0f, 0.1f, { it.fireFreezeCircleLineWidth }, { c, v -> c.fireFreezeCircleLineWidth = v }, ::oneDecimal),
				toggle("Refreeze Alert", { it.fireFreezeRefreezeAlertEnabled }, { c, v -> c.fireFreezeRefreezeAlertEnabled = v }),
				sound(
					"Alert Sound",
					{ it.fireFreezeRefreezeAlertSoundId }, { c, v -> c.fireFreezeRefreezeAlertSoundId = v },
					{ it.fireFreezeRefreezeAlertSoundVolume }, { c, v -> c.fireFreezeRefreezeAlertSoundVolume = v },
					{ it.fireFreezeRefreezeAlertSoundPitch }, { c, v -> c.fireFreezeRefreezeAlertSoundPitch = v },
					preview = { c, _ -> FireFreezeFeature.playAlertPreview(c) },
					enabledWhen = { it.fireFreezeRefreezeAlertEnabled },
				),
				hudLink("fire_freeze_timers", "fire_freeze_refreeze_alert"),
			),

			// Chat & IRC
			module(
				"irc_bridge", "IRC Bridge",
				"Relays chat through the IRC server: server URL, auth token, poll interval, message format, and co-op relay.",
				ClickGuiCategory.CHAT, { it.ircBridgeEnabled }, { c, v -> c.ircBridgeEnabled = v },
				ClickGuiOption.Text("IRC Server URL", "http://127.0.0.1:8765", { it.ircServerBaseUrl }, { c, raw ->
					c.ircServerBaseUrl = raw.trim()
					null
				}),
				ClickGuiOption.Text("IRC Auth Token", "shared secret", { it.backendAuthToken }, { c, raw ->
					c.backendAuthToken = raw.trim()
					null
				}),
				ClickGuiOption.Text(
					"Poll Interval (ms)", "minimum 500", { it.backendPollIntervalMs.toString() },
					{ c, raw ->
						val value = raw.trim().toLongOrNull()
						when {
							value == null -> "Poll interval must be a number."
							value < 500L -> "Poll interval must be at least 500 ms."
							else -> {
								c.backendPollIntervalMs = value
								null
							}
						}
					},
				),
				ClickGuiOption.Text("IRC Format", "[IRC] <%player%> %message%", { it.ircCommandFormat }, { c, raw ->
					c.ircCommandFormat = raw
					null
				}),
				toggle("Co-op Relay", { it.coopChatRelayEnabled }, { c, v -> c.coopChatRelayEnabled = v }),
				ClickGuiOption.Button("Test IRC Server", { _, actions -> actions.testIrcConnection() }),
				hudLink("irc_chat_tab_button"),
			),
			module(
				"chat", "Chat",
				"Client-side chat cleanup and message hiders such as the Implosion hider.",
				ClickGuiCategory.CHAT, { it.chatModuleEnabled }, { c, v -> c.chatModuleEnabled = v },
				toggle("Implosion Hider", { it.chatImplosionHiderEnabled }, { c, v -> c.chatImplosionHiderEnabled = v }),
			),

			// General
			module(
				"auto_sprint", "Auto Sprint",
				"Automatically sprints while moving forward.",
				ClickGuiCategory.GENERAL, { it.autoSprintModuleEnabled }, { c, v -> c.autoSprintModuleEnabled = v },
				toggle("Disable Fully Underwater", { it.autoSprintDisableWhenFullySubmerged }, { c, v -> c.autoSprintDisableWhenFullySubmerged = v }),
			),
			module(
				"time_changer", "Time Changer",
				"Client-side world time presets, including real time.",
				ClickGuiCategory.GENERAL, { it.timeChangerEnabled }, { c, v -> c.timeChangerEnabled = v },
				ClickGuiOption.Choice(
					"Time", ClientTimeChanger.modeCount, ClientTimeChanger::displayName,
					{ it.timeChangerMode.coerceIn(0, ClientTimeChanger.modeCount - 1) }, { c, v -> c.timeChangerMode = v },
					dropdown = true,
				),
			),
			module(
				"crosshair", "Crosshair",
				"Replaces the vanilla or resource pack crosshair with a custom editable grid.",
				ClickGuiCategory.GENERAL, { it.customCrosshairModuleEnabled }, { c, v -> c.customCrosshairModuleEnabled = v },
				toggle("Show In First Person", { it.customCrosshairShowInFirstPerson }, { c, v -> c.customCrosshairShowInFirstPerson = v }),
				toggle("Visible In F5", { it.customCrosshairVisibleInF5 }, { c, v -> c.customCrosshairVisibleInF5 = v }),
				ClickGuiOption.Button("Reset Grid", { c, _ -> c.customCrosshairPattern = CustomCrosshairFeature.resetPattern() }),
				ClickGuiOption.Custom("Crosshair Grid", CrosshairGridComponent()),
			),
			module(
				"inventory_preview", "Inventory Preview",
				"Shows your inventory as a HUD element, optionally with armor.",
				ClickGuiCategory.GENERAL, { it.inventoryPreviewModuleEnabled }, { c, v -> c.inventoryPreviewModuleEnabled = v },
				toggle("Show Armor", { it.inventoryPreviewShowArmor }, { c, v -> c.inventoryPreviewShowArmor = v }),
				hudLink("inventory_preview"),
			),
			module(
				"mob_model", "Mob Model",
				"Replaces your player model client-side with any living mob model and syncs it through the backend.",
				ClickGuiCategory.GENERAL, { it.mobModelModuleEnabled }, { c, v -> c.mobModelModuleEnabled = v },
				ClickGuiOption.Select(
					"Mob",
					{ MobModelCatalog.displayName(it.mobModelEntityType) },
					{ mobEntries },
					{ c, id -> id == c.mobModelEntityType },
					{ c, id ->
						c.mobModelEntityType = id
						if (MobModelVariantCatalog.validate(id, c.mobModelVariant) != null) c.mobModelVariant = ""
					},
				),
				ClickGuiOption.Select(
					"Variant",
					{ it.mobModelVariant.ifBlank { "Default" } },
					::mobVariantEntries,
					{ c, id -> if (id == MobModelVariantCatalog.DEFAULT_OPTION) c.mobModelVariant.isBlank() else id == c.mobModelVariant },
					{ c, id -> c.mobModelVariant = if (id == MobModelVariantCatalog.DEFAULT_OPTION) "" else id },
					unavailable = { c -> if (mobVariantEntries(c).isEmpty()) "This mob has no configurable variants." else null },
				),
				toggle("Baby Variant", { it.mobModelBaby }, { c, v -> c.mobModelBaby = v }),
				toggle("Show Armor", { it.mobModelShowArmor }, { c, v -> c.mobModelShowArmor = v }),
				toggle("Show Held Items", { it.mobModelShowHeldItems }, { c, v -> c.mobModelShowHeldItems = v }),
				ClickGuiOption.Slider("Scale", 0.25f, 4.0f, 0.05f, { it.mobModelScale }, { c, v -> c.mobModelScale = v }, ::twoDecimals),
			),
			module(
				"profiles", "Profiles",
				"Switches command and safe Loadouts-menu keybind sets for SkyBlock activities, with an active profile HUD.",
				ClickGuiCategory.GENERAL, { it.profilesModuleEnabled }, { c, v -> c.profilesModuleEnabled = v },
				toggle("Auto Close Loadout Menu", { it.profilesAutoCloseLoadoutMenu }, { c, v -> c.profilesAutoCloseLoadoutMenu = v }),
				toggle("Prevent Reopen", { it.profilesPreventLoadoutReopen }, { c, v -> c.profilesPreventLoadoutReopen = v }, { it.profilesAutoCloseLoadoutMenu }),
				toggle("Active Profile HUD", { it.profilesHudEnabled }, { c, v -> c.profilesHudEnabled = v }),
				openButton("Manage Profiles") { actions, parent -> actions.mod.openProfilesEditorScreen(parent) },
				hudLink("active_activity_profile"),
			),
			module(
				"waypoints", "Waypoints",
				"Skyblocker-compatible island waypoints, ordered routes, imports, and chat waypoints.",
				ClickGuiCategory.GENERAL, { it.waypointsModuleEnabled }, { c, v -> c.waypointsModuleEnabled = v },
				openButton("Manage Waypoints") { actions, parent -> actions.mod.openWaypointEditorScreen(parent) },
			),
			module(
				"custom_esp", "Custom ESP",
				"Island-aware ESP rules for Hypixel mobs, names, players, dropped items, blocks, and displays.",
				ClickGuiCategory.GENERAL, { it.espModuleEnabled }, { c, v -> c.espModuleEnabled = v },
				openButton("Edit ESP Rules") { actions, parent -> actions.mod.openEspEditorScreen(parent) },
			),
			module(
				"wormhole_finder", "Wormhole Finder",
				"Water-surface ring and tracer for the active wormhole, with a departure alert sound.",
				ClickGuiCategory.GENERAL, { it.wormholeFinderModuleEnabled }, { c, v -> c.wormholeFinderModuleEnabled = v },
				toggle("Departure Alert", { it.wormholeDepartureAlertEnabled }, { c, v -> c.wormholeDepartureAlertEnabled = v }),
				sound(
					"Alert Sound",
					{ it.wormholeDepartureAlertSoundId }, { c, v -> c.wormholeDepartureAlertSoundId = v },
					{ it.wormholeDepartureAlertSoundVolume }, { c, v -> c.wormholeDepartureAlertSoundVolume = v },
					{ it.wormholeDepartureAlertSoundPitch }, { c, v -> c.wormholeDepartureAlertSoundPitch = v },
					enabledWhen = { it.wormholeDepartureAlertEnabled },
				),
				hudLink("wormhole_departure_alert"),
			),
			module(
				"chimera_drop", "Chimera Drop",
				"Totem-style screen effect and sound when a Chimera book drops.",
				ClickGuiCategory.GENERAL, { it.chimeraBookDropEffectsModuleEnabled }, { c, v -> c.chimeraBookDropEffectsModuleEnabled = v },
				sound(
					"Drop Sound",
					{ it.chimeraBookDropEffectsSoundId }, { c, v -> c.chimeraBookDropEffectsSoundId = v },
					{ it.chimeraBookDropEffectsSoundVolume }, { c, v -> c.chimeraBookDropEffectsSoundVolume = v },
					{ it.chimeraBookDropEffectsSoundPitch }, { c, v -> c.chimeraBookDropEffectsSoundPitch = v },
				),
				ClickGuiOption.Button(
					"Test Effect",
					{ c, actions ->
						if (ChimeraBookDropEffectsFeature.runTest(c)) {
							actions.status("Triggered Chimera book effect test.", ClickGuiSeverity.SUCCESS)
						} else {
							actions.status("Developer mode and the module must be enabled.", ClickGuiSeverity.ERROR)
						}
					},
				),
			),
			module(
				"deployable", "Deployable",
				"Alerts when your deployable items (flares, orbs) are about to expire.",
				ClickGuiCategory.GENERAL, { it.deploybleModuleEnabled }, { c, v -> c.deploybleModuleEnabled = v },
				hudLink("deployble_alert", "deployable_timers"),
			),
			module(
				"item_update_fix", "Item Update Fix",
				"Keeps bow use and drill mining stable across server inventory updates without sending packets.",
				ClickGuiCategory.GENERAL, { it.itemUpdateFixModuleEnabled }, { c, v -> c.itemUpdateFixModuleEnabled = v },
			),
			module(
				"silent_disconnect", "Silent Disconnect",
				"Sets your Hypixel status offline on disconnect and restores it on rejoin.",
				ClickGuiCategory.GENERAL, { it.silentDisconnectModuleEnabled }, { c, v -> c.silentDisconnectModuleEnabled = v },
			),
			module(
				"auction_house", "Auction House",
				"Copies BIN underbids and tracks High Class Dice lowest BIN sell signals.",
				ClickGuiCategory.GENERAL, { it.auctionHouseModuleEnabled }, { c, v -> c.auctionHouseModuleEnabled = v },
				toggle("Auto Copy Underbid", { it.auctionHouseAutoCopyUnderbidEnabled }, { c, v -> c.auctionHouseAutoCopyUnderbidEnabled = v }),
				toggle("High Class Dice Sell Tracker", { it.highClassDiceTrackerEnabled }, { c, v -> c.highClassDiceTrackerEnabled = v }),
				hudLink("auction_underbid_copied"),
			),
			module(
				"experimentation", "Experimentation",
				"Experimentation Table solvers (Chronomatron, Ultrasequencer, Superpairs) and a table macro: /xclipsen experiments start. Private Island only.",
				ClickGuiCategory.GENERAL, { it.experimentationTableModuleEnabled }, { c, v -> c.experimentationTableModuleEnabled = v },
				toggle("Show Remembered Superpairs Items", { it.autoExperimentsAutoPairs }, { c, v -> c.autoExperimentsAutoPairs = v }),
				toggle("Auto Superpairs", { it.autoExperimentsAutoSuperpairs }, { c, v -> c.autoExperimentsAutoSuperpairs = v }),
				toggle("Avoid XP Pairs", { it.autoExperimentsAvoidXpPairs }, { c, v -> c.autoExperimentsAvoidXpPairs = v }),
				toggle("Auto Close", { it.autoExperimentsAutoClose }, { c, v -> c.autoExperimentsAutoClose = v }),
				toggle("Get Max XP", { it.autoExperimentsGetMaxXp }, { c, v -> c.autoExperimentsGetMaxXp = v }),
				toggle("Macro: Guardian Pet", { it.autoExperimentsUseGuardianPet }, { c, v -> c.autoExperimentsUseGuardianPet = v }),
				toggle("Macro: Buy Bonus Charges", { it.autoExperimentsBuyRenewals }, { c, v -> c.autoExperimentsBuyRenewals = v }),
				ClickGuiOption.Text(
					"Click Delay (ms)", "200", { it.autoExperimentsClickDelayMs.toString() },
					{ c, raw ->
						val value = raw.trim().toIntOrNull()
						when {
							value == null -> "Auto Experiments click delay must be a number."
							value < 50 -> "Auto Experiments click delay must be at least 50 ms."
							else -> {
								c.autoExperimentsClickDelayMs = value
								null
							}
						}
					},
				),
				ClickGuiOption.Text(
					"Delay Variety (ms)", "50", { it.autoExperimentsDelayVarietyMs.toString() },
					{ c, raw ->
						val value = raw.trim().toIntOrNull()
						when {
							value == null -> "Auto Experiments delay variety must be a number."
							value < 0 -> "Auto Experiments delay variety must be at least 0 ms."
							else -> {
								c.autoExperimentsDelayVarietyMs = value
								null
							}
						}
					},
				),
				intSlider("Serum Count", 0, 3, 1, { it.autoExperimentsSerumCount.coerceIn(0, 3) }, { c, v -> c.autoExperimentsSerumCount = v }),
				intSlider(
					"Bonus Charges per Day", 0, 3, 1,
					{ it.autoExperimentsRenewalCount.coerceIn(0, 3) }, { c, v -> c.autoExperimentsRenewalCount = v },
					{ it.autoExperimentsBuyRenewals },
				),
			),

			// System
			module(
				"setup", "Setup",
				"Mod API endpoint (fixed): ${BridgeConfigManager.MOD_BACKEND_BASE_URL}",
				ClickGuiCategory.SYSTEM, null, null,
			),
			module(
				"status", "Status",
				"Mod updates: check for updates, auto-update, Check Now, and the HUD editor for all HUD element positions.",
				ClickGuiCategory.SYSTEM, null, null,
				toggle("Check for Updates", { it.checkForUpdatesEnabled }, { c, v -> c.checkForUpdatesEnabled = v }),
				toggle("Auto-Update", { it.autoUpdateEnabled }, { c, v -> c.autoUpdateEnabled = v }, { it.checkForUpdatesEnabled }),
				ClickGuiOption.Button("Check Now", { _, actions -> actions.checkForUpdatesNow() }),
				openButton("Open HUD Editor") { actions, parent -> actions.mod.openHudEditorScreen(parent) },
				summary = { "Updater: ${ModUpdateChecker.statusLine()}" },
			),
			module(
				"gui_scanner", "GUI Scanner",
				"Developer tool: exports the open SkyBlock container as an AI-readable JSON report.",
				ClickGuiCategory.SYSTEM, { it.guiScannerModuleEnabled }, { c, v -> c.guiScannerModuleEnabled = v },
				available = { it.devModeEnabled },
			),
			module(
				"shizo_pack_compatibility", "Shizo Pack Compatibility",
				"Prevents Shizo's duplicate Hypixel pack from overriding standalone PackDisabler.",
				ClickGuiCategory.SYSTEM, { it.shizoPackCompatibilityModuleEnabled }, { c, v -> c.shizoPackCompatibilityModuleEnabled = v },
			),
		)
	}

	private val SHULKER_LINE_MODES = listOf("Off", "Nearest Shulker", "Next 2 Shulkers", "Next 3 Shulkers")
	private val DUNGEON_FLOORS = listOf("F1", "F2", "F3", "F4", "F5", "F6", "F7", "M1", "M2", "M3", "M4", "M5", "M6", "M7")

	private fun currentFloor(config: BridgeConfig): String = "${if (config.dungeonAutoKickMasterMode) "M" else "F"}${config.dungeonAutoKickFloor}"

	private fun mobVariantEntries(config: BridgeConfig): List<ClickGuiListEntry> {
		val entityId = MobModelCatalog.normalize(config.mobModelEntityType) ?: return emptyList()
		return MobModelVariantCatalog.options(entityId).map { variant ->
			ClickGuiListEntry(variant, if (variant == MobModelVariantCatalog.DEFAULT_OPTION) "Default" else variant)
		}
	}

	private fun oneDecimal(value: Float): String = String.format(Locale.ROOT, "%.1f", value)

	private fun twoDecimals(value: Float): String = String.format(Locale.ROOT, "%.2f", value)

	/** Accepts plain seconds or `m:ss`, ignoring thousands separators. */
	private fun parseDurationSeconds(raw: String): Int? {
		val normalized = raw.trim().replace(",", "").replace("_", "")
		if (normalized.isBlank()) return null
		if (!normalized.contains(':')) return normalized.toIntOrNull()?.takeIf { it >= 0 }
		val parts = normalized.split(":")
		if (parts.size != 2) return null
		val minutes = parts[0].toIntOrNull() ?: return null
		val seconds = parts[1].toIntOrNull() ?: return null
		if (minutes < 0 || seconds !in 0..59) return null
		return minutes * 60 + seconds
	}

	private fun module(
		id: String,
		label: String,
		description: String,
		category: ClickGuiCategory,
		enabledGetter: ((BridgeConfig) -> Boolean)?,
		enabledSetter: ((BridgeConfig, Boolean) -> Unit)?,
		vararg options: ClickGuiOption?,
		available: (BridgeConfig) -> Boolean = { true },
		summary: (() -> String)? = null,
	): ClickGuiModule = ClickGuiModule(id, label, description, category, enabledGetter, enabledSetter, options.filterNotNull(), available, summary)

	private fun toggle(
		label: String,
		get: (BridgeConfig) -> Boolean,
		set: (BridgeConfig, Boolean) -> Unit,
		enabledWhen: ((BridgeConfig) -> Boolean)? = null,
	) = ClickGuiOption.Toggle(label, get, set, enabledWhen)

	private fun intSlider(
		label: String,
		min: Int,
		max: Int,
		step: Int,
		get: (BridgeConfig) -> Int,
		set: (BridgeConfig, Int) -> Unit,
		enabledWhen: ((BridgeConfig) -> Boolean)? = null,
	) = ClickGuiOption.Slider(
		label,
		min.toFloat(),
		max.toFloat(),
		step.toFloat(),
		{ get(it).toFloat() },
		{ c, v -> set(c, kotlin.math.round(v).toInt().coerceIn(min, max)) },
		{ kotlin.math.round(it).toInt().toString() },
		enabledWhen,
	)

	private fun color(label: String, get: (BridgeConfig) -> String, set: (BridgeConfig, String) -> Unit) = ClickGuiOption.Color(label, get, set)

	private fun sound(
		label: String,
		getId: (BridgeConfig) -> String,
		setId: (BridgeConfig, String) -> Unit,
		getVolume: (BridgeConfig) -> Float,
		setVolume: (BridgeConfig, Float) -> Unit,
		getPitch: (BridgeConfig) -> Float,
		setPitch: (BridgeConfig, Float) -> Unit,
		preview: ((BridgeConfig, ClickGuiActions) -> Unit)? = null,
		enabledWhen: ((BridgeConfig) -> Boolean)? = null,
	) = ClickGuiOption.Sound(label, getId, setId, getVolume, setVolume, getPitch, setPitch, preview, enabledWhen)

	/** Opens another screen with the ClickGUI as its parent after saving the working copy. */
	private fun openButton(label: String, open: (ClickGuiActions, net.minecraft.client.gui.screens.Screen) -> Unit) =
		ClickGuiOption.Button(label, { _, actions -> actions.saveAndOpen { parent -> open(actions, parent) } })

	/** An "Edit HUD Position" button for modules that own HUD elements registered in [XclipsenHudManager]. */
	private fun hudLink(vararg elementIds: String): ClickGuiOption? {
		if (XclipsenHudManager.elements.none { it.id in elementIds }) return null
		return openButton("Edit HUD Position") { actions, parent -> actions.mod.openHudEditorScreen(parent) }
	}

	/** The 7x7 crosshair editor; arrow keys move the keyboard cell and Enter or Space toggles it. */
	private class CrosshairGridComponent : ClickGuiCustomComponent {
		private var cursorRow = CustomCrosshairFeature.GRID_SIZE / 2
		private var cursorColumn = CustomCrosshairFeature.GRID_SIZE / 2
		private var cachedPattern: String? = null
		private var cachedCells = BooleanArray(0)

		private fun cellSize(width: Int): Int = ((width - PADDING * 2) / CustomCrosshairFeature.GRID_SIZE).coerceIn(MIN_CELL, MAX_CELL)

		private fun gridLeft(left: Int, right: Int, cell: Int): Int = left + (right - left - cell * CustomCrosshairFeature.GRID_SIZE) / 2

		override fun height(width: Int): Int = cellSize(width) * CustomCrosshairFeature.GRID_SIZE + PADDING

		private fun cells(pattern: String): BooleanArray {
			if (pattern != cachedPattern) {
				cachedCells = CustomCrosshairFeature.decode(pattern)
				cachedPattern = pattern
			}
			return cachedCells
		}

		override fun draw(context: GuiGraphicsExtractor, font: Font, left: Int, top: Int, right: Int, mouseX: Int, mouseY: Int, config: BridgeConfig, enabled: Boolean, focused: Boolean) {
			val cell = cellSize(right - left)
			val gridLeft = gridLeft(left, right, cell)
			val cells = cells(config.customCrosshairPattern)
			// Same cell math as the click handler, so the highlighted cell is the one a click toggles.
			val hoveredColumn = if (enabled && mouseX >= gridLeft) (mouseX - gridLeft) / cell else -1
			val hoveredRow = if (enabled && mouseY >= top) (mouseY - top) / cell else -1
			for (row in 0 until CustomCrosshairFeature.GRID_SIZE) {
				for (column in 0 until CustomCrosshairFeature.GRID_SIZE) {
					val cellLeft = gridLeft + column * cell
					val cellTop = top + row * cell
					val active = cells.getOrElse(row * CustomCrosshairFeature.GRID_SIZE + column) { false }
					val hovered = row == hoveredRow && column == hoveredColumn
					context.fill(cellLeft, cellTop, cellLeft + cell, cellTop + cell, XclipsenUiTokens.SURFACE_INPUT)
					when {
						active -> context.fill(cellLeft, cellTop, cellLeft + cell, cellTop + cell, if (hovered) XclipsenUiTokens.ACCENT else XclipsenUiTokens.ACCENT_TRANSLUCENT)
						hovered -> context.fill(cellLeft, cellTop, cellLeft + cell, cellTop + cell, XclipsenUiTokens.SURFACE_HOVER)
					}
					val keyboardCell = focused && row == cursorRow && column == cursorColumn
					context.outline(cellLeft, cellTop, cell, cell, if (keyboardCell) XclipsenUiTokens.ACCENT else XclipsenUiTokens.BORDER_SUBTLE)
				}
			}
			if (!enabled) context.fill(gridLeft, top, gridLeft + cell * CustomCrosshairFeature.GRID_SIZE, top + cell * CustomCrosshairFeature.GRID_SIZE, XclipsenUiTokens.SURFACE_EDITOR_OVERLAY)
		}

		override fun mouseClicked(mouseX: Int, mouseY: Int, left: Int, top: Int, right: Int, config: BridgeConfig): Boolean {
			val cell = cellSize(right - left)
			val gridLeft = gridLeft(left, right, cell)
			if (mouseX < gridLeft || mouseY < top) return false
			val column = (mouseX - gridLeft) / cell
			val row = (mouseY - top) / cell
			if (row !in 0 until CustomCrosshairFeature.GRID_SIZE || column !in 0 until CustomCrosshairFeature.GRID_SIZE) return false
			cursorRow = row
			cursorColumn = column
			config.customCrosshairPattern = CustomCrosshairFeature.toggleCell(config.customCrosshairPattern, row, column)
			return true
		}

		override fun keyPressed(key: Int, config: BridgeConfig): Boolean {
			val last = CustomCrosshairFeature.GRID_SIZE - 1
			when (key) {
				GLFW.GLFW_KEY_LEFT -> cursorColumn = (cursorColumn - 1).coerceIn(0, last)
				GLFW.GLFW_KEY_RIGHT -> cursorColumn = (cursorColumn + 1).coerceIn(0, last)
				GLFW.GLFW_KEY_UP -> cursorRow = (cursorRow - 1).coerceIn(0, last)
				GLFW.GLFW_KEY_DOWN -> cursorRow = (cursorRow + 1).coerceIn(0, last)
				GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER, GLFW.GLFW_KEY_SPACE ->
					config.customCrosshairPattern = CustomCrosshairFeature.toggleCell(config.customCrosshairPattern, cursorRow, cursorColumn)
				else -> return false
			}
			return true
		}

		private companion object {
			const val PADDING = 6
			const val MIN_CELL = 8
			const val MAX_CELL = 18
		}
	}
}
