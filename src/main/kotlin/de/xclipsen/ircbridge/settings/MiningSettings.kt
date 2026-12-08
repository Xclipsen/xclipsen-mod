package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.PickaxeAbilityCooldownFeature
import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection

/** Settings of the Mining category modules migrated to the declarative model. */
internal object MiningSettings {
	private val alertEnabled: ConfigCondition = { it.pickaxeAbilityCooldownAlertEnabled }

	private val pickaxeCooldown = moduleSettings(ConfigSection.PICKAXE_COOLDOWN) {
		group("General") {
			toggle("Show When Ready", { it.pickaxeAbilityCooldownShowReady }, { config, value -> config.pickaxeAbilityCooldownShowReady = value })
			toggle("Pickobulus Helper", { it.pickobulusHelperModuleEnabled }, { config, value -> config.pickobulusHelperModuleEnabled = value })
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

	val modules: List<ModuleSettings> = listOf(pickaxeCooldown)
}
