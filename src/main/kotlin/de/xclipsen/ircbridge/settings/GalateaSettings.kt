package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection
import de.xclipsen.ircbridge.XclipsenSoundPickerRenderer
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

	val modules: List<ModuleSettings> = listOf(hideonleafMacro)
}
