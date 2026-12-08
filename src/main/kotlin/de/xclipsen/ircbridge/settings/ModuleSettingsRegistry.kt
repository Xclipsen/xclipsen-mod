package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.XclipsenConfigScreen
import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection
import net.minecraft.client.Minecraft

/**
 * Every module's declarative settings, collected from the per-category files. A module with settings that is not
 * migrated yet gets a temporary placeholder whose only button opens the classic ClickGUI on it; both the placeholder
 * and that screen go once every module is migrated (see `docs/nebula-ui-plan.md`).
 */
internal object ModuleSettingsRegistry {
	private val declared: Map<ConfigSection, ModuleSettings> =
		(
			SystemSettings.modules + MiningSettings.modules + GardenSettings.modules + GalateaSettings.modules + SafariSettings.modules +
				DungeonSettings.modules + VisualsSettings.modules
		).associateBy { it.section }

	private val legacy = HashMap<ConfigSection, ModuleSettings>()

	/** The settings of [section], a legacy placeholder for an unmigrated one, or null for a module without settings. */
	fun of(section: ConfigSection): ModuleSettings? {
		declared[section]?.let { return it }
		if (!section.hasSettings) return null
		return legacy.getOrPut(section) { legacyPlaceholder(section) }
	}

	fun isMigrated(section: ConfigSection): Boolean = section in declared || !section.hasSettings

	private fun legacyPlaceholder(section: ConfigSection): ModuleSettings = ModuleSettings(
		section,
		listOf(
			SettingGroup(
				"",
				listOf(
					ButtonSetting(
						"Open legacy settings",
						action = { context ->
							context.saveAndOpen { parent -> Minecraft.getInstance().gui.setScreen(XclipsenConfigScreen(parent, context.mod, section)) }
						},
						description = "These settings are not in the new ClickGUI yet.",
					),
				),
			),
		),
		legacy = true,
	)
}
