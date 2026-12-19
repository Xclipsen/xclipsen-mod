package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.ClientColor
import de.xclipsen.ircbridge.ConfigSection
import de.xclipsen.ircbridge.LoaderBridge
import de.xclipsen.ircbridge.ModUpdateChecker
import de.xclipsen.ircbridge.XclipsenUiTokens

/**
 * Settings of the System category modules. The former Setup module (only the fixed mod API URL) was removed; the former
 * Status info rows are diagnostics: `/xclipsen dev status` (backend), `/xclipsen dev loader status` and
 * `/xclipsen dev updater status`.
 */
internal object SystemSettings {
	private val interfaceModule = moduleSettings(ConfigSection.INTERFACE) {
		group {
			color("Accent Color", { it.uiAccentColor }, { config, value -> config.uiAccentColor = value })
			toggle("Animations", { it.uiAnimationsEnabled }, { config, value -> config.uiAnimationsEnabled = value })
			// The HUD editor belongs to this module (its breadcrumb is System › Interface); the sidebar entry opens it too.
			button("Open HUD Editor", description = "Move and scale the HUD elements over the game.") { context ->
				context.saveAndOpen { parent -> context.mod.openHudEditorScreen(parent) }
			}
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
			toggle(
				"Release Notes on Join",
				{ it.releaseNotesOnJoinEnabled },
				{ config, value -> config.releaseNotesOnJoinEnabled = value },
				description = "Shows what's new in this version in chat once per connection when you join SkyBlock; /xclipsen changelog shows it anytime.",
			)
			button("Check Now") { context ->
				if (context.save()) {
					context.showStatus(if (ModUpdateChecker.requestCheckNow()) "Started update check." else "Update check already running or disabled.")
				}
			}
		}
	}

	val modules: List<ModuleSettings> = listOf(interfaceModule, status)
}
