package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.BackupVersion
import de.xclipsen.ircbridge.ClientColor
import de.xclipsen.ircbridge.ConfigSection
import de.xclipsen.ircbridge.LoaderBridge
import de.xclipsen.ircbridge.ModUpdateChecker
import de.xclipsen.ircbridge.PlayerSync
import de.xclipsen.ircbridge.SettingsSnapshot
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
		group("Backend sync") {
			toggle(
				"Backend Sync",
				{ it.backendSyncEnabled },
				{ config, value -> config.backendSyncEnabled = value },
				description = "Keeps your macro runs and a backup of your settings in the mod backend, for your Minecraft account only.",
			)
			paragraph {
				"Sent: finished macro runs (macro, island, times, why it stopped, kills and profit where measured) and a backup of your settings " +
					"with waypoints, ESP rules, profiles and HUD places, and of your progress (visitors, dailies, slayer meter, Fairy Souls, games). " +
					"Never sent: chat, names of other players, where you are, tokens and server addresses."
			}
			paragraph { PlayerSync.statusText(it.backendSyncEnabled) }
			actions(
				ChipAction({ "Back up now" }, run = PlayerSync::requestBackup),
				ChipAction({ "Show backups" }, run = PlayerSync::loadVersions),
				visibleWhen = { it.backendSyncEnabled },
			)
			backups(SettingsSnapshot.Kind.SETTINGS, "Settings")
			backups(SettingsSnapshot.Kind.ACCOUNT, "Progress")
			paragraph { PlayerSync.picked?.let { version -> "Backup of ${PlayerSync.timeText(version.createdAt)}, version ${version.modVersion}. ${PlayerSync.preview ?: "Loading..."}" } }
			button(
				"Restore at the next start",
				visibleWhen = { PlayerSync.canRestore() },
				confirmLabel = "Restore it",
				confirmPrompt = "The next start of the game replaces these values.",
				confirmTimeoutMillis = CONFIRM_MS,
			) { context -> context.showStatus(PlayerSync.restorePicked()) }
			button(
				"Delete my data in the backend",
				danger = true,
				description = "Removes all macro runs and backups of your account from the mod backend.",
				visibleWhen = { !it.backendSyncEnabled },
				confirmLabel = "Delete all of it",
				confirmPrompt = "The backups cannot be brought back.",
				confirmTimeoutMillis = CONFIRM_MS,
			) { context ->
				if (context.save()) {
					PlayerSync.deleteAll()
					context.showStatus("Asked the backend to delete your runs and backups.")
				}
			}
		}
	}

	private const val CONFIRM_MS = 5_000L

	/** The backups of one kind the settings offer at once. */
	private const val OFFERED = 5

	private fun SettingGroupBuilder.backups(kind: SettingsSnapshot.Kind, label: String) {
		fun version(index: Int): BackupVersion? = PlayerSync.versions?.filter { it.kind == kind }?.getOrNull(index)
		actions(
			*Array(OFFERED) { index ->
				ChipAction(
					{ version(index)?.let { PlayerSync.timeText(it.createdAt) }.orEmpty() },
					isOn = { PlayerSync.picked != null && PlayerSync.picked === version(index) },
					isVisible = { version(index) != null },
				) { version(index)?.let(PlayerSync::pick) }
			},
			label = label,
			visibleWhen = { PlayerSync.versions?.any { it.kind == kind } == true },
		)
	}

	val modules: List<ModuleSettings> = listOf(interfaceModule, status)
}
