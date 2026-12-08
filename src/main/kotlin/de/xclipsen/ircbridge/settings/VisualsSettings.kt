package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection

/** Settings of the Visuals category modules migrated to the declarative model. */
internal object VisualsSettings {
	private val waypoints = moduleSettings(ConfigSection.WAYPOINTS) {
		group {
			button("Open editor", description = "Groups, routes, etherwarp waypoints, imports and options.") { context ->
				context.saveAndOpen { parent -> context.mod.openWaypointEditorScreen(parent) }
			}
		}
	}

	private val customEsp = moduleSettings(ConfigSection.CUSTOM_ESP) {
		group {
			button("Open editor", description = "The ESP rules: targets, islands, colours and sounds.") { context ->
				context.saveAndOpen { parent -> context.mod.openEspEditorScreen(parent) }
			}
		}
	}

	val modules: List<ModuleSettings> = listOf(waypoints, customEsp)
}
