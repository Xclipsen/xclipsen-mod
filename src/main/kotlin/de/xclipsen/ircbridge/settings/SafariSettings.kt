package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.SafariEspMode
import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection

/** Settings of the Safari category modules migrated to the declarative model. */
internal object SafariSettings {
	private val ESP_MODES: List<Int> = (0 until SafariEspMode.modeCount).toList()

	/**
	 * The one global Safari ESP mode, shown in each module that uses it so it is found from either; both rows edit the
	 * same `safariEspMode` field.
	 */
	private fun SettingGroupBuilder.globalEspMode() {
		dropdown(
			"Global ESP Mode",
			ESP_MODES,
			SafariEspMode::displayName,
			{ SafariEspMode.normalize(it.safariEspMode) },
			{ config, value -> config.safariEspMode = value },
			description = "Shared by Duplico ESP and Hideyho ESP.",
		)
	}

	private val floorDropEsp = moduleSettings(ConfigSection.FLOOR_DROP_ESP) {
		group {
			toggle("Tracer to nearest", { it.floorDropEspTracerEnabled }, { config, value -> config.floorDropEspTracerEnabled = value })
		}
	}

	private val duplicoEsp = moduleSettings(ConfigSection.DUPLICO_ESP) {
		group { globalEspMode() }
		normalize { config -> config.safariEspMode = SafariEspMode.normalize(config.safariEspMode) }
	}

	private val hideyhoEsp = moduleSettings(ConfigSection.HIDEYHO_ESP) {
		group { globalEspMode() }
		normalize { config -> config.safariEspMode = SafariEspMode.normalize(config.safariEspMode) }
	}

	val modules: List<ModuleSettings> = listOf(floorDropEsp, duplicoEsp, hideyhoEsp)
}
