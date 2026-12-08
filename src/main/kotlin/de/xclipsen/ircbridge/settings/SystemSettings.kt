package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.ClientColor
import de.xclipsen.ircbridge.LoaderBridge
import de.xclipsen.ircbridge.ModUpdateChecker
import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection
import de.xclipsen.ircbridge.XclipsenUiTokens

/**
 * Settings of the System category modules. Setup has no changeable options (the mod API is fixed), so it has no panel;
 * the former Status info rows are diagnostics: `/xclipsen dev status` (backend), `/xclipsen dev loader status` and
 * `/xclipsen dev updater status`.
 */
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

	private val status = moduleSettings(ConfigSection.STATUS) {
		group {
			toggle("Check for Updates", { it.checkForUpdatesEnabled }, { config, value -> config.checkForUpdatesEnabled = value })
			toggle("Auto-Update", { it.autoUpdateEnabled }, { config, value -> config.autoUpdateEnabled = value }, enabledWhen = { it.checkForUpdatesEnabled })
			// The channel belongs to the loader (loader.json), not to BridgeConfig: it is written at once and applies on the next start.
			dropdown(
				"Update Channel",
				LoaderBridge.Channel.entries,
				LoaderBridge.Channel::label,
				{ LoaderBridge.channel() },
				{ _, channel -> LoaderBridge.setChannel(channel) },
				description = "The release channel the loader fetches on the next start.",
				onChange = { context, channel -> context.showStatus("Update channel: ${channel.label} (applies on next start)") },
			)
			button("Check Now") { context ->
				if (context.save()) {
					context.showStatus(if (ModUpdateChecker.requestCheckNow()) "Started update check." else "Update check already running or disabled.")
				}
			}
			button("Open HUD Editor") { context -> context.saveAndOpen { parent -> context.mod.openHudEditorScreen(parent) } }
		}
	}

	val modules: List<ModuleSettings> = listOf(interfaceModule, status)
}
