package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection

/** Settings of the Steuerung (controls) category modules. */
internal object ControlsSettings {
	private val profiles = moduleSettings(ConfigSection.PROFILES) {
		group {
			toggle("Auto Close Loadout Menu", { it.profilesAutoCloseLoadoutMenu }, { config, value -> config.profilesAutoCloseLoadoutMenu = value })
			toggle(
				"Prevent Reopen",
				{ it.profilesPreventLoadoutReopen },
				{ config, value -> config.profilesPreventLoadoutReopen = value },
				enabledWhen = { it.profilesAutoCloseLoadoutMenu },
			)
			toggle("Active Profile HUD", { it.profilesHudEnabled }, { config, value -> config.profilesHudEnabled = value })
			button("Manage Profiles", description = "Create, edit and switch the activity profiles.") { context ->
				context.saveAndOpen { parent -> context.mod.openProfilesEditorScreen(parent) }
			}
		}
	}

	private val autoSprint = moduleSettings(ConfigSection.AUTO_SPRINT) {
		group {
			toggle(
				"Disable Fully Underwater",
				{ it.autoSprintDisableWhenFullySubmerged },
				{ config, value -> config.autoSprintDisableWhenFullySubmerged = value },
			)
		}
	}

	val modules: List<ModuleSettings> = listOf(profiles, autoSprint)
}
