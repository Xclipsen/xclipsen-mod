package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.ConfigSection
import de.xclipsen.ircbridge.EspBoxStyle
import de.xclipsen.ircbridge.HideonleafShardTracker
import de.xclipsen.ircbridge.XclipsenSoundPickerRenderer
import de.xclipsen.ircbridge.hideonleaf.HideonleafBot
import de.xclipsen.ircbridge.hideonleaf.HideonleafMacroOptions
import java.util.Locale
import kotlin.math.round

/** Settings of the Galatea category modules migrated to the declarative model. */
internal object GalateaSettings {
	/** Percent and minute steps of the macro sliders; finer steps would be lost to the slider's pixel resolution. */
	private const val MACRO_SLIDER_STEP = 5
	private const val MACRO_CLICK_DISTANCE_STEP = 0.1

	private val failsafeAlertEnabled: ConfigCondition = { it.hideonleafMacroFailsafeAlertEnabled }

	private fun percentLabel(percent: Int): String = "$percent %"

	private val hideonleafMacro = moduleSettings(ConfigSection.HIDEONLEAF_MACRO) {
		group("Start") {
			toggle("Auto Warp to Galatea", { it.hideonleafMacroAutoWarpToGalatea }, { config, value -> config.hideonleafMacroAutoWarpToGalatea = value })
			toggle("Lobby Hopping", { it.hideonleafMacroLobbyHopping }, { config, value -> config.hideonleafMacroLobbyHopping = value })
			macroStartSetup(
				{ it.hideonleafMacroStartProfileId }, { config, value -> config.hideonleafMacroStartProfileId = value },
				{ it.hideonleafMacroStartLoadoutSlot }, { config, value -> config.hideonleafMacroStartLoadoutSlot = value },
			)
			macroToggleKey { HideonleafBot.toggleKey }
			toggle(
				"Disable Jump Boost", { it.hideonleafMacroDisableJumpBoost }, { config, value -> config.hideonleafMacroDisableJumpBoost = value },
				description = "With Jump Boost active, every start first switches off Jump Boost and Rabbit in /boostercookie (Toggle Potion Effects).",
			)
		}
		group("Behaviour") {
			intSlider(
				"Variation", 0, HideonleafMacroOptions.MAX_VARIATION_PERCENT, MACRO_SLIDER_STEP,
				{ it.hideonleafMacroVariationPercent }, { config, value -> config.hideonleafMacroVariationPercent = value },
				::percentLabel,
			)
			intSlider(
				"Look Speed", HideonleafMacroOptions.MIN_LOOK_SPEED_PERCENT, HideonleafMacroOptions.MAX_LOOK_SPEED_PERCENT, MACRO_SLIDER_STEP,
				{ it.hideonleafMacroLookSpeedPercent }, { config, value -> config.hideonleafMacroLookSpeedPercent = value },
				::percentLabel,
			)
			toggle("Look Around", { it.hideonleafMacroLookAround }, { config, value -> config.hideonleafMacroLookAround = value })
			toggle("Intercept Bullets", { it.hideonleafMacroInterceptBullets }, { config, value -> config.hideonleafMacroInterceptBullets = value })
			toggle("Follow Bullet", { it.hideonleafMacroFollowBullet }, { config, value -> config.hideonleafMacroFollowBullet = value })
			slider(
				"Click Distance", HideonleafMacroOptions.MIN_CLICK_DISTANCE, HideonleafMacroOptions.MAX_CLICK_DISTANCE, MACRO_CLICK_DISTANCE_STEP,
				{ it.hideonleafMacroClickDistance },
				// Stored to one decimal: the stepped value would otherwise land in the config as 1.7000000000000002.
				{ config, value -> config.hideonleafMacroClickDistance = round(value * 10.0) / 10.0 },
				{ blocks -> String.format(Locale.ROOT, "%.1f blocks", blocks) },
			)
		}
		group("Safety") {
			intSlider(
				"Max Runtime", 0, HideonleafMacroOptions.MAX_RUNTIME_LIMIT_MINUTES, MACRO_SLIDER_STEP,
				{ it.hideonleafMacroMaxRuntimeMinutes }, { config, value -> config.hideonleafMacroMaxRuntimeMinutes = value },
				{ minutes -> if (minutes == 0) "Off" else "$minutes min" },
			)
			toggle("Failsafe Alert", { it.hideonleafMacroFailsafeAlertEnabled }, { config, value -> config.hideonleafMacroFailsafeAlertEnabled = value })
			sound(
				"Alert Sound",
				{ it.hideonleafMacroFailsafeAlertSoundId }, { config, value -> config.hideonleafMacroFailsafeAlertSoundId = value },
				{ it.hideonleafMacroFailsafeAlertSoundVolume }, { config, value -> config.hideonleafMacroFailsafeAlertSoundVolume = value },
				{ it.hideonleafMacroFailsafeAlertSoundPitch }, { config, value -> config.hideonleafMacroFailsafeAlertSoundPitch = value },
				enabledWhen = failsafeAlertEnabled,
			)
			button("Play Sound", enabledWhen = failsafeAlertEnabled) { context ->
				val config = context.config
				XclipsenSoundPickerRenderer.preview(
					config.hideonleafMacroFailsafeAlertSoundId,
					config.hideonleafMacroFailsafeAlertSoundVolume,
					config.hideonleafMacroFailsafeAlertSoundPitch,
				)
			}
		}
		group("Display") {
			toggle("Show Path", { it.hideonleafBotShowPath }, { config, value -> config.hideonleafBotShowPath = value })
			toggle("Profit HUD", { it.hideonleafMacroProfitHudEnabled }, { config, value -> config.hideonleafMacroProfitHudEnabled = value })
			toggle(
				"Sell Offer Prices",
				{ it.hideonleafMacroProfitSellOffer },
				{ config, value -> config.hideonleafMacroProfitSellOffer = value },
				enabledWhen = { it.hideonleafMacroProfitHudEnabled },
			)
		}
		normalize { config ->
			config.hideonleafMacroVariationPercent = config.hideonleafMacroVariationPercent.coerceIn(0, HideonleafMacroOptions.MAX_VARIATION_PERCENT)
			config.hideonleafMacroLookSpeedPercent = config.hideonleafMacroLookSpeedPercent
				.coerceIn(HideonleafMacroOptions.MIN_LOOK_SPEED_PERCENT, HideonleafMacroOptions.MAX_LOOK_SPEED_PERCENT)
			config.hideonleafMacroClickDistance = HideonleafMacroOptions.clickDistanceOf(config.hideonleafMacroClickDistance)
			config.hideonleafMacroMaxRuntimeMinutes = config.hideonleafMacroMaxRuntimeMinutes.coerceIn(0, HideonleafMacroOptions.MAX_RUNTIME_LIMIT_MINUTES)
		}
	}

	private const val MAX_TRACER_LINE_MODE = 3
	private const val TRACER_LINE_WIDTH_STEP = 0.1

	private val lostFightAlertEnabled: ConfigCondition = { it.hideonleafLostFightAlertEnabled }

	private val hideonleafHelper = moduleSettings(ConfigSection.HIDEONLEAF_HELPER) {
		group("Glow") {
			toggle("Shulker Glow", { it.shulkerGlowEnabled }, { config, value -> config.shulkerGlowEnabled = value })
			color("Shulker Color", { it.shulkerGlowColorHex }, { config, value -> config.shulkerGlowColorHex = value })
			color("Projectile Color", { it.shulkerProjectileGlowColorHex }, { config, value -> config.shulkerProjectileGlowColorHex = value })
		}
		group("Tracer") {
			color("Line Color", { it.shulkerTracerLineColorHex }, { config, value -> config.shulkerTracerLineColorHex = value })
			intSlider(
				"Shulker Line", 0, MAX_TRACER_LINE_MODE, 1,
				{ it.shulkerTracerLineMode },
				{ config, value ->
					config.shulkerTracerLineMode = value
					config.shulkerTracerLineEnabled = value > 0
				},
			)
			slider(
				"Line Width", 1.0, 8.0, TRACER_LINE_WIDTH_STEP,
				{ it.shulkerTracerLineWidth.toDouble() }, { config, value -> config.shulkerTracerLineWidth = value.toFloat() },
			)
		}
		group("Alert") {
			toggle("Lost Fight Alert", { it.hideonleafLostFightAlertEnabled }, { config, value -> config.hideonleafLostFightAlertEnabled = value })
			sound(
				"Alert Sound",
				{ it.hideonleafLostFightAlertSoundId }, { config, value -> config.hideonleafLostFightAlertSoundId = value },
				{ it.hideonleafLostFightAlertSoundVolume }, { config, value -> config.hideonleafLostFightAlertSoundVolume = value },
				{ it.hideonleafLostFightAlertSoundPitch }, { config, value -> config.hideonleafLostFightAlertSoundPitch = value },
				enabledWhen = lostFightAlertEnabled,
			)
			button("Play Sound", enabledWhen = lostFightAlertEnabled) { context -> context.mod.playHideonleafLostFightSound(context.config) }
		}
		group("Tracker") {
			toggle("Share Data", { it.hideonleafShareDataEnabled }, { config, value -> config.hideonleafShareDataEnabled = value })
			toggle("Shard Tracker", { it.shardTrackerEnabled }, { config, value -> config.shardTrackerEnabled = value })
			button(
				"Reset Total",
				confirmLabel = "Confirm Reset Total",
				confirmPrompt = "Click again to reset Hideonleaf total data.",
			) { context ->
				// The tracker resets its session here and sends the backend reset through its own executor.
				HideonleafShardTracker.resetTotal()
				context.showStatus("Hideonleaf total data reset.")
			}
		}
		normalize { config ->
			config.shulkerTracerLineMode = config.shulkerTracerLineMode.coerceIn(0, MAX_TRACER_LINE_MODE)
			config.shulkerTracerLineEnabled = config.shulkerTracerLineMode > 0
		}
	}

	private val foragingCleanup = moduleSettings(ConfigSection.FORAGING_CLEANUP) {
		group {
			toggle("Hide Campfire Smoke", { it.foragingHideCampfireSmoke }, { config, value -> config.foragingHideCampfireSmoke = value })
			toggle("Hide Floating Tree Blocks", { it.foragingHideTreeBlocks }, { config, value -> config.foragingHideTreeBlocks = value })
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
		}
	}

	val modules: List<ModuleSettings> = listOf(hideonleafHelper, hideonleafMacro, foragingCleanup, svenSolver)
}
