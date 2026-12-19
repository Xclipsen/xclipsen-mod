package de.xclipsen.ircbridge.gametest

import de.xclipsen.ircbridge.ReleaseNotesFeature
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenNebulaScreen
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.TitleScreen

/** Vanilla title screen and the mod's ClickGUI as `/xclipsen` opens it; also the example for scripted shots. */
object CoreScreenshots : ScreenshotProvider {
	override fun registerScreenshots(screens: ScreenshotScreens) {
		screens.register("title", "Vanilla title screen") { TitleScreen() }

		screens.register(
			name = "config",
			description = "The ClickGUI as opened by /xclipsen, over a world; also captures a search",
			needsWorld = true,
			script = {
				// The search box is the first visible text field of the ClickGUI.
				clickWidget { it is EditBox }
				type("waypoint")
				waitTicks(2)
				capture("search")
			},
		) { client -> XclipsenNebulaScreen(client.gui.screen(), mod()) }

		screens.register(
			name = "config-status",
			description = "SYSTEM > Status settings: updates, update channel of the loader, versions",
			needsWorld = true,
		) { client -> openOn(client, "SYSTEM", "STATUS") }

		screens.register(
			name = "release-notes",
			description = "The release notes block in the open chat, as a SkyBlock join posts it",
			needsWorld = true,
		) { client ->
			ReleaseNotesFeature.chatMessage(mod().config().uiAccentColor)?.let(client.gui.hud.chat::addClientSystemMessage)
			ChatScreen("", false)
		}
	}

	/** Opens the ClickGUI on [category] with the module [section] (a `ConfigSection` name) selected, as it reopens. */
	private fun openOn(client: Minecraft, category: String, section: String): XclipsenNebulaScreen {
		val mod = mod()
		val config = mod.config().copy()
		config.uiLastCategory = category
		config.uiLastSection = section
		mod.saveAndApplyConfig(config)
		return XclipsenNebulaScreen(client.gui.screen(), mod)
	}

	private fun mod(): XclipsenIrcBridgeClient = checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" }
}
