package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient

/** Settings of the Social category modules. */
internal object SocialSettings {
	private const val MIN_POLL_INTERVAL_MS = 500L

	/** Like the classic ClickGUI's `text.trim().toLong()`: no separators. */
	private fun parseTrimmedLong(raw: String): Long? = raw.trim().toLongOrNull()

	private val ircBridge = moduleSettings(ConfigSection.IRC_BRIDGE) {
		group {
			text(
				"IRC Server URL",
				{ it.ircServerBaseUrl },
				{ config, value -> config.ircServerBaseUrl = value },
				placeholder = "http://127.0.0.1:8765",
			)
			// The IRC bearer token: shown masked, never logged or put into a status message.
			text(
				"IRC Auth Token",
				{ it.backendAuthToken },
				{ config, value -> config.backendAuthToken = value },
				placeholder = "shared secret",
				masked = true,
			)
			number(
				"Poll Interval (ms)", MIN_POLL_INTERVAL_MS, Long.MAX_VALUE,
				{ it.backendPollIntervalMs }, { config, value -> config.backendPollIntervalMs = value },
				placeholder = "minimum 500",
				invalidMessage = "Poll interval must be a number.",
				rangeMessage = "Poll interval must be at least 500 ms.",
				parse = ::parseTrimmedLong,
			)
			text(
				"IRC Format",
				{ it.ircCommandFormat },
				{ config, value -> config.ircCommandFormat = value },
				placeholder = "[IRC] <%player%> %message%",
			)
			toggle("Co-op Relay", { it.coopChatRelayEnabled }, { config, value -> config.coopChatRelayEnabled = value })
			button("Test IRC Server") { context ->
				context.showStatus("Testing connection...")
				// Runs on the IRC executor; the callback is back on the client thread.
				context.mod.testBackendConnection(context.config) { status -> context.showStatus(XclipsenIrcBridgeClient.formatStatus(status)) }
			}
		}
		normalize { config ->
			config.ircServerBaseUrl = config.ircServerBaseUrl.trim()
			config.backendAuthToken = config.backendAuthToken.trim()
		}
	}

	private val chat = moduleSettings(ConfigSection.CHAT) {
		group {
			toggle("Implosion Hider", { it.chatImplosionHiderEnabled }, { config, value -> config.chatImplosionHiderEnabled = value })
		}
	}

	private val minigames = moduleSettings(ConfigSection.MINIGAMES) {
		group {
			toggle("Invite Toasts", { it.minigameInviteToasts }, { config, value -> config.minigameInviteToasts = value })
			toggle("Sounds", { it.minigameSounds }, { config, value -> config.minigameSounds = value })
			button("Open Minigame Hub", description = "The game list: play against the computer, invite players, open or join lobbies.") { context ->
				context.saveAndOpen { parent -> context.mod.minigames().openHub(parent) }
			}
		}
	}

	val modules: List<ModuleSettings> = listOf(ircBridge, chat, minigames)
}
