package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection

/** Every module's declarative settings, collected from the per-category files. */
internal object ModuleSettingsRegistry {
	private val declared: Map<ConfigSection, ModuleSettings> =
		(
			SystemSettings.modules + MiningSettings.modules + GardenSettings.modules + GalateaSettings.modules + SafariSettings.modules +
				DungeonSettings.modules + SkyBlockSettings.modules + VisualsSettings.modules + ControlsSettings.modules + SocialSettings.modules
		).associateBy { it.section }

	/** The settings of [section], or null for a module without settings (it gets no detail panel). */
	fun of(section: ConfigSection): ModuleSettings? = declared[section]

	/** True when every module that has settings declares them; the tests check this. */
	fun isMigrated(section: ConfigSection): Boolean = section in declared || !section.hasSettings
}
