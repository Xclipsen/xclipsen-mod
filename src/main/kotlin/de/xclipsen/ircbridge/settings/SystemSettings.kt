package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.ClientColor
import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection
import de.xclipsen.ircbridge.XclipsenUiTokens

/** Settings of the System category modules migrated to the declarative model. */
internal object SystemSettings {
	private val interfaceModule = moduleSettings(ConfigSection.INTERFACE) {
		group {
			color("Accent Color", { it.uiAccentColor }, { config, value -> config.uiAccentColor = value })
			toggle("Animations", { it.uiAnimationsEnabled }, { config, value -> config.uiAnimationsEnabled = value })
		}
		normalize { config ->
			config.uiAccentColor = ClientColor.parseRgb(config.uiAccentColor)?.let(ClientColor::formatRgb) ?: XclipsenUiTokens.DEFAULT_ACCENT_HEX
		}
	}

	val modules: List<ModuleSettings> = listOf(interfaceModule)
}
